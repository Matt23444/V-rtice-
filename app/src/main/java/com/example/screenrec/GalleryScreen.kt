package com.example.screenrec

import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Cuadrícula de videos y capturas. En la pestaña Editor muestra solo videos (tocar = editar)
 * y permite elegir cualquier otro video del teléfono.
 */
class GalleryScreen(private val a: MainActivity, private val editorMode: Boolean) : Screen {

    private var items: List<MediaRepo.Item> = emptyList()

    private val empty = Ui.body(a, "", 14f, dim = true).apply { gravity = Gravity.CENTER }

    /** Celda cuadrada: su alto es siempre igual a su ancho. */
    private class Cell(c: Context) : FrameLayout(c) {
        val image = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val badge = TextView(c).apply {
            setTextColor(-1)
            textSize = 11f
            setShadowLayer(4f, 0f, 1f, -16777216)
        }

        init {
            addView(image, LayoutParams(-1, -1))
            val m = Ui.dp(c, 6)
            addView(badge, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(m, m, m, m) })
        }

        override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, w)
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].id
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val cell = convertView as? Cell ?: Cell(a).apply {
                setBackgroundColor(Ui.colors(a).surface2)
            }
            val it = items[position]
            cell.badge.text = if (it.video) MediaRepo.time(it.durationMs) else "Captura"
            MediaRepo.thumb(cell.image, it)
            return cell
        }
    }

    override val view: View = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        val p = Ui.dp(context, 16)
        setPadding(p, p, p, 0)
        addView(Ui.title(a, if (editorMode) "Editor" else "Galería"))
        addView(Ui.space(a, 12))
        if (editorMode) {
            addView(Ui.primary(a, "Elegir otro video") { pick() })
            addView(Ui.space(a, 12))
        }
        val frame = FrameLayout(context)
        val grid = GridView(context).apply {
            numColumns = 3
            horizontalSpacing = Ui.dp(context, 6)
            verticalSpacing = Ui.dp(context, 6)
            adapter = this@GalleryScreen.adapter
            setOnItemClickListener { _, _, i, _ -> open(items[i]) }
            setOnItemLongClickListener { _, _, i, _ -> menu(items[i]); true }
        }
        frame.addView(grid)
        frame.addView(empty, FrameLayout.LayoutParams(-1, -1))
        addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    override fun onShow() {
        MediaRepo.load(a) { list ->
            items = if (editorMode) list.filter { it.video } else list
            empty.text = if (editorMode) "Aún no hay grabaciones." else "Tus videos y capturas aparecerán aquí."
            empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            adapter.notifyDataSetChanged()
        }
    }

    private fun pick() {
        a.startActivity(Intent(a, EditorActivity::class.java).putExtra("pick", true))
    }

    private fun open(it: MediaRepo.Item) {
        val target = if (editorMode) EditorActivity::class.java else PlayerActivity::class.java
        a.startActivity(Intent(a, target).setData(it.uri).putExtra("video", it.video))
    }

    private fun menu(it: MediaRepo.Item) {
        val mime = if (it.video) "video/mp4" else "image/png"
        val options = if (it.video) arrayOf("Compartir", "Enviar a Discord", "Editar", "Borrar") else arrayOf("Compartir", "Enviar a Discord", "Borrar")
        AlertDialog.Builder(a).setItems(options) { _, n ->
            when (options[n]) {
                "Compartir" -> MediaRepo.share(a, it.uri, mime)
                "Enviar a Discord" -> DiscordFlow.start(a, it.uri, it.video)
                "Editar" -> a.startActivity(Intent(a, EditorActivity::class.java).setData(it.uri))
                else -> confirmDelete(a, it.uri) { onShow() }
            }
        }.show()
    }

    companion object {
        fun confirmDelete(a: Activity, uri: android.net.Uri, done: () -> Unit) {
            AlertDialog.Builder(a)
                .setMessage("¿Borrar este archivo? No se puede deshacer.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Borrar") { _, _ ->
                    try {
                        a.contentResolver.delete(uri, null, null)
                        done()
                    } catch (ex: SecurityException) {
                        // Archivos de una instalación anterior: Android pide confirmación aparte.
                        if (Build.VERSION.SDK_INT >= 29 && ex is RecoverableSecurityException) {
                            a.startIntentSenderForResult(ex.userAction.actionIntent.intentSender, 9, null, 0, 0, 0)
                        }
                    }
                }.show()
        }
    }
}
