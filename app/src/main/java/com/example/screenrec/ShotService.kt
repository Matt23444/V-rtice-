package com.example.screenrec

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.widget.Toast

/** Captura de pantalla de un solo fotograma (PNG en Pictures/Vortice). Se detiene sola al terminar. */
class ShotService : Service() {

    companion object {
        const val ACTION_SHOT = "com.example.screenrec.SHOT"
        private const val CHANNEL = "shot"
        private const val NOTIF_ID = 3

        /** El overlay lo usa para volver a mostrar la burbuja. */
        @Volatile var onFinished: (() -> Unit)? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var done = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SHOT) start(intent) else finish(false)
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Captura", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Tomando captura")
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, n)
        }
        try {
            val code = intent.getIntExtra(RecordService.EXTRA_CODE, 0)
            val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(RecordService.EXTRA_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra(RecordService.EXTRA_DATA)
            }
            if (data == null) throw IllegalStateException("Sin permiso de captura")
            val proj = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { main.post { finish(false) } }
            }, main)
            projection = proj
            // Se espera un momento a que desaparezca el diálogo del sistema.
            main.postDelayed({ grab() }, 450)
            main.postDelayed({ finish(false) }, 6000)
        } catch (ex: Exception) {
            Toast.makeText(this, "No se pudo tomar la captura: ${ex.message}", Toast.LENGTH_LONG).show()
            finish(false)
        }
    }

    private fun grab() {
        val proj = projection ?: return
        if (done) return
        try {
            val dm = DisplayMetrics()
            val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            @Suppress("DEPRECATION") d.getRealMetrics(dm)
            val r = ImageReader.newInstance(dm.widthPixels, dm.heightPixels, PixelFormat.RGBA_8888, 2)
            reader = r
            r.setOnImageAvailableListener({ ir ->
                val img = try { ir.acquireLatestImage() } catch (ex: Exception) { null }
                if (img != null) {
                    ir.setOnImageAvailableListener(null, null)
                    val bmp = try { Store.toBitmap(img) } catch (ex: Exception) { null }
                    img.close()
                    Thread({
                        val ok = bmp != null && Store.savePng(this, bmp)
                        bmp?.recycle()
                        main.post { finish(ok) }
                    }, "shot-save").start()
                }
            }, main)
            display = proj.createVirtualDisplay(
                "VorticeShot", dm.widthPixels, dm.heightPixels, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
            )
        } catch (ex: Exception) {
            Toast.makeText(this, "No se pudo tomar la captura: ${ex.message}", Toast.LENGTH_LONG).show()
            finish(false)
        }
    }

    private fun finish(ok: Boolean) {
        if (done) return
        done = true
        main.removeCallbacksAndMessages(null)
        try { display?.release() } catch (ex: Exception) {}
        try { reader?.close() } catch (ex: Exception) {}
        try { projection?.stop() } catch (ex: Exception) {}
        display = null; reader = null; projection = null
        if (ok) Toast.makeText(this, "Captura guardada en Imágenes/Vortice", Toast.LENGTH_SHORT).show()
        onFinished?.invoke()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!done) finish(false)
    }
}
