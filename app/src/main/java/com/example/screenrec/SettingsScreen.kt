package com.example.screenrec

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar

/** Ajustes de grabación, burbuja y transmisión. Los mismos que usa la burbuja. */
class SettingsScreen(private val a: MainActivity) : Screen {

    private val col = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        val p = Ui.dp(context, 20)
        setPadding(p, p, p, p)
    }
    override val view: View = ScrollView(a).apply { addView(col) }

    private fun onOff(v: Boolean) = if (v) "Sí" else "No"

    private fun LinearLayout.row(name: String, value: () -> String, change: () -> Unit) {
        lateinit var r: LinearLayout
        r = Ui.settingRow(a, name, value()) {
            change()
            Ui.setRowValue(r, value())
        }
        addView(r)
    }

    private fun group(title: String, fill: LinearLayout.() -> Unit) {
        col.addView(Ui.label(a, title))
        col.addView(Ui.space(a, 8))
        col.addView(Ui.card(a, 12).apply(fill))
        col.addView(Ui.space(a, 20))
    }

    override fun onShow() {
        col.removeAllViews()
        col.addView(Ui.title(a, "Ajustes"))
        col.addView(Ui.space(a, 16))

        group("Video") {
            row("Resolución", { Cfg.resolutionName(a) }) { Cfg.cycle(a, "res", Cfg.RES.size, Cfg.DEF_RES) }
            row("Fotogramas por segundo", { "${Cfg.fps(a)}" }) { Cfg.cycle(a, "fps", Cfg.FPS.size, Cfg.DEF_FPS) }
            row("Calidad de video", { "${Cfg.videoKbps(a) / 1000} Mbps" }) {
                Cfg.cycle(a, "video", Cfg.VIDEO_KBPS.size, Cfg.DEF_VIDEO)
            }
        }
        group("Sonido") {
            row("Audio interno", { onOff(Cfg.audioOn(a)) }) { Cfg.toggleAudio(a) }
            row("Micrófono", { onOff(Cfg.micOn(a)) }) { Cfg.toggleMic(a) }
            row("Calidad de audio", { "${Cfg.audioKbps(a)} kbps" }) {
                Cfg.cycle(a, "audioq", Cfg.AUDIO_KBPS.size, Cfg.DEF_AUDIO_Q)
            }
        }
        group("Grabación") {
            row("Cuenta atrás", { Cfg.countdownName(a) }) { Cfg.cycle(a, "countdown", Cfg.COUNTDOWN.size, 1) }
            row("Parada automática", { Cfg.autoStopName(a) }) { Cfg.cycle(a, "autostop", Cfg.AUTOSTOP.size, 0) }
        }
        group("Burbuja") {
            row("Ocultar al grabar", { onOff(Cfg.hideBubble(a)) }) { Cfg.toggleHideBubble(a) }
            row("Esconder en el borde", { onOff(Cfg.dockOn(a)) }) { Cfg.toggleDock(a) }
            val label = Ui.body(a, "Opacidad de la burbuja: ${Cfg.opacity(a)} %", 15f).apply {
                setPadding(Ui.dp(a, 4), Ui.dp(a, 12), Ui.dp(a, 4), Ui.dp(a, 4))
            }
            addView(label)
            addView(SeekBar(a).apply {
                max = 80
                progress = Cfg.opacity(a) - 20
                setPadding(Ui.dp(a, 16), Ui.dp(a, 8), Ui.dp(a, 16), Ui.dp(a, 12))
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, v: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        Cfg.setOpacity(a, v + 20)
                        label.text = "Opacidad de la burbuja: ${v + 20} %"
                        OverlayService.onOpacity?.invoke()
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })
        }
        group("Transmisión por Wi-Fi") {
            row("Modo", { if (CfgStream.h264(a)) "H.264 ligero" else "Compatible" }) { CfgStream.toggleH264(a) }
            row("Calidad adaptable", { onOff(CfgStream.adaptive(a)) }) { CfgStream.toggleAdaptive(a) }
            row("Resolución", { "${Cfg.streamRes(a)}p" }) { Cfg.cycle(a, "sres", Cfg.STREAM_RES.size, Cfg.DEF_SRES) }
            row("Fotogramas por segundo", { "${Cfg.streamFps(a)}" }) {
                Cfg.cycle(a, "sfps", Cfg.STREAM_FPS.size, Cfg.DEF_SFPS)
            }
            row("Calidad", { Cfg.streamQualityName(a) }) { Cfg.cycle(a, "sq", Cfg.STREAM_Q.size, Cfg.DEF_SQ) }
            row("Sonido", { onOff(Cfg.streamAudioOn(a)) }) { Cfg.toggleStreamAudio(a) }
        }
        group("Discord") {
            addView(Ui.body(a, "Los videos se envían solo cuando tú lo pides, desde la galería (mantén o toca un video → Enviar a Discord). Pega aquí el enlace del webhook de tu canal: es como una contraseña, no lo compartas.", 13f, dim = true))
            val state = Ui.body(a, "", 13f, dim = true)
            fun refresh() {
                val h = Discord.hook(a)
                state.text = when {
                    h.isEmpty() -> "Sin configurar"
                    Discord.validHook(h) -> "Enlace válido"
                    else -> "El enlace no parece un webhook de Discord"
                }
            }
            addView(EditText(a).apply {
                hint = "Enlace del webhook"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setSingleLine(true)
                setTextColor(Ui.colors(a).text)
                setHintTextColor(Ui.colors(a).dim)
                setText(Discord.hook(a))
                addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(s: Editable?) { Discord.setHook(a, s?.toString() ?: ""); refresh() }
                    override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, n: Int) {}
                    override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                })
            })
            refresh()
            addView(state)
            row("Límite de tamaño", { Discord.LIMIT_NAMES[Discord.limitIdx(a)] }) { Discord.cycleLimit(a) }
            row("Enviar mensaje de prueba", { "Probar" }) { Discord.test(a) }
        }
        group("Subtítulos automáticos") {
            addView(Ui.body(a, "Escriben lo que se dice en el video sin usar internet. El modelo de voz se descarga una sola vez (unos 40 MB).", 13f, dim = true))
            row("Idioma del audio", { Captions.lang(a).name }) { Captions.setLang(a, (Captions.langIdx(a) + 1) % Captions.LANGS.size) }
            lateinit var model: LinearLayout
            model = Ui.settingRow(a, "Modelo de voz", if (Captions.installed(a, Captions.lang(a))) "Instalado" else "Descargar") {
                val l = Captions.lang(a)
                if (Captions.installed(a, l)) {
                    android.app.AlertDialog.Builder(a).setMessage("¿Borrar el modelo de ${l.name}? Podrás descargarlo otra vez.")
                        .setNegativeButton("Cancelar", null)
                        .setPositiveButton("Borrar") { _, _ -> Captions.delete(a, l); onShow() }.show()
                } else Captions.ensureModel(a, l) { onShow() }
            }
            addView(model)
        }
        group("YouTube en vivo") {
            addView(Ui.body(a, "Clave de transmisión (YouTube Studio → Crear → Transmitir en vivo). Es como una contraseña.", 13f, dim = true))
            addView(EditText(a).apply {
                hint = "Clave de transmisión"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setSingleLine(true)
                setTextColor(Ui.colors(a).text)
                setHintTextColor(Ui.colors(a).dim)
                setText(Cfg.ytKey(a))
                addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(s: Editable?) { Cfg.setYtKey(a, s?.toString() ?: "") }
                    override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, n: Int) {}
                    override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                })
            })
        }
    }
}
