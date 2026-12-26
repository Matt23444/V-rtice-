package com.example.screenrec

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Reducción de ruido por compuerta espectral con seguimiento del ruido mínimo (para un solo canal, en flujo continuo). */
private class Denoiser(private val alpha: Float, private val floor: Float) {
    private val half = N / 2
    private val win = FloatArray(N) { sqrt((0.5 - 0.5 * cos(2.0 * PI * it / N)).toFloat()) }
    private val cosT = FloatArray(half) { cos(2.0 * PI * it / N).toFloat() }
    private val sinT = FloatArray(half) { -sin(2.0 * PI * it / N).toFloat() }
    private val inBuf = FloatArray(N)
    private val acc = FloatArray(N)
    private val re = FloatArray(N)
    private val im = FloatArray(N)
    private val smooth = FloatArray(half + 1)
    private val noise = FloatArray(half + 1)
    private val gain = FloatArray(half + 1) { 1f }
    private val target = FloatArray(half + 1)
    private var primed = false

    private fun fft(inverse: Boolean) {
        // reordenar por inversión de bits
        var j = 0
        for (i in 1 until N) {
            var bit = N shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val tr = re[i]; re[i] = re[j]; re[j] = tr; val ti = im[i]; im[i] = im[j]; im[j] = ti }
        }
        var len = 2
        while (len <= N) {
            val step = N / len
            var i = 0
            while (i < N) {
                for (k in 0 until len / 2) {
                    val wr = cosT[k * step]
                    val wi = if (inverse) -sinT[k * step] else sinT[k * step]
                    val a = i + k
                    val b = a + len / 2
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) { val inv = 1f / N; for (i in 0 until N) { re[i] = re[i] * inv; im[i] = im[i] * inv } }
    }

    /** Consume HOP muestras de `src` desde `so` y escribe HOP muestras (retrasadas un salto) en `dst` desde `d`. */
    fun hop(src: FloatArray, so: Int, dst: FloatArray, d: Int) {
        System.arraycopy(inBuf, HOP, inBuf, 0, HOP)
        System.arraycopy(src, so, inBuf, HOP, HOP)
        for (i in 0 until N) { re[i] = inBuf[i] * win[i]; im[i] = 0f }
        fft(false)
        for (k in 0..half) {
            val mag = sqrt(re[k] * re[k] + im[k] * im[k])
            if (!primed) { smooth[k] = mag; noise[k] = mag * 0.7f } else {
                smooth[k] = 0.6f * smooth[k] + 0.4f * mag
                noise[k] = min(smooth[k], noise[k] * 1.001f + 1e-7f)
            }
            target[k] = (1f - alpha * noise[k] / (mag + 1e-9f)).coerceIn(floor, 1f)
        }
        primed = true
        for (k in 0..half) {
            val t = (target[if (k > 0) k - 1 else 0] + 2 * target[k] + target[if (k < half) k + 1 else half]) / 4f
            gain[k] = if (t > gain[k]) gain[k] + (t - gain[k]) * 0.6f else gain[k] + (t - gain[k]) * 0.2f
            re[k] *= gain[k]; im[k] *= gain[k]
            if (k in 1 until half) { re[N - k] = re[k]; im[N - k] = -im[k] }
        }
        fft(true)
        for (i in 0 until N) acc[i] += re[i] * win[i]
        System.arraycopy(acc, 0, dst, d, HOP)
        System.arraycopy(acc, HOP, acc, 0, HOP)
        java.util.Arrays.fill(acc, HOP, N, 0f)
    }

    companion object {
        const val N = 512
        const val HOP = 256
    }
}

/** Filtro de graves y parejado suave de volumen, muestra a muestra. */
private class Leveler(rate: Int, private val level: Boolean) {
    private val a = exp(-2.0 * PI * 80.0 / rate).toFloat()
    private var px = 0f
    private var py = 0f
    private var power = 0.0004f
    private var g = 1f
    private val pk = (1.0 / (0.4 * rate)).toFloat()
    private val gk = (1.0 / (0.35 * rate)).toFloat()

    fun process(x: Float): Float {
        val y = a * (py + x - px)
        px = x; py = y
        var o = y
        if (level) {
            power += (y * y - power) * pk
            val rms = sqrt(power)
            if (rms > 0.006f) g += ((0.12f / rms).coerceIn(0.6f, 4f) - g) * gk
            o = y * g
        }
        return o.coerceIn(-0.98f, 0.98f)
    }
}

/**
 * Limpieza de voz: filtro de graves, reducción de ruido constante (nivel 1 suave, 2 fuerte) y volumen parejo.
 * Trabaja con audio PCM de 16 bits y no cambia la duración.
 */
class VoiceCleanProcessor(private val strength: Int, private val level: Boolean) : BaseAudioProcessor() {
    private var ch = 1
    private var dens: Array<Denoiser?> = arrayOf()
    private var lev: Array<Leveler> = arrayOf()
    private var pend: Array<FloatArray> = arrayOf()
    private var pn = 0
    private var skip = 0
    private var totalIn = 0L
    private var emitted = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun onFlush() {
        ch = inputAudioFormat.channelCount
        val rate = inputAudioFormat.sampleRate
        val alpha = if (strength >= 2) 2.4f else 1.5f
        val floor = if (strength >= 2) 0.08f else 0.25f
        dens = Array(ch) { if (strength > 0) Denoiser(alpha, floor) else null }
        lev = Array(ch) { Leveler(rate, level) }
        pend = Array(ch) { FloatArray(Denoiser.HOP) }
        pn = 0
        skip = if (strength > 0) Denoiser.HOP else 0
        totalIn = 0
        emitted = 0
    }

    private fun emit(chans: Array<FloatArray>, n: Int) {
        var start = 0
        if (skip > 0) { val s = min(skip, n); skip -= s; start = s }
        val count = min((n - start).toLong(), totalIn - emitted).toInt().coerceAtLeast(0)
        val out = replaceOutputBuffer(count * ch * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until count) {
            for (c in 0 until ch) {
                val v = lev[c].process(chans[c][start + i])
                out.putShort((v * 32767f).toInt().coerceIn(-32768, 32767).toShort())
            }
        }
        emitted += count
        out.flip()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frames = inputBuffer.remaining() / (2 * ch)
        if (frames == 0) { replaceOutputBuffer(0).flip(); return }
        val src = inputBuffer.order(ByteOrder.nativeOrder())
        val tmp = Array(ch) { FloatArray(frames) }
        for (i in 0 until frames) for (c in 0 until ch) tmp[c][i] = src.getShort() / 32768f
        totalIn += frames
        if (strength == 0) { emit(tmp, frames); return }
        val total = pn + frames
        val hops = total / Denoiser.HOP
        val out = Array(ch) { FloatArray(hops * Denoiser.HOP) }
        for (c in 0 until ch) {
            val all = FloatArray(total)
            System.arraycopy(pend[c], 0, all, 0, pn)
            System.arraycopy(tmp[c], 0, all, pn, frames)
            for (h in 0 until hops) dens[c]!!.hop(all, h * Denoiser.HOP, out[c], h * Denoiser.HOP)
            val rest = total - hops * Denoiser.HOP
            java.util.Arrays.fill(pend[c], 0f)
            System.arraycopy(all, hops * Denoiser.HOP, pend[c], 0, rest)
        }
        pn = total - hops * Denoiser.HOP
        emit(out, hops * Denoiser.HOP)
    }

    override fun onQueueEndOfStream() {
        if (strength == 0) return
        val hop = Denoiser.HOP
        val hops = if (pn > 0) 2 else 1
        val out = Array(ch) { FloatArray(hops * hop) }
        for (c in 0 until ch) {
            val zeros = FloatArray(hop)
            var o = 0
            if (pn > 0) { dens[c]!!.hop(pend[c], 0, out[c], o); o += hop }   // el resto, completado con ceros
            dens[c]!!.hop(zeros, 0, out[c], o)
        }
        pn = 0
        emit(out, hops * hop)
    }
}
