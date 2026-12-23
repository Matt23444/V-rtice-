package com.example.screenrec

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/** Envío manual de grabaciones a un canal de Discord mediante un webhook. No usa tu cuenta ni tu contraseña. */
object Discord {
    /** Límites de subida que se pueden elegir, en MB. */
    val LIMITS_MB = intArrayOf(10, 20, 50, 100, 500, 1000)
    val LIMIT_NAMES = arrayOf("10 MB", "20 MB (gratis)", "50 MB (Nitro Basic)", "100 MB", "500 MB", "1 GB (Nitro)")
    private const val DEF_LIMIT = 1

    private val HOOK = Regex("^https://(?:(?:ptb|canary)\\.)?discord(?:app)?\\.com/api/webhooks/\\d+/[A-Za-z0-9_\\-]+$")

    private fun prefs(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    fun hook(c: Context): String = prefs(c).getString("dc_hook", "")!!.trim()
    fun setHook(c: Context, v: String) = prefs(c).edit().putString("dc_hook", v.trim()).apply()
    fun validHook(v: String) = HOOK.matches(v.trim())

    fun limitIdx(c: Context) = prefs(c).getInt("dc_limit", DEF_LIMIT).coerceIn(0, LIMITS_MB.lastIndex)
    fun cycleLimit(c: Context): Int {
        val n = (limitIdx(c) + 1) % LIMITS_MB.size
        prefs(c).edit().putInt("dc_limit", n).apply()
        return n
    }
    fun limitBytes(c: Context) = LIMITS_MB[limitIdx(c)] * 1024L * 1024L

    class Failure(val msg: String) : Exception(msg)

    private fun explain(code: Int, body: String): String = when (code) {
        401, 403 -> "Discord rechazó el webhook. Revisa que el enlace sea correcto."
        404 -> "El webhook ya no existe. Crea uno nuevo en el canal y pégalo en Ajustes."
        413 -> "Discord dice que el archivo es demasiado grande para este servidor. Elige un límite menor en Ajustes."
        429 -> "Discord pide esperar un momento. Inténtalo de nuevo en unos segundos."
        else -> "Discord respondió con el error $code."
    }

    /** Sube un archivo (o solo un mensaje si `uri` es null). Se llama desde un hilo secundario. */
    fun post(ctx: Context, uri: Uri?, fileName: String, mime: String, message: String, size: Long, cancel: () -> Boolean, progress: (Int) -> Unit) {
        val url = hook(ctx)
        if (!validHook(url)) throw Failure("El enlace del webhook no es válido. Revísalo en Ajustes.")
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            val payload = JSONObject().put("content", message)
                .put("allowed_mentions", JSONObject().put("parse", org.json.JSONArray()))   // nunca menciona a nadie
                .toString()
            if (uri == null) {
                val body = payload.toByteArray()
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            } else {
                val b = "----nebula${System.currentTimeMillis()}"
                val head = ("--$b\r\nContent-Disposition: form-data; name=\"payload_json\"\r\nContent-Type: application/json\r\n\r\n$payload\r\n" +
                    "--$b\r\nContent-Disposition: form-data; name=\"files[0]\"; filename=\"$fileName\"\r\nContent-Type: $mime\r\n\r\n").toByteArray()
                val tail = "\r\n--$b--\r\n".toByteArray()
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$b")
                conn.setFixedLengthStreamingMode(head.size + size + tail.size)
                conn.outputStream.use { out ->
                    out.write(head)
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        val buf = ByteArray(64 * 1024)
                        var sent = 0L
                        var last = -1
                        while (true) {
                            if (cancel()) throw Failure("Envío cancelado.")
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            sent += n
                            val pct = (sent * 100 / max(size, 1)).toInt()
                            if (pct != last) { last = pct; progress(pct) }
                        }
                    } ?: throw Failure("No se pudo leer el archivo.")
                    out.write(tail)
                }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = try { conn.errorStream?.bufferedReader()?.readText() ?: "" } catch (e: Exception) { "" }
                throw Failure(explain(code, err))
            }
        } catch (e: Failure) {
            throw e
        } catch (e: Exception) {
            throw Failure("No se pudo conectar con Discord. Revisa tu conexión a internet.")
        } finally {
            conn.disconnect()
        }
    }

    /** Mensaje de prueba, desde Ajustes. */
    fun test(a: Activity) {
        if (!validHook(hook(a))) { Toast.makeText(a, "Primero pega un enlace de webhook válido", Toast.LENGTH_LONG).show(); return }
        val app = a.applicationContext
        thread {
            val r = try { post(app, null, "", "", "Prueba de Nébula ✅", 0, { false }) {}; "Mensaje de prueba enviado" } catch (e: Failure) { e.msg }
            a.runOnUiThread { Toast.makeText(a, r, Toast.LENGTH_LONG).show() }
        }
    }
}

/** Flujo de «Enviar a Discord»: confirma, reduce el video si no cabe y lo sube. Todo con permiso explícito. */
object DiscordFlow {
    private val main = Handler(Looper.getMainLooper())

    private fun mb(b: Long) = "%.1f MB".format(b / 1024.0 / 1024.0)

    private fun info(c: Context, uri: Uri): Pair<String, Long> {
        var name = "Nebula"
        var size = -1L
        try {
            c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) { it.getString(0)?.let { n -> name = n }; size = it.getLong(1) }
            }
        } catch (e: Exception) { }
        if (size <= 0) size = try { c.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L } catch (e: Exception) { -1L }
        return Pair(name.replace(Regex("[^A-Za-z0-9._-]"), "_"), size)
    }

    fun start(a: Activity, uri: Uri, video: Boolean) {
        if (!Discord.validHook(Discord.hook(a))) {
            AlertDialog.Builder(a).setTitle("Falta el webhook de Discord")
                .setMessage("En Discord: Ajustes del canal → Integraciones → Webhooks → Nuevo webhook → Copiar URL. Luego pégala en Nébula, en Ajustes → Discord.")
                .setPositiveButton("Entendido", null).show()
            return
        }
        val (name, size) = info(a, uri)
        if (size <= 0) { Toast.makeText(a, "No se pudo leer el archivo", Toast.LENGTH_LONG).show(); return }
        val limit = Discord.limitBytes(a)
        val tooBig = size > limit
        val msg = EditText(a).apply { hint = "Mensaje (opcional)"; setSingleLine(false); maxLines = 3 }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            val p = Ui.dp(a, 22)
            setPadding(p, Ui.dp(a, 8), p, 0)
            addView(TextView(a).apply {
                text = "Tamaño: ${mb(size)}  ·  Límite elegido: ${Discord.LIMIT_NAMES[Discord.limitIdx(a)]}" +
                    if (tooBig) (if (video) "\n\nPesa más que el límite. Puedo reducir la calidad para que quepa." else "\n\nLa imagen pesa más que el límite y no se puede reducir.") else ""
            })
            addView(msg)
        }
        val canSend = !tooBig || video
        val b = AlertDialog.Builder(a).setTitle("Enviar a Discord").setView(box).setNegativeButton("Cancelar", null)
        if (canSend) b.setPositiveButton(if (tooBig) "Reducir y enviar" else "Enviar") { _, _ ->
            Run(a, uri, name, size, video, tooBig, msg.text.toString().trim()).go()
        }
        b.show()
    }

    private class Run(val a: Activity, val uri: Uri, val name: String, val size: Long, val video: Boolean, val shrink: Boolean, val text: String) {
        var cancelled = false
        var transformer: Transformer? = null
        var dialog: AlertDialog? = null
        lateinit var label: TextView
        lateinit var bar: ProgressBar
        var temp: File? = null

        fun go() {
            a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(a, 24), Ui.dp(a, 12), Ui.dp(a, 24), 0) }
            label = TextView(a).apply { text = "Preparando…" }
            bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal)
            box.addView(label); box.addView(bar)
            dialog = AlertDialog.Builder(a).setTitle("Enviando a Discord").setView(box).setCancelable(false)
                .setNegativeButton("Cancelar") { _, _ -> cancelled = true; transformer?.cancel(); finish(null) }.show()
            if (shrink) shrinkThenSend() else upload(uri, size, if (video) "video/mp4" else "image/png")
        }

        fun finish(result: String?) {
            a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            dialog?.dismiss()
            temp?.delete()
            if (result != null) Toast.makeText(a, result, Toast.LENGTH_LONG).show()
        }

        fun upload(u: Uri, bytes: Long, mime: String) {
            main.post { label.text = "Subiendo…"; bar.progress = 0 }
            val app = a.applicationContext
            thread {
                val r = try {
                    Discord.post(app, u, if (video) name.substringBeforeLast('.') + ".mp4" else name, mime,
                        text.ifEmpty { "" }, bytes, { cancelled }) { p -> main.post { bar.progress = p; label.text = "Subiendo… $p %" } }
                    "Enviado a Discord ✅"
                } catch (e: Discord.Failure) { e.msg }
                main.post { if (!cancelled) finish(r) }
            }
        }

        fun shrinkThenSend() {
            val limit = Discord.limitBytes(a)
            val r = MediaMetadataRetriever()
            var durMs = 0L
            var w = 0
            var h = 0
            try {
                r.setDataSource(a, uri)
                durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            } catch (e: Exception) { } finally { r.release() }
            if (durMs <= 0 || w <= 0 || h <= 0) { finish("No se pudo leer el video"); return }
            val totalBps = (limit * 0.86 * 8 / (durMs / 1000.0)).toLong()
            val vbps = (totalBps - 128_000).toInt()
            if (vbps < 250_000) {
                finish("El video es demasiado largo para ese límite. Recórtalo o elige un límite mayor en Ajustes.")
                return
            }
            val shortSide = min(min(w, h), if (vbps < 900_000) 480 else if (vbps < 2_200_000) 720 else 1080)
            val k = shortSide.toFloat() / min(w, h)
            val ow = (w * k).toInt() and 1.inv()
            val oh = (h * k).toInt() and 1.inv()
            val out = File(a.cacheDir, "discord_small.mp4").also { it.delete() }
            temp = out
            val ei = EditedMediaItem.Builder(MediaItem.fromUri(uri))
                .setEffects(Effects(listOf<AudioProcessor>(), listOf<Effect>(Presentation.createForWidthAndHeight(ow, oh, Presentation.LAYOUT_SCALE_TO_FIT))))
                .build()
            val comp = Composition.Builder(EditedMediaItemSequence(listOf(ei))).build()
            val t = Transformer.Builder(a).setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(
                    DefaultEncoderFactory.Builder(a)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(vbps).build()).build()
                )
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        val len = out.length()
                        if (len > limit) finish("Aun reducido pesa ${mb(len)}. Recorta el video o elige un límite mayor en Ajustes.")
                        else upload(Uri.fromFile(out), len, "video/mp4")
                    }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        finish("No se pudo reducir el video (${exportException.errorCodeName}).")
                    }
                }).build()
            transformer = t
            main.post { label.text = "Reduciendo el video…" }
            t.start(comp, out.absolutePath)
            val holder = ProgressHolder()
            main.post(object : Runnable {
                override fun run() {
                    val cur = transformer ?: return
                    if (cur !== t || cancelled) return
                    if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) { bar.progress = holder.progress; label.text = "Reduciendo el video… ${holder.progress} %" }
                    main.postDelayed(this, 300)
                }
            })
        }
    }
}
