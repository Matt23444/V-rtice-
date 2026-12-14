package com.example.screenrec

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Dibujar sobre la pantalla mientras se graba. Son ventanas overlay, así que salen en la grabación.
 * Una ventana a pantalla completa recibe el tacto y una barra pequeña tiene colores, grosor, deshacer,
 * borrar y salir. Los trazos ya terminados se guardan en un bitmap y solo se redibuja la zona sucia.
 */
class DrawOverlay(private val ctx: Context, private val onExit: () -> Unit) {

    private class Stroke(val path: Path, val color: Int, val width: Float)

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val strokes = ArrayList<Stroke>()
    private var canvasView: CanvasView? = null
    private var bar: View? = null
    var showing = false
        private set

    private var color = 0xFFFF3B30.toInt()
    private var widthIdx = 1
    private val widths = floatArrayOf(4f, 8f, 16f)
    private val palette = intArrayOf(0xFFFF3B30.toInt(), 0xFFFFD60A.toInt(), 0xFF34C759.toInt(), 0xFF0A84FF.toInt(), 0xFFFFFFFF.toInt())

    private inner class CanvasView(c: Context) : View(c) {
        private var cache: Bitmap? = null
        private var cacheCanvas: Canvas? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private var cur: Path? = null
        private var lastX = 0f
        private var lastY = 0f
        private val dirty = RectF()
        private val ir = Rect()

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            cache?.recycle()
            cache = null
            cacheCanvas = null
            if (w > 0 && h > 0) {
                try {
                    val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    cache = b
                    cacheCanvas = Canvas(b)
                    redrawAll()
                } catch (ex: OutOfMemoryError) {
                }
            }
        }

        fun redrawAll() {
            val cc = cacheCanvas ?: return
            cc.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            for (s in strokes) drawStroke(cc, s.path, s.color, s.width)
            invalidate()
        }

        private fun drawStroke(c: Canvas, p: Path, col: Int, w: Float) {
            paint.color = col
            paint.strokeWidth = w
            c.drawPath(p, paint)
        }

        override fun onDraw(canvas: Canvas) {
            cache?.let { canvas.drawBitmap(it, 0f, 0f, null) }
            cur?.let { drawStroke(canvas, it, color, widths[widthIdx] * resources.displayMetrics.density) }
        }

        private fun grow(x: Float, y: Float) {
            val pad = widths[widthIdx] * resources.displayMetrics.density + 2f
            dirty.set(minOf(lastX, x) - pad, minOf(lastY, y) - pad, maxOf(lastX, x) + pad, maxOf(lastY, y) + pad)
            dirty.roundOut(ir)
            invalidate(ir)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val x = e.x
            val y = e.y
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val p = Path()
                    p.moveTo(x, y)
                    p.lineTo(x + 0.1f, y + 0.1f)   // un toque deja un punto
                    cur = p
                    lastX = x; lastY = y
                    grow(x, y)
                }
                MotionEvent.ACTION_MOVE -> {
                    val p = cur ?: return true
                    // Se procesan también los puntos intermedios del gesto.
                    for (i in 0 until e.historySize) segment(p, e.getHistoricalX(i), e.getHistoricalY(i))
                    segment(p, x, y)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val p = cur
                    if (p != null) {
                        p.lineTo(lastX, lastY)
                        val s = Stroke(p, color, widths[widthIdx] * resources.displayMetrics.density)
                        strokes.add(s)
                        cacheCanvas?.let { drawStroke(it, s.path, s.color, s.width) }
                        cur = null
                        invalidate()
                    }
                }
            }
            return true
        }

        /** Curva cuadrática por los puntos medios: trazo suave sin picos. */
        private fun segment(p: Path, x: Float, y: Float) {
            if (abs(x - lastX) < 1.5f && abs(y - lastY) < 1.5f) return
            val mx = (x + lastX) / 2f
            val my = (y + lastY) / 2f
            p.quadTo(lastX, lastY, mx, my)
            val ox = lastX
            val oy = lastY
            lastX = x; lastY = y
            val pad = widths[widthIdx] * resources.displayMetrics.density + 2f
            dirty.set(minOf(ox, x, mx) - pad, minOf(oy, y, my) - pad, maxOf(ox, x, mx) + pad, maxOf(oy, y, my) + pad)
            dirty.roundOut(ir)
            invalidate(ir)
        }
    }

    fun show() {
        if (showing) return
        val cv = CanvasView(ctx)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        val b = buildBar()
        val blp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = Ui.dp(ctx, 28)
        }
        try {
            wm.addView(cv, lp)
            wm.addView(b, blp)
        } catch (ex: Exception) {
            try { wm.removeView(cv) } catch (e2: Exception) {}
            return
        }
        canvasView = cv
        bar = b
        showing = true
    }

    fun hide() {
        if (!showing) return
        canvasView?.let { try { wm.removeView(it) } catch (ex: Exception) {} }
        bar?.let { try { wm.removeView(it) } catch (ex: Exception) {} }
        canvasView = null
        bar = null
        strokes.clear()
        showing = false
    }

    private fun buildBar(): View {
        val k = Ui.colors(ctx)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(k.surface, Ui.dpf(ctx, 26f), k.line, 1)
            val p = Ui.dp(ctx, 8)
            setPadding(p, p, p, p)
        }
        val sz = Ui.dp(ctx, 34)
        fun lp() = LinearLayout.LayoutParams(sz, sz).apply { marginStart = Ui.dp(ctx, 3); marginEnd = Ui.dp(ctx, 3) }
        val dots = ArrayList<View>()
        fun markDots() {
            for ((i, d) in dots.withIndex()) {
                d.background = Ui.round(palette[i], Ui.dpf(ctx, 17f),
                    if (palette[i] == color) k.accent else k.line, if (palette[i] == color) 3 else 1)
            }
        }
        for (c in palette) {
            val d = View(ctx)
            d.setOnClickListener { color = c; markDots() }
            dots.add(d)
            row.addView(d, lp())
        }
        markDots()
        fun txt(label: String, onClick: (TextView) -> Unit): TextView = TextView(ctx).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(k.text)
            textSize = 15f
            background = Ui.round(k.surface2, Ui.dpf(ctx, 17f))
            setOnClickListener { onClick(this) }
        }
        val thick = txt("●") { t ->
            widthIdx = (widthIdx + 1) % widths.size
            t.textSize = 8f + widthIdx * 5f
        }
        thick.textSize = 8f + widthIdx * 5f
        row.addView(thick, lp())
        row.addView(txt("↶") { canvasView?.let { v -> if (strokes.isNotEmpty()) { strokes.removeAt(strokes.size - 1); v.redrawAll() } } }, lp())
        row.addView(txt("⌫") { canvasView?.let { v -> strokes.clear(); v.redrawAll() } }, lp())
        row.addView(txt("✕") { onExit() }.apply { setTextColor(k.danger) }, lp())
        return row
    }
}
