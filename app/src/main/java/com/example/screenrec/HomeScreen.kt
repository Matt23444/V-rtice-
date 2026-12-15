package com.example.screenrec

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

/** Inicio: grabar, capturar, transmitir y encender la burbuja. */
class HomeScreen(private val a: MainActivity) : Screen {

    private val perms = Ui.card(a)
    private val state = Ui.body(a, "", 13f, dim = true)
    private val rec = Ui.danger(a, "") { onRec() }
    private val pause = Ui.tonal(a, "") {
        val act = if (RecordService.paused) RecordService.ACTION_RESUME else RecordService.ACTION_PAUSE
        a.startService(Intent(a, RecordService::class.java).setAction(act))
    }
    private val shot = Ui.tonal(a, "Captura de pantalla") { a.capture("shot") }
    private val net = Ui.tonal(a, "") {
        if (StreamService.streaming) {
            a.startService(Intent(a, StreamService::class.java).setAction(StreamService.ACTION_STOP))
        } else a.capture("stream")
    }
    private val copy = Ui.tonal(a, "Copiar enlace") {
        val u = StreamService.url ?: return@tonal
        a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Vórtice", u))
        Toast.makeText(a, "Enlace copiado", Toast.LENGTH_SHORT).show()
    }
    private val yt = Ui.tonal(a, "") {
        if (RecordService.recording && RecordService.live) stopRecording()
        else if (Cfg.ytKey(a).isEmpty()) {
            Toast.makeText(a, "Primero pega tu clave de YouTube en Ajustes", Toast.LENGTH_LONG).show()
        } else a.capture("live")
    }
    private val qr = android.widget.ImageView(a).apply {
        contentDescription = "Código QR del enlace"
        adjustViewBounds = true
        maxHeight = Ui.dp(a, 200)
    }
    private var qrUrl: String? = null
    private val bubble = Ui.primary(a, "") { onBubble() }

    override val view: View = ScrollView(a).apply {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = Ui.dp(context, 20)
            setPadding(p, p, p, p)
        }
        col.addView(Ui.title(a, "Vórtice", 32f))
        col.addView(state)
        col.addView(Ui.space(a, 16))
        col.addView(perms)

        col.addView(section("Grabación", rec, pause, shot))
        col.addView(Ui.space(a, 12))
        col.addView(section("Transmitir", net, qr, copy, yt))
        col.addView(Ui.space(a, 12))
        col.addView(section("Burbuja flotante", bubble))
        addView(col)
    }

    private fun section(title: String, vararg items: View) = Ui.card(a).apply {
        addView(Ui.label(a, title))
        for (v in items) {
            addView(Ui.space(a, 8))
            addView(v)
        }
    }

    private fun onRec() {
        if (RecordService.recording) {
            if (!RecordService.live) stopRecording()
            else Toast.makeText(a, "Hay un directo en curso", Toast.LENGTH_SHORT).show()
        } else a.capture("record")
    }

    private fun stopRecording() {
        a.startService(Intent(a, RecordService::class.java).setAction(RecordService.ACTION_STOP))
    }

    private fun onBubble() {
        if (OverlayService.running) {
            a.stopService(Intent(a, OverlayService::class.java))
        } else if (!Settings.canDrawOverlays(a)) {
            openOverlaySettings()
        } else {
            a.startForegroundService(Intent(a, OverlayService::class.java))
            a.moveTaskToBack(true)
        }
    }

    private fun openOverlaySettings() {
        Toast.makeText(a, "Activa «Mostrar sobre otras apps»", Toast.LENGTH_LONG).show()
        a.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${a.packageName}")))
    }

    override fun onShow() {
        perms.removeAllViews()
        val missing = a.missingPermissions()
        val overlay = Settings.canDrawOverlays(a)
        perms.visibility = if (missing.isEmpty() && overlay) View.GONE else View.VISIBLE
        perms.addView(Ui.label(a, "Falta un paso"))
        perms.addView(Ui.space(a, 8))
        perms.addView(Ui.body(a, "Vórtice necesita permisos para grabar el sonido, avisarte y mostrar la burbuja."))
        perms.addView(Ui.space(a, 8))
        perms.addView(Ui.primary(a, "Conceder permisos") {
            if (a.missingPermissions().isNotEmpty()) a.requestPermissions(a.missingPermissions(), 1)
            else openOverlaySettings()
        })
        onTick()
    }

    override fun onTick() {
        val recording = RecordService.recording && !RecordService.live
        val live = RecordService.recording && RecordService.live
        rec.text = if (recording) "Detener grabación" else "Grabar pantalla"
        pause.text = if (RecordService.paused) "Continuar" else "Pausar"
        pause.visibility = if (recording) View.VISIBLE else View.GONE
        net.text = if (StreamService.streaming) "Dejar de transmitir" else "Transmitir por Wi-Fi"
        copy.visibility = if (StreamService.streaming && StreamService.url != null) View.VISIBLE else View.GONE
        val link = if (StreamService.streaming) StreamService.url else null
        qr.visibility = if (link != null) View.VISIBLE else View.GONE
        if (link != qrUrl) {
            qrUrl = link
            if (link != null) qr.setImageBitmap(QrCode.bitmap(link, Ui.dp(a, 200)))
        }
        yt.text = if (live) "Terminar directo" else "En vivo en YouTube"
        bubble.text = if (OverlayService.running) "Apagar burbuja" else "Encender burbuja"
        state.text = when {
            recording && RecordService.paused -> "En pausa"
            recording -> "Grabando"
            live -> "En vivo en YouTube"
            StreamService.streaming -> "Transmitiendo en tu red"
            Build.VERSION.SDK_INT < 29 -> "Tu versión de Android no permite audio interno: se usa el micrófono."
            else -> "Listo para grabar, con audio interno."
        }
    }
}
