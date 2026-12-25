package com.example.screenrec

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.LruCache
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.effect.BitmapOverlay
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Filtros y ajustes de color. La misma matriz sirve para la vista previa y para exportar. */
object FilterLib {
    val NAMES = arrayOf(
        "Original", "Blanco y negro", "Noir", "Sepia", "Cálido", "Frío", "Vívido", "Dramático",
        "Vintage", "Cine", "Desvanecido", "Atardecer", "Menta", "Negativo",
        "Cyberpunk", "Polaroid", "Noche americana", "Verano", "Otoño", "Hielo", "Dorado", "Matriz", "Duotono violeta", "Rosa"
    )

    private val IDENTITY = floatArrayOf(
        1f, 0f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f, 0f,
        0f, 0f, 1f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f
    )

    private fun rgb(r: Float, g: Float, b: Float, o: Float = 0f) = floatArrayOf(
        r, 0f, 0f, 0f, o, 0f, g, 0f, 0f, o, 0f, 0f, b, 0f, o, 0f, 0f, 0f, 1f, 0f
    )

    private fun then(a: FloatArray, b: FloatArray) = ColorMatrix(a).also { it.postConcat(ColorMatrix(b)) }.array

    private fun sat(s: Float) = ColorMatrix().also { it.setSaturation(s) }.array
    private fun contrast(c: Float) = rgb(c, c, c, 128f * (1 - c))

    private fun preset(i: Int): FloatArray = when (i) {
        1 -> sat(0f)
        2 -> then(sat(0f), then(contrast(1.45f), rgb(1f, 1f, 1f, -18f)))
        3 -> floatArrayOf(
            0.393f, 0.769f, 0.189f, 0f, 0f,
            0.349f, 0.686f, 0.168f, 0f, 0f,
            0.272f, 0.534f, 0.131f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
        4 -> rgb(1.12f, 1.03f, 0.86f)
        5 -> rgb(0.88f, 1f, 1.15f)
        6 -> then(sat(1.5f), contrast(1.1f))
        7 -> then(sat(0.8f), contrast(1.35f))
        8 -> then(sat(0.7f), then(rgb(1.08f, 1f, 0.88f), then(contrast(0.92f), rgb(1f, 1f, 1f, 14f))))
        9 -> then(
            floatArrayOf(
                1.12f, 0f, -0.06f, 0f, 0f,
                0f, 1f, 0.02f, 0f, 0f,
                -0.04f, 0.06f, 1.1f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            ), contrast(1.1f)
        )
        10 -> then(sat(0.85f), then(contrast(0.85f), rgb(1f, 1f, 1f, 22f)))
        11 -> then(rgb(1.2f, 1f, 0.8f), sat(1.2f))
        12 -> rgb(0.92f, 1.08f, 1f)
        13 -> rgb(-1f, -1f, -1f, 255f)
        14 -> then(then(rgb(1.1f, 0.9f, 1.25f), sat(1.3f)), contrast(1.1f))
        15 -> then(rgb(1.06f, 1f, 0.9f, 8f), then(sat(0.85f), contrast(0.9f)))
        16 -> then(rgb(0.6f, 0.75f, 1.1f, -10f), contrast(1.1f))
        17 -> then(rgb(1.1f, 1.04f, 0.92f), sat(1.25f))
        18 -> then(rgb(1.15f, 0.98f, 0.8f), sat(1.1f))
        19 -> then(rgb(0.85f, 1f, 1.2f), sat(0.8f))
        20 -> then(rgb(1.2f, 1.05f, 0.7f), contrast(1.05f))
        21 -> then(sat(0f), rgb(0.2f, 1.1f, 0.3f))
        22 -> then(sat(0f), rgb(0.75f, 0.45f, 1.1f, 10f))
        23 -> then(rgb(1.1f, 0.9f, 1.05f), sat(1.2f))
        else -> IDENTITY
    }

    /** Matriz final (filtro con su intensidad + ajustes). null si no cambia nada. */
    fun matrix(p: Project): ColorMatrix? {
        val neutral = p.filter == 0 && p.brightness == 0 && p.contrast == 0 && p.saturation == 0 &&
            p.warmth == 0 && p.tint == 0 && p.fade == 0
        if (neutral) return null
        val a = p.filterAmount / 100f
        val pre = preset(p.filter)
        var m = FloatArray(20) { IDENTITY[it] + (pre[it] - IDENTITY[it]) * a }
        if (p.saturation != 0) m = then(m, sat(1f + p.saturation / 100f))
        if (p.contrast != 0) m = then(m, contrast(1f + p.contrast / 100f * 0.6f))
        if (p.brightness != 0) { val o = p.brightness / 100f * 70f; m = then(m, rgb(1f, 1f, 1f, o)) }
        if (p.warmth != 0) { val w = p.warmth / 100f * 0.18f; m = then(m, rgb(1f + w, 1f, 1f - w)) }
        if (p.tint != 0) { val t = p.tint / 100f * 0.16f; m = then(m, rgb(1f + t / 2, 1f - t, 1f + t / 2)) }
        if (p.fade != 0) { val f = p.fade / 100f; m = then(m, rgb(1f - 0.2f * f, 1f - 0.2f * f, 1f - 0.2f * f, 30f * f)) }
        return ColorMatrix(m)
    }

    /** La misma matriz en el formato 4x4 por columnas que usa Media3 (desplazamientos en 0..1). */
    fun gl(p: Project): FloatArray? {
        val a = matrix(p)?.array ?: return null
        val m = FloatArray(16)
        for (row in 0..2) {
            for (col in 0..2) m[col * 4 + row] = a[row * 5 + col]
            m[12 + row] = a[row * 5 + 4] / 255f
        }
        m[15] = 1f
        return m
    }

    /** Matriz de un filtro suelto, para las miniaturas del selector. */
    fun previewMatrix(i: Int): ColorMatrix? = if (i == 0) null else ColorMatrix(preset(i))
}

/** Fundidos entre fragmentos y al principio/final. Devuelve (factor 1..0, color 0 negro / 1 blanco). */
object FadeMath {
    const val DIP_MS = 400L
    const val EDGE_MS = 700L

    fun at(p: Project, i: Int, localMs: Long): Pair<Float, Int> {
        val c = p.clips[i]
        val len = c.lenMs()
        val prev = p.clips.getOrNull(i - 1)
        var inMs = 0L
        var inColor = 0
        if (prev != null && prev.trans != 0) { inMs = DIP_MS; inColor = prev.trans - 1 }
        else if (i == 0 && p.fadeInOut) inMs = EDGE_MS
        var outMs = 0L
        var outColor = 0
        if (c.trans != 0 && i < p.clips.lastIndex) { outMs = DIP_MS; outColor = c.trans - 1 }
        else if (i == p.clips.lastIndex && p.fadeInOut) outMs = EDGE_MS
        inMs = min(inMs, len / 2)
        outMs = min(outMs, len / 2)
        val fi = if (inMs > 0 && localMs < inMs) localMs.toFloat() / inMs else 1f
        val fo = if (outMs > 0 && localMs > len - outMs) (len - localMs).toFloat() / outMs else 1f
        return if (fi <= fo) Pair(fi.coerceIn(0f, 1f), inColor) else Pair(fo.coerceIn(0f, 1f), outColor)
    }

    fun inMs(p: Project, i: Int): Long {
        val prev = p.clips.getOrNull(i - 1)
        val v = if (prev != null && prev.trans != 0) DIP_MS else if (i == 0 && p.fadeInOut) EDGE_MS else 0L
        return min(v, p.clips[i].lenMs() / 2)
    }

    fun outMs(p: Project, i: Int): Long {
        val c = p.clips[i]
        val v = if (c.trans != 0 && i < p.clips.lastIndex) DIP_MS else if (i == p.clips.lastIndex && p.fadeInOut) EDGE_MS else 0L
        return min(v, c.lenMs() / 2)
    }
}

/** Imágenes de las capas, reducidas para no gastar memoria. */
object Imgs {
    private val cache = LruCache<String, Bitmap>(24 * 1024 * 1024) // bytes
    private val failed = HashSet<String>()

    private fun lru(): LruCache<String, Bitmap> = cache

    fun peek(uri: String): Bitmap? = synchronized(cache) { cache.get(uri) }

    /** Carga en el hilo actual (llamar fuera del hilo principal si es posible). */
    fun load(ctx: Context, uri: String, maxSide: Int = 1080): Bitmap? {
        peek(uri)?.let { return it }
        if (synchronized(failed) { uri in failed }) return null
        return try {
            val u = android.net.Uri.parse(uri)
            val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, b) }
            var s = 1
            while (max(b.outWidth, b.outHeight) / s > maxSide) s *= 2
            val o = BitmapFactory.Options().apply { inSampleSize = s }
            val bmp = ctx.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
            if (bmp != null) synchronized(cache) { cache.put(uri, bmp) } else synchronized(failed) { failed += uri }
            bmp
        } catch (e: Exception) {
            synchronized(failed) { failed += uri }
            null
        }
    }

    init { lru() }
}

/** Dibuja capas y viñeta igual en la vista previa y en el video exportado. */
object OverlayArt {
    const val ANIM_MS = 450L
    val ANIM_IN = arrayOf("Ninguna", "Aparecer", "Subir", "Rebote", "Deslizar", "Zoom", "Máquina de escribir")
    val ANIM_OUT = arrayOf("Ninguna", "Desvanecer", "Caer", "Encoger")
    val ANIM_LOOP = arrayOf("Ninguna", "Pulso", "Flotar", "Temblor", "Balanceo", "Parpadeo")
    val FONTS = arrayOf("Normal", "Serif", "Mono", "Cursiva", "Condensada")

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val rect = RectF()

    fun typeface(font: Int, bold: Boolean): Typeface {
        val st = if (bold) Typeface.BOLD else Typeface.NORMAL
        return when (font) {
            1 -> Typeface.create(Typeface.SERIF, st)
            2 -> Typeface.create(Typeface.MONOSPACE, st)
            3 -> Typeface.create("cursive", st)
            4 -> Typeface.create("sans-serif-condensed", st)
            else -> Typeface.create(Typeface.SANS_SERIF, st)
        }
    }

    private fun lines(l: Layer, visible: String = l.text) = (if (visible.isEmpty()) " " else visible).split("\n")

    /** Medio ancho y medio alto de la capa, sin girar, en píxeles del lienzo. */
    fun halfSize(l: Layer, w: Int, h: Int, size: Float = l.size): Pair<Float, Float> {
        if (l.kind == Layer.KIND_IMAGE) {
            val b = Imgs.peek(l.uri)
            val bw = size * w
            val bh = if (b != null) bw * b.height / b.width else bw
            return Pair(bw / 2, bh / 2)
        }
        paint.typeface = typeface(l.font, l.bold)
        paint.textSize = size * w
        val ls = lines(l)
        val tw = ls.maxOf { paint.measureText(it) }
        val th = paint.textSize * 1.2f * ls.size
        val pad = if (l.bg != 0) paint.textSize * 0.35f else 0f
        return Pair(tw / 2 + pad, th / 2 + pad * 0.6f)
    }

    private fun ease(t: Float) = 1f - (1f - t) * (1f - t)

    fun visible(l: Layer, t: Long) = t >= l.startMs && t <= l.endMs

    fun animating(p: Project, t: Long): Boolean = p.layers.any {
        visible(it, t) && ((it.animIn != 0 && t - it.startMs < ANIM_MS) || (it.animOut != 0 && it.endMs - t < ANIM_MS) ||
            it.animLoop != 0 || it.kfs.size > 1)
    }

    /** Estado de las capas visibles: sirve para saber si hace falta volver a pintar. */
    fun signature(p: Project, t: Long): Long {
        var h = 17L
        for (l in p.layers) if (visible(l, t)) h = h * 31 + l.id
        if (p.vignette > 0) h = h * 31 + 7
        if (p.bars) h = h * 31 + 11
        if (p.grain > 0) h = h * 31 + 13 + t / 80
        if (animating(p, t)) h = h * 31 + t / 33
        return h
    }

    fun vignette(c: Canvas, w: Int, h: Int, amount: Int) {
        if (amount <= 0) return
        val r = Math.hypot(w / 2.0, h / 2.0).toFloat()
        val a = (amount / 100f * 200).toInt()
        paint.shader = RadialGradient(
            w / 2f, h / 2f, r,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(a, 0, 0, 0)),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
    }

    /** Dibuja todo lo que se ve en el instante t (ms de la línea de tiempo). */
    fun draw(c: Canvas, p: Project, t: Long, w: Int, h: Int) {
        vignette(c, w, h, p.vignette)
        if (p.grain > 0) grain(c, w, h, p.grain, t)
        for (l in p.layers) if (visible(l, t)) drawLayer(c, l, t, w, h)
        if (p.bars) {
            val bh = (h - w / 2.39f) / 2f
            if (bh > 1f) {
                paint.color = Color.BLACK
                c.drawRect(0f, 0f, w.toFloat(), bh, paint)
                c.drawRect(0f, h - bh, w.toFloat(), h.toFloat(), paint)
            }
        }
    }

    private var noise: Bitmap? = null

    /** Grano de película: ruido fijo que se desplaza al azar cada pocos fotogramas. */
    private fun grain(c: Canvas, w: Int, h: Int, amount: Int, t: Long) {
        val nb = noise ?: Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).also { b ->
            val r = java.util.Random(7)
            for (y in 0 until 128) for (x in 0 until 128) {
                val v = if (r.nextBoolean()) 255 else 0
                b.setPixel(x, y, Color.argb(r.nextInt(256), v, v, v))
            }
            noise = b
        }
        val sh = android.graphics.BitmapShader(nb, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        val m = android.graphics.Matrix()
        val k = t / 80
        val s = max(1f, w / 640f)
        m.setScale(s, s)
        m.postTranslate(((k * 37) % 128).toFloat(), ((k * 91) % 128).toFloat())
        sh.setLocalMatrix(m)
        paint.shader = sh
        paint.alpha = (amount * 1.5f).toInt().coerceIn(0, 150)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        paint.alpha = 255
    }

    private fun drawLayer(c: Canvas, l: Layer, t: Long, w: Int, h: Int) {
        val span = max(1L, min(ANIM_MS, (l.endMs - l.startMs) / 2))
        val pin = if (l.animIn != 0) ease(((t - l.startMs).toFloat() / span).coerceIn(0f, 1f)) else 1f
        val pout = if (l.animOut != 0) ease(((l.endMs - t).toFloat() / span).coerceIn(0f, 1f)) else 1f
        val e = l.eff(t - l.startMs)
        var alpha = e.opacity
        var dx = 0f
        var dy = 0f
        var sc = 1f
        var chars = -1
        var spin = 0f
        run {
            val local = (t - l.startMs).toFloat()
            val ph = local / 1000f * 2f * Math.PI.toFloat()
            when (l.animLoop) {
                1 -> sc *= 1f + 0.06f * Math.sin(ph * 1.5).toFloat()
                2 -> dy += Math.sin(ph.toDouble()).toFloat() * h * 0.012f
                3 -> { dx += Math.sin(local * 0.09).toFloat() * w * 0.004f; dy += Math.cos(local * 0.11).toFloat() * h * 0.003f }
                4 -> spin = Math.sin(ph * 0.8).toFloat() * 5f
                5 -> alpha *= 0.65f + 0.35f * (0.5f + 0.5f * Math.sin(ph * 2.5).toFloat())
            }
        }
        when (l.animIn) {
            1 -> alpha *= pin
            2 -> { dy += (1 - pin) * h * 0.08f; alpha *= pin }
            3 -> sc *= if (pin < 0.75f) pin / 0.75f * 1.12f else 1.12f - (pin - 0.75f) / 0.25f * 0.12f
            4 -> { dx -= (1 - pin) * w * 0.4f; alpha *= pin }
            5 -> { sc *= 0.5f + 0.5f * pin; alpha *= pin }
            6 -> if (l.kind != Layer.KIND_IMAGE) {
                val raw = ((t - l.startMs).toFloat() / (span * 3)).coerceIn(0f, 1f)
                chars = ceil(l.text.length * raw).toInt()
            }
        }
        when (l.animOut) {
            1 -> alpha *= pout
            2 -> { dy += (1 - pout) * h * 0.08f; alpha *= pout }
            3 -> { sc *= 0.5f + 0.5f * pout; alpha *= pout }
        }
        if (alpha <= 0.01f) return
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        val (hw, hh) = halfSize(l, w, h, e.size)
        c.save()
        c.translate(e.x * w + dx, e.y * h + dy)
        c.rotate(e.rot + spin)
        c.scale(sc, sc)
        if (l.kind == Layer.KIND_IMAGE) {
            val b = Imgs.peek(l.uri)
            if (b != null) {
                paint.alpha = a
                rect.set(-hw, -hh, hw, hh)
                c.drawBitmap(b, null, rect, paint)
                paint.alpha = 255
            }
        } else {
            paint.typeface = typeface(l.font, l.bold)
            paint.textSize = e.size * w
            if (l.bg != 0) {
                paint.color = l.bg
                paint.alpha = (Color.alpha(l.bg) * alpha).toInt().coerceIn(0, 255)
                rect.set(-hw, -hh, hw, hh)
                c.drawRoundRect(rect, paint.textSize * 0.4f, paint.textSize * 0.4f, paint)
            }
            val visibleText = if (chars >= 0) l.text.take(chars) else l.text
            val ls = lines(l, visibleText)
            val lh = paint.textSize * 1.2f
            val full = lines(l)
            val top = -lh * full.size / 2f
            stroke.typeface = paint.typeface
            stroke.textSize = paint.textSize
            stroke.strokeWidth = paint.textSize * 0.14f
            stroke.color = Color.argb(a, 0, 0, 0)
            paint.textAlign = Paint.Align.CENTER
            for ((n, line) in ls.withIndex()) {
                val by = top + lh * n + lh / 2 - (paint.ascent() + paint.descent()) / 2
                if (l.outline) c.drawText(line, 0f, by, stroke.also { it.textAlign = Paint.Align.CENTER })
                paint.color = l.color
                paint.alpha = (Color.alpha(l.color) * alpha).toInt().coerceIn(0, 255)
                if (l.shadow && l.bg == 0) paint.setShadowLayer(paint.textSize * 0.08f, 0f, paint.textSize * 0.04f, Color.argb(a / 2, 0, 0, 0))
                c.drawText(line, 0f, by, paint)
                paint.clearShadowLayer()
            }
            paint.textAlign = Paint.Align.LEFT
            paint.color = Color.BLACK
            paint.alpha = 255
        }
        c.restore()
    }

    /** Superposición para Transformer: un mapa de bits del tamaño del fotograma, con tiempo de la línea de tiempo. */
    class Export(private val p: Project, private val w: Int, private val h: Int, private val offsetMs: Long) : BitmapOverlay() {
        private var first = Long.MIN_VALUE
        private val buffers = arrayOfNulls<Bitmap>(2)
        private var turn = 0
        private var last = Long.MIN_VALUE
        private var lastBitmap: Bitmap? = null

        override fun getBitmap(presentationTimeUs: Long): Bitmap {
            if (first == Long.MIN_VALUE) first = presentationTimeUs
            val t = offsetMs + (presentationTimeUs - first) / 1000
            val sig = signature(p, t)
            val keep = lastBitmap
            if (keep != null && sig == last) return keep
            turn = 1 - turn
            val b = buffers[turn] ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { buffers[turn] = it }
            val c = Canvas(b)
            c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            draw(c, p, t, w, h)
            last = sig
            lastBitmap = b
            return b
        }
    }
}

/** Volumen con fundidos de entrada y salida, sobre audio PCM de 16 bits. */
class GainProcessor(
    private val volume: Float,
    private val fadeInMs: Long,
    private val fadeOutMs: Long,
    private val totalMs: Long
) : BaseAudioProcessor() {
    private var frames = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val ch = inputAudioFormat.channelCount
        val rate = inputAudioFormat.sampleRate.toDouble()
        val out = replaceOutputBuffer(inputBuffer.remaining())
        out.order(ByteOrder.nativeOrder())
        val src = inputBuffer.order(ByteOrder.nativeOrder())
        while (src.remaining() >= ch * 2) {
            val ms = frames * 1000.0 / rate
            var g = volume
            if (fadeInMs > 0 && ms < fadeInMs) g *= (ms / fadeInMs).toFloat()
            if (fadeOutMs > 0 && totalMs > 0 && ms > totalMs - fadeOutMs) g *= ((totalMs - ms) / fadeOutMs).coerceIn(0.0, 1.0).toFloat()
            for (k in 0 until ch) {
                val s = src.getShort().toInt()
                out.putShort((s * g).toInt().coerceIn(-32768, 32767).toShort())
            }
            frames++
        }
        // Restos que no forman un fotograma completo: se pasan sin cambios.
        while (src.hasRemaining()) out.put(src.get())
        out.flip()
    }

    override fun onFlush() {
        frames = 0
    }
}

/** Archivo WAV de silencio (48 kHz, estéreo, 16 bits) para colocar el audio en un instante concreto. */
object SilentWav {
    fun create(file: File, ms: Long) {
        val rate = 48000
        val frames = ms * rate / 1000
        val dataBytes = frames * 4
        FileOutputStream(file).use { o ->
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()).putInt((36 + dataBytes).toInt()).put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * 4)
                .putShort(4).putShort(16)
            h.put("data".toByteArray()).putInt(dataBytes.toInt())
            o.write(h.array())
            val zeros = ByteArray(64 * 1024)
            var left = dataBytes
            while (left > 0) {
                val n = min(left, zeros.size.toLong()).toInt()
                o.write(zeros, 0, n)
                left -= n
            }
        }
    }
}

/** Cálculos pequeños de geometría compartidos por la vista previa y la exportación. */
object Geo {
    fun cos(deg: Float) = cos(Math.toRadians(deg.toDouble())).toFloat()
    fun sin(deg: Float) = sin(Math.toRadians(deg.toDouble())).toFloat()

    /** Gradiente decorativo para tarjetas vacías. */
    fun gradient(w: Float, h: Float, a: Int, b: Int) = LinearGradient(0f, 0f, w, h, a, b, Shader.TileMode.CLAMP)
}
