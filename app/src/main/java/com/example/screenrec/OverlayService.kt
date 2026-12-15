package com.example.screenrec

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/** Burbuja flotante minimalista (arrastrable) con un panel de acciones y ajustes. */
class OverlayService : Service() {

    companion object {
        const val ACTION_CLOSE = "com.example.screenrec.CLOSE"
        private const val CHANNEL = "overlay"
        private const val NOTIF_ID = 2

        @Volatile var running = false
        /** La pantalla de Ajustes avisa aquí para ver el cambio de opacidad al momento. */
        @Volatile var onOpacity: (() -> Unit)? = null
    }

    /** ScrollView que nunca pasa de cierta altura (el panel crece hasta ahí y luego se desplaza). */
    private class MaxScroll(c: Context, var maxH: Int) : ScrollView(c) {
        override fun onMeasure(w: Int, h: Int) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
        }
    }

    private lateinit var wm: WindowManager
    private lateinit var bubble: TextView
    private var scroll: MaxScroll? = null
    private lateinit var bubbleLp: WindowManager.LayoutParams
    private lateinit var panelLp: WindowManager.LayoutParams

    // Widgets del panel
    private var panelDark = true
    private lateinit var statusTv: TextView
    private lateinit var recBtn: Button
    private lateinit var shotBtn: Button
    private lateinit var drawBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var liveBtn: Button
    private lateinit var streamBtn: Button
    private lateinit var streamBox: LinearLayout
    private lateinit var streamExtra: LinearLayout
    private lateinit var linkText: TextView
    private lateinit var eyeBtn: Button
    private lateinit var copyBtn: Button
    private val updaters = ArrayList<() -> Unit>()
    private var showUrl = false
    private var streamBoxUrl: String? = null

    private val main = Handler(Looper.getMainLooper())
    private val dockRunnable = Runnable { dock() }
    private val tick = object : Runnable {
        override fun run() {
            updateBubble()
            if (panelShown) updateStatus()
            if (bubbleShown && RecordService.recording) main.postDelayed(this, 1000)
        }
    }
    private var docked = false
    private var anim: ValueAnimator? = null

    private var built = false
    private var bubbleShown = false
    private var panelShown = false
    private var draw: DrawOverlay? = null
    private var shotPending = false

    private fun busy() = RecordService.recording || RecordService.counting || StreamService.streaming
    private val bub get() = dp(52)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNow()
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Falta el permiso «Mostrar sobre otras apps»", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }
        wm = getSystemService(WindowManager::class.java)
        buildBubble()
        built = true
        running = true
        onOpacity = { applyAlpha() }
        RecordService.onState = { _ -> onActiveChanged() }
        StreamService.onState = { _ -> onActiveChanged() }
        ShotService.onFinished = { main.post { shotPending = false; syncBubble() } }
        showBubble()
        updateBubble()
        main.post { ensurePanel() }   // se prepara ya para que el panel abra al instante
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CLOSE) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        onOpacity = null
        super.onDestroy()
        running = false
        main.removeCallbacksAndMessages(null)
        anim?.cancel()
        if (built) {
            RecordService.onState = null
            StreamService.onState = null
            ShotService.onFinished = null
            draw?.hide()
            hidePanel()
            hideBubble()
        }
    }

    // ------------------------------------------------------------ utilidades

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun overlayParams(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    // ------------------------------------------------------------ burbuja

    private fun buildBubble() {
        bubble = TextView(this).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        bubbleLp = overlayParams(bub, bub).apply {
            x = dp(8)
            y = dp(220)
        }
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        var wasDocked = false
        bubble.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    main.removeCallbacks(dockRunnable)
                    anim?.cancel()
                    wasDocked = docked
                    startX = bubbleLp.x; startY = bubbleLp.y
                    touchX = e.rawX; touchY = e.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - touchX).toInt()
                    val dy = (e.rawY - touchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        if (docked) { docked = false; applyAlpha() }
                        bubbleLp.x = startX + dx
                        bubbleLp.y = startY + dy
                        try { wm.updateViewLayout(v, bubbleLp) } catch (ex: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (wasDocked) undock() else togglePanel()
                    } else {
                        scheduleDock()
                    }
                    true
                }
                else -> false
            }
        }
    }

    /** Punto o cronómetro dentro de un círculo semitransparente; el color del borde indica el estado. */
    private fun updateBubble() {
        if (!built) return
        val k = Ui.colors(this)
        val rec = RecordService.recording
        val paused = RecordService.paused
        val strm = StreamService.streaming
        val ring = when {
            rec && paused -> k.dim
            rec -> k.danger
            strm -> k.accent
            else -> k.line
        }
        if (rec) {
            bubble.text = RecordService.format(RecordService.elapsedMs())
            bubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            bubble.setTextColor(if (paused) k.dim else k.text)
            bubble.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        } else {
            bubble.text = "●"
            bubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            bubble.setTextColor(if (strm) k.accent else k.danger)
            bubble.typeface = Typeface.DEFAULT
        }
        bubble.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor((k.surface and 0x00FFFFFF) or 0xE6000000.toInt())
            setStroke(dp(2), ring)
        }
    }

    // ------------------------------------------------------------ panel

    private fun styleBtn(b: Button, bg: Int, fg: Int) {
        b.setTextColor(fg)
        b.background = Ui.round(bg, Ui.dpf(this, 14f))
    }

    private fun compact(b: Button) {
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        b.setPadding(dp(4), dp(8), dp(4), dp(8))
    }

    private fun LinearLayout.addRow(v: View, bottom: Int = 8) {
        addView(v, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(bottom) })
    }

    private fun setting(parent: LinearLayout, name: String, value: () -> String, onClick: () -> Unit) {
        lateinit var row: LinearLayout
        row = Ui.settingRow(this, name, value()) {
            if (!busy()) { onClick(); refresh() }
        }
        updaters.add {
            Ui.setRowValue(row, value())
            row.alpha = if (busy()) 0.4f else 1f
        }
        parent.addView(row)
    }

    /** Sección plegable: cabecera con flecha y contenido que se muestra u oculta. */
    private fun section(parent: LinearLayout, title: String): LinearLayout {
        val k = Ui.colors(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val arrow = TextView(this).apply { text = "▸"; setTextColor(k.dim) }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(12), dp(4), dp(12))
            addView(Ui.label(this@OverlayService, title), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(arrow)
            setOnClickListener {
                val open = content.visibility != View.VISIBLE
                content.visibility = if (open) View.VISIBLE else View.GONE
                arrow.text = if (open) "▾" else "▸"
            }
        }
        parent.addView(Ui.divider(this))
        parent.addView(head)
        parent.addView(content)
        return content
    }

    private fun ensurePanel() {
        val dark = Ui.colors(this).dark
        if (scroll != null && dark == panelDark) return
        scroll = null
        buildPanel()
    }

    private fun buildPanel() {
        updaters.clear()
        val k = Ui.colors(this)
        panelDark = k.dark
        val dm = resources.displayMetrics
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(16)
            setPadding(p, p, p, dp(8))
        }
        val sc = MaxScroll(this, (dm.heightPixels * 0.8f).toInt()).apply {
            background = Ui.round(k.surface, Ui.dpf(this@OverlayService, 20f), k.line, 1)
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            isVerticalScrollBarEnabled = false
            addView(panel)
            // Un toque fuera del panel lo cierra.
            setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) hidePanel(); false }
        }
        scroll = sc
        panelLp = overlayParams(dp(300), WindowManager.LayoutParams.WRAP_CONTENT).apply {
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }

        // Cabecera
        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        head.addView(Ui.title(this, "Vórtice", 20f))
        statusTv = Ui.body(this, "", 13f, dim = true)
        head.addView(statusTv)
        panel.addRow(head, 14)

        // Acciones principales
        recBtn = Ui.danger(this, "Grabar") { onRecClick() }
        shotBtn = Ui.tonal(this, "Captura") { onShotClick() }
        drawBtn = Ui.tonal(this, "Dibujar") { onDrawClick() }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (b in listOf(recBtn, shotBtn, drawBtn)) {
            compact(b)
            actions.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (b !== recBtn) marginStart = dp(6)
            })
        }
        panel.addRow(actions)

        stopBtn = Ui.danger(this, "Detener grabación") {
            startService(Intent(this, RecordService::class.java).setAction(RecordService.ACTION_STOP))
            hidePanel()
        }
        panel.addRow(stopBtn)

        liveBtn = Ui.tonal(this, "En vivo en YouTube") { onLiveClick() }
        panel.addRow(liveBtn)
        streamBtn = Ui.tonal(this, "Transmitir pantalla") { onStreamClick() }
        panel.addRow(streamBtn)

        // Enlace de la transmisión
        streamBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        linkText = Ui.body(this, "", 12f, dim = true)
        streamBox.addRow(linkText)
        streamExtra = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }   // aquí va el QR
        streamBox.addRow(streamExtra)
        val linkRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        copyBtn = Ui.tonal(this, "Copiar enlace") {
            val u = StreamService.url
            if (u != null) {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Vórtice", u))
                Toast.makeText(this, "Enlace copiado", Toast.LENGTH_SHORT).show()
            }
        }
        eyeBtn = Ui.tonal(this, "Mostrar enlace") { showUrl = !showUrl; refresh() }
        compact(copyBtn); compact(eyeBtn)
        linkRow.addView(copyBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        linkRow.addView(eyeBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        streamBox.addRow(linkRow)
        panel.addRow(streamBox)

        // Calidad
        val q = section(panel, "Calidad")
        q.addView(Ui.label(this, "Grabación"))
        setting(q, "Resolución", { "${Cfg.resolution(this)}p" }) { Cfg.cycle(this, "res", Cfg.RES.size, Cfg.DEF_RES) }
        setting(q, "Fotogramas", { "${Cfg.fps(this)} fps" }) { Cfg.cycle(this, "fps", Cfg.FPS.size, Cfg.DEF_FPS) }
        setting(q, "Video", { "${Cfg.videoKbps(this) / 1000} Mbps" }) { Cfg.cycle(this, "video", Cfg.VIDEO_KBPS.size, Cfg.DEF_VIDEO) }
        q.addView(Ui.space(this, 6))
        q.addView(Ui.label(this, "Transmisión por Wi-Fi"))
        setting(q, "Resolución", { "${Cfg.streamRes(this)}p" }) { Cfg.cycle(this, "sres", Cfg.STREAM_RES.size, Cfg.DEF_SRES) }
        setting(q, "Fluidez", { "${Cfg.streamFps(this)} fps" }) { Cfg.cycle(this, "sfps", Cfg.STREAM_FPS.size, Cfg.DEF_SFPS) }
        setting(q, "Imagen", { Cfg.streamQualityName(this) }) { Cfg.cycle(this, "sq", Cfg.STREAM_Q.size, Cfg.DEF_SQ) }

        // Audio
        val a = section(panel, "Audio")
        if (Build.VERSION.SDK_INT >= 29) {
            setting(a, "Audio interno", { yn(Cfg.audioOn(this)) }) { Cfg.toggleAudio(this) }
            setting(a, "Micrófono", { yn(Cfg.micOn(this)) }) { Cfg.toggleMic(this) }
        } else {
            a.addView(Ui.body(this, "Android 8 y 9 no permiten grabar el audio interno del teléfono; se usa el micrófono.", 12f, dim = true))
            setting(a, "Audio (micrófono)", { yn(Cfg.audioOn(this)) }) { Cfg.toggleAudio(this) }
        }
        setting(a, "Calidad de audio", { "${Cfg.audioKbps(this)} kbps" }) { Cfg.cycle(this, "audioq", Cfg.AUDIO_KBPS.size, Cfg.DEF_AUDIO_Q) }
        setting(a, "Audio de la transmisión", { yn(Cfg.streamAudioOn(this)) }) { Cfg.toggleStreamAudio(this) }

        // Grabación
        val g = section(panel, "Grabación")
        setting(g, "Cuenta atrás", { Cfg.countdownName(this) }) { Cfg.cycle(this, "countdown", Cfg.COUNTDOWN.size, 1) }
        setting(g, "Parada automática", { Cfg.autoStopName(this) }) { Cfg.cycle(this, "autostop", Cfg.AUTOSTOP.size, 0) }
        setting(g, "Burbuja al grabar", { if (Cfg.hideBubble(this)) "Oculta" else "Visible" }) { Cfg.toggleHideBubble(this) }

        // Aspecto
        val s = section(panel, "Aspecto")
        setting(s, "Opacidad de la burbuja", { "${Cfg.opacity(this)}%" }) { Cfg.cycleOpacity(this); applyAlpha() }
        setting(s, "Esconder al borde", { yn(Cfg.dockOn(this)) }) {
            Cfg.toggleDock(this)
            if (!Cfg.dockOn(this) && docked) undock() else scheduleDock()
        }

        panel.addView(Ui.space(this, 4))
        panel.addRow(Ui.tonal(this, "Cerrar overlay") { stopSelf() }.also { compact(it) }, 8)
    }

    private fun yn(v: Boolean) = if (v) "Sí" else "No"

    /**
     * GANCHO PARA EL QR: se llama una vez cada vez que cambia el enlace de la transmisión.
     * Aquí se puede insertar una vista (p. ej. el código QR) con container.addView(...).
     */
    private fun onStreamPanel(container: LinearLayout) {
        val u = StreamService.url ?: return
        val side = Ui.dp(this, 150)
        container.addView(android.widget.ImageView(this).apply {
            setImageBitmap(QrCode.bitmap(u, side))
            contentDescription = "Código QR del enlace"
        }, LinearLayout.LayoutParams(side, side).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL })
    }

    private fun onRecClick() {
        when {
            RecordService.recording && !RecordService.live -> {
                val act = if (RecordService.paused) RecordService.ACTION_RESUME else RecordService.ACTION_PAUSE
                startService(Intent(this, RecordService::class.java).setAction(act))
                hidePanel()
            }
            else -> {
                hidePanel()
                startActivity(Intent(this, CaptureRequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    private fun onShotClick() {
        hidePanel()
        shotPending = true
        syncBubble()
        main.postDelayed({
            if (RecordService.recording) {
                startService(Intent(this, RecordService::class.java).setAction(RecordService.ACTION_SHOT))
            } else {
                startActivity(
                    Intent(this, CaptureRequestActivity::class.java)
                        .putExtra("mode", "shot").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }, 250)
    }

    private fun onDrawClick() {
        hidePanel()
        val d = DrawOverlay(this) { exitDraw() }
        draw = d
        d.show()
        syncBubble()
    }

    private fun exitDraw() {
        draw?.hide()
        draw = null
        syncBubble()
    }

    private fun onLiveClick() {
        hidePanel()
        if (RecordService.live) {
            startService(Intent(this, RecordService::class.java).setAction(RecordService.ACTION_STOP))
        } else if (Cfg.ytKey(this).isEmpty()) {
            Toast.makeText(this, "Primero pega tu clave de YouTube en la app Vórtice", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            startActivity(
                Intent(this, CaptureRequestActivity::class.java).putExtra("mode", "live").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun onStreamClick() {
        hidePanel()
        if (StreamService.streaming) {
            startService(Intent(this, StreamService::class.java).setAction(StreamService.ACTION_STOP))
        } else {
            startActivity(
                Intent(this, CaptureRequestActivity::class.java).putExtra("mode", "stream").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun updateStatus() {
        statusTv.text = when {
            RecordService.counting -> "Empezando…"
            RecordService.live -> "En vivo en YouTube · " + RecordService.format(RecordService.elapsedMs())
            RecordService.recording && RecordService.paused -> "En pausa · " + RecordService.format(RecordService.elapsedMs())
            RecordService.recording -> "Grabando · " + RecordService.format(RecordService.elapsedMs())
            StreamService.streaming -> "Transmitiendo por Wi-Fi"
            else -> "Listo"
        }
    }

    /** Actualiza textos y el aspecto según los ajustes y el estado. */
    private fun refresh() {
        if (!built) return
        updateBubble()
        applyAlpha()
        main.removeCallbacks(tick)
        if (bubbleShown && RecordService.recording) main.postDelayed(tick, 1000)
        if (scroll == null) return
        val k = Ui.colors(this)
        val live = RecordService.live
        val rec = RecordService.recording && !live
        val strm = StreamService.streaming
        val counting = RecordService.counting
        val other = counting

        updateStatus()
        recBtn.text = when {
            rec && RecordService.paused -> "Reanudar"
            rec -> "Pausar"
            else -> "Grabar"
        }
        if (rec) styleBtn(recBtn, k.surface2, k.text) else styleBtn(recBtn, k.danger, Color.WHITE)
        recBtn.isEnabled = !strm && !live && !other
        recBtn.alpha = if (recBtn.isEnabled) 1f else 0.4f
        stopBtn.visibility = if (rec || live) View.VISIBLE else View.GONE
        stopBtn.text = if (live) "Terminar directo" else "Detener grabación"
        liveBtn.text = if (live) "Terminar directo" else "En vivo en YouTube"
        liveBtn.visibility = if (rec) View.GONE else View.VISIBLE
        liveBtn.isEnabled = !strm && !other
        liveBtn.alpha = if (liveBtn.isEnabled) 1f else 0.4f
        streamBtn.text = if (strm) "Detener transmisión" else "Transmitir pantalla"
        streamBtn.isEnabled = !rec && !live && !other
        streamBtn.alpha = if (streamBtn.isEnabled) 1f else 0.4f

        val u = StreamService.url
        val showBox = strm && u != null
        streamBox.visibility = if (showBox) View.VISIBLE else View.GONE
        if (!strm) showUrl = false
        if (u != streamBoxUrl) {
            streamBoxUrl = u
            streamExtra.removeAllViews()
            if (showBox) onStreamPanel(streamExtra)
        }
        eyeBtn.text = if (showUrl) "Ocultar enlace" else "Mostrar enlace"
        // La dirección no se muestra a menos que se pida, para que no salga en capturas ni grabaciones.
        linkText.text = if (showUrl) "En el otro dispositivo (misma red Wi-Fi) abre:\n$u"
        else "Enlace listo. Cópialo y pégalo en el navegador del otro dispositivo (misma red Wi-Fi)."

        for (u2 in updaters) u2()
    }

    private fun onActiveChanged() {
        if (!built) return
        hidePanel()
        refresh()
        syncBubble()
    }

    /** Muestra u oculta la burbuja según lo que esté pasando. */
    private fun syncBubble() {
        if (!built) return
        val hide = draw != null || shotPending || ((RecordService.recording || StreamService.streaming) && Cfg.hideBubble(this))
        if (hide) hideBubble() else showBubble()
        refresh()
    }

    // ------------------------------------------------------------ ventanas

    private fun showBubble() {
        if (bubbleShown) return
        try { wm.addView(bubble, bubbleLp); bubbleShown = true } catch (ex: Exception) {}
        applyAlpha()
        scheduleDock()
    }

    private fun hideBubble() {
        if (!bubbleShown) return
        main.removeCallbacks(dockRunnable)
        main.removeCallbacks(tick)
        anim?.cancel()
        if (docked) {
            // Al reaparecer, la burbuja vuelve a quedar entera y a la vista.
            val sw = resources.displayMetrics.widthPixels
            bubbleLp.x = if (bubbleLp.x + bub / 2 < sw / 2) dp(8) else sw - bub - dp(8)
            docked = false
        }
        try { wm.removeView(bubble) } catch (ex: Exception) {}
        bubbleShown = false
    }

    // ------------------------------------------------------------ opacidad y borde

    /** Aplica la opacidad elegida a la burbuja (el panel no se ve afectado). */
    private fun applyAlpha() {
        if (!built) return
        val a = Cfg.opacity(this) / 100f
        bubble.alpha = if (docked) maxOf(a * 0.7f, 0.3f) else a
    }

    private fun scheduleDock() {
        main.removeCallbacks(dockRunnable)
        if (built && bubbleShown && !panelShown && !docked && Cfg.dockOn(this)) {
            main.postDelayed(dockRunnable, 3000)
        }
    }

    private fun slideTo(x: Int) {
        anim?.cancel()
        val a = ValueAnimator.ofInt(bubbleLp.x, x).setDuration(200)
        a.addUpdateListener {
            bubbleLp.x = it.animatedValue as Int
            if (bubbleShown) try { wm.updateViewLayout(bubble, bubbleLp) } catch (ex: Exception) {}
        }
        anim = a
        a.start()
    }

    /** Esconde la burbuja en el borde más cercano, dejando asomar solo una tira. */
    private fun dock() {
        if (!built || !bubbleShown || panelShown || docked || !Cfg.dockOn(this)) return
        val sw = resources.displayMetrics.widthPixels
        val left = bubbleLp.x + bub / 2 < sw / 2
        val visible = dp(26)
        docked = true
        slideTo(if (left) -(bub - visible) else sw - visible)
        applyAlpha()
    }

    /** Un toque sobre la tira escondida la devuelve a la pantalla. */
    private fun undock() {
        val sw = resources.displayMetrics.widthPixels
        val left = bubbleLp.x + bub / 2 < sw / 2
        docked = false
        slideTo(if (left) dp(8) else sw - bub - dp(8))
        applyAlpha()
        scheduleDock()
    }

    private fun togglePanel() {
        if (panelShown) hidePanel() else showPanel()
    }

    private fun showPanel() {
        if (panelShown) return
        main.removeCallbacks(dockRunnable)
        ensurePanel()
        val sc = scroll ?: return
        val dm = resources.displayMetrics
        sc.maxH = (dm.heightPixels * 0.8f).toInt()
        refresh()
        panelLp.x = (bubbleLp.x + bub + dp(8)).coerceAtMost(dm.widthPixels - dp(300) - dp(8)).coerceAtLeast(dp(8))
        panelLp.y = dp(40)
        sc.scrollTo(0, 0)
        sc.alpha = 0f
        sc.translationY = dp(10).toFloat()
        try {
            wm.addView(sc, panelLp)
            panelShown = true
            sc.animate().alpha(1f).translationY(0f).setDuration(130).start()
        } catch (ex: Exception) {}
    }

    private fun hidePanel() {
        if (!panelShown) return
        scroll?.let {
            it.animate().cancel()
            try { wm.removeView(it) } catch (ex: Exception) {}
        }
        panelShown = false
        scheduleDock()
    }

    // ------------------------------------------------------------ notificación

    private fun startForegroundNow() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Overlay", NotificationManager.IMPORTANCE_LOW)
        )
        val closePi = PendingIntent.getService(
            this, 0,
            Intent(this, OverlayService::class.java).setAction(ACTION_CLOSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val action = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Cerrar", closePi
        ).build()
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Vórtice")
            .setContentText("Overlay activo")
            .setOngoing(true)
            .addAction(action)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }
}
