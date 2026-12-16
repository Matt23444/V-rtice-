package com.example.screenrec

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object Fmt {
    fun time(ms: Long): String {
        val t = max(0L, ms)
        val m = t / 60000
        val s = (t / 1000) % 60
        val d = (t % 1000) / 100
        return "%d:%02d.%d".format(m, s, d)
    }

    fun short(ms: Long): String {
        val t = max(0L, ms) / 1000
        return "%d:%02d".format(t / 60, t % 60)
    }
}

interface ThumbSource {
    /** Devuelve la miniatura si ya está lista; si no, la pide y avisa al terminar. */
    fun get(clip: Clip, srcMs: Long): Bitmap?
}

interface TimelineHost {
    fun onTouchStart()
    fun onScrub(tMs: Long)
    fun onSelect(kind: Int, id: Int)
    fun onEditStart()
    fun onEdited(structural: Boolean)
    fun onAdd()
}

/**
 * Línea de tiempo con la marca de reproducción fija al centro: el contenido se desplaza.
 * Pista principal (fragmentos), capas visuales y pistas de audio, con tiradores para recortar.
 */
class TimelineView(ctx: Context, private val p: Project, private val thumbs: ThumbSource) : View(ctx) {
    companion object {
        const val SEL_NONE = 0
        const val SEL_CLIP = 1
        const val SEL_LAYER = 2
        const val SEL_TRACK = 3
    }

    var host: TimelineHost? = null
    var timeMs = 0L
        private set
    var pps = 90f   // píxeles por segundo
        private set
    var selKind = SEL_NONE
    var selId = -1

    private val k = EdTheme.k
    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    private val rulerH = dp(26f)
    private val mainH = dp(58f)
    private val rowH = dp(28f)
    private val gap = dp(6f)
    private val handleW = dp(14f)
    private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(11f); color = k.dim }
    private val rect = RectF()
    private val clipPath = Path()
    private val ui = Handler(Looper.getMainLooper())

    private class Hit(val kind: Int, val id: Int, val r: RectF, val index: Int = 0)

    private var hits = ArrayList<Hit>()
    private var addRect = RectF()
    private var rowsLayers = 0
    private var rowsTracks = 0

    private val scale = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(g: ScaleGestureDetector): Boolean {
            pps = (pps * g.scaleFactor).coerceIn(12f, 700f)
            invalidate()
            return true
        }
    })

    // ------------------------------------------------------------ estado externo

    fun setTime(t: Long) {
        if (mode == 2 || mode == 3 || mode == 6) return
        timeMs = t.coerceIn(0L, max(0L, p.totalMs()))
        invalidate()
    }

    fun zoom(f: Float) {
        pps = (pps * f).coerceIn(12f, 700f)
        invalidate()
    }

    fun fitAll() {
        val total = max(1000L, p.totalMs())
        pps = ((width * 0.8f) / (total / 1000f)).coerceIn(12f, 700f)
        invalidate()
    }

    fun refresh() {
        requestLayout()
        invalidate()
    }

    // ------------------------------------------------------------ geometría

    private fun x0() = width / 2f - timeMs / 1000f * pps
    private fun xOf(ms: Long) = x0() + ms / 1000f * pps

    /** Reparte las capas y las pistas en filas para que no se tapen. */
    private fun packRows(items: List<Triple<Int, Long, Long>>): Pair<Map<Int, Int>, Int> {
        val ends = ArrayList<Long>()
        val map = HashMap<Int, Int>()
        for ((id, s, e) in items.sortedBy { it.second }) {
            var row = ends.indexOfFirst { it <= s }
            if (row < 0) { ends += e; row = ends.lastIndex } else ends[row] = e
            map[id] = row
        }
        return Pair(map, ends.size)
    }

    private fun build() {
        hits = ArrayList()
        var y = rulerH + gap
        var t = 0L
        for ((i, c) in p.clips.withIndex()) {
            val len = c.lenMs()
            hits += Hit(SEL_CLIP, c.id, RectF(xOf(t), y, xOf(t + len), y + mainH), i)
            t += len
        }
        addRect = RectF(xOf(t) + dp(8f), y, xOf(t) + dp(8f) + mainH * 0.8f, y + mainH)
        y += mainH + gap
        val (lrows, nl) = packRows(p.layers.map { Triple(it.id, it.startMs, it.endMs) })
        rowsLayers = nl
        for (l in p.layers) {
            val r = lrows[l.id] ?: 0
            hits += Hit(SEL_LAYER, l.id, RectF(xOf(l.startMs), y + r * rowH, xOf(l.endMs), y + r * rowH + rowH - dp(3f)))
        }
        y += nl * rowH + (if (nl > 0) gap else 0f)
        val (trows, nt) = packRows(p.tracks.map { Triple(it.id, it.startMs, it.startMs + it.lenMs()) })
        rowsTracks = nt
        for (a in p.tracks) {
            val r = trows[a.id] ?: 0
            hits += Hit(SEL_TRACK, a.id, RectF(xOf(a.startMs), y + r * rowH, xOf(a.startMs + a.lenMs()), y + r * rowH + rowH - dp(3f)))
        }
    }

    override fun onMeasure(w: Int, h: Int) {
        val (_, nl) = packRows(p.layers.map { Triple(it.id, it.startMs, it.endMs) })
        val (_, nt) = packRows(p.tracks.map { Triple(it.id, it.startMs, it.startMs + it.lenMs()) })
        val rows = max(1, nl) + max(1, nt)
        val minH = (rulerH + gap + mainH + gap + rows * rowH + gap).toInt()
        setMeasuredDimension(MeasureSpec.getSize(w), max(minH, Ui.dp(context, 170)))
    }

    // ------------------------------------------------------------ dibujo

    override fun onDraw(c: Canvas) {
        build()
        val total = p.totalMs()
        paint.style = Paint.Style.FILL

        // zona fuera del proyecto, más oscura
        paint.color = k.surface
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)

        drawRuler(c, total)
        drawClips(c)
        drawLayers(c)
        drawTracks(c)

        // marca de reproducción
        val cx = width / 2f
        paint.color = Color.WHITE
        c.drawRect(cx - dp(1f), 0f, cx + dp(1f), height.toFloat(), paint)
        paint.color = k.accent
        c.drawCircle(cx, dp(5f), dp(5f), paint)
    }

    private fun tick(): Long {
        // paso entre marcas según el zoom, buscando unos 70 px entre etiquetas
        val steps = longArrayOf(100, 200, 500, 1000, 2000, 5000, 10000, 15000, 30000, 60000, 120000, 300000)
        return steps.firstOrNull { it / 1000f * pps >= dp(54f) } ?: 600000
    }

    private fun drawRuler(c: Canvas, total: Long) {
        val step = tick()
        var t = (((timeMs - (width / 2f / pps * 1000).toLong()) / step) * step).coerceAtLeast(0L)
        val end = timeMs + (width / 2f / pps * 1000).toLong() + step
        paint.color = k.dim
        text.color = k.dim
        while (t <= end) {
            val x = xOf(t)
            c.drawRect(x - 0.5f, rulerH - dp(7f), x + 0.5f, rulerH, paint)
            c.drawText(if (step >= 1000) Fmt.short(t) else Fmt.time(t), x + dp(3f), rulerH - dp(10f), text)
            val half = xOf(t + step / 2)
            c.drawRect(half - 0.5f, rulerH - dp(3f), half + 0.5f, rulerH, paint)
            t += step
        }
        if (total > 0) {
            paint.color = k.accent
            c.drawRect(xOf(total) - dp(1f), rulerH - dp(10f), xOf(total) + dp(1f), rulerH, paint)
        }
    }

    private fun drawClips(c: Canvas) {
        for (h in hits) {
            if (h.kind != SEL_CLIP) continue
            val clip = p.clips[h.index]
            val r = h.r
            if (r.right < 0 || r.left > width) continue
            val sel = selKind == SEL_CLIP && selId == clip.id
            c.save()
            clipPath.reset()
            clipPath.addRoundRect(r.left + 1, r.top, r.right - 1, r.bottom, dp(7f), dp(7f), Path.Direction.CW)
            c.clipPath(clipPath)
            paint.color = k.surface2
            c.drawRect(r, paint)
            // miniaturas en mosaico
            val tile = mainH
            var n = 0
            val first = max(0, ((0f - r.left) / tile).toInt())
            var x = r.left + first * tile
            n = first
            while (x < min(r.right, width.toFloat())) {
                val tileMs = (n * tile / pps * 1000).toLong()
                val src = clip.inMs + ((tileMs + (tile / pps * 500)) * clip.speed).toLong()
                val b = thumbs.get(clip, src.coerceIn(0L, clip.srcMs))
                if (b != null) {
                    rect.set(x, r.top, x + tile, r.bottom)
                    val side = min(b.width, b.height)
                    val sx = (b.width - side) / 2
                    val sy = (b.height - side) / 2
                    c.drawBitmap(b, android.graphics.Rect(sx, sy, sx + side, sy + side), rect, null)
                }
                x += tile
                n++
            }
            paint.color = Color.argb(70, 0, 0, 0)
            c.drawRect(r, paint)
            c.restore()
            // etiqueta
            val label = buildString {
                append(Fmt.short(clip.lenMs()))
                if (clip.speed != 1f) append("  ${speedText(clip.speed)}")
                if (clip.volume == 0f) append("  🔇")
            }
            text.color = Color.WHITE
            c.drawText(label, r.left + dp(8f), r.top + dp(15f), text)
            if (sel) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(2.2f)
                paint.color = Color.WHITE
                rect.set(r.left + 1, r.top, r.right - 1, r.bottom)
                c.drawRoundRect(rect, dp(7f), dp(7f), paint)
                paint.style = Paint.Style.FILL
                drawHandle(c, r.left + 1, r.top, r.bottom, true)
                drawHandle(c, r.right - 1, r.top, r.bottom, false)
            }
            // transición
            if (clip.trans != 0 && h.index < p.clips.lastIndex) {
                val cx = r.right
                paint.color = if (clip.trans == 2) Color.WHITE else Color.BLACK
                c.drawCircle(cx, r.centerY(), dp(9f), paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.5f)
                paint.color = k.accent
                c.drawCircle(cx, r.centerY(), dp(9f), paint)
                paint.style = Paint.Style.FILL
            }
        }
        // botón añadir
        paint.color = k.accent
        paint.alpha = 60
        c.drawRoundRect(addRect, dp(8f), dp(8f), paint)
        paint.alpha = 255
        paint.color = k.accent
        val cx = addRect.centerX()
        val cy = addRect.centerY()
        c.drawRect(cx - dp(9f), cy - dp(1.2f), cx + dp(9f), cy + dp(1.2f), paint)
        c.drawRect(cx - dp(1.2f), cy - dp(9f), cx + dp(1.2f), cy + dp(9f), paint)
    }

    private fun speedText(s: Float) = (if (s == s.toInt().toFloat()) s.toInt().toString() else s.toString()) + "x"

    private fun drawHandle(c: Canvas, x: Float, top: Float, bottom: Float, left: Boolean) {
        val w = dp(11f)
        rect.set(if (left) x - 1 else x - w + 1, top, if (left) x + w - 1 else x + 1, bottom)
        paint.color = Color.WHITE
        c.drawRoundRect(rect, dp(5f), dp(5f), paint)
        paint.color = Color.argb(150, 0, 0, 0)
        val m = rect.centerX()
        c.drawRect(m - dp(0.9f), rect.centerY() - dp(8f), m + dp(0.9f), rect.centerY() + dp(8f), paint)
    }

    private fun drawBar(c: Canvas, r: RectF, color: Int, label: String, sel: Boolean) {
        if (r.right < 0 || r.left > width) return
        paint.color = color
        c.drawRoundRect(r, dp(6f), dp(6f), paint)
        c.save()
        c.clipRect(r.left + dp(4f), r.top, r.right - dp(4f), r.bottom)
        text.color = Color.WHITE
        c.drawText(label, max(r.left, 0f) + dp(8f), r.centerY() + dp(4f), text)
        c.restore()
        if (sel) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2f)
            paint.color = Color.WHITE
            c.drawRoundRect(r, dp(6f), dp(6f), paint)
            paint.style = Paint.Style.FILL
            drawHandle(c, r.left, r.top, r.bottom, true)
            drawHandle(c, r.right, r.top, r.bottom, false)
        }
    }

    private fun drawLayers(c: Canvas) {
        for (h in hits) {
            if (h.kind != SEL_LAYER) continue
            val l = p.layers.firstOrNull { it.id == h.id } ?: continue
            val color = when (l.kind) {
                Layer.KIND_TEXT -> 0xFF7C5CE0.toInt()
                Layer.KIND_STICKER -> 0xFFD9569A.toInt()
                else -> 0xFF2A8FBF.toInt()
            }
            val label = when (l.kind) {
                Layer.KIND_IMAGE -> "Imagen"
                else -> l.text.replace("\n", " ")
            }
            drawBar(c, h.r, color, label, selKind == SEL_LAYER && selId == l.id)
        }
    }

    private fun drawTracks(c: Canvas) {
        for (h in hits) {
            if (h.kind != SEL_TRACK) continue
            val a = p.tracks.firstOrNull { it.id == h.id } ?: continue
            val color = if (a.voice) 0xFFD98A2B.toInt() else 0xFF2E9E6B.toInt()
            drawBar(c, h.r, color, (if (a.voice) "🎙 " else "♪ ") + a.name, selKind == SEL_TRACK && selId == a.id)
        }
    }

    // ------------------------------------------------------------ gestos

    private var mode = 0   // 0 libre, 1 pendiente, 2 desplazar, 3 tirador izq., 4 tirador der., 5 mover, 6 reordenar, 7 zoom
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var pending: Hit? = null
    private var vel: VelocityTracker? = null
    private var fling: ValueAnimator? = null
    private var s0 = 0L
    private var s1 = 0L
    private var s2 = 0L
    private var longPress = Runnable {
        val h = pending
        if (mode == 1 && h != null && h.kind == SEL_CLIP && p.clips.size > 1) {
            mode = 6
            select(h.kind, h.id)
            host?.onEditStart()
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
    }

    private fun select(kind: Int, id: Int) {
        selKind = kind
        selId = id
        host?.onSelect(kind, id)
        invalidate()
    }

    private fun selectedHit() = hits.firstOrNull { it.kind == selKind && it.id == selId }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scale.onTouchEvent(e)
        if (scale.isInProgress || e.pointerCount > 1) {
            if (mode != 7) { ui.removeCallbacks(longPress); mode = 7 }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) mode = 0
            return true
        }
        if (mode == 7) {
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) mode = 0
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(e)
            MotionEvent.ACTION_MOVE -> move(e)
            MotionEvent.ACTION_UP -> up(e, false)
            MotionEvent.ACTION_CANCEL -> up(e, true)
        }
        return true
    }

    private fun down(e: MotionEvent) {
        fling?.cancel()
        parent?.requestDisallowInterceptTouchEvent(true)
        vel?.recycle()
        vel = VelocityTracker.obtain().also { it.addMovement(e) }
        downX = e.x; downY = e.y; lastX = e.x
        build()
        pending = null
        mode = 1
        // tiradores del elemento seleccionado
        val sel = selectedHit()
        if (sel != null && e.y >= sel.r.top - dp(6f) && e.y <= sel.r.bottom + dp(6f)) {
            val z = dp(20f)
            if (abs(e.x - sel.r.left) <= z && abs(e.x - sel.r.left) <= abs(e.x - sel.r.right)) { startHandle(sel, true); return }
            if (abs(e.x - sel.r.right) <= z) { startHandle(sel, false); return }
        }
        pending = hits.asReversed().firstOrNull { it.r.contains(e.x, e.y) }
        if (pending == null && addRect.contains(e.x, e.y)) pending = Hit(-1, 0, addRect)
        if (pending?.kind == SEL_CLIP) ui.postDelayed(longPress, 380)
    }

    private fun startHandle(h: Hit, left: Boolean) {
        mode = if (left) 3 else 4
        pending = h
        host?.onTouchStart()
        host?.onEditStart()
        when (h.kind) {
            SEL_CLIP -> { val c = p.clips[h.index]; s0 = c.inMs; s1 = c.outMs }
            SEL_LAYER -> { val l = p.layers.first { it.id == h.id }; s0 = l.startMs; s1 = l.endMs }
            SEL_TRACK -> { val a = p.tracks.first { it.id == h.id }; s0 = a.startMs; s1 = a.outMs; s2 = a.inMs }
        }
    }

    private fun move(e: MotionEvent) {
        vel?.addMovement(e)
        val dx = e.x - downX
        when (mode) {
            1 -> {
                if (abs(e.y - downY) > touchSlop && abs(e.y - downY) > abs(dx) * 1.5f && height > ((parent as? View)?.height ?: height)) {
                    // gesto vertical: lo toma el desplazamiento de las filas
                    ui.removeCallbacks(longPress)
                    mode = 0
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return
                }
                if (abs(dx) > touchSlop || abs(e.y - downY) > touchSlop) {
                    ui.removeCallbacks(longPress)
                    val h = pending
                    val sel = h != null && h.kind == selKind && h.id == selId
                    if (h != null && h.kind > 0 && sel && h.kind != SEL_CLIP) {
                        mode = 5
                        host?.onTouchStart()
                        host?.onEditStart()
                        if (h.kind == SEL_LAYER) { val l = p.layers.first { it.id == h.id }; s0 = l.startMs; s1 = l.endMs }
                        else { val a = p.tracks.first { it.id == h.id }; s0 = a.startMs }
                    } else {
                        mode = 2
                        host?.onTouchStart()
                    }
                }
            }
            2 -> {
                val dt = -((e.x - lastX) / pps * 1000).toLong()
                timeMs = (timeMs + dt).coerceIn(0L, max(0L, p.totalMs()))
                host?.onScrub(timeMs)
                invalidate()
            }
            3, 4 -> dragHandle(e, dx)
            5 -> dragBody(dx)
            6 -> dragReorder(e)
        }
        lastX = e.x
    }

    private fun snapTargets(): List<Long> {
        val out = ArrayList<Long>()
        out += 0L
        out += timeMs
        var t = 0L
        for (c in p.clips) { out += t; t += c.lenMs() }
        out += t
        for (l in p.layers) { out += l.startMs; out += l.endMs }
        for (a in p.tracks) { out += a.startMs; out += a.startMs + a.lenMs() }
        return out
    }

    private fun snap(ms: Long, skip: List<Long>): Long {
        val limit = (dp(8f) / pps * 1000).toLong()
        var best = ms
        var bd = limit + 1
        for (t in snapTargets()) {
            if (t in skip) continue
            val dd = abs(t - ms)
            if (dd < bd) { bd = dd; best = t }
        }
        return if (bd <= limit) best else ms
    }

    private fun dragHandle(e: MotionEvent, dx: Float) {
        val h = pending ?: return
        val dMs = (dx / pps * 1000).toLong()
        val left = mode == 3
        when (h.kind) {
            SEL_CLIP -> {
                val c = p.clips[h.index]
                val minSrc = (Clip.MIN_MS * c.speed).toLong()
                val dSrc = (dMs * c.speed).toLong()
                if (left) {
                    c.inMs = (s0 + dSrc).coerceIn(0L, c.outMs - minSrc)
                    // el borde sigue al dedo: se desplaza la línea de tiempo
                    val start = p.clipStart(h.index)
                    timeMs = (start + ((width / 2f - e.x) / pps * 1000).toLong()).coerceIn(0L, max(0L, p.totalMs()))
                } else {
                    c.outMs = (s1 + dSrc).coerceIn(c.inMs + minSrc, c.srcMs)
                }
            }
            SEL_LAYER -> {
                val l = p.layers.first { it.id == h.id }
                val total = max(p.totalMs(), 1000L)
                if (left) l.startMs = snap(s0 + dMs, listOf(s0)).coerceIn(0L, l.endMs - 200)
                else l.endMs = snap(s1 + dMs, listOf(s1)).coerceIn(l.startMs + 200, max(total, l.startMs + 200))
            }
            SEL_TRACK -> {
                val a = p.tracks.first { it.id == h.id }
                if (left) {
                    val shift = (s0 + dMs).coerceAtLeast(0L) - s0
                    val newIn = (s2 + shift).coerceIn(0L, a.outMs - Clip.MIN_MS)
                    val real = newIn - s2
                    a.inMs = newIn
                    a.startMs = (s0 + real).coerceAtLeast(0L)
                } else {
                    a.outMs = (s1 + dMs).coerceIn(a.inMs + Clip.MIN_MS, a.srcMs)
                }
            }
        }
        host?.onScrub(timeMs)
        host?.onEdited(false)
        invalidate()
    }

    private fun dragBody(dx: Float) {
        val h = pending ?: return
        val dMs = (dx / pps * 1000).toLong()
        when (h.kind) {
            SEL_LAYER -> {
                val l = p.layers.first { it.id == h.id }
                val len = s1 - s0
                var ns = (s0 + dMs).coerceAtLeast(0L)
                val sn = snap(ns, listOf(s0, s1))
                if (sn != ns) ns = sn else {
                    val se = snap(ns + len, listOf(s0, s1)) - len
                    if (se != ns - 0 && abs(se - ns) < (dp(8f) / pps * 1000).toLong()) ns = se.coerceAtLeast(0L)
                }
                l.startMs = ns
                l.endMs = ns + len
            }
            SEL_TRACK -> {
                val a = p.tracks.first { it.id == h.id }
                a.startMs = snap((s0 + dMs).coerceAtLeast(0L), listOf(s0))
            }
        }
        host?.onEdited(false)
        invalidate()
    }

    private fun dragReorder(e: MotionEvent) {
        val idx = p.clips.indexOfFirst { it.id == selId }
        if (idx < 0) return
        val t = ((e.x - x0()) / pps * 1000).toLong()
        var acc = 0L
        var target = p.clips.lastIndex
        for ((i, c) in p.clips.withIndex()) {
            val len = c.lenMs()
            if (t < acc + len) { target = i; break }
            acc += len
        }
        if (target != idx) {
            val c = p.clips.removeAt(idx)
            p.clips.add(target, c)
            host?.onEdited(false)
        }
        invalidate()
    }

    private fun up(e: MotionEvent, cancel: Boolean) {
        ui.removeCallbacks(longPress)
        val m = mode
        val h = pending
        mode = 0
        pending = null
        when (m) {
            1 -> if (!cancel) {
                when {
                    h == null -> {
                        if (e.y < rulerH) {
                            timeMs = ((e.x - x0()) / pps * 1000).toLong().coerceIn(0L, max(0L, p.totalMs()))
                            host?.onTouchStart(); host?.onScrub(timeMs)
                        } else select(SEL_NONE, -1)
                        invalidate()
                    }
                    h.kind == -1 -> host?.onAdd()
                    else -> {
                        // un toque sobre la marca de transición abre ese fragmento
                        select(h.kind, h.id)
                    }
                }
            }
            2 -> {
                vel?.computeCurrentVelocity(1000)
                val v = vel?.xVelocity ?: 0f
                if (!cancel && abs(v) > 600f) startFling(-v / pps * 1000f)
            }
            3, 4, 5, 6 -> {
                host?.onEdited(true)
                refresh()
            }
        }
        vel?.recycle()
        vel = null
    }

    private fun startFling(msPerSec: Float) {
        val from = timeMs
        val dist = (msPerSec * 0.45f).toLong()
        fling = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 650
            interpolator = DecelerateInterpolator(2f)
            addUpdateListener {
                timeMs = (from + dist * (it.animatedValue as Float)).toLong().coerceIn(0L, max(0L, p.totalMs()))
                host?.onScrub(timeMs)
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        fling?.cancel()
        ui.removeCallbacks(longPress)
        super.onDetachedFromWindow()
    }
}
