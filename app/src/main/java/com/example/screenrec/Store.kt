package com.example.screenrec

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Guarda videos y capturas en el cubo «Vortice» (Movies/Vortice y Pictures/Vortice), en Android 8 a 14. */
object Store {
    const val DIR = "Vortice"

    class Out(val uri: Uri?, val file: File?, val pfd: ParcelFileDescriptor?, val name: String)

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun legacyDir(ctx: Context, type: String): File {
        val d = File(Environment.getExternalStoragePublicDirectory(type), DIR)
        if ((d.isDirectory || d.mkdirs()) && d.canWrite()) return d
        // Sin permiso de almacenamiento: carpeta propia de la app, para no perder la grabación.
        val f = ctx.getExternalFilesDir(type) ?: ctx.filesDir
        f.mkdirs()
        return f
    }

    fun createVideo(ctx: Context): Out {
        val name = "Vortice_${stamp()}.mp4"
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + DIR)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val u = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)
                ?: throw IllegalStateException("No se pudo crear el archivo")
            val p = ctx.contentResolver.openFileDescriptor(u, "rw")
                ?: throw IllegalStateException("No se pudo abrir el archivo")
            return Out(u, null, p, name)
        }
        val f = File(legacyDir(ctx, Environment.DIRECTORY_MOVIES), name)
        val p = ParcelFileDescriptor.open(
            f, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
        )
        return Out(null, f, p, name)
    }

    /** Cierra el archivo y lo registra en MediaStore. */
    fun finish(ctx: Context, o: Out, mime: String) {
        try { o.pfd?.close() } catch (ex: Exception) {}
        if (o.uri != null) {
            try {
                val v = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                ctx.contentResolver.update(o.uri, v, null, null)
            } catch (ex: Exception) {}
        } else if (o.file != null) {
            MediaScannerConnection.scanFile(ctx, arrayOf(o.file.absolutePath), arrayOf(mime), null)
        }
    }

    /** Guarda un PNG en Pictures/Vortice. Devuelve true si todo salió bien. */
    fun savePng(ctx: Context, bmp: Bitmap): Boolean {
        val name = "Vortice_${stamp()}.png"
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + DIR)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val u = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return false
                ctx.contentResolver.openOutputStream(u)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    ?: return false
                val d = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                ctx.contentResolver.update(u, d, null, null)
            } else {
                val f = File(legacyDir(ctx, Environment.DIRECTORY_PICTURES), name)
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf("image/png"), null)
            }
            true
        } catch (ex: Exception) {
            false
        }
    }

    /** Convierte un fotograma RGBA_8888 de ImageReader en Bitmap (quita el relleno de cada fila). */
    fun toBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        val w = img.width
        val h = img.height
        val px = plane.pixelStride
        val padded = Bitmap.createBitmap(plane.rowStride / px, h, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        if (padded.width == w) return padded
        val out = Bitmap.createBitmap(padded, 0, 0, w, h)
        padded.recycle()
        return out
    }
}
