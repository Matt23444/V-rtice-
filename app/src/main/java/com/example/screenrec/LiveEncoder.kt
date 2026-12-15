package com.example.screenrec

import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Process
import android.view.Surface
import kotlin.concurrent.thread

/**
 * H.264 + AAC en vivo empaquetados en fMP4 hacia [hub]. Solo trabaja mientras [setActive] sea true,
 * salvo al arrancar, hasta conocer el formato del video.
 */
class LiveEncoder(
    val hub: LiveHub,
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val maxBitrate: Int,
    private val sampleRate: Int,          // 0 = sin audio
    private val audioSource: () -> AudioRecord?,
) {
    private lateinit var video: MediaCodec
    private lateinit var repeater: GlRepeater
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null

    @Volatile private var running = true
    @Volatile private var active = false
    @Volatile private var muxer: FragMp4Muxer? = null
    @Volatile private var t0 = 0L                 // µs (reloj System.nanoTime)
    private var bitrate = maxBitrate

    val surface: Surface get() = repeater.surface()

    fun start() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, maxBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
        }
        val v = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            v.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val input = v.createInputSurface()
            v.start()
            video = v
            repeater = GlRepeater(input, width, height, fps)
        } catch (ex: Exception) {
            v.release()
            throw ex
        }
        t0 = System.nanoTime() / 1000
        repeater.setRunning(true)
        videoThread = thread(name = "live-video") { videoLoop() }
        if (sampleRate > 0) audioThread = thread(name = "live-audio") { audioLoop() }
    }

    fun setActive(on: Boolean) {
        if (on == active) return
        active = on
        if (on) {
            repeater.setRunning(true)
            keyFrame()
        } else if (muxer != null) {
            repeater.setRunning(false)
            hub.clearCache()
        }
    }

    private fun param(key: String, value: Int) {
        try { video.setParameters(Bundle().apply { putInt(key, value) }) } catch (ex: Exception) {}
    }

    fun keyFrame() = param(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)

    /** Se llama cada pocos segundos: baja la tasa si hubo atascos y la recupera poco a poco. */
    fun adapt(drops: Int) {
        val next = if (drops > 0) (bitrate * 7 / 10).coerceAtLeast(maxBitrate / 4)
        else (bitrate * 11 / 10).coerceAtMost(maxBitrate)
        if (next != bitrate) {
            bitrate = next
            param(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, next)
        }
        if (drops > 0) keyFrame()
    }

    private fun videoLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        val info = MediaCodec.BufferInfo()
        var bytes = ByteArray(128 * 1024)
        var held: ByteArray? = null        // muestra en espera: su duración es la distancia a la siguiente
        var heldTime = 0L
        var heldKey = false
        while (running) {
            val i = try { video.dequeueOutputBuffer(info, 20_000) } catch (ex: Exception) { break }
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = video.outputFormat
                fun nal(name: String): ByteArray? = f.getByteBuffer(name)?.let { b ->
                    FragMp4Muxer.strip(ByteArray(b.remaining()).also { b.duplicate().get(it) })
                }
                val sps = nal("csd-0") ?: continue
                val pps = nal("csd-1") ?: continue
                val m = FragMp4Muxer(width, height, sps, pps, sampleRate, 2)
                muxer = m
                hub.setInit(m.init(), m.codecs())
                if (!active) repeater.setRunning(false)
                continue
            }
            if (i < 0) continue
            val m = muxer
            val buf = video.getOutputBuffer(i)
            if (buf != null && m != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                if (bytes.size < info.size) bytes = ByteArray(info.size * 2)
                buf.position(info.offset)
                buf.get(bytes, 0, info.size)
                val sample = FragMp4Muxer.toAvcc(bytes, info.size)
                val time = ((info.presentationTimeUs - t0) * 9 / 100).coerceAtLeast(heldTime + 1)
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                held?.let {
                    // Tras una pausa no se estira el último fotograma: el visor salta el hueco.
                    val d = (time - heldTime).coerceAtMost(FragMp4Muxer.VIDEO_SCALE / 2L).toInt()
                    hub.push(m.video(it, heldTime, d, heldKey), heldKey)
                }
                held = sample
                heldTime = time
                heldKey = key
            }
            video.releaseOutputBuffer(i, false)
        }
    }

    private fun audioLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        var rec: AudioRecord? = null
        var aac: MediaCodec? = null
        val pcm = ByteArray(4096)                 // 1024 muestras estéreo
        val info = MediaCodec.BufferInfo()
        var samples = -1L                         // posición de la siguiente trama
        var fed = 0L
        var retryAt = 0L
        try {
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, pcm.size)
            }
            aac = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            aac.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            aac.start()
            while (running) {
                if (!active) {
                    rec?.let { try { it.stop() } catch (ex: Exception) {}; it.release() }
                    rec = null
                    samples = -1
                    Thread.sleep(100)
                    continue
                }
                if (rec == null && System.currentTimeMillis() >= retryAt) {
                    retryAt = System.currentTimeMillis() + 1000
                    rec = audioSource()?.also { try { it.startRecording() } catch (ex: Exception) {} }
                }
                var n = rec?.read(pcm, 0, pcm.size) ?: 0
                if (n <= 0) {
                    // Fuente perdida: se envía silencio para que el video no se detenga en el visor.
                    rec?.release()
                    rec = null
                    pcm.fill(0)
                    n = pcm.size
                    Thread.sleep(1000L * (n / 4) / sampleRate)
                }
                val now = (System.nanoTime() / 1000 - t0) * sampleRate / 1_000_000 - n / 4
                // Reloj por muestras, corregido solo si se desvía más de 150 ms del reloj del video.
                if (samples < 0 || Math.abs(now - samples) > sampleRate * 15L / 100) samples = now.coerceAtLeast(0)
                val i = aac.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    aac.getInputBuffer(i)!!.apply { clear(); put(pcm, 0, n) }
                    fed = samples * 1_000_000 / sampleRate
                    aac.queueInputBuffer(i, 0, n, fed, 0)
                    samples += n / 4
                }
                while (true) {
                    val o = aac.dequeueOutputBuffer(info, 0)
                    if (o < 0) break
                    val m = muxer
                    val b = aac.getOutputBuffer(o)
                    if (b != null && m != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val data = ByteArray(info.size)
                        b.position(info.offset)
                        b.get(data)
                        hub.push(m.audio(data, info.presentationTimeUs * sampleRate / 1_000_000), false)
                    }
                    aac.releaseOutputBuffer(o, false)
                }
            }
        } catch (ex: Exception) {
            // sin audio
        } finally {
            try { rec?.release() } catch (ex: Exception) {}
            try { aac?.release() } catch (ex: Exception) {}
        }
    }

    fun stop() {
        running = false
        try { videoThread?.join(1000) } catch (ex: Exception) {}
        try { audioThread?.join(1500) } catch (ex: Exception) {}
        try { repeater.release() } catch (ex: Exception) {}
        try { video.stop() } catch (ex: Exception) {}
        try { video.release() } catch (ex: Exception) {}
    }
}
