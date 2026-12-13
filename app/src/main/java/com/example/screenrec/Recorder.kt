package com.example.screenrec

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.locks.LockSupport

/**
 * Graba pantalla (H.264 por hardware) + audio interno (AAC) directamente a un MP4.
 * No usa librerías externas: solo las APIs nativas de Android.
 */
class Recorder(
    private val projection: MediaProjection,
    private val fd: FileDescriptor?,
    private val width: Int,
    private val height: Int,
    private val dpi: Int,
    private val fps: Int,
    private val videoBitrate: Int,
    private val withAudio: Boolean,
    private val audioBitrate: Int,
    private val withMic: Boolean = false,
    private val rtmp: RtmpPublisher? = null,
) {
    private class Sample(val isVideo: Boolean, val data: ByteArray, val pts: Long, val flags: Int)

    companion object {
        private const val SAMPLE_RATE = 44100
        private const val CHANNELS = 2
    }

    private val lock = Any()
    private val pending = ArrayList<Sample>()

    private var muxer: MediaMuxer? = null
    private var vTrack = -1
    private var aTrack = -1
    private var muxerStarted = false

    @Volatile private var running = false
    private var audioOn = false

    private val clock = PauseClock()
    @Volatile var paused = false
        private set
    private val muxInfo = MediaCodec.BufferInfo()

    private var originUs = 0L
    private var vBaseUs = Long.MIN_VALUE
    private var lastV = -1L
    private var lastA = -1L

    private var vCodec: MediaCodec? = null
    private var aCodec: MediaCodec? = null
    private var aRecord: AudioRecord? = null
    private var mRecord: AudioRecord? = null
    private var inputSurface: Surface? = null
    private var display: VirtualDisplay? = null
    private var vThread: Thread? = null
    private var aThread: Thread? = null

    fun start() {
        originUs = System.nanoTime() / 1000
        if (rtmp == null) muxer = MediaMuxer(fd!!, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        audioOn = (withAudio || withMic) && setupAudio()
        if (rtmp != null) {
            rtmp.sendMetadata(width, height, fps, videoBitrate / 1000, audioOn, audioBitrate / 1000)
            if (audioOn) rtmp.sendAudioConfig()
        }
        setupVideo()
        running = true
        vThread = Thread({ videoLoop() }, "rec-video").also { it.start() }
        if (audioOn) aThread = Thread({ audioLoop() }, "rec-audio").also { it.start() }
    }

    // ---------------------------------------------------------------- video

    private fun videoFormat(high: Boolean): MediaFormat =
        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, videoBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            // Directo: bitrate constante (YouTube lo prefiere). Archivo: variable (mejor calidad por tamaño).
            setInteger(
                MediaFormat.KEY_BITRATE_MODE,
                if (rtmp != null) MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                else MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            )
            // Si la pantalla está quieta, repite el último fotograma para no dejar huecos.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, if (rtmp != null) 200_000L else 500_000L)
            setInteger(MediaFormat.KEY_PRIORITY, 0)   // tiempo real
            if (rtmp != null) setInteger(MediaFormat.KEY_LATENCY, 1)
            if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            if (high) {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
                setInteger(MediaFormat.KEY_LEVEL, highLevel())
            }
        }

    /** Nivel más alto que el codificador admite con el perfil High, o 0 si no lo admite. */
    private fun highLevel(): Int {
        var best = 0
        try {
            val info = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).let {
                val i = it.codecInfo
                it.release()
                i
            }
            for (pl in info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).profileLevels) {
                if (pl.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh && pl.level > best) best = pl.level
            }
        } catch (ex: Exception) {
        }
        return best
    }

    private fun setupVideo() {
        var codec: MediaCodec? = null
        val tryHigh = highLevel() > 0
        for (high in if (tryHigh) listOf(true, false) else listOf(false)) {
            try {
                val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                try {
                    c.configure(videoFormat(high), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                } catch (ex: Exception) {
                    c.release()
                    throw ex
                }
                codec = c
                break
            } catch (ex: Exception) {
                if (!high) throw ex
            }
        }
        val c = codec ?: throw IllegalStateException("No hay codificador de video")
        val surface = c.createInputSurface()
        c.start()
        vCodec = c
        inputSurface = surface
        display = projection.createVirtualDisplay(
            "Vortice", width, height, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null
        )
    }

    private fun videoLoop() {
        val codec = vCodec ?: return
        val info = MediaCodec.BufferInfo()
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        try {
            while (true) {
                val i = codec.dequeueOutputBuffer(info, 50_000)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (rtmp == null) synchronized(lock) {
                        vTrack = muxer!!.addTrack(codec.outputFormat)
                        tryStart()
                    }
                } else if (i >= 0) {
                    val buf = codec.getOutputBuffer(i)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        if (rtmp != null && buf != null) sendVideoConfig(buf, info)
                        info.size = 0
                    }
                    if (info.size > 0 && buf != null) emit(true, buf, info)
                    codec.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } catch (ex: Exception) {
        }
    }

    // ---------------------------------------------------------------- audio

    private fun audioFormat(channelMask: Int): AudioFormat = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(SAMPLE_RATE)
        .setChannelMask(channelMask)
        .build()

    private fun bufferSize(channelMask: Int): Int {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        return maxOf(minBuf, 4096) * 4
    }

    /** Audio que suena en el teléfono (apps, juegos, videos). */
    private fun buildInternal(): AudioRecord? = try {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val rec = AudioRecord.Builder()
            .setAudioFormat(audioFormat(AudioFormat.CHANNEL_IN_STEREO))
            .setBufferSizeInBytes(bufferSize(AudioFormat.CHANNEL_IN_STEREO))
            .setAudioPlaybackCaptureConfig(cfg)
            .build()
        if (rec.state == AudioRecord.STATE_INITIALIZED) rec else { rec.release(); null }
    } catch (ex: Exception) {
        null
    }

    /** Micrófono (mono; se convierte a estéreo al mezclar). */
    private fun buildMic(): AudioRecord? = try {
        val rec = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(audioFormat(AudioFormat.CHANNEL_IN_MONO))
            .setBufferSizeInBytes(bufferSize(AudioFormat.CHANNEL_IN_MONO))
            .build()
        if (rec.state == AudioRecord.STATE_INITIALIZED) rec else { rec.release(); null }
    } catch (ex: Exception) {
        null
    }

    private fun setupAudio(): Boolean {
        if (withAudio) aRecord = buildInternal()
        if (withMic) mRecord = buildMic()
        if (aRecord == null && mRecord == null) return false
        return try {
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, audioBitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            aCodec = codec
            true
        } catch (ex: Exception) {
            aRecord?.release()
            aRecord = null
            mRecord?.release()
            mRecord = null
            false
        }
    }

    private fun sample(b: ByteArray, i: Int): Int = (b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xFF)

    private fun put(b: ByteArray, i: Int, v: Int) {
        val c = v.coerceIn(-32768, 32767)
        b[i] = (c and 0xFF).toByte()
        b[i + 1] = ((c shr 8) and 0xFF).toByte()
    }

    private class Chunk(val data: ByteArray) { @JvmField var len = 0 }

    /** Lee una fuente de audio en su propio hilo. Si se pierde (p. ej. cambian los auriculares), la vuelve a crear. */
    private inner class Reader(private val isInternal: Boolean, first: AudioRecord) :
        Thread(if (isInternal) "rec-in" else "rec-mic") {
        val queue = ArrayBlockingQueue<Chunk>(12)
        val free = ArrayBlockingQueue<Chunk>(16)
        @Volatile var alive = true
        private var rec: AudioRecord? = first
        private val size = if (isInternal) 4096 else 2048

        init {
            repeat(16) { free.offer(Chunk(ByteArray(size))) }
        }

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            try { rec?.startRecording() } catch (ex: Exception) { drop() }
            while (alive) {
                val r = rec
                if (r == null) {
                    try { sleep(400) } catch (ex: InterruptedException) { break }
                    val nr = if (isInternal) buildInternal() else buildMic()
                    if (nr != null) {
                        try {
                            nr.startRecording()
                            rec = nr
                        } catch (ex: Exception) {
                            try { nr.release() } catch (e2: Exception) {}
                        }
                    }
                    continue
                }
                val c = free.poll() ?: queue.poll()
                if (c == null) { try { sleep(5) } catch (ex: InterruptedException) { break }; continue }
                val n = try { r.read(c.data, 0, size) } catch (ex: Exception) { -1 }
                if (n > 0) {
                    c.len = n
                    if (!queue.offer(c)) {
                        queue.poll()?.let { free.offer(it) }
                        queue.offer(c)
                    }
                } else {
                    free.offer(c)
                    if (n < 0) drop()
                }
            }
            drop()
        }

        fun recycle(c: Chunk) { free.offer(c) }

        /** Descarta lo acumulado (al reanudar, para no mezclar audio viejo). */
        fun flush() {
            while (true) free.offer(queue.poll() ?: break)
        }

        private fun drop() {
            val r = rec
            rec = null
            if (r != null) {
                try { r.stop() } catch (ex: Exception) {}
                try { r.release() } catch (ex: Exception) {}
            }
        }
    }

    /** Compresión suave para que no sature (evita la distorsión al sumar juego + voz). */
    private fun softClip(v: Float): Int {
        val x = v / 32768f
        val a = kotlin.math.abs(x)
        val y = if (a <= 0.8f) x else kotlin.math.sign(x) * (0.8f + 0.2f * kotlin.math.tanh((a - 0.8f) / 0.2f))
        return (y * 32767f).toInt()
    }

    /** Mezcla un bloque de 1024 muestras: interno (estéreo) + micrófono (mono). Si falta una fuente, va en silencio. */
    private fun mixChunk(a: Chunk?, m: Chunk?, out: ByteArray, hasIn: Boolean, hasMic: Boolean) {
        val gA = if (hasMic) 0.85f else 1f
        val gM = if (hasIn) 1.6f else 1.3f
        for (f in 0 until 1024) {
            var l = 0f
            var r = 0f
            if (a != null && f * 4 + 3 < a.len) {
                l += sample(a.data, f * 4) * gA
                r += sample(a.data, f * 4 + 2) * gA
            }
            if (m != null && f * 2 + 1 < m.len) {
                val v = sample(m.data, f * 2) * gM
                l += v
                r += v
            }
            put(out, f * 4, softClip(l))
            put(out, f * 4 + 2, softClip(r))
        }
    }

    private fun takeLatest(r: Reader): Chunk? {
        val q = r.queue
        while (q.size > 3) q.poll()?.let { r.recycle(it) }   // si se acumula retraso, se descarta lo más viejo
        return q.poll()
    }

    private fun feedAudio(codec: MediaCodec, data: ByteArray, pts: Long) {
        var tries = 0
        while (tries++ < 5) {
            val idx = codec.dequeueInputBuffer(10_000)
            if (idx >= 0) {
                val ib = codec.getInputBuffer(idx)!!
                ib.clear()
                ib.put(data, 0, data.size)
                codec.queueInputBuffer(idx, 0, data.size, pts, 0)
                return
            }
        }
    }

    /**
     * Un solo hilo marca el ritmo (un bloque cada ~23 ms según el reloj real) y mezcla lo que hayan
     * leído las fuentes. Así, aunque una fuente se corte, el audio no se detiene ni se desincroniza.
     */
    private fun audioLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val codec = aCodec ?: return
        val inR = aRecord?.let { Reader(true, it) }
        val micR = mRecord?.let { Reader(false, it) }
        val info = MediaCodec.BufferInfo()
        val out = ByteArray(4096)
        val frameNs = 1024L * 1_000_000_000L / SAMPLE_RATE
        var chunks = 0L
        try {
            inR?.start()
            micR?.start()
            val startNs = System.nanoTime()
            val baseUs = (startNs / 1000 - originUs).coerceAtLeast(0L)
            var wasPaused = false
            while (running) {
                if (paused) {
                    // En pausa: no se alimenta el codificador; solo se vacían las fuentes.
                    inR?.flush(); micR?.flush()
                    wasPaused = true
                    LockSupport.parkNanos(20_000_000L)
                    continue
                }
                if (wasPaused) { inR?.flush(); micR?.flush(); wasPaused = false }
                val due = startNs + (chunks + 1) * frameNs + clock.totalPaused() * 1000L
                var wait = due - System.nanoTime()
                while (wait > 0 && running) {
                    LockSupport.parkNanos(wait)
                    wait = due - System.nanoTime()
                }
                if (!running) break
                val a = inR?.let { takeLatest(it) }
                val m = micR?.let { takeLatest(it) }
                mixChunk(a, m, out, inR != null, micR != null)
                if (a != null) inR?.recycle(a)
                if (m != null) micR?.recycle(m)
                feedAudio(codec, out, baseUs + chunks * 1024L * 1_000_000L / SAMPLE_RATE)
                chunks++
                drainAudio(codec, info, 0)
            }
            // Fin de flujo
            val endPts = baseUs + chunks * 1024L * 1_000_000L / SAMPLE_RATE
            var queued = false
            var tries = 0
            while (!queued && tries++ < 50) {
                val idx = codec.dequeueInputBuffer(20_000)
                if (idx >= 0) {
                    codec.queueInputBuffer(idx, 0, 0, endPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    queued = true
                }
            }
            tries = 0
            while (tries++ < 100) {
                if (drainAudio(codec, info, 10_000)) break
            }
        } catch (ex: Exception) {
            // Si el audio falla de verdad, se sigue con video solamente.
            synchronized(lock) {
                audioOn = false
                tryStart()
            }
        } finally {
            inR?.alive = false
            micR?.alive = false
            try { inR?.join(800) } catch (ex: Exception) {}
            try { micR?.join(800) } catch (ex: Exception) {}
        }
    }

    /** Devuelve true si llegó el fin de flujo. */
    private fun drainAudio(codec: MediaCodec, info: MediaCodec.BufferInfo, timeoutUs: Long): Boolean {
        while (true) {
            val i = codec.dequeueOutputBuffer(info, timeoutUs)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (rtmp == null) synchronized(lock) {
                    aTrack = muxer!!.addTrack(codec.outputFormat)
                    tryStart()
                }
            } else if (i >= 0) {
                val buf = codec.getOutputBuffer(i)
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (info.size > 0 && buf != null) emit(false, buf, info)
                codec.releaseOutputBuffer(i, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
            } else {
                return false
            }
        }
    }

    /** Saca SPS y PPS del bloque de configuración del codificador y los manda al servidor. */
    private fun sendVideoConfig(buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        val bytes = ByteArray(info.size)
        buf.position(info.offset)
        buf.limit(info.offset + info.size)
        buf.get(bytes)
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        for (n in RtmpPublisher.splitAnnexB(bytes)) {
            val type = bytes[n[0]].toInt() and 0x1F
            val nal = bytes.copyOfRange(n[0], n[0] + n[1])
            if (type == 7 && sps == null) sps = nal
            if (type == 8 && pps == null) pps = nal
        }
        if (sps != null && pps != null) rtmp?.sendVideoConfig(sps, pps)
    }

    // ---------------------------------------------------------------- muxer

    private fun emit(isVideo: Boolean, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(lock) {
            var pts: Long
            if (isVideo) {
                if (vBaseUs == Long.MIN_VALUE) {
                    // Normalmente la marca de tiempo del video usa el mismo reloj que nanoTime().
                    val d = info.presentationTimeUs - originUs
                    vBaseUs = if (d in -2_000_000L..10_000_000L) originUs else info.presentationTimeUs
                }
                val rel: Long
                if (vBaseUs == originUs) {
                    // Mismo reloj: se descartan los fotogramas de la pausa y se resta el tiempo pausado.
                    val m = clock.map(info.presentationTimeUs)
                    if (m < 0) return
                    rel = m - vBaseUs
                } else {
                    if (clock.isPaused()) return
                    rel = info.presentationTimeUs - vBaseUs - clock.totalPaused()
                }
                pts = rel.coerceAtLeast(0L)
                if (pts <= lastV) pts = lastV + 1
                lastV = pts
            } else {
                pts = info.presentationTimeUs.coerceAtLeast(0L)
                if (pts <= lastA) pts = lastA + 1
                lastA = pts
            }

            buf.position(info.offset)
            buf.limit(info.offset + info.size)

            if (rtmp != null) {
                val copy = ByteArray(info.size)
                buf.get(copy)
                if (isVideo) rtmp.sendVideoFrame(copy, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0, pts)
                else rtmp.sendAudioFrame(copy, pts)
                return
            }

            if (!muxerStarted) {
                val copy = ByteArray(info.size)
                buf.get(copy)
                pending.add(Sample(isVideo, copy, pts, info.flags))
                return
            }
            val bi = muxInfo
            bi.set(info.offset, info.size, pts, info.flags)
            try {
                muxer!!.writeSampleData(if (isVideo) vTrack else aTrack, buf, bi)
            } catch (ex: Exception) {
            }
        }
    }

    /** Debe llamarse con [lock] tomado. Arranca el muxer cuando están listas las pistas. */
    private fun tryStart() {
        if (muxerStarted || muxer == null) return
        if (vTrack >= 0 && (!audioOn || aTrack >= 0)) {
            muxer!!.start()
            muxerStarted = true
            val bi = MediaCodec.BufferInfo()
            for (s in pending) {
                bi.set(0, s.data.size, s.pts, s.flags)
                try {
                    muxer!!.writeSampleData(if (s.isVideo) vTrack else aTrack, ByteBuffer.wrap(s.data), bi)
                } catch (ex: Exception) {
                }
            }
            pending.clear()
        }
    }

    // ---------------------------------------------------------------- pausa y captura

    private fun nowUs() = System.nanoTime() / 1000

    fun pause() {
        if (!running || paused || rtmp != null) return
        clock.pause(nowUs())
        paused = true
        try {
            vCodec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_SUSPEND, 1) })
        } catch (ex: Exception) {}
    }

    fun resume() {
        if (!running || !paused) return
        clock.resume(nowUs())
        try {
            vCodec?.setParameters(Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_SUSPEND, 0)
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            })
        } catch (ex: Exception) {}
        paused = false
    }

    /**
     * Toma un fotograma sin pedir otro permiso de captura: durante un instante la pantalla virtual
     * (la misma de la grabación) se redirige a un ImageReader y luego vuelve al codificador.
     * La imagen sale al tamaño de la grabación. Llamar desde un hilo que no sea el principal.
     */
    fun grabFrame(): Bitmap? {
        val d = display ?: return null
        val surf = inputSurface ?: return null
        val ht = HandlerThread("rec-shot").also { it.start() }
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val latch = java.util.concurrent.CountDownLatch(1)
        var bmp: Bitmap? = null
        reader.setOnImageAvailableListener({ r ->
            val img = try { r.acquireLatestImage() } catch (ex: Exception) { null }
            if (img != null) {
                if (bmp == null) {
                    try { bmp = Store.toBitmap(img) } catch (ex: Exception) {}
                    latch.countDown()
                }
                img.close()
            }
        }, Handler(ht.looper))
        try {
            d.surface = reader.surface
            latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (ex: Exception) {
        } finally {
            try { d.surface = surf } catch (ex: Exception) {}
            reader.close()
            ht.quitSafely()
        }
        return bmp
    }

    // ---------------------------------------------------------------- stop

    fun stop() {
        if (!running) return
        running = false
        try { display?.release() } catch (ex: Exception) {}
        try { vCodec?.signalEndOfInputStream() } catch (ex: Exception) {}
        try { aThread?.join(3000) } catch (ex: Exception) {}
        try { vThread?.join(3000) } catch (ex: Exception) {}

        try { vCodec?.stop() } catch (ex: Exception) {}
        try { vCodec?.release() } catch (ex: Exception) {}
        try { aCodec?.stop() } catch (ex: Exception) {}
        try { aCodec?.release() } catch (ex: Exception) {}
        try { aRecord?.release() } catch (ex: Exception) {}
        try { mRecord?.release() } catch (ex: Exception) {}
        try { inputSurface?.release() } catch (ex: Exception) {}

        synchronized(lock) {
            try { if (muxerStarted) muxer?.stop() } catch (ex: Exception) {}
            try { muxer?.release() } catch (ex: Exception) {}
            muxerStarted = false
        }
    }
}
