package com.example.screenrec

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import androidx.media3.effect.BitmapOverlay
import kotlin.math.abs
import kotlin.math.hypot

/** Una capa de texto o imagen. Posición y tamaño van en fracciones del fotograma. */
class Layer(val text: String?, val image: Bitmap?, var color: Int = Color.WHITE) {
    var x = 0.5f
    var y = 0.5f
    var size = if (image != null) 0.35f else 0.08f   // imagen: ancho; texto: alto de letra (respecto al ancho)
}

/** Dibuja las capas igual en la vista previa y en el video exportado. */
object LayerArt {
    val ANIMATIONS = arrayOf("Sin animación", "Aparecer", "Subir", "Rebote")
    private const val ANIM_US = 600_000f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()

    fun bounds(l: Layer, w: Int, h: Int, out: RectF) {
        val cx = l.x * w
        val cy = l.y * h
        val bw: Float
        val bh: Float
        if (l.image != null) {
            bw = l.size * w
            bh = bw * l.image.height / l.image.width
        } else {
            paint.textSize = l.size * w
            paint.typeface = Typeface.DEFAULT_BOLD
            bw = paint.measureText(l.text ?: "")
            bh = paint.textSize * 1.2f
        }
        out.set(cx - bw / 2, cy - bh / 2, cx + bw / 2, cy + bh / 2)
    }

    /** progress va de 0 a 1 durante la animación de entrada. */
    fun draw(c: Canvas, layers: List<Layer>, w: Int, h: Int, anim: Int, progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        val ease = 1f - (1f - p) * (1f - p)
        for (l in layers) {
            bounds(l, w, h, box)
            c.save()
            var alpha = 255
            when (anim) {
                1 -> alpha = (255 * ease).toInt()
                2 -> { c.translate(0f, (1 - ease) * h * 0.15f); alpha = (255 * ease).toInt() }
                3 -> {
                    val s = if (p < 0.7f) p / 0.7f * 1.15f else 1.15f - (p - 0.7f) / 0.3f * 0.15f
                    c.scale(s, s, box.centerX(), box.centerY())
                }
            }
            paint.alpha = alpha
            if (l.image != null) {
                c.drawBitmap(l.image, null, box, paint)
            } else {
                paint.color = l.color
                paint.alpha = alpha
                paint.setShadowLayer(paint.textSize * 0.08f, 0f, paint.textSize * 0.04f, Color.argb(alpha / 2, 0, 0, 0))
                c.drawText(l.text ?: "", box.left, box.centerY() - (paint.ascent() + paint.descent()) / 2, paint)
                paint.clearShadowLayer()
            }
            paint.color = Color.BLACK
            c.restore()
        }
    }

    /** Superposición para Transformer: un mapa de bits del tamaño del fotograma. */
    class Export(private val layers: List<Layer>, private val w: Int, private val h: Int, private val anim: Int) :
        BitmapOverlay() {
        private var start = Long.MIN_VALUE
        private var still: Bitmap? = null
        private var buffers: Array<Bitmap>? = null
        private var turn = 0

        private fun render(into: Bitmap, progress: Float): Bitmap {
            val c = Canvas(into)
            c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            draw(c, layers, w, h, anim, progress)
            return into
        }

        private fun blank() = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

        override fun getBitmap(presentationTimeUs: Long): Bitmap {
            if (start == Long.MIN_VALUE) start = presentationTimeUs
            val p = (presentationTimeUs - start) / ANIM_US
            if (anim != 0 && p < 1f) {
                // Dos mapas alternados para que cada fotograma animado se vuelva a subir a la GPU.
                val b = buffers ?: arrayOf(blank(), blank()).also { buffers = it }
                turn = 1 - turn
                return render(b[turn], p)
            }
            return still ?: render(blank(), 1f).also { still = it }
        }
    }
}

/** Filtros de color: la misma definición sirve para la vista previa y para exportar. */
object Filters {
    val NAMES = arrayOf("Sin filtro", "Blanco y negro", "Cálido", "Frío", "Vivo", "Contraste", "Negativo")

    /** Matriz de Android (4x5, desplazamientos en 0..255); null = sin cambios. */
    fun matrix(i: Int): ColorMatrix? = when (i) {
        1 -> ColorMatrix().apply { setSaturation(0f) }
        2 -> ColorMatrix().apply { setScale(1.12f, 1.02f, 0.86f, 1f) }
        3 -> ColorMatrix().apply { setScale(0.88f, 1f, 1.15f, 1f) }
        4 -> ColorMatrix().apply { setSaturation(1.45f) }
        5 -> ColorMatrix(contrast(1.25f, -32f))
        6 -> ColorMatrix(contrast(-1f, 255f))
        else -> null
    }

    private fun contrast(s: Float, o: Float) = floatArrayOf(
        s, 0f, 0f, 0f, o,
        0f, s, 0f, 0f, o,
        0f, 0f, s, 0f, o,
        0f, 0f, 0f, 1f, 0f
    )

    /** La misma matriz en el formato 4x4 por columnas que usa Media3. */
    fun gl(i: Int): FloatArray? {
        val a = matrix(i)?.array ?: return null
        val m = FloatArray(16)
        for (row in 0..2) {
            for (col in 0..2) m[col * 4 + row] = a[row * 5 + col]
            m[12 + row] = a[row * 5 + 4] / 255f
        }
        m[15] = 1f
        return m
    }
}

/** Barra de recorte con dos tiradores y marca de reproducción. */
class RangeBar(c: Context) : View(c) {
    var from = 0f
    var to = 1f
    var head = 0f
        set(v) { field = v; invalidate() }
    /** Recibe la posición que se está moviendo, para mostrar ese fotograma. */
    var onChange: ((Float) -> Unit)? = null

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val k = Ui.colors(c)
    private val handle = Ui.dpf(c, 7f)
    private var dragging = 0

    private fun px(f: Float) = handle * 2 + f * (width - handle * 4)

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), Ui.dp(context, 44))

    override fun onDraw(c: Canvas) {
        val mid = height / 2f
        val r = handle
        p.color = k.surface2
        c.drawRoundRect(px(0f), mid - r, px(1f), mid + r, r, r, p)
        p.color = k.accent
        c.drawRect(px(from), mid - r, px(to), mid + r, p)
        for (f in floatArrayOf(from, to)) c.drawRoundRect(px(f) - r, mid - r * 2.6f, px(f) + r, mid + r * 2.6f, r, r, p)
        p.color = k.text
        c.drawRect(px(head) - 2, mid - r * 2, px(head) + 2, mid + r * 2, p)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val f = ((e.x - handle * 2) / (width - handle * 4)).coerceIn(0f, 1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                dragging = if (abs(f - from) <= abs(f - to)) 1 else 2
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
        }
        if (dragging == 1) from = f.coerceAtMost(to - 0.02f).coerceAtLeast(0f)
        else to = f.coerceAtLeast(from + 0.02f).coerceAtMost(1f)
        onChange?.invoke(if (dragging == 1) from else to)
        invalidate()
        return true
    }
}

/** Capas sobre la vista previa: se arrastran con el dedo. */
class LayersView(c: Context, private val layers: List<Layer>) : View(c) {
    var selected: Layer? = null
    private val box = RectF()
    private val frame = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = Ui.dpf(c, 1.5f)
        color = Ui.colors(c).accent
    }

    override fun onDraw(c: Canvas) {
        LayerArt.draw(c, layers, width, height, 0, 1f)
        val s = selected ?: return
        LayerArt.bounds(s, width, height, box)
        c.drawRect(box, frame)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            // La capa más cercana al dedo.
            selected = layers.minByOrNull { hypot(it.x * width - e.x, it.y * height - e.y) }
            if (selected == null) return false
        }
        val s = selected ?: return false
        if (e.actionMasked == MotionEvent.ACTION_MOVE) {
            s.x = (e.x / width).coerceIn(0f, 1f)
            s.y = (e.y / height).coerceIn(0f, 1f)
        }
        invalidate()
        return true
    }
}
