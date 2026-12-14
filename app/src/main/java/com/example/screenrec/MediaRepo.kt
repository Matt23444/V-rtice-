package com.example.screenrec

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Lectura y escritura de los archivos de la carpeta «Vortice» para la galería y el editor. */
object MediaRepo {

    class Item(val id: Long, val uri: Uri, val video: Boolean, val date: Long, val durationMs: Long)

    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val thumbs = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun load(ctx: Context, done: (List<Item>) -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            val list = (query(app, true) + query(app, false)).sortedByDescending { it.date }
            main.post { done(list) }
        }
    }

    private fun query(ctx: Context, video: Boolean): List<Item> {
        val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val cols = if (video) arrayOf("_id", "date_added", "duration") else arrayOf("_id", "date_added")
        val out = ArrayList<Item>()
        try {
            ctx.contentResolver.query(base, cols, "bucket_display_name = ?", arrayOf(Store.DIR), null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    out += Item(id, ContentUris.withAppendedId(base, id), video, c.getLong(1), if (video) c.getLong(2) else 0L)
                }
            }
        } catch (ex: Exception) {
            // Sin permiso de lectura: se muestra lo que haya podido leerse.
        }
        return out
    }

    /** Carga la miniatura en segundo plano; la etiqueta de la vista evita que se cruce al reciclarla. */
    fun thumb(view: ImageView, item: Item) {
        val key = item.uri.toString()
        view.tag = key
        val hit = thumbs.get(key)
        view.setImageBitmap(hit)
        if (hit != null) return
        val ctx = view.context.applicationContext
        io.execute {
            if (view.tag != key) return@execute
            val bmp = try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ctx.contentResolver.loadThumbnail(item.uri, Size(360, 360), null)
                } else if (item.video) {
                    @Suppress("DEPRECATION")
                    MediaStore.Video.Thumbnails.getThumbnail(
                        ctx.contentResolver, item.id, MediaStore.Video.Thumbnails.MINI_KIND, null
                    )
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Images.Thumbnails.getThumbnail(
                        ctx.contentResolver, item.id, MediaStore.Images.Thumbnails.MINI_KIND, null
                    )
                }
            } catch (ex: Exception) {
                null
            } ?: return@execute
            thumbs.put(key, bmp)
            main.post { if (view.tag == key) view.setImageBitmap(bmp) }
        }
    }

    fun share(ctx: Context, uri: Uri, mime: String) {
        val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(i, "Compartir"))
    }

    /** Copia un archivo terminado a la carpeta pública (video editado o audio extraído). */
    fun publish(ctx: Context, src: File, audio: Boolean): Uri? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = if (audio) "Vortice_audio_$stamp.m4a" else "Vortice_edit_$stamp.mp4"
        val mime = if (audio) "audio/mp4" else "video/mp4"
        val type = if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
        if (Build.VERSION.SDK_INT >= 29) {
            val base = if (audio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$type/${Store.DIR}")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val u = ctx.contentResolver.insert(base, v) ?: return null
            return try {
                ctx.contentResolver.openOutputStream(u)!!.use { out -> src.inputStream().use { it.copyTo(out) } }
                ctx.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                u
            } catch (ex: Exception) {
                ctx.contentResolver.delete(u, null, null)
                null
            }
        }
        return try {
            val dir = File(Environment.getExternalStoragePublicDirectory(type), Store.DIR)
            dir.mkdirs()
            val f = File(dir, name)
            src.copyTo(f, overwrite = true)
            MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf(mime), null)
            Uri.fromFile(f)
        } catch (ex: Exception) {
            null
        }
    }

    fun time(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }
}
