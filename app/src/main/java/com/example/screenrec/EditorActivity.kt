package com.example.screenrec

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * Editor de video: varios fragmentos, recortes, velocidad, texto, stickers, imágenes, música,
 * narración, filtros, ajustes de color, formatos, fundidos, deshacer y borrador automático.
 */
class EditorActivity : Activity(), TimelineHost, StageHost, ThumbSource {

    private val k = EdTheme.k
    private val p = Project()
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var stage: EditorStage
    private lateinit var timeline: TimelineView
    private lateinit var timeLabel: TextView
    private lateinit var playBtn: TextView
    private lateinit var undoBtn: TextView
    private lateinit var redoBtn: TextView
    private lateinit var rail: LinearLayout
    private lateinit var panelScroll: ScrollView
    private lateinit var panelBox: LinearLayout
    private lateinit var hint: TextView

    private var player: ExoPlayer? = null
    private var timeMs = 0L
    private var panelName = ""
    private val undo = ArrayList<String>()
    private val redo = ArrayList<String>()

    // exportación
    private var transformer: Transformer? = null
    private var progressDialog: AlertDialog? = null
    private var exportFile: File? = null
    private var built: Built? = null
    private var expRes = 1
    private var expQuality = 1

    // narración
    private var recorder: MediaRecorder? = null
    private var recFile: File? = null
    private var recStart = 0L
    private var recBegan = 0L
    private var recLabel: TextView? = null

    // música en la vista previa
    private val mps = HashMap<Int, MediaPlayer>()
    private val mpReady = HashSet<Int>()

    // miniaturas
    private val thumbCache = object : LruCache<String, Bitmap>(14 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val thumbPending = HashSet<String>()
    private val retrievers = HashMap<String, MediaMetadataRetriever>()
    private val exec = Executors.newSingleThreadExecutor()

    private val draft get() = File(filesDir, "editor_draft.json")
    private fun mediaDir() = File(filesDir, "media").also { it.mkdirs() }

    // ------------------------------------------------------------ ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = k.bg
        window.navigationBarColor = k.surface
        buildUi()
        val data = intent.data
        when {
            savedInstanceState != null -> loadDraft()
            data != null -> addClips(listOf(data))
            intent.getBooleanExtra("pick", false) -> {
                if (draft.exists()) {
                    dlg().setTitle("Proyecto anterior")
                        .setMessage("Tienes una edición sin terminar. ¿Quieres continuarla?")
                        .setPositiveButton("Continuar") { _, _ -> loadDraft() }
                        .setNegativeButton("Empezar de nuevo") { _, _ -> draft.delete(); pickVideos() }
                        .setOnCancelListener { finish() }.show()
                } else pickVideos()
            }
            draft.exists() -> loadDraft()
            else -> pickVideos()
        }
    }

    override fun onStart() {
        super.onStart()
        if (player == null) {
            player = ExoPlayer.Builder(this).build().also { pl ->
                pl.setVideoTextureView(stage.texture)
                pl.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                pl.addListener(object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = applyClipProps()
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        playBtn.text = if (isPlaying) "❚❚" else "▶"
                        if (isPlaying) { handler.removeCallbacks(tick); handler.post(tick) } else stopTracks()
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_ENDED) {
                            timeMs = p.totalMs()
                            updateTime()
                            if (recorder != null) stopRecord()
                        }
                    }
                })
            }
            rebuildPlaylist()
        }
    }

    override fun onStop() {
        if (recorder != null) stopRecord()
        saveDraftNow()
        handler.removeCallbacks(tick)
        player?.release()
        player = null
        for (m in mps.values) try { m.release() } catch (e: Exception) { }
        mps.clear(); mpReady.clear()
        super.onStop()
    }

    override fun onDestroy() {
        transformer?.cancel()
        transformer = null
        progressDialog?.dismiss()
        exec.execute { for (r in retrievers.values) try { r.release() } catch (e: Exception) { } ; retrievers.clear() }
        exec.shutdown()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            panelName.isNotEmpty() -> closePanel()
            timeline.selKind != TimelineView.SEL_NONE -> setSelection(TimelineView.SEL_NONE, -1)
            else -> { saveDraftNow(); if (p.clips.isNotEmpty()) Toast.makeText(this, "Edición guardada como borrador", Toast.LENGTH_SHORT).show(); finish() }
        }
    }

    private fun dlg() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    // ------------------------------------------------------------ interfaz

    private fun iconBtn(glyph: String, size: Int = 40, onClick: () -> Unit) = TextView(this).apply {
        text = glyph
        gravity = Gravity.CENTER
        setTextColor(k.text)
        textSize = 19f
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(EdUi.dp(context, size), EdUi.dp(context, 40))
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(k.bg) }

        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(EdUi.dp(context, 6), EdUi.dp(context, 4), EdUi.dp(context, 10), EdUi.dp(context, 4))
        }
        top.addView(iconBtn("✕") { onBackPressed() })
        undoBtn = iconBtn("↶") { doUndo() }
        redoBtn = iconBtn("↷") { doRedo() }
        top.addView(undoBtn); top.addView(redoBtn)
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(EdUi.pill(this, "Exportar", true) { exportSheet() })
        root.addView(top)

        stage = EditorStage(this, p).apply { host = this@EditorActivity; setPadding(EdUi.dp(context, 8), 0, EdUi.dp(context, 8), 0) }
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        val controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(EdUi.dp(context, 14), EdUi.dp(context, 2), EdUi.dp(context, 8), EdUi.dp(context, 2))
        }
        timeLabel = EdUi.text(this, "0:00.0 / 0:00.0", 12.5f, k.dim)
        controls.addView(timeLabel, LinearLayout.LayoutParams(0, -2, 1f))
        playBtn = TextView(this).apply {
            text = "▶"
            gravity = Gravity.CENTER
            setTextColor(k.onAccent)
            textSize = 17f
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(k.accent) }
            setOnClickListener { togglePlay() }
        }
        controls.addView(playBtn, LinearLayout.LayoutParams(EdUi.dp(this, 46), EdUi.dp(this, 46)))
        val zoom = LinearLayout(this).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        zoom.addView(iconBtn("−", 36) { timeline.zoom(0.7f) })
        zoom.addView(iconBtn("+", 36) { timeline.zoom(1.4f) })
        zoom.addView(iconBtn("⤢", 36) { timeline.fitAll() })
        controls.addView(zoom, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(controls)

        timeline = TimelineView(this, p, this).apply { host = this@EditorActivity }
        val tlScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            setBackgroundColor(k.surface)
            addView(timeline, FrameLayout.LayoutParams(-1, -2))
        }
        root.addView(tlScroll, LinearLayout.LayoutParams(-1, EdUi.dp(this, 178)))

        hint = EdUi.text(this, "", 12f, k.dim).apply {
            gravity = Gravity.CENTER
            setPadding(EdUi.dp(context, 12), EdUi.dp(context, 4), EdUi.dp(context, 12), EdUi.dp(context, 2))
            setBackgroundColor(k.surface)
        }
        root.addView(hint)

        panelBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(EdUi.dp(context, 14), EdUi.dp(context, 6), EdUi.dp(context, 14), EdUi.dp(context, 10))
        }
        panelScroll = object : ScrollView(this) {
            override fun onMeasure(w: Int, h: Int) =
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(EdUi.dp(context, 215), MeasureSpec.AT_MOST))
        }.apply {
            visibility = View.GONE
            isVerticalScrollBarEnabled = false
            background = EdUi.round(k.surface, EdUi.dp(context, 18).toFloat()).also { it.cornerRadii = floatArrayOf(36f, 36f, 36f, 36f, 0f, 0f, 0f, 0f) }
            addView(panelBox)
        }
        root.addView(panelScroll, LinearLayout.LayoutParams(-1, -2))

        rail = LinearLayout(this).apply { setPadding(EdUi.dp(context, 6), 0, EdUi.dp(context, 6), EdUi.dp(context, 2)) }
        val railScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(k.surface)
            addView(rail)
        }
        root.addView(railScroll, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        rebuildRail()
        updateUndoButtons()
        updateHint()
    }

    private fun updateHint() {
        hint.text = when {
            p.clips.isEmpty() -> "Toca + en la pista o «Video» para empezar"
            timeline.selKind == TimelineView.SEL_NONE -> "Toca un elemento para editarlo · mantén un fragmento para reordenarlo"
            else -> "Arrastra los bordes blancos para recortar"
        }
    }

    // ------------------------------------------------------------ selección y barra de herramientas

    private fun setSelection(kind: Int, id: Int) {
        timeline.selKind = kind
        timeline.selId = id
        stage.selectedLayer = if (kind == TimelineView.SEL_LAYER) id else -1
        if (kind == TimelineView.SEL_LAYER) {
            val l = p.layers.firstOrNull { it.id == id }
            if (l != null && timeMs !in l.startMs..l.endMs) { timeMs = l.startMs; seekPlayer(); updateTime() }
        }
        closePanel()
        rebuildRail()
        updateHint()
        timeline.invalidate()
    }

    override fun onSelect(kind: Int, id: Int) = setSelection(kind, id)

    private fun curClip(): Clip? = p.clips.firstOrNull { it.id == timeline.selId && timeline.selKind == TimelineView.SEL_CLIP }
    private fun curLayer(): Layer? = p.layers.firstOrNull { it.id == timeline.selId && timeline.selKind == TimelineView.SEL_LAYER }
    private fun curTrack(): Track? = p.tracks.firstOrNull { it.id == timeline.selId && timeline.selKind == TimelineView.SEL_TRACK }

    private fun rebuildRail() {
        rail.removeAllViews()
        fun t(g: String, l: String, active: Boolean = false, danger: Boolean = false, f: () -> Unit) =
            rail.addView(EdUi.tool(this, g, l, active, danger, f))
        when (timeline.selKind) {
            TimelineView.SEL_CLIP -> {
                val c = curClip() ?: return
                t("✓", "Listo") { setSelection(TimelineView.SEL_NONE, -1) }
                t("✂", "Dividir") { splitClip() }
                t("⏱", "Velocidad", panelName == "speed") { panelSpeed() }
                t("🔊", "Volumen", panelName == "vol") { panelVolume() }
                t("⟳", "Girar") { change(true) { c.rot = (c.rot + 1) % 4 } }
                t("⇋", "Espejo") { change(true) { c.flipH = !c.flipH } }
                t("⇵", "Invertir") { change(true) { c.flipV = !c.flipV } }
                t("◑", "Transición", panelName == "trans") { panelTrans() }
                t("🎙", "Voz", panelName == "voice") { panelVoice() }
                t("⧉", "Duplicar") { change(true) { p.clips.add(p.clips.indexOf(c) + 1, c.copy(p.newId())) } }
                t("📷", "Fotograma") { saveFrame(c) }
                t("🗑", "Eliminar", danger = true) { deleteClip(c) }
            }
            TimelineView.SEL_LAYER -> {
                val l = curLayer() ?: return
                t("✓", "Listo") { setSelection(TimelineView.SEL_NONE, -1) }
                if (l.kind != Layer.KIND_IMAGE) t("✎", "Texto") { askText(l) }
                if (l.kind == Layer.KIND_TEXT) t("Aa", "Estilo", panelName == "style") { panelStyle() }
                t("⤢", "Tamaño", panelName == "size") { panelLayerSize() }
                t("✦", "Animación", panelName == "anim") { panelAnim() }
                t("◆", "Fotogramas", panelName == "kf") { panelKeyframes() }
                t("⇥", "Al cursor") { change { val len = l.endMs - l.startMs; l.startMs = timeMs; l.endMs = timeMs + len } }
                t("✂", "Dividir") { splitLayer(l) }
                t("⧉", "Duplicar") { change { val n = l.copy(p.newId()); p.layers += n; setSelection(TimelineView.SEL_LAYER, n.id) } }
                t("🗑", "Eliminar", danger = true) { change { p.layers.remove(l); setSelection(TimelineView.SEL_NONE, -1) } }
            }
            TimelineView.SEL_TRACK -> {
                val a = curTrack() ?: return
                t("✓", "Listo") { setSelection(TimelineView.SEL_NONE, -1) }
                t("🔊", "Volumen", panelName == "tvol") { panelTrackVolume() }
                t("✂", "Dividir") { splitTrack(a) }
                t("⇥", "Al cursor") { change { a.startMs = timeMs } }
                t("⧉", "Duplicar") { change { val n = a.copy(p.newId()); n.startMs = a.startMs + a.lenMs(); p.tracks += n } }
                t("🗑", "Eliminar", danger = true) { change { p.tracks.remove(a); setSelection(TimelineView.SEL_NONE, -1) } }
            }
            else -> {
                t("＋", "Video") { pickVideos() }
                t("🖼", "Foto") { pick("image/*", PICK_PHOTO, false) }
                t("✂", "Dividir") { splitClip() }
                t("T", "Texto") { askText(null) }
                t("☺", "Sticker", panelName == "stickers") { panelStickers() }
                t("▣", "Imagen") { pick("image/*", PICK_IMAGE, false) }
                t("♪", "Música") { pick("audio/*", PICK_AUDIO, false) }
                t("🎙", "Narrar", panelName == "rec") { panelRecord() }
                t("◐", "Filtros", panelName == "filters") { panelFilters() }
                t("☼", "Ajustes", panelName == "adjust") { panelAdjust() }
                t("▭", "Formato", panelName == "format") { panelFormat() }
                t("CC", "Subtítulos", panelName == "captions") { panelCaptions() }
            }
        }
    }

    private fun showPanel(name: String, vararg views: View) {
        panelName = name
        panelBox.removeAllViews()
        for (v in views) panelBox.addView(v, LinearLayout.LayoutParams(-1, -2))
        panelScroll.visibility = View.VISIBLE
        panelScroll.scrollTo(0, 0)
        rebuildRail()
    }

    private fun closePanel() {
        if (panelName == "rec" && recorder != null) stopRecord(discard = true)
        panelName = ""
        panelScroll.visibility = View.GONE
        panelBox.removeAllViews()
        if (::rail.isInitialized) rebuildRail()
    }

    private fun title(t: String, extra: View? = null): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(EdUi.text(this, t, 15f, k.text, true), LinearLayout.LayoutParams(0, -2, 1f))
        if (extra != null) row.addView(extra)
        row.addView(EdUi.pill(this, "Cerrar", false) { closePanel() }.apply { setPadding(EdUi.dp(context, 12), EdUi.dp(context, 5), EdUi.dp(context, 12), EdUi.dp(context, 5)) })
        row.setPadding(0, 0, 0, EdUi.dp(this, 4))
        return row
    }

    // ------------------------------------------------------------ cambios, deshacer y borrador

    private fun pushUndo() {
        val s = p.toJson()
        if (undo.lastOrNull() != s) { undo += s; if (undo.size > 80) undo.removeAt(0) }
        redo.clear()
        updateUndoButtons()
    }

    private fun updateUndoButtons() {
        if (!::undoBtn.isInitialized) return
        undoBtn.alpha = if (undo.isEmpty()) 0.3f else 1f
        redoBtn.alpha = if (redo.isEmpty()) 0.3f else 1f
    }

    private fun doUndo() {
        if (undo.isEmpty()) return
        player?.pause()
        redo += p.toJson()
        p.load(undo.removeAt(undo.lastIndex))
        afterStructure()
    }

    private fun doRedo() {
        if (redo.isEmpty()) return
        player?.pause()
        undo += p.toJson()
        p.load(redo.removeAt(redo.lastIndex))
        afterStructure()
    }

    /** Aplica un cambio con deshacer. `structural` = cambia la duración u orden de los fragmentos. */
    private fun change(structural: Boolean = false, block: () -> Unit) {
        pushUndo()
        block()
        if (structural) afterStructure() else liveApply()
        rebuildRail()
    }

    private fun liveApply() {
        stage.applyFilter()
        stage.relayout()
        applyClipProps()
        stage.redraw()
        timeline.refresh()
        updateTime()
        scheduleSave()
    }

    private fun afterStructure() {
        timeMs = timeMs.coerceIn(0L, p.totalMs())
        val ok = when (timeline.selKind) {
            TimelineView.SEL_CLIP -> curClip() != null
            TimelineView.SEL_LAYER -> curLayer() != null
            TimelineView.SEL_TRACK -> curTrack() != null
            else -> true
        }
        if (!ok) { timeline.selKind = TimelineView.SEL_NONE; timeline.selId = -1; stage.selectedLayer = -1; closePanel() }
        stage.relayout()
        stage.applyFilter()
        rebuildPlaylist()
        timeline.refresh()
        timeline.setTime(timeMs)
        updateTime()
        rebuildRail()
        updateUndoButtons()
        updateHint()
        scheduleSave()
        preloadImages()
    }

    private val saver = Runnable { saveDraftNow() }
    private fun scheduleSave() { handler.removeCallbacks(saver); handler.postDelayed(saver, 1200) }

    private fun saveDraftNow() {
        handler.removeCallbacks(saver)
        try {
            if (p.clips.isEmpty()) draft.delete() else draft.writeText(p.toJson())
        } catch (e: Exception) { }
    }

    private fun accessible(uri: String) = try {
        contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.close(); true
    } catch (e: Exception) { false }

    private fun loadDraft() {
        thread {
            val ok = try { p.load(draft.readText()); true } catch (e: Exception) { false }
            var dropped = 0
            if (ok) {
                val before = p.clips.size
                p.clips.removeAll { !accessible(it.uri) }
                p.tracks.removeAll { !accessible(it.uri) }
                p.layers.removeAll { it.kind == Layer.KIND_IMAGE && !accessible(it.uri) }
                dropped = before - p.clips.size
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (!ok || p.clips.isEmpty()) {
                    if (dropped > 0) Toast.makeText(this, "Los archivos de la edición anterior ya no están disponibles", Toast.LENGTH_LONG).show()
                    pickVideos()
                } else {
                    if (dropped > 0) Toast.makeText(this, "Algunos videos ya no están disponibles y se quitaron", Toast.LENGTH_LONG).show()
                    afterStructure()
                    timeline.fitAll()
                }
            }
        }
    }

    private fun preloadImages() {
        val missing = p.layers.filter { it.kind == Layer.KIND_IMAGE && Imgs.peek(it.uri) == null }
        if (missing.isEmpty()) return
        thread {
            for (l in missing) Imgs.load(applicationContext, l.uri)
            runOnUiThread { if (!isDestroyed) stage.redraw() }
        }
    }

    // ------------------------------------------------------------ reproducción

    private fun togglePlay() {
        val pl = player ?: return
        if (p.clips.isEmpty()) return
        if (pl.isPlaying) { pl.pause(); return }
        if (timeMs >= p.totalMs() - 50) { timeMs = 0; seekPlayer() }
        pl.play()
    }

    private val tick = object : Runnable {
        override fun run() {
            val pl = player ?: return
            if (!pl.isPlaying) return
            val i = pl.currentMediaItemIndex
            val c = p.clips.getOrNull(i)
            if (c != null) {
                timeMs = p.clipStart(i) + (pl.currentPosition / c.speed).toLong()
                updateTime()
                tracksTick()
            }
            if (recorder != null) recLabel?.text = "Grabando…  " + Fmt.time(System.currentTimeMillis() - recBegan)
            handler.postDelayed(this, 33)
        }
    }

    private fun updateTime() {
        timeline.setTime(timeMs)
        stage.setTime(timeMs)
        timeLabel.text = "${Fmt.time(timeMs)} / ${Fmt.time(p.totalMs())}"
    }

    private fun rebuildPlaylist() {
        val pl = player ?: return
        if (p.clips.isEmpty()) { pl.clearMediaItems(); stage.applyClip(null, 0); return }
        val items = p.clips.map {
            MediaItem.Builder().setUri(Uri.parse(it.uri)).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(it.inMs).setEndPositionMs(it.outMs).build()
            ).build()
        }
        val (i, local) = p.locate(timeMs.coerceAtMost(p.totalMs()))
        pl.setMediaItems(items, i, (local * p.clips[i].speed).toLong())
        pl.prepare()
        applyClipProps(i)
    }

    private fun applyClipProps(index: Int = player?.currentMediaItemIndex ?: 0) {
        val pl = player ?: return
        val c = p.clips.getOrNull(index)
        if (c == null) { stage.applyClip(null, 0); return }
        pl.setPlaybackSpeed(c.speed)
        pl.volume = if (recorder != null) 0f else c.volume.coerceAtMost(1f)
        stage.applyClip(c, index)
    }

    private fun seekPlayer() {
        val pl = player ?: return
        if (p.clips.isEmpty()) return
        val (i, local) = p.locate(timeMs)
        pl.seekTo(i, (local * p.clips[i].speed).toLong())
        applyClipProps(i)
    }

    override fun onTouchStart() { player?.pause() }

    override fun onScrub(tMs: Long) {
        timeMs = tMs
        seekPlayer()
        stage.setTime(timeMs)
        timeLabel.text = "${Fmt.time(timeMs)} / ${Fmt.time(p.totalMs())}"
    }

    override fun onEditStart() = pushUndo()

    override fun onEdited(structural: Boolean) {
        if (structural) { afterStructure() } else { stage.redraw(); updateTime(); scheduleSave() }
        updateUndoButtons()
    }

    override fun onAdd() = pickVideos()

    // ---- música y narración durante la vista previa

    private fun tracksTick() {
        val ids = p.tracks.map { it.id }.toSet()
        for (id in mps.keys.toList()) if (id !in ids) { try { mps.remove(id)?.release() } catch (e: Exception) { }; mpReady -= id }
        for (t in p.tracks) {
            val mp = mps[t.id] ?: try {
                MediaPlayer().apply {
                    setDataSource(this@EditorActivity, Uri.parse(t.uri))
                    setOnPreparedListener { mpReady += t.id }
                    prepareAsync()
                }.also { mps[t.id] = it }
            } catch (e: Exception) { continue }
            if (t.id !in mpReady) continue
            val local = timeMs - t.startMs
            try {
                if (local in 0 until t.lenMs()) {
                    var g = t.volume
                    if (t.fadeInMs > 0 && local < t.fadeInMs) g *= local.toFloat() / t.fadeInMs
                    val left = t.lenMs() - local
                    if (t.fadeOutMs > 0 && left < t.fadeOutMs) g *= left.toFloat() / t.fadeOutMs
                    g = g.coerceIn(0f, 1f)
                    mp.setVolume(g, g)
                    if (!mp.isPlaying) { mp.seekTo((t.inMs + local).toInt()); mp.start() }
                } else if (mp.isPlaying) mp.pause()
            } catch (e: Exception) { }
        }
    }

    private fun stopTracks() {
        for (m in mps.values) try { if (m.isPlaying) m.pause() } catch (e: Exception) { }
    }

    // ------------------------------------------------------------ miniaturas

    override fun get(clip: Clip, srcMs: Long): Bitmap? {
        val q = srcMs / 500 * 500
        val key = "${clip.uri}@$q"
        thumbCache.get(key)?.let { return it }
        synchronized(thumbPending) { if (!thumbPending.add(key)) return null }
        if (exec.isShutdown) return null
        exec.execute {
            val b = try {
                val r = retrievers.getOrPut(clip.uri) { MediaMetadataRetriever().also { it.setDataSource(this, Uri.parse(clip.uri)) } }
                r.getFrameAtTime(q * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let {
                    val w = 160
                    Bitmap.createScaledBitmap(it, w, max(1, w * it.height / it.width), true)
                }
            } catch (e: Exception) { null }
            if (b != null) thumbCache.put(key, b)
            synchronized(thumbPending) { thumbPending.remove(key) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                timeline.invalidate()
                if (panelName == "filters") panelFilters()
            }
        }
        return null
    }

    // ------------------------------------------------------------ elegir archivos

    private fun pick(type: String, code: Int, multiple: Boolean) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
        @Suppress("DEPRECATION")
        startActivityForResult(i, code)
    }

    private fun pickVideos() = pick("video/*", PICK_VIDEOS, true)

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uris = ArrayList<Uri>()
        data?.clipData?.let { cd -> for (n in 0 until cd.itemCount) uris += cd.getItemAt(n).uri }
        if (uris.isEmpty()) data?.data?.let { uris += it }
        if (resultCode != RESULT_OK || uris.isEmpty()) {
            if (requestCode == PICK_VIDEOS && p.clips.isEmpty()) finish()
            return
        }
        for (u in uris) try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { }
        when (requestCode) {
            PICK_VIDEOS -> addClips(uris)
            PICK_PHOTO -> addPhoto(uris[0])
            PICK_IMAGE -> addImageLayer(uris[0])
            PICK_AUDIO -> addMusic(uris[0])
        }
    }

    private fun probe(u: Uri): Clip? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(this, u)
            fun num(key: Int) = r.extractMetadata(key)?.toLongOrNull() ?: 0L
            val dur = num(MediaMetadataRetriever.METADATA_KEY_DURATION)
            var w = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            var h = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            val rot = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            if (rot == 90L || rot == 270L) { val t = w; w = h; h = t }
            val audio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
            if (dur <= 0 || w <= 0 || h <= 0) null else Clip(p.newId(), u.toString(), dur, w, h, audio)
        } catch (e: Exception) { null } finally { r.release() }
    }

    private fun addClips(uris: List<Uri>) {
        thread {
            val found = uris.mapNotNull { probe(it) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (found.size < uris.size) Toast.makeText(this, "No se pudo abrir ${uris.size - found.size} video(s)", Toast.LENGTH_LONG).show()
                if (found.isEmpty()) { if (p.clips.isEmpty()) finish(); return@runOnUiThread }
                insertClips(found)
            }
        }
    }

    private fun insertClips(found: List<Clip>) {
        val first = p.clips.isEmpty()
        pushUndo()
        val total = p.totalMs()
        val at = if (first || timeMs <= 0 || timeMs >= total) p.clips.size else p.locate(timeMs).first + 1
        p.clips.addAll(at, found)
        afterStructure()
        if (first) timeline.fitAll()
    }

    private fun addPhoto(u: Uri) {
        Toast.makeText(this, "Preparando la foto…", Toast.LENGTH_SHORT).show()
        val out = File(mediaDir(), "photo_${System.currentTimeMillis()}.mp4")
        val app = applicationContext
        EditorExport.photoClip(app, u, out, 5000) { ok ->
            if (isDestroyed) return@photoClip
            val c = if (ok) probe(Uri.fromFile(out)) else null
            if (c == null) { Toast.makeText(this, "No se pudo usar la foto", Toast.LENGTH_LONG).show(); return@photoClip }
            c.hasAudio = false
            c.outMs = min(c.srcMs, 3000L)
            insertClips(listOf(c))
        }
    }

    private fun placeLayer(l: Layer) {
        val total = max(p.totalMs(), 1000L)
        l.startMs = min(timeMs, max(0L, total - 1000))
        l.endMs = min(l.startMs + 3000, total).coerceAtLeast(l.startMs + 500)
        pushUndo()
        p.layers += l
        afterStructure()
        setSelection(TimelineView.SEL_LAYER, l.id)
    }

    private fun addImageLayer(u: Uri) {
        thread {
            val bmp = Imgs.load(applicationContext, u.toString())
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (bmp == null) Toast.makeText(this, "No se pudo abrir la imagen", Toast.LENGTH_SHORT).show()
                else placeLayer(Layer(p.newId(), Layer.KIND_IMAGE).also { it.uri = u.toString(); it.animIn = 1; it.animOut = 1 })
            }
        }
    }

    private fun displayName(u: Uri): String = try {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) { null } ?: "Audio"

    private fun duration(u: Uri): Long {
        val r = MediaMetadataRetriever()
        return try { r.setDataSource(this, u); r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L } catch (e: Exception) { 0L } finally { r.release() }
    }

    private fun addMusic(u: Uri) {
        thread {
            val d = duration(u)
            val name = displayName(u).substringBeforeLast('.')
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (d <= 0) { Toast.makeText(this, "No se pudo abrir el audio", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                val t = Track(p.newId(), u.toString(), name, d, false)
                t.startMs = timeMs
                pushUndo()
                p.tracks += t
                afterStructure()
                setSelection(TimelineView.SEL_TRACK, t.id)
            }
        }
    }

    // ------------------------------------------------------------ operaciones de edición

    private fun splitClip() {
        if (p.clips.isEmpty()) return
        val (i, local) = p.locate(timeMs)
        val c = p.clips[i]
        if (local < Clip.MIN_MS || c.lenMs() - local < Clip.MIN_MS) {
            Toast.makeText(this, "Coloca la marca dentro del fragmento para dividirlo", Toast.LENGTH_SHORT).show()
            return
        }
        pushUndo()
        val cut = p.sourceMs(i, local)
        val second = c.copy(p.newId())
        second.inMs = cut
        c.outMs = cut
        c.trans = 0
        p.clips.add(i + 1, second)
        afterStructure()
    }

    private fun deleteClip(c: Clip) {
        if (p.clips.size == 1) {
            dlg().setTitle("Eliminar el único fragmento").setMessage("El proyecto quedará vacío.")
                .setPositiveButton("Eliminar") { _, _ -> change(true) { p.clips.remove(c) } }
                .setNegativeButton("Cancelar", null).show()
        } else change(true) { p.clips.remove(c) }
    }

    private fun splitLayer(l: Layer) {
        if (timeMs <= l.startMs + 200 || timeMs >= l.endMs - 200) {
            Toast.makeText(this, "Coloca la marca dentro de la capa", Toast.LENGTH_SHORT).show(); return
        }
        change {
            val n = l.copy(p.newId())
            n.x = l.x; n.y = l.y
            n.startMs = timeMs; n.endMs = l.endMs
            l.endMs = timeMs
            p.layers += n
        }
    }

    private fun splitTrack(a: Track) {
        val local = timeMs - a.startMs
        if (local < 200 || local > a.lenMs() - 200) {
            Toast.makeText(this, "Coloca la marca dentro del audio", Toast.LENGTH_SHORT).show(); return
        }
        change {
            val n = a.copy(p.newId())
            n.startMs = timeMs
            n.inMs = a.inMs + local
            n.fadeInMs = 0
            a.outMs = a.inMs + local
            a.fadeOutMs = 0
            p.tracks += n
        }
    }

    private fun saveFrame(c: Clip) {
        val (i, local) = p.locate(timeMs)
        val clip = p.clips[i]
        val src = p.sourceMs(i, local)
        thread {
            val ok = EditorExport.saveFrame(applicationContext, clip, src, p)
            runOnUiThread { Toast.makeText(this, if (ok) "Fotograma guardado en Imágenes/Vortice" else "No se pudo guardar el fotograma", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun askText(existing: Layer?) {
        val input = EditText(this).apply {
            hint = "Escribe el texto"
            setText(existing?.text ?: "")
            setTextColor(Color.WHITE)
            setHintTextColor(k.dim)
            minLines = 2
            gravity = Gravity.TOP
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(EdUi.dp(context, 20), EdUi.dp(context, 10), EdUi.dp(context, 20), EdUi.dp(context, 10))
        }
        dlg().setTitle(if (existing == null) "Añadir texto" else "Editar texto").setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Aceptar") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isEmpty()) return@setPositiveButton
                if (existing != null) change { existing.text = t }
                else placeLayer(Layer(p.newId(), Layer.KIND_TEXT).also { it.text = t; it.animIn = 2; it.animOut = 1 })
            }.show()
    }

    // ------------------------------------------------------------ paneles de herramientas

    private fun fmtSpeed(s: Float) = (if (s == s.toInt().toFloat()) s.toInt().toString() else s.toString()) + "x"

    private fun panelSpeed() {
        val c = curClip() ?: return
        val values = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)
        val sel = values.indexOfFirst { it == c.speed }
        showPanel(
            "speed", title("Velocidad"),
            EdUi.chips(this, values.map { fmtSpeed(it) }, sel) { n -> change(true) { c.speed = values[n] }; panelSpeed() },
            EdUi.text(this, "Duración del fragmento: ${Fmt.time(c.lenMs())}", 12f, k.dim)
        )
    }

    private fun panelVolume() {
        val c = curClip() ?: return
        if (!c.hasAudio) {
            showPanel("vol", title("Volumen"), EdUi.text(this, "Este fragmento no tiene audio.", 13f, k.dim)); return
        }
        showPanel(
            "vol", title("Volumen del fragmento"),
            EdUi.slider(this, "Volumen", 0, 200, (c.volume * 100).toInt(), { "$it %" },
                onStart = { pushUndo() }, onChange = { c.volume = it / 100f; applyClipProps(); timeline.invalidate(); scheduleSave() }),
            EdUi.toggle(this, "Silenciar", c.volume == 0f) { on -> change { c.volume = if (on) 0f else 1f }; panelVolume() }
        )
    }

    private fun panelTrans() {
        val c = curClip() ?: return
        val last = p.clips.last() === c
        showPanel(
            "trans", title("Transición al siguiente fragmento"),
            EdUi.chips(this, listOf("Ninguna", "Fundido a negro", "Fundido a blanco"), c.trans) { n -> change(true) { c.trans = n }; panelTrans() },
            EdUi.text(this, if (last) "Es el último fragmento: no tiene siguiente." else "La imagen y el sonido se desvanecen entre los dos fragmentos.", 12f, k.dim)
        )
    }

    private fun panelStickers() {
        val emojis = "😀😂😍😎🤩😭😡🥳😴🤔👍👏🙌🔥💯✨⭐❤💔🎉🎬🎵🎮💥💡⚡🌈☀🌙🍀🌸🐶🐱🦄👑💎🚀👀💬❗❓➡⬅⬆⬇✅❌".toList()
            .let { chars ->
                val out = ArrayList<String>()
                var i = 0
                while (i < chars.size) {
                    val ch = chars[i]
                    if (Character.isHighSurrogate(ch) && i + 1 < chars.size) { out += "$ch${chars[i + 1]}"; i += 2 } else { out += ch.toString(); i++ }
                }
                out
            }
        val rows = 4
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val per = (emojis.size + rows - 1) / rows
        for (r in 0 until rows) {
            val line = LinearLayout(this)
            for (n in r * per until min(emojis.size, (r + 1) * per)) {
                line.addView(TextView(this).apply {
                    text = emojis[n]
                    textSize = 28f
                    gravity = Gravity.CENTER
                    setOnClickListener { addSticker(emojis[n]) }
                }, LinearLayout.LayoutParams(EdUi.dp(this, 50), EdUi.dp(this, 48)))
            }
            grid.addView(line)
        }
        showPanel("stickers", title("Stickers"), HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(grid) })
    }

    private fun addSticker(e: String) {
        placeLayer(Layer(p.newId(), Layer.KIND_STICKER).also { it.text = e; it.bold = false; it.shadow = false; it.animIn = 3; it.animOut = 1 })
    }

    private val textColors = intArrayOf(
        0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFFFD54F.toInt(), 0xFFFF5C5C.toInt(), 0xFFFF8A3D.toInt(),
        0xFF7CE08A.toInt(), 0xFF38BDF8.toInt(), 0xFF8B5CF6.toInt(), 0xFFF472B6.toInt(), 0xFF9AA0A6.toInt()
    )
    private val bgColors = intArrayOf(
        0xCC000000.toInt(), 0xCCFFFFFF.toInt(), 0xCCFFD54F.toInt(), 0xCCFF5C5C.toInt(), 0xCC38BDF8.toInt(), 0xCC8B5CF6.toInt(), 0xCCF472B6.toInt()
    )

    private fun panelStyle() {
        val l = curLayer() ?: return
        showPanel(
            "style", title("Estilo del texto"),
            EdUi.section(this, "Color"),
            EdUi.swatches(this, textColors, l.color, false) { col -> change { l.color = col }; panelStyle() },
            EdUi.section(this, "Fondo"),
            EdUi.swatches(this, bgColors, l.bg, true) { col -> change { l.bg = col }; panelStyle() },
            EdUi.section(this, "Fuente"),
            EdUi.chips(this, OverlayArt.FONTS.toList(), l.font) { n -> change { l.font = n }; panelStyle() },
            EdUi.toggle(this, "Negrita", l.bold) { on -> change { l.bold = on } },
            EdUi.toggle(this, "Sombra", l.shadow) { on -> change { l.shadow = on } },
            EdUi.toggle(this, "Contorno", l.outline) { on -> change { l.outline = on } }
        )
    }

    private fun loc(l: Layer) = (timeMs - l.startMs).coerceAtLeast(0L)

    private fun panelLayerSize() {
        val l = curLayer() ?: return
        val e = l.eff(loc(l))
        showPanel(
            "size", title("Tamaño, giro y opacidad"),
            EdUi.slider(this, "Tamaño", 2, 100, (e.size * 100).toInt().coerceIn(2, 100), { "$it %" },
                onStart = { pushUndo() }, onChange = { l.edit(loc(l), ns = it / 100f); stage.redraw(); scheduleSave() }),
            EdUi.slider(this, "Giro", -180, 180, e.rot.toInt().coerceIn(-180, 180), { "$it°" },
                onStart = { pushUndo() }, onChange = { l.edit(loc(l), nr = it.toFloat()); stage.redraw(); scheduleSave() }),
            EdUi.slider(this, "Opacidad", 5, 100, (e.opacity * 100).toInt().coerceIn(5, 100), { "$it %" },
                onStart = { pushUndo() }, onChange = { l.edit(loc(l), no = it / 100f); stage.redraw(); scheduleSave() }),
            EdUi.text(this, "También puedes arrastrar la capa, pellizcar con dos dedos o tirar de la esquina.", 12f, k.dim)
        )
    }

    private fun panelAnim() {
        val l = curLayer() ?: return
        val ins = if (l.kind == Layer.KIND_IMAGE) OverlayArt.ANIM_IN.dropLast(1) else OverlayArt.ANIM_IN.toList()
        showPanel(
            "anim", title("Animación"),
            EdUi.section(this, "Entrada"),
            EdUi.chips(this, ins, l.animIn) { n -> change { l.animIn = n }; timeMs = l.startMs; seekPlayer(); updateTime(); panelAnim() },
            EdUi.section(this, "Salida"),
            EdUi.chips(this, OverlayArt.ANIM_OUT.toList(), l.animOut) { n -> change { l.animOut = n }; timeMs = max(l.startMs, l.endMs - OverlayArt.ANIM_MS / 2); seekPlayer(); updateTime(); panelAnim() },
            EdUi.section(this, "Bucle (mientras se ve)"),
            EdUi.chips(this, OverlayArt.ANIM_LOOP.toList(), l.animLoop) { n -> change { l.animLoop = n }; panelAnim() }
        )
    }

    private fun panelTrackVolume() {
        val a = curTrack() ?: return
        showPanel(
            "tvol", title(if (a.voice) "Narración" else "Música"),
            EdUi.slider(this, "Volumen", 0, 200, (a.volume * 100).toInt(), { "$it %" },
                onStart = { pushUndo() }, onChange = { a.volume = it / 100f; scheduleSave() }),
            EdUi.slider(this, "Entrada gradual", 0, 50, (a.fadeInMs / 100).toInt(), { "%.1f s".format(it / 10f) },
                onStart = { pushUndo() }, onChange = { a.fadeInMs = it * 100L; scheduleSave() }),
            EdUi.slider(this, "Salida gradual", 0, 50, (a.fadeOutMs / 100).toInt(), { "%.1f s".format(it / 10f) },
                onStart = { pushUndo() }, onChange = { a.fadeOutMs = it * 100L; scheduleSave() }),
            EdUi.section(this, "Limpieza de voz (al exportar)"),
            EdUi.chips(this, listOf("Apagada", "Suave", "Fuerte"), a.clean) { n -> change { a.clean = n }; panelTrackVolume() },
            EdUi.toggle(this, "Parejar el volumen", a.level) { on -> change { a.level = on } }
        )
    }

    private fun panelFilters() {
        val (i, local) = if (p.clips.isEmpty()) Pair(0, 0L) else p.locate(timeMs)
        val clip = p.clips.getOrNull(i)
        val thumb = clip?.let { get(it, p.sourceMs(i, local)) }
        val row = LinearLayout(this).apply { setPadding(0, EdUi.dp(context, 2), 0, EdUi.dp(context, 4)) }
        for (n in FilterLib.NAMES.indices) {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setOnClickListener { change { p.filter = n; if (p.filterAmount == 0) p.filterAmount = 100 }; panelFilters() }
            }
            val on = p.filter == n
            val img = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                if (thumb != null) setImageBitmap(thumb) else setBackgroundColor(k.surface2)
                FilterLib.previewMatrix(n)?.let { colorFilter = ColorMatrixColorFilter(it) }
                background = null
            }
            val frame = FrameLayout(this).apply {
                background = EdUi.round(k.surface2, EdUi.dp(context, 10).toFloat(), if (on) k.accent else k.line, EdUi.dp(context, if (on) 3 else 1))
                setPadding(EdUi.dp(context, 3), EdUi.dp(context, 3), EdUi.dp(context, 3), EdUi.dp(context, 3))
                addView(img, FrameLayout.LayoutParams(-1, -1))
            }
            col.addView(frame, LinearLayout.LayoutParams(EdUi.dp(this, 72), EdUi.dp(this, 72)))
            col.addView(EdUi.text(this, FilterLib.NAMES[n], 11f, if (on) k.accent else k.dim).apply { gravity = Gravity.CENTER; maxLines = 1 },
                LinearLayout.LayoutParams(EdUi.dp(this, 76), -2))
            row.addView(col, LinearLayout.LayoutParams(EdUi.dp(this, 80), -2))
        }
        val views = ArrayList<View>()
        views += title("Filtros")
        views += HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        if (p.filter != 0) views += EdUi.slider(this, "Intensidad", 0, 100, p.filterAmount, { "$it %" },
            onStart = { pushUndo() }, onChange = { p.filterAmount = it; stage.applyFilter(); scheduleSave() })
        showPanel("filters", *views.toTypedArray())
    }

    private fun panelAdjust() {
        class Adj(val name: String, val min: Int, val get: () -> Int, val set: (Int) -> Unit)
        val list = listOf(
            Adj("Brillo", -100, { p.brightness }, { p.brightness = it }),
            Adj("Contraste", -100, { p.contrast }, { p.contrast = it }),
            Adj("Saturación", -100, { p.saturation }, { p.saturation = it }),
            Adj("Calidez", -100, { p.warmth }, { p.warmth = it }),
            Adj("Matiz (verde ↔ magenta)", -100, { p.tint }, { p.tint = it }),
            Adj("Desvanecido", 0, { p.fade }, { p.fade = it }),
            Adj("Viñeta", 0, { p.vignette }, { p.vignette = it }),
            Adj("Grano de película", 0, { p.grain }, { p.grain = it })
        )
        val views = ArrayList<View>()
        views += title("Ajustes de color", EdUi.pill(this, "Restablecer", false) {
            change { p.brightness = 0; p.contrast = 0; p.saturation = 0; p.warmth = 0; p.tint = 0; p.fade = 0; p.vignette = 0; p.grain = 0; p.bars = false }
            panelAdjust()
        }.apply { setPadding(EdUi.dp(context, 12), EdUi.dp(context, 5), EdUi.dp(context, 12), EdUi.dp(context, 5)) })
        for (a in list) views += EdUi.slider(this, a.name, a.min, 100, a.get(), { v -> "$v" },
            onStart = { pushUndo() }, onChange = { a.set(it); stage.applyFilter(); stage.redraw(); scheduleSave() })
        views += EdUi.toggle(this, "Barras de cine", p.bars) { on -> change { p.bars = on } }
        showPanel("adjust", *views.toTypedArray())
    }

    private fun panelFormat() {
        showPanel(
            "format", title("Formato del video"),
            EdUi.section(this, "Proporción"),
            EdUi.chips(this, Aspects.NAMES.toList(), p.aspect) { n -> change(true) { p.aspect = n }; panelFormat() },
            EdUi.section(this, "Encaje de la imagen"),
            EdUi.chips(this, listOf("Ajustar (con bandas)", "Llenar (recortar)"), if (p.fill) 1 else 0) { n -> change(true) { p.fill = n == 1 }; panelFormat() },
            EdUi.toggle(this, "Fundido a negro al inicio y al final", p.fadeInOut) { on -> change(true) { p.fadeInOut = on } }
        )
    }

    // ---- voz, subtítulos y fotogramas clave

    private fun seekTo(t: Long) {
        player?.pause()
        timeMs = t.coerceIn(0L, p.totalMs())
        seekPlayer()
        updateTime()
    }

    private fun panelVoice() {
        val c = curClip() ?: return
        if (!c.hasAudio) { showPanel("voice", title("Limpiar la voz"), EdUi.text(this, "Este fragmento no tiene audio.", 13f, k.dim)); return }
        showPanel(
            "voice", title("Limpiar la voz"),
            EdUi.chips(this, listOf("Apagada", "Suave", "Fuerte"), c.clean) { n -> change { c.clean = n }; panelVoice() },
            EdUi.toggle(this, "Parejar el volumen", c.level) { on -> change { c.level = on } },
            EdUi.text(this, "Se aplica al exportar; en la vista previa se oye el original. Quita ruido constante (ventiladores, siseo) y parejea el volumen. No separa la voz de la música.", 12f, k.dim)
        )
    }

    private var capStyle = 0

    private fun panelCaptions() {
        val l = Captions.lang(this)
        val views = ArrayList<View>()
        views += title("Subtítulos automáticos")
        views += EdUi.section(this, "Idioma del audio")
        views += EdUi.chips(this, Captions.LANGS.map { it.name }, Captions.langIdx(this)) { n -> Captions.setLang(this, n); panelCaptions() }
        if (!Captions.installed(this, l)) {
            views += EdUi.text(this, "Falta descargar el modelo de voz (${l.mb} MB, una sola vez). Después funciona sin internet.", 12.5f, k.dim)
            views += EdUi.space(this, 6)
            views += EdUi.pill(this, "Descargar modelo", true) { Captions.ensureModel(this, l) { panelCaptions() } }
        } else {
            views += EdUi.text(this, "Escribe lo que se dice en los fragmentos con audio. Funciona mejor con voz clara y poco ruido; revisa el resultado.", 12.5f, k.dim)
            views += EdUi.space(this, 6)
            views += EdUi.pill(this, "Generar subtítulos", true) { generateCaptions(l) }
        }
        val caps = p.layers.filter { it.caption }
        if (caps.isNotEmpty()) {
            views += EdUi.section(this, "Estilo de los ${caps.size} subtítulos")
            views += EdUi.chips(this, Captions.STYLE_NAMES, capStyle) { n -> capStyle = n; change { caps.forEach { Captions.style(it, n) } }; panelCaptions() }
            views += EdUi.slider(this, "Tamaño", 3, 12, (caps[0].size * 100).toInt().coerceIn(3, 12), { "$it %" },
                onStart = { pushUndo() }, onChange = { v -> caps.forEach { it.size = v / 100f }; stage.redraw(); scheduleSave() })
            views += EdUi.slider(this, "Posición vertical", 40, 95, (caps[0].y * 100).toInt().coerceIn(40, 95), { "$it %" },
                onStart = { pushUndo() }, onChange = { v -> caps.forEach { it.y = v / 100f }; stage.redraw(); scheduleSave() })
            views += EdUi.text(this, "Para corregir una palabra, toca el subtítulo en la línea de tiempo y usa «Texto».", 12f, k.dim)
            views += EdUi.pill(this, "Borrar todos los subtítulos", false) { change(true) { p.layers.removeAll { it.caption } }; panelCaptions() }
        }
        showPanel("captions", *views.toTypedArray())
    }

    private class CapJob(val uri: String, val inMs: Long, val outMs: Long, val speed: Float, val start: Long)

    private fun generateCaptions(l: Captions.Lang) {
        val jobs = p.clips.mapIndexedNotNull { i, c -> if (c.hasAudio && c.volume > 0f) CapJob(c.uri, c.inMs, c.outMs, c.speed, p.clipStart(i)) else null }
        if (jobs.isEmpty()) { Toast.makeText(this, "No hay audio para reconocer", Toast.LENGTH_LONG).show(); return }
        if (p.layers.any { it.caption }) {
            dlg().setTitle("Ya hay subtítulos").setMessage("¿Quieres reemplazarlos por unos nuevos?")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Reemplazar") { _, _ -> runCaptions(l, jobs) }.show()
        } else runCaptions(l, jobs)
    }

    private fun runCaptions(l: Captions.Lang, jobs: List<CapJob>) {
        player?.pause()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        var cancelled = false
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(EdUi.dp(context, 24), EdUi.dp(context, 12), EdUi.dp(context, 24), 0) }
        val label = EdUi.text(this, "Preparando…", 13f, k.dim)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        box.addView(label); box.addView(bar)
        val d = dlg().setTitle("Escribiendo subtítulos").setView(box).setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ -> cancelled = true }.show()
        val app = applicationContext
        thread {
            val words = ArrayList<Captions.Word>()
            var error: String? = null
            try {
                for ((n, j) in jobs.withIndex()) {
                    val ws = Captions.transcribe(app, Uri.parse(j.uri), l, j.inMs, j.outMs, { pct ->
                        val all = (n * 100 + pct) / jobs.size
                        runOnUiThread { bar.progress = all; label.text = "Escuchando… $all %" }
                    }, { cancelled })
                    for (w in ws) words += Captions.Word(j.start + ((w.startMs - j.inMs) / j.speed).toLong(), j.start + ((w.endMs - j.inMs) / j.speed).toLong(), w.text)
                }
            } catch (e: Captions.Failure) { error = e.msg }
            val phrases = if (error == null) Captions.phrases(words.sortedBy { it.startMs }) else emptyList()
            runOnUiThread {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                d.dismiss()
                if (isDestroyed || cancelled) return@runOnUiThread
                if (error != null) { dlg().setTitle("No se pudieron crear los subtítulos").setMessage(error).setPositiveButton("Cerrar", null).show(); return@runOnUiThread }
                if (phrases.isEmpty()) { Toast.makeText(this, "No se entendió ninguna palabra", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                pushUndo()
                p.layers.removeAll { it.caption }
                val total = p.totalMs()
                for (ph in phrases) {
                    val s = ph.startMs.coerceIn(0L, total)
                    val e = ph.endMs.coerceIn(s + 200, max(total, s + 200))
                    val ly = Layer(p.newId(), Layer.KIND_TEXT)
                    ly.text = ph.text; ly.startMs = s; ly.endMs = e
                    ly.x = 0.5f; ly.y = 0.82f; ly.size = 0.06f
                    ly.animIn = 1; ly.animOut = 0; ly.caption = true
                    Captions.style(ly, capStyle)
                    p.layers += ly
                }
                afterStructure()
                panelCaptions()
                Toast.makeText(this, "${phrases.size} subtítulos creados", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun panelKeyframes() {
        val l = curLayer() ?: return
        val at = loc(l)
        val views = ArrayList<View>()
        views += title("Fotogramas clave")
        views += EdUi.text(this, "Guardan posición, tamaño, giro y opacidad en un instante; entre dos fotogramas la capa se mueve sola. Mueve la marca de tiempo, coloca la capa en la vista previa y ya queda guardado.", 12f, k.dim)
        val row = LinearLayout(this).apply { setPadding(0, EdUi.dp(context, 6), 0, EdUi.dp(context, 6)) }
        row.addView(EdUi.pill(this, "◆ Añadir aquí", true) {
            change {
                if (l.kfs.isEmpty()) {
                    l.kfs += Kf(0, l.x, l.y, l.size, l.rot, l.opacity)
                }
                val e = l.eff(at)
                if (l.kfs.none { Math.abs(it.tMs - at) <= 60 }) { l.kfs += Kf(at, e.x, e.y, e.size, e.rot, e.opacity); l.kfs.sortBy { it.tMs } }
            }
            panelKeyframes()
        }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = EdUi.dp(this@EditorActivity, 8) })
        if (l.kfs.isNotEmpty()) {
            row.addView(EdUi.pill(this, "Quitar este", false) {
                change {
                    val near = l.kfs.minByOrNull { Math.abs(it.tMs - at) }
                    if (near != null) {
                        l.kfs.remove(near)
                        if (l.kfs.isEmpty()) { l.x = near.x; l.y = near.y; l.size = near.size; l.rot = near.rot; l.opacity = near.opacity }
                    }
                }
                panelKeyframes()
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = EdUi.dp(this@EditorActivity, 8) })
            row.addView(EdUi.pill(this, "Quitar todos", false) {
                change { val e = l.eff(at); l.kfs.clear(); l.x = e.x; l.y = e.y; l.size = e.size; l.rot = e.rot; l.opacity = e.opacity }
                panelKeyframes()
            })
        }
        views += HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        if (l.kfs.isNotEmpty()) {
            views += EdUi.section(this, "Fotogramas (toca uno para ir a él)")
            val sel = l.kfs.indexOfFirst { Math.abs(it.tMs - at) <= 60 }
            views += EdUi.chips(this, l.kfs.map { "◆ %.1f s".format(it.tMs / 1000f) }, sel) { n -> seekTo(l.startMs + l.kfs[n].tMs); panelKeyframes() }
        }
        showPanel("kf", *views.toTypedArray())
    }

    // ---- narración

    private fun panelRecord() {
        val label = EdUi.text(this, "Pulsa para grabar tu voz sobre el video, desde la marca actual.", 12.5f, k.dim)
        recLabel = label
        val btn = EdUi.pill(this, "● Grabar", true) { if (recorder == null) startRecord() else stopRecord() }
        btn.background = EdUi.round(k.danger, EdUi.dp(this, 18).toFloat())
        showPanel("rec", title("Narración"), label, EdUi.space(this, 8), btn)
    }

    private fun startRecord() {
        if (p.clips.isEmpty()) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 9)
            return
        }
        val f = File(mediaDir(), "voice_${System.currentTimeMillis()}.m4a")
        try {
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(128_000)
            r.setAudioSamplingRate(44_100)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
            recorder = r
        } catch (e: Exception) {
            Toast.makeText(this, "No se pudo usar el micrófono", Toast.LENGTH_LONG).show()
            return
        }
        recFile = f
        recStart = timeMs
        recBegan = System.currentTimeMillis()
        applyClipProps()
        player?.play()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 9 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startRecord()
        else if (requestCode == 9) Toast.makeText(this, "Sin permiso de micrófono no se puede narrar", Toast.LENGTH_LONG).show()
    }

    private fun stopRecord(discard: Boolean = false) {
        val r = recorder ?: return
        recorder = null
        player?.pause()
        try { r.stop() } catch (e: Exception) { }
        try { r.release() } catch (e: Exception) { }
        applyClipProps()
        val f = recFile ?: return
        if (discard || System.currentTimeMillis() - recBegan < 600) { f.delete(); return }
        val d = duration(Uri.fromFile(f))
        if (d <= 0) { f.delete(); return }
        val n = p.tracks.count { it.voice } + 1
        val t = Track(p.newId(), Uri.fromFile(f).toString(), "Narración $n", d, true)
        t.startMs = recStart
        pushUndo()
        p.tracks += t
        panelName = ""
        panelScroll.visibility = View.GONE
        afterStructure()
        setSelection(TimelineView.SEL_TRACK, t.id)
    }

    // ------------------------------------------------------------ StageHost

    override fun onStageTap() = togglePlay()

    override fun onLayerSelected(id: Int) {
        if (id == -1) setSelection(TimelineView.SEL_NONE, -1)
        else {
            timeline.selKind = TimelineView.SEL_LAYER
            timeline.selId = id
            closePanel(); rebuildRail(); updateHint(); timeline.invalidate()
        }
    }

    override fun onLayerEditStart() = pushUndo()
    override fun onLayerEdited() { timeline.invalidate(); scheduleSave() }
    override fun onLayerDoubleTap(id: Int) {
        p.layers.firstOrNull { it.id == id && it.kind != Layer.KIND_IMAGE }?.let { askText(it) }
    }

    // ------------------------------------------------------------ exportar

    private fun exportSheet() {
        if (p.clips.isEmpty()) { Toast.makeText(this, "Añade primero un video", Toast.LENGTH_SHORT).show(); return }
        player?.pause()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(EdUi.dp(context, 20), EdUi.dp(context, 4), EdUi.dp(context, 20), EdUi.dp(context, 4))
        }
        lateinit var d: AlertDialog
        fun render() {
            box.removeAllViews()
            val (w, h) = EditorExport.size(p, ExportSettings.RES[expRes])
            val s = ExportSettings(ExportSettings.RES[expRes], expQuality, false)
            box.addView(EdUi.section(this, "Resolución"))
            box.addView(EdUi.chips(this, ExportSettings.RES_NAMES.toList(), expRes) { expRes = it; render() })
            box.addView(EdUi.section(this, "Calidad"))
            box.addView(EdUi.chips(this, ExportSettings.QUALITY_NAMES.toList(), expQuality) { expQuality = it; render() })
            box.addView(EdUi.text(this, "${w}×$h · ${Fmt.short(p.totalMs())} · aprox. %.0f MB".format(EditorExport.estimateMb(p, s)), 12.5f, k.dim))
            box.addView(EdUi.space(this, 12))
            box.addView(Ui.primary(this, "Exportar video") { d.dismiss(); startExport(s) }.also { it.background = EdUi.round(k.accent, EdUi.dp(this, 14).toFloat()) })
            box.addView(EdUi.space(this, 8))
            box.addView(Ui.tonal(this, "Solo audio (.m4a)") { d.dismiss(); startExport(ExportSettings(ExportSettings.RES[expRes], expQuality, true)) }
                .also { it.setTextColor(k.text); it.background = EdUi.round(k.surface2, EdUi.dp(this, 14).toFloat()) })
            box.addView(EdUi.space(this, 8))
            box.addView(Ui.tonal(this, "Guardar fotograma actual") { d.dismiss(); p.clips.getOrNull(p.locate(timeMs).first)?.let { saveFrame(it) } }
                .also { it.setTextColor(k.text); it.background = EdUi.round(k.surface2, EdUi.dp(this, 14).toFloat()) })
        }
        render()
        d = dlg().setTitle("Exportar").setView(box).setNegativeButton("Cancelar", null).create()
        d.show()
    }

    private fun startExport(s: ExportSettings) {
        player?.pause()
        val out = File(cacheDir, if (s.audioOnly) "export.m4a" else "export.mp4")
        out.delete()
        exportFile = out
        showProgress()
        val app = applicationContext
        thread {
            val b = try { EditorExport.build(app, p, s) } catch (e: Exception) { null }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (b == null) { endExport(); showError("No se pudo preparar la exportación."); return@runOnUiThread }
                built = b
                try {
                    val t = EditorExport.transformer(this, b, s.audioOnly, object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) = finishExport(out, s.audioOnly)
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            cleanupExport()
                            endExport()
                            showError(exportException.errorCodeName)
                        }
                    })
                    transformer = t
                    t.start(b.composition, out.absolutePath)
                } catch (e: Exception) {
                    cleanupExport(); endExport(); showError(e.message ?: "Error desconocido")
                }
            }
        }
    }

    private fun showError(msg: String) {
        dlg().setTitle("No se pudo exportar")
            .setMessage("$msg\n\nPrueba con una resolución menor o sin alguno de los elementos añadidos.")
            .setPositiveButton("Cerrar", null).show()
    }

    private fun showProgress() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(EdUi.dp(context, 24), EdUi.dp(context, 12), EdUi.dp(context, 24), 0) }
        val label = EdUi.text(this, "Preparando…", 13f, k.dim)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            progressTintList = android.content.res.ColorStateList.valueOf(k.accent)
        }
        box.addView(label); box.addView(bar)
        progressDialog = dlg().setTitle("Exportando…").setView(box).setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ -> transformer?.cancel(); cleanupExport(); endExport() }.show()
        val holder = ProgressHolder()
        handler.post(object : Runnable {
            override fun run() {
                if (progressDialog == null) return
                val t = transformer
                if (t != null && t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    bar.progress = holder.progress
                    label.text = "${holder.progress} %"
                }
                handler.postDelayed(this, 250)
            }
        })
    }

    private fun cleanupExport() {
        exportFile?.delete()
        built?.temps?.forEach { it.delete() }
        built = null
    }

    private fun endExport() {
        transformer = null
        progressDialog?.dismiss()
        progressDialog = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun finishExport(file: File, audio: Boolean) {
        transformer = null
        val app = applicationContext
        thread {
            val saved = MediaRepo.publish(app, file, audio)
            file.delete()
            runOnUiThread {
                built?.temps?.forEach { it.delete() }
                built = null
                endExport()
                if (isDestroyed) return@runOnUiThread
                if (saved == null) { Toast.makeText(this, "No se pudo guardar el archivo", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                dlg().setTitle("Listo")
                    .setMessage(if (audio) "El audio se guardó en Música/Vortice." else "El video se guardó en la galería.")
                    .setPositiveButton("Compartir") { _, _ -> MediaRepo.share(this, saved, if (audio) "audio/mp4" else "video/mp4") }
                    .setNegativeButton("Cerrar", null).show()
            }
        }
    }

    companion object {
        private const val PICK_VIDEOS = 1
        private const val PICK_PHOTO = 2
        private const val PICK_IMAGE = 3
        private const val PICK_AUDIO = 4
    }
}
