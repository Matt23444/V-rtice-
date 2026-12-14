package com.example.screenrec

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import java.io.File
import kotlin.concurrent.thread

/** Editor sencillo: recorte, velocidad, audio, texto, imágenes, filtros y animaciones de entrada. */
class EditorActivity : Activity() {

    private val speeds = floatArrayOf(0.5f, 1f, 1.5f, 2f)
    private val audioNames = arrayOf("Original", "Sin sonido", "Mezclar con música", "Solo música")

    private var uri: Uri? = null
    private var music: Uri? = null
    private var duration = 0L
    private var frameW = 0
    private var frameH = 0
    private var hasAudio = true

    private var speed = 1
    private var audioMode = 0
    private var filter = 0
    private var anim = 0
    private val layers = ArrayList<Layer>()

    private var player: ExoPlayer? = null
    private var texture: TextureView? = null
    private lateinit var overlay: LayersView
    private lateinit var range: RangeBar
    private lateinit var times: TextView
    private lateinit var sizeBar: SeekBar

    private var transformer: Transformer? = null
    private var progressDialog: AlertDialog? = null
    private var output: File? = null

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (p.playWhenReady && duration > 0) {
                if (p.currentPosition >= endMs() || p.currentPosition < startMs() - 300) p.seekTo(startMs())
                range.head = p.currentPosition.toFloat() / duration
            }
            handler.postDelayed(this, 50)
        }
    }

    private fun startMs() = (range.from * duration).toLong()
    private fun endMs() = (range.to * duration).toLong()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent.data
        when {
            data != null -> open(data)
            savedInstanceState == null -> pick("video/*", PICK_VIDEO)
        }
    }

    private fun pick(type: String, code: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
        @Suppress("DEPRECATION")
        startActivityForResult(i, code)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val u = data?.data
        if (resultCode != RESULT_OK || u == null) {
            if (requestCode == PICK_VIDEO) finish()
            if (requestCode == PICK_MUSIC && music == null) audioMode = 0
            return
        }
        when (requestCode) {
            PICK_VIDEO -> open(u)
            PICK_MUSIC -> { music = u; applyPreview() }
            PICK_IMAGE -> addImage(u)
        }
    }

    private fun open(u: Uri) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(this, u)
            fun num(key: Int) = r.extractMetadata(key)?.toLongOrNull() ?: 0L
            duration = num(MediaMetadataRetriever.METADATA_KEY_DURATION)
            frameW = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            frameH = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            val rot = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            if (rot == 90L || rot == 270L) frameW = frameH.also { frameH = frameW }
            hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
        } catch (ex: Exception) {
            duration = 0
        } finally {
            r.release()
        }
        if (duration <= 0 || frameW <= 0 || frameH <= 0) {
            Toast.makeText(this, "No se pudo abrir este video", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        uri = u
        build()
        startPlayer()
    }

    private fun build() {
        val k = Ui.colors(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(k.bg)
            val p = Ui.dp(context, 12)
            setPadding(p, p, p, p)
        }

        // Vista previa con la proporción exacta del video, para que las capas caigan donde se ven.
        val box = object : FrameLayout(this) {
            override fun onMeasure(w: Int, h: Int) {
                val maxW = MeasureSpec.getSize(w)
                val maxH = MeasureSpec.getSize(h)
                var bw = maxW
                var bh = maxW * frameH / frameW
                if (bh > maxH) {
                    bh = maxH
                    bw = maxH * frameW / frameH
                }
                super.onMeasure(
                    MeasureSpec.makeMeasureSpec(bw, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(bh, MeasureSpec.EXACTLY)
                )
            }
        }
        val tv = TextureView(this)
        texture = tv
        overlay = LayersView(this, layers)
        box.addView(tv, FrameLayout.LayoutParams(-1, -1))
        box.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        val stage = FrameLayout(this)
        stage.addView(box, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        stage.setOnClickListener { togglePlay() }
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        times = Ui.body(this, "", 13f, dim = true).apply { gravity = Gravity.CENTER }
        root.addView(times)
        range = RangeBar(this).apply {
            onChange = { f ->
                player?.playWhenReady = false
                player?.seekTo((f * duration).toLong())
                head = f
                showTimes()
            }
        }
        root.addView(range)

        sizeBar = SeekBar(this).apply {
            max = 100
            visibility = View.GONE
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, fromUser: Boolean) {
                    val l = overlay.selected ?: return
                    if (!fromUser) return
                    l.size = if (l.image != null) 0.05f + v / 100f * 0.95f else 0.02f + v / 100f * 0.23f
                    overlay.invalidate()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        root.addView(sizeBar)

        fun row(vararg views: View) {
            val line = LinearLayout(this)
            for (v in views) line.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply {
                val m = Ui.dp(this@EditorActivity, 3)
                setMargins(m, m, m, m)
            })
            root.addView(line)
        }

        lateinit var speedBtn: android.widget.Button
        speedBtn = Ui.tonal(this, "Velocidad 1x") {
            speed = (speed + 1) % speeds.size
            speedBtn.text = "Velocidad ${speeds[speed].toString().removeSuffix(".0")}x"
            applyPreview()
            showTimes()
        }
        lateinit var audioBtn: android.widget.Button
        audioBtn = Ui.tonal(this, "Audio: ${audioNames[0]}") {
            choose("Audio", audioNames) { n ->
                audioMode = n
                audioBtn.text = "Audio: ${audioNames[n]}"
                if (n >= 2) {
                    Toast.makeText(this, "La música se escucha en el video exportado", Toast.LENGTH_SHORT).show()
                    pick("audio/*", PICK_MUSIC)
                }
                applyPreview()
            }
        }
        lateinit var filterBtn: android.widget.Button
        filterBtn = Ui.tonal(this, Filters.NAMES[0]) {
            choose("Filtro", Filters.NAMES) { n ->
                filter = n
                filterBtn.text = Filters.NAMES[n]
                applyPreview()
            }
        }
        lateinit var animBtn: android.widget.Button
        animBtn = Ui.tonal(this, LayerArt.ANIMATIONS[0]) {
            choose("Animación de entrada de las capas", LayerArt.ANIMATIONS) { n ->
                anim = n
                animBtn.text = LayerArt.ANIMATIONS[n]
            }
        }
        row(speedBtn, audioBtn)
        row(filterBtn, animBtn)
        row(
            Ui.tonal(this, "+ Texto") { askText() },
            Ui.tonal(this, "+ Imagen") { pick("image/*", PICK_IMAGE) },
            Ui.tonal(this, "Quitar capa") {
                overlay.selected?.let { layers.remove(it) }
                select(layers.lastOrNull())
            }
        )
        row(
            Ui.tonal(this, "Extraer audio") { export(audioOnly = true) },
            Ui.primary(this, "Exportar video") { export(audioOnly = false) }
        )
        overlay.setOnTouchListener { _, e ->
            if (layers.isEmpty()) {
                if (e.actionMasked == android.view.MotionEvent.ACTION_UP) togglePlay()
                true
            } else {
                overlay.onTouchEvent(e)
                if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) select(overlay.selected)
                true
            }
        }
        setContentView(root)
        showTimes()
    }

    private fun choose(title: String, names: Array<String>, done: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setItems(names) { _, n -> done(n) }.show()
    }

    private fun showTimes() {
        val out = ((endMs() - startMs()) / speeds[speed]).toLong()
        times.text = "${MediaRepo.time(startMs())} – ${MediaRepo.time(endMs())}  ·  resultado ${MediaRepo.time(out)}"
    }

    private fun togglePlay() {
        player?.let { it.playWhenReady = !it.playWhenReady }
    }

    private fun select(l: Layer?) {
        overlay.selected = l
        sizeBar.visibility = if (l == null) View.GONE else View.VISIBLE
        if (l != null) {
            val v = if (l.image != null) (l.size - 0.05f) / 0.95f else (l.size - 0.02f) / 0.23f
            sizeBar.progress = (v * 100).toInt()
        }
        overlay.invalidate()
    }

    private fun askText() {
        val input = EditText(this).apply { hint = "Escribe el texto" }
        val colors = intArrayOf(Color.WHITE, Color.BLACK, 0xFFFFD54F.toInt(), 0xFFFF5C5C.toInt(), 0xFF7AA2FF.toInt())
        val names = arrayOf("Blanco", "Negro", "Amarillo", "Rojo", "Azul")
        AlertDialog.Builder(this).setTitle("Texto").setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Elegir color") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) choose("Color", names) { n ->
                    val l = Layer(text, null, colors[n])
                    layers += l
                    select(l)
                }
            }.show()
    }

    private fun addImage(u: Uri) {
        thread {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val bmp = try {
                contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1080) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, opts) }
            } catch (ex: Exception) {
                null
            }
            runOnUiThread {
                if (bmp == null) {
                    Toast.makeText(this, "No se pudo abrir la imagen", Toast.LENGTH_SHORT).show()
                } else {
                    val l = Layer(null, bmp)
                    layers += l
                    select(l)
                }
            }
        }
    }

    private fun applyPreview() {
        player?.setPlaybackSpeed(speeds[speed])
        player?.volume = if (audioMode == 1 || audioMode == 3) 0f else 1f
        val paint = Filters.matrix(filter)?.let { m -> Paint().apply { colorFilter = ColorMatrixColorFilter(m) } }
        texture?.setLayerPaint(paint)
    }

    private fun startPlayer() {
        val u = uri ?: return
        val view = texture ?: return
        if (player != null) return
        player = ExoPlayer.Builder(this).build().also {
            it.setVideoTextureView(view)
            it.setMediaItem(MediaItem.fromUri(u))
            it.prepare()
            it.seekTo(startMs())
        }
        applyPreview()
        handler.post(tick)
    }

    // ------------------------------------------------------------ exportar

    private fun export(audioOnly: Boolean) {
        val u = uri ?: return
        if (audioOnly && !hasAudio) {
            Toast.makeText(this, "Este video no tiene audio", Toast.LENGTH_SHORT).show()
            return
        }
        if (!audioOnly && audioMode >= 2 && music == null) {
            Toast.makeText(this, "Elige primero la música", Toast.LENGTH_SHORT).show()
            pick("audio/*", PICK_MUSIC)
            return
        }
        player?.playWhenReady = false

        val item = MediaItem.Builder().setUri(u).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(startMs()).setEndPositionMs(endMs()).build()
        ).build()

        val audioFx = ArrayList<AudioProcessor>()
        val videoFx = ArrayList<Effect>()
        val s = speeds[speed]
        if (s != 1f) {
            audioFx += SonicAudioProcessor().apply { setSpeed(s) }
            if (!audioOnly) videoFx += SpeedChangeEffect(s)
        }
        if (!audioOnly) {
            Filters.gl(filter)?.let { m -> videoFx += RgbMatrix { _, _ -> m } }
            if (layers.isNotEmpty()) {
                val art = LayerArt.Export(layers.toList(), frameW, frameH, anim)
                videoFx += OverlayEffect(ImmutableList.of<TextureOverlay>(art))
            }
        }
        val main = EditedMediaItem.Builder(item)
            .setRemoveVideo(audioOnly)
            .setRemoveAudio(!audioOnly && (audioMode == 1 || audioMode == 3))
            .setEffects(Effects(audioFx, videoFx))
            .build()

        val sequences = arrayListOf(EditedMediaItemSequence(listOf(main)))
        val m = music
        val withMusic = !audioOnly && audioMode >= 2 && m != null
        if (withMusic) {
            val track = EditedMediaItem.Builder(MediaItem.fromUri(m!!)).setRemoveVideo(true).build()
            sequences += EditedMediaItemSequence(listOf(track), true)   // se repite hasta que acaba el video
        }
        val composition = Composition.Builder(sequences)
            .experimentalSetForceAudioTrack(withMusic && (audioMode == 3 || !hasAudio))
            .build()

        val file = File(cacheDir, if (audioOnly) "export.m4a" else "export.mp4")
        file.delete()
        output = file
        val t = Transformer.Builder(this)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) = save(file, audioOnly)
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    endExport()
                    file.delete()
                    AlertDialog.Builder(this@EditorActivity)
                        .setTitle("No se pudo exportar")
                        .setMessage(exportException.errorCodeName)
                        .setPositiveButton("Cerrar", null).show()
                }
            }).build()
        transformer = t
        showProgress()
        t.start(composition, file.absolutePath)
    }

    private fun showProgress() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            val p = Ui.dp(context, 24)
            setPadding(p, p, p, 0)
        }
        progressDialog = AlertDialog.Builder(this).setTitle("Exportando…").setView(bar).setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ ->
                transformer?.cancel()
                endExport()
                output?.delete()
            }.show()
        val holder = ProgressHolder()
        handler.post(object : Runnable {
            override fun run() {
                val t = transformer ?: return
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) bar.progress = holder.progress
                handler.postDelayed(this, 250)
            }
        })
    }

    private fun endExport() {
        transformer = null
        progressDialog?.dismiss()
        progressDialog = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun save(file: File, audio: Boolean) {
        transformer = null
        val app = applicationContext
        thread {
            val saved = MediaRepo.publish(app, file, audio)
            file.delete()
            runOnUiThread {
                endExport()
                val msg = when {
                    saved == null -> "No se pudo guardar el archivo"
                    audio -> "Audio guardado en Música/Vortice"
                    else -> "Video guardado en la galería"
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        startPlayer()
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        player?.release()
        player = null
        super.onStop()
    }

    override fun onDestroy() {
        transformer?.cancel()
        transformer = null
        progressDialog?.dismiss()
        super.onDestroy()
    }

    companion object {
        private const val PICK_VIDEO = 1
        private const val PICK_MUSIC = 2
        private const val PICK_IMAGE = 3
    }
}
