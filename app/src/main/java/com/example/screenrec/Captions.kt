package com.example.screenrec

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/** Subtítulos automáticos sin internet: reconocimiento de voz con Vosk y un modelo pequeño que se descarga una vez. */
object Captions {
    class Lang(val code: String, val name: String, val url: String, val mb: Int)
    class Word(val startMs: Long, val endMs: Long, val text: String)
    class Phrase(val startMs: Long, val endMs: Long, val text: String)
    class Failure(val msg: String) : Exception(msg)

    val LANGS = listOf(
        Lang("es", "Español", "https://alphacephei.com/vosk/models/vosk-model-small-es-0.42.zip", 39),
        Lang("en", "English", "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip", 40),
        Lang("pt", "Português", "https://alphacephei.com/vosk/models/vosk-model-small-pt-0.3.zip", 31),
        Lang("fr", "Français", "https://alphacephei.com/vosk/models/vosk-model-small-fr-0.22.zip", 41),
        Lang("de", "Deutsch", "https://alphacephei.com/vosk/models/vosk-model-small-de-0.15.zip", 45)
    )

    val STYLE_NAMES = listOf("Clásico", "Caja negra", "Amarillo", "Destacado")

    private val main = Handler(Looper.getMainLooper())
    private fun prefs(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    fun langIdx(c: Context) = prefs(c).getInt("cc_lang", 0).coerceIn(0, LANGS.lastIndex)
    fun setLang(c: Context, i: Int) = prefs(c).edit().putInt("cc_lang", i).apply()
    fun lang(c: Context) = LANGS[langIdx(c)]

    private fun dir(c: Context, l: Lang) = File(c.filesDir, "vosk/${l.code}")
    fun installed(c: Context, l: Lang) = File(dir(c, l), "am").isDirectory

    fun delete(c: Context, l: Lang) { dir(c, l).deleteRecursively() }

    // ------------------------------------------------------------ descarga del modelo

    /** Descarga y descomprime el modelo. Bloquea: llamar desde un hilo secundario. */
    private fun download(c: Context, l: Lang, progress: (Int) -> Unit, cancel: () -> Boolean) {
        val zip = File(c.cacheDir, "vosk_${l.code}.zip")
        val tmp = File(c.filesDir, "vosk/${l.code}.tmp")
        try {
            tmp.deleteRecursively()
            val conn = URL(l.url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            if (conn.responseCode != 200) throw Failure("No se pudo descargar el modelo (error ${conn.responseCode}).")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                zip.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var last = -1
                    while (true) {
                        if (cancel()) throw Failure("Descarga cancelada.")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) { val p = (done * 90 / total).toInt(); if (p != last) { last = p; progress(p) } }
                    }
                }
            }
            tmp.mkdirs()
            val root = tmp.canonicalPath + File.separator
            ZipInputStream(zip.inputStream().buffered()).use { zin ->
                while (true) {
                    val e = zin.nextEntry ?: break
                    // se quita la carpeta superior del zip
                    val rel = e.name.substringAfter('/', "")
                    if (rel.isEmpty()) continue
                    val f = File(tmp, rel)
                    if (!f.canonicalPath.startsWith(root)) throw Failure("Archivo del modelo no válido.")
                    if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zin.copyTo(it) } }
                }
            }
            if (!File(tmp, "am").isDirectory) throw Failure("El modelo descargado está incompleto.")
            dir(c, l).deleteRecursively()
            if (!tmp.renameTo(dir(c, l))) throw Failure("No se pudo guardar el modelo.")
            progress(100)
        } catch (e: Failure) {
            tmp.deleteRecursively(); throw e
        } catch (e: Exception) {
            tmp.deleteRecursively()
            throw Failure("No se pudo descargar el modelo. Revisa tu conexión a internet.")
        } finally {
            zip.delete()
        }
    }

    /** Pide confirmación, descarga el modelo con una barra de progreso y llama a `then` al terminar. */
    fun ensureModel(a: Activity, l: Lang, then: () -> Unit) {
        if (installed(a, l)) { then(); return }
        AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Descargar modelo de voz")
            .setMessage("Para escribir lo que se dice en ${l.name} hace falta un modelo de unos ${l.mb} MB. Se descarga una sola vez y después todo funciona sin internet. Conviene usar Wi-Fi.")
            .setNegativeButton("Ahora no", null)
            .setPositiveButton("Descargar") { _, _ -> runDownload(a, l, then) }.show()
    }

    private fun runDownload(a: Activity, l: Lang, then: () -> Unit) {
        var cancelled = false
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(a, 24), Ui.dp(a, 12), Ui.dp(a, 24), 0) }
        val label = TextView(a).apply { text = "Descargando…" }
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal)
        box.addView(label); box.addView(bar)
        val d = AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Modelo de voz").setView(box)
            .setCancelable(false).setNegativeButton("Cancelar") { _, _ -> cancelled = true }.show()
        val app = a.applicationContext
        thread {
            val err = try {
                download(app, l, { p -> main.post { bar.progress = p; label.text = if (p < 90) "Descargando… $p %" else "Preparando…" } }, { cancelled })
                null
            } catch (e: Failure) { e.msg }
            main.post {
                d.dismiss()
                if (a.isDestroyed) return@post
                if (err != null) { if (!cancelled) Toast.makeText(a, err, Toast.LENGTH_LONG).show() } else then()
            }
        }
    }

    // ------------------------------------------------------------ reconocimiento

    /**
     * Reconoce la voz de un tramo del archivo (en ms del archivo original). Bloquea: llamar desde un hilo secundario.
     * Devuelve las palabras con su tiempo dentro del archivo original.
     */
    fun transcribe(ctx: Context, uri: Uri, l: Lang, fromMs: Long, toMs: Long, progress: (Int) -> Unit, cancel: () -> Boolean): List<Word> {
        if (!installed(ctx, l)) throw Failure("Falta el modelo de voz.")
        val words = ArrayList<Word>()
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        var model: Model? = null
        var rec: Recognizer? = null
        try {
            ex.setDataSource(ctx, uri, null)
            var track = -1
            for (i in 0 until ex.trackCount) {
                if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; break }
            }
            if (track < 0) throw Failure("El video no tiene audio.")
            ex.selectTrack(track)
            ex.seekTo(fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val fmt = ex.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()

            model = try { Model(dir(ctx, l).absolutePath) } catch (e: Exception) { throw Failure("No se pudo cargar el modelo de voz. Bórralo en Ajustes y descárgalo de nuevo.") }
            rec = Recognizer(model, 16000f)
            rec.setWords(true)

            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var origin = -1L           // tiempo (ms del archivo) de la primera muestra enviada al reconocedor
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val chunk = ByteArray(8000)
            var fill = 0
            var phase = 1.0
            var prev = 0f
            var lastPct = -1

            fun collect(json: String) {
                val arr = JSONObject(json).optJSONArray("result") ?: return
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val s = origin + (o.getDouble("start") * 1000).toLong()
                    val e = origin + (o.getDouble("end") * 1000).toLong()
                    if (s >= fromMs - 50 && e <= toMs + 200) words += Word(s, e, o.getString("word"))
                }
            }
            fun feed(v: Float) {
                val s = v.toInt().coerceIn(-32768, 32767)
                chunk[fill++] = (s and 0xFF).toByte()
                chunk[fill++] = ((s shr 8) and 0xFF).toByte()
                if (fill == chunk.size) {
                    if (rec.acceptWaveForm(chunk, fill)) collect(rec.result)
                    fill = 0
                }
            }

            while (!outputDone) {
                if (cancel()) throw Failure("Cancelado.")
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0 || ex.sampleTime > toMs * 1000) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    oi >= 0 -> {
                        if (info.size > 0) {
                            if (origin < 0) origin = info.presentationTimeUs / 1000
                            val sb = codec.getOutputBuffer(oi)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                            val step = rate / 16000.0
                            while (sb.remaining() >= ch) {
                                var sum = 0
                                for (c in 0 until ch) sum += sb.get()
                                val cur = sum.toFloat() / ch
                                while (phase < 1.0) { feed(prev + (cur - prev) * phase.toFloat()); phase += step }
                                phase -= 1.0
                                prev = cur
                            }
                            val pct = ((info.presentationTimeUs / 1000 - fromMs) * 100 / max(1L, toMs - fromMs)).toInt().coerceIn(0, 99)
                            if (pct != lastPct) { lastPct = pct; progress(pct) }
                        }
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                }
            }
            if (fill > 0) rec.acceptWaveForm(chunk, fill)
            collect(rec.finalResult)
            progress(100)
        } catch (e: Failure) {
            throw e
        } catch (e: Exception) {
            throw Failure("No se pudo leer el audio de este video.")
        } finally {
            try { rec?.close() } catch (e: Exception) { }
            try { model?.close() } catch (e: Exception) { }
            try { codec?.stop() } catch (e: Exception) { }
            try { codec?.release() } catch (e: Exception) { }
            ex.release()
        }
        return words
    }

    /** Agrupa palabras en frases cortas de hasta dos líneas, con pausas naturales. */
    fun phrases(words: List<Word>, maxLine: Int = 22): List<Phrase> {
        val out = ArrayList<Phrase>()
        var cur = ArrayList<Word>()
        fun text(ws: List<Word>): String {
            val lines = ArrayList<String>()
            var line = ""
            for (w in ws) {
                if (line.isNotEmpty() && line.length + 1 + w.text.length > maxLine) { lines += line; line = w.text } else line = if (line.isEmpty()) w.text else line + " " + w.text
            }
            if (line.isNotEmpty()) lines += line
            return lines.joinToString("\n")
        }
        fun flush() {
            if (cur.isEmpty()) return
            out += Phrase(cur.first().startMs, cur.last().endMs, text(cur))
            cur = ArrayList()
        }
        for (w in words) {
            if (cur.isNotEmpty()) {
                val gap = w.startMs - cur.last().endMs
                val chars = cur.sumOf { it.text.length + 1 } + w.text.length
                if (gap > 650 || chars > maxLine * 2 - 2 || w.endMs - cur.first().startMs > 3200) flush()
            }
            cur += w
        }
        flush()
        // cada frase dura un poco más de lo que se dice, sin pisar a la siguiente
        return out.mapIndexed { i, p ->
            val limit = out.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE
            val end = min(max(p.endMs + 250, p.startMs + 700), limit)
            Phrase(p.startMs, max(end, p.startMs + 300), p.text)
        }
    }

    /** Aplica uno de los estilos de subtítulo a una capa. */
    fun style(l: Layer, preset: Int) {
        l.bold = true
        l.shadow = true
        l.outline = true
        l.font = 0
        when (preset) {
            1 -> { l.color = 0xFFFFFFFF.toInt(); l.bg = 0xCC000000.toInt(); l.outline = false; l.shadow = false }
            2 -> { l.color = 0xFFFFD54F.toInt(); l.bg = 0 }
            3 -> { l.color = 0xFFFFFFFF.toInt(); l.bg = 0xCC8B5CF6.toInt(); l.outline = false; l.shadow = false }
            else -> { l.color = 0xFFFFFFFF.toInt(); l.bg = 0 }
        }
    }
}
