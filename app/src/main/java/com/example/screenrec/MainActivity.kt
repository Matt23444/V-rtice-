package com.example.screenrec

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Una pestaña de la pantalla principal. */
interface Screen {
    val view: View
    fun onShow() {}
    /** Se llama dos veces por segundo mientras está visible. */
    fun onTick() {}
}

/** Pantalla principal con cuatro pestañas: Inicio, Galería, Editor y Ajustes. */
class MainActivity : Activity() {

    private val names = arrayOf("Inicio", "Galería", "Editor", "Ajustes")
    private val screens = arrayOfNulls<Screen>(4)
    private val tabs = ArrayList<TextView>()
    private lateinit var content: FrameLayout
    private var current = 0

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            screens[current]?.onTick()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val k = Ui.colors(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(k.bg)
        }
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(Ui.divider(this))
        val bar = LinearLayout(this).apply { setBackgroundColor(k.surface) }
        names.forEachIndexed { i, n ->
            val t = TextView(this).apply {
                text = n
                gravity = Gravity.CENTER
                textSize = 13f
                setPadding(0, Ui.dp(context, 18), 0, Ui.dp(context, 18))
                setOnClickListener { select(i) }
            }
            tabs += t
            bar.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(bar)
        setContentView(root)
        select(savedInstanceState?.getInt("tab") ?: 0)
    }

    private fun screen(i: Int): Screen = screens[i] ?: when (i) {
        0 -> HomeScreen(this)
        1 -> GalleryScreen(this, editorMode = false)
        2 -> GalleryScreen(this, editorMode = true)
        else -> SettingsScreen(this)
    }.also { screens[i] = it }

    private fun select(i: Int) {
        current = i
        val k = Ui.colors(this)
        tabs.forEachIndexed { n, t ->
            t.setTextColor(if (n == i) k.accent else k.dim)
            t.paint.isFakeBoldText = n == i
            t.invalidate()
        }
        val s = screen(i)
        content.removeAllViews()
        content.addView(s.view)
        s.onShow()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", current)
    }

    override fun onResume() {
        super.onResume()
        screens[current]?.onShow()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        screens[current]?.onShow()
    }

    fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** Permisos de ejecución que todavía faltan. */
    fun missingPermissions(): Array<String> {
        val need = ArrayList<String>()
        if (!has(Manifest.permission.RECORD_AUDIO)) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        if (Build.VERSION.SDK_INT <= 28 && !has(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
            need += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        return need.toTypedArray()
    }

    /** Pide la captura de pantalla en el modo indicado y aparta la app para que no salga en el video. */
    fun capture(mode: String) {
        startActivity(
            Intent(this, CaptureRequestActivity::class.java)
                .putExtra("mode", mode)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        moveTaskToBack(true)
    }
}
