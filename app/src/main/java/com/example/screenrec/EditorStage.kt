package com.example.screenrec

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

interface StageHost {
    fun onStageTap()
    fun onLayerSelected(id: Int)
    fun onLayerEditStart()
    fun onLayerEdited()
    fun onLayerDoubleTap(id: Int)
}

/** Vista previa: lienzo con la proporción elegida, video, capas y gestos para moverlas. */
class EditorStage(ctx: Context, private val p: Project) : FrameLayout(ctx) {
    var host: StageHost? = null
    val texture = TextureView(ctx)
    private val box = FrameLayout(ctx)
    private val layerView = LayerView(ctx)
    private var clip: Clip? = null
    private var timeMs = 0L
    private var clipIndex = 0

    var selectedLayer: Int = -1
        set(v) { field = v; layerView.invalidate() }

    init {
        box.setBackgroundColor(Color.BLACK)
        box.clipChildren = true
        box.addView(texture, LayoutParams(-1, -1, Gravity.CENTER))
        box.addView(layerView, LayoutParams(-1, -1))
        addView(box, LayoutParams(-1, -1, Gravity.CENTER))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        relayout()
    }

    /** Ajusta el lienzo a la proporción del proyecto dentro del espacio disponible. */
    fun relayout() {
        val aw = width - paddingLeft - paddingRight
        val ah = height - paddingTop - paddingBottom
        if (aw <= 0 || ah <= 0) return
        val r = p.canvasRatio()
        var bw = aw
        var bh = (aw / r).toInt()
        if (bh > ah) { bh = ah; bw = (ah * r).toInt() }
        val lp = box.layoutParams as LayoutParams
        if (lp.width != bw || lp.height != bh) {
            lp.width = bw; lp.height = bh; lp.gravity = Gravity.CENTER
            box.layoutParams = lp
        }
        box.post { applyClip(clip, clipIndex) }
    }

    /** Coloca y gira el video del fragmento actual dentro del lienzo. */
    fun applyClip(c: Clip?, index: Int) {
        clip = c
        clipIndex = index
        if (c == null) return
        val bw = box.width.toFloat()
        val bh = box.height.toFloat()
        if (bw <= 0 || bh <= 0) return
        val dw = c.dispW().toFloat()
        val dh = c.dispH().toFloat()
        val s = if (p.fill) max(bw / dw, bh / dh) else min(bw / dw, bh / dh)
        val lp = texture.layoutParams as LayoutParams
        val nw = (c.w * s).toInt()
        val nh = (c.h * s).toInt()
        if (lp.width != nw || lp.height != nh) {
            lp.width = nw; lp.height = nh; lp.gravity = Gravity.CENTER
            texture.layoutParams = lp
        }
        texture.rotation = c.rot * 90f
        texture.scaleX = if (c.srcFlipX()) -1f else 1f
        texture.scaleY = if (c.srcFlipY()) -1f else 1f
    }

    fun applyFilter() {
        val m = FilterLib.matrix(p)
        texture.setLayerPaint(m?.let { Paint().apply { colorFilter = ColorMatrixColorFilter(it) } })
    }

    fun setTime(ms: Long) {
        timeMs = ms
        layerView.invalidate()
    }

    fun redraw() = layerView.invalidate()

    private inner class LayerView(c: Context) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val accent = EdTheme.k.accent
        private val d = c.resources.displayMetrics.density

        private var drag = 0              // 0 nada, 1 mover, 2 esquina (escala y giro)
        private var started = false
        private var lx = 0f
        private var ly = 0f
        private var guideX = false
        private var guideY = false
        private var pinch = 0f
        private var pinchAng = 0f
        private var pinchSize = 0f
        private var pinchRot = 0f
        private var moved = false

        private val taps = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val l = pick(e.x, e.y)
                if (l != null) host?.onLayerDoubleTap(l.id)
                return true
            }
        })

        override fun onDraw(c: Canvas) {
            val w = width
            val h = height
            // fundido de transición
            if (p.clips.isNotEmpty()) {
                val (i, local) = p.locate(timeMs)
                val (f, color) = FadeMath.at(p, i, local)
                if (f < 1f) {
                    paint.color = if (color == 1) Color.WHITE else Color.BLACK
                    paint.alpha = ((1f - f) * 255).toInt()
                    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                    paint.alpha = 255
                }
            }
            OverlayArt.draw(c, p, timeMs, w, h)
            val sel = p.layers.firstOrNull { it.id == selectedLayer }
            if (sel != null && OverlayArt.visible(sel, timeMs)) drawSelection(c, sel, w, h)
            if (guideX || guideY) {
                paint.color = Color.argb(200, 255, 255, 255)
                paint.strokeWidth = d
                if (guideX) c.drawLine(w / 2f, 0f, w / 2f, h.toFloat(), paint)
                if (guideY) c.drawLine(0f, h / 2f, w.toFloat(), h / 2f, paint)
            }
        }

        private fun drawSelection(c: Canvas, l: Layer, w: Int, h: Int) {
            val e = l.eff(timeMs - l.startMs)
            val (hw, hh) = OverlayArt.halfSize(l, w, h, e.size)
            c.save()
            c.translate(e.x * w, e.y * h)
            c.rotate(e.rot)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f * d
            paint.color = accent
            rect.set(-hw, -hh, hw, hh)
            c.drawRect(rect, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            c.drawCircle(hw, hh, 7f * d, paint)
            paint.color = accent
            c.drawCircle(hw, hh, 4f * d, paint)
            c.restore()
        }

        /** Capa visible más arriba bajo el dedo. */
        private fun pick(x: Float, y: Float): Layer? {
            for (l in p.layers.asReversed()) {
                if (!OverlayArt.visible(l, timeMs)) continue
                val e = l.eff(timeMs - l.startMs)
                val (hw, hh) = OverlayArt.halfSize(l, width, height, e.size)
                val a = -Math.toRadians(e.rot.toDouble())
                val dx = x - e.x * width
                val dy = y - e.y * height
                val rx = (dx * Math.cos(a) - dy * Math.sin(a)).toFloat()
                val ry = (dx * Math.sin(a) + dy * Math.cos(a)).toFloat()
                val pad = 10f * d
                if (Math.abs(rx) <= hw + pad && Math.abs(ry) <= hh + pad) return l
            }
            return null
        }

        private fun onCorner(l: Layer, x: Float, y: Float): Boolean {
            val e = l.eff(timeMs - l.startMs)
            val (hw, hh) = OverlayArt.halfSize(l, width, height, e.size)
            val a = Math.toRadians(e.rot.toDouble())
            val cx = e.x * width + (hw * Math.cos(a) - hh * Math.sin(a)).toFloat()
            val cy = e.y * height + (hw * Math.sin(a) + hh * Math.cos(a)).toFloat()
            return hypot(x - cx, y - cy) <= 22f * d
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            taps.onTouchEvent(e)
            val sel = p.layers.firstOrNull { it.id == selectedLayer }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    moved = false
                    started = false
                    lx = e.x; ly = e.y
                    drag = 0
                    if (sel != null && OverlayArt.visible(sel, timeMs) && onCorner(sel, e.x, e.y)) {
                        drag = 2
                    } else {
                        val l = pick(e.x, e.y)
                        if (l != null) {
                            if (l.id != selectedLayer) { selectedLayer = l.id; host?.onLayerSelected(l.id) }
                            drag = 1
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> if (sel != null && e.pointerCount == 2) {
                    pinch = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
                    pinchAng = Math.toDegrees(atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())).toFloat()
                    val e0 = sel.eff(timeMs - sel.startMs)
                    pinchSize = e0.size
                    pinchRot = e0.rot
                    drag = 3
                    begin()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (sel == null) return true
                    if (drag == 3 && e.pointerCount >= 2) {
                        val dist = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
                        val ang = Math.toDegrees(atan2((e.getY(1) - e.getY(0)).toDouble(), (e.getX(1) - e.getX(0)).toDouble())).toFloat()
                        val loc = timeMs - sel.startMs
                        if (pinch > 0) sel.edit(loc, ns = (pinchSize * dist / pinch).coerceIn(0.02f, 1.2f))
                        sel.edit(loc, nr = pinchRot + (ang - pinchAng))
                        host?.onLayerEdited(); invalidate()
                    } else if (drag == 1) {
                        if (!moved && hypot(e.x - lx, e.y - ly) < 6 * d) return true
                        moved = true
                        begin()
                        val loc = timeMs - sel.startMs
                        val cur = sel.eff(loc)
                        var nx = (cur.x + (e.x - lx) / width).coerceIn(0f, 1f)
                        var ny = (cur.y + (e.y - ly) / height).coerceIn(0f, 1f)
                        guideX = Math.abs(nx - 0.5f) < 0.02f
                        guideY = Math.abs(ny - 0.5f) < 0.02f
                        if (guideX) nx = 0.5f
                        if (guideY) ny = 0.5f
                        sel.edit(loc, nx, ny)
                        lx = e.x; ly = e.y
                        host?.onLayerEdited(); invalidate()
                    } else if (drag == 2) {
                        begin()
                        val loc = timeMs - sel.startMs
                        val cur = sel.eff(loc)
                        val dx = e.x - cur.x * width
                        val dy = e.y - cur.y * height
                        val (hw0, hh0) = OverlayArt.halfSize(sel, width, height, cur.size)
                        val r0 = hypot(hw0, hh0)
                        val r1 = hypot(dx, dy)
                        if (r0 > 0) sel.edit(loc, ns = (cur.size * r1 / r0).coerceIn(0.02f, 1.2f))
                        val base = Math.toDegrees(atan2(hh0.toDouble(), hw0.toDouble())).toFloat()
                        sel.edit(loc, nr = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat() - base)
                        host?.onLayerEdited(); invalidate()
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> if (drag == 3) drag = 0
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasTap = !moved && !started && drag != 2 && e.actionMasked == MotionEvent.ACTION_UP
                    if (wasTap && pick(e.x, e.y) == null) {
                        if (selectedLayer != -1) { selectedLayer = -1; host?.onLayerSelected(-1) } else host?.onStageTap()
                    }
                    guideX = false; guideY = false
                    drag = 0
                    invalidate()
                }
            }
            return true
        }

        private fun begin() {
            if (!started) { started = true; host?.onLayerEditStart() }
        }
    }
}
