package com.example.screenrec

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

/** Ver un video o una captura, compartirlo, editarlo o borrarlo. */
class PlayerActivity : Activity() {

    private var player: ExoPlayer? = null
    private var position = 0L
    private var playerView: PlayerView? = null
    private lateinit var uri: Uri
    private var video = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uri = intent.data ?: return finish()
        video = intent.getBooleanExtra("video", true)
        position = savedInstanceState?.getLong("pos") ?: 0L
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val media = if (video) PlayerView(this).also { playerView = it }
        else ImageView(this).apply { setImageURI(uri) }
        root.addView(media, LinearLayout.LayoutParams(-1, 0, 1f))

        val bar = LinearLayout(this).apply {
            val p = Ui.dp(context, 8)
            setPadding(p, p, p, p)
            setBackgroundColor(Ui.colors(context).bg)
        }
        fun add(v: android.view.View) = bar.addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply {
            val m = Ui.dp(this@PlayerActivity, 4)
            setMargins(m, 0, m, 0)
        })
        add(Ui.tonal(this, "Compartir") { MediaRepo.share(this, uri, if (video) "video/mp4" else "image/png") })
        if (video) add(Ui.primary(this, "Editar") {
            startActivity(Intent(this, EditorActivity::class.java).setData(uri))
        })
        add(Ui.tonal(this, "Borrar") { GalleryScreen.confirmDelete(this, uri) { finish() } })
        root.addView(bar)
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        val view = playerView ?: return
        player = ExoPlayer.Builder(this).build().also {
            view.player = it
            it.setMediaItem(MediaItem.fromUri(uri))
            it.prepare()
            it.seekTo(position)
            it.playWhenReady = true
        }
    }

    override fun onStop() {
        player?.let {
            position = it.currentPosition
            it.release()
        }
        player = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("pos", player?.currentPosition ?: position)
    }
}
