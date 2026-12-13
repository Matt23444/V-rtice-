package com.example.screenrec

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.service.quicksettings.TileService
import android.content.ComponentName
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.Display
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

class RecordService : Service() {

    companion object {
        const val ACTION_START = "com.example.screenrec.START"
        const val ACTION_STOP = "com.example.screenrec.STOP"
        const val ACTION_PAUSE = "com.example.screenrec.PAUSE"
        const val ACTION_RESUME = "com.example.screenrec.RESUME"
        const val ACTION_SHOT = "com.example.screenrec.REC_SHOT"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val EXTRA_LIVE = "live"
        private const val CHANNEL = "rec"
        private const val NOTIF_ID = 1

        @Volatile var recording = false

        /** true mientras la grabación está en pausa. */
        @Volatile var paused = false

        /** true durante la cuenta atrás previa a grabar. */
        @Volatile var counting = false

        @Volatile private var startedAt = 0L
        @Volatile private var pausedAcc = 0L
        @Volatile private var pausedSince = 0L

        /** Tiempo grabado en milisegundos, sin contar las pausas. */
        fun elapsedMs(): Long {
            if (!recording) return 0L
            val now = SystemClock.elapsedRealtime()
            val extra = if (pausedSince > 0) now - pausedSince else 0L
            return (now - startedAt - pausedAcc - extra).coerceAtLeast(0L)
        }

        fun format(ms: Long): String {
            val t = ms / 1000
            val h = t / 3600
            val m = (t / 60) % 60
            val sec = t % 60
            return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
            else String.format(Locale.US, "%02d:%02d", m, sec)
        }

        /** true si lo que está activo es una transmisión en vivo (no una grabación a archivo). */
        @Volatile var live = false

        /** Lo usa el overlay para enterarse de los cambios de estado. */
        @Volatile var onState: ((Boolean) -> Unit)? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var recorder: Recorder? = null
    private var pfd: ParcelFileDescriptor? = null
    private var stopping = false
    private var publisher: RtmpPublisher? = null
    private var micOk = false
    private var liveNotif = false
    private var out: Store.Out? = null
    private var cdView: TextView? = null
    private var cdLeft = 0
    private var autoLimitMs = 0L
    private val autoStop = Runnable {
        Toast.makeText(this, "Se alcanzó el tiempo máximo: grabación detenida", Toast.LENGTH_LONG).show()
        stopRecording()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording(intent)
            ACTION_STOP -> stopRecording()
            ACTION_PAUSE -> pauseRecording()
            ACTION_RESUME -> resumeRecording()
            ACTION_SHOT -> shot()
        }
        return START_NOT_STICKY
    }

    private fun setState(v: Boolean) {
        recording = v
        notifyChange()
    }

    private fun notifyChange() {
        main.post { onState?.invoke(recording) }
        try {
            TileService.requestListeningState(this, ComponentName(this, QuickTileService::class.java))
        } catch (ex: Exception) {}
    }

    // ------------------------------------------------------------ pausa, captura y tiempo

    private fun pauseRecording() {
        val r = recorder ?: return
        if (!recording || paused || live) return
        r.pause()
        pausedSince = SystemClock.elapsedRealtime()
        paused = true
        main.removeCallbacks(autoStop)
        updateNotification()
        notifyChange()
    }

    private fun resumeRecording() {
        val r = recorder ?: return
        if (!recording || !paused) return
        r.resume()
        pausedAcc += SystemClock.elapsedRealtime() - pausedSince
        pausedSince = 0L
        paused = false
        scheduleAutoStop()
        updateNotification()
        notifyChange()
    }

    private fun scheduleAutoStop() {
        main.removeCallbacks(autoStop)
        if (autoLimitMs <= 0 || !recording || paused) return
        main.postDelayed(autoStop, (autoLimitMs - elapsedMs()).coerceAtLeast(0L))
    }

    /** Captura de pantalla con la grabación en curso (misma pantalla virtual, sin otro permiso). */
    private fun shot() {
        val r = recorder ?: return
        if (!recording) return
        Thread({
            val bmp = try { r.grabFrame() } catch (ex: Exception) { null }
            val ok = bmp != null && Store.savePng(this, bmp)
            bmp?.recycle()
            main.post {
                Toast.makeText(
                    this,
                    if (ok) "Captura guardada en Imágenes/Vortice" else "No se pudo tomar la captura",
                    Toast.LENGTH_SHORT
                ).show()
                ShotService.onFinished?.invoke()
            }
        }, "rec-shot-save").start()
    }

    // ------------------------------------------------------------ cuenta atrás

    private fun countdown(sec: Int, then: () -> Unit) {
        val wm = getSystemService(WindowManager::class.java)
        val tv = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 96f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = Ui.round(0x99000000.toInt(), Ui.dpf(this@RecordService, 90f))
            setOnClickListener { stopRecording() }   // un toque cancela
        }
        val size = Ui.dp(this, 180)
        val lp = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }
        try { wm.addView(tv, lp) } catch (ex: Exception) { then(); return }
        cdView = tv
        counting = true
        cdLeft = sec
        val tick = object : Runnable {
            override fun run() {
                if (!counting) return
                if (cdLeft <= 0) {
                    removeCountdown()
                    main.postDelayed({ if (!stopping) then() }, 150)   // deja que la ventana desaparezca
                    return
                }
                tv.text = cdLeft.toString()
                cdLeft--
                main.postDelayed(this, 1000)
            }
        }
        tick.run()
    }

    private fun removeCountdown() {
        counting = false
        cdView?.let { try { getSystemService(WindowManager::class.java).removeView(it) } catch (ex: Exception) {} }
        cdView = null
    }

    private fun startRecording(intent: Intent) {
        if (recording || counting) return
        val audioPerm = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        // Android 8 y 9 no tienen audio interno: «Audio» usa el micrófono.
        val micWanted = (Cfg.micOn(this) || (Build.VERSION.SDK_INT < 29 && Cfg.audioOn(this))) && audioPerm
        liveNotif = intent.getBooleanExtra(EXTRA_LIVE, false)
        val micAllowed = startForegroundNow(micWanted)
        micOk = micAllowed
        if (micWanted && !micAllowed) {
            Toast.makeText(this, "Android no permitió usar el micrófono; se graba sin él", Toast.LENGTH_LONG).show()
        }

        if (!liveNotif) {
            val cd = Cfg.countdownSec(this)
            if (cd > 0 && Settings.canDrawOverlays(this)) countdown(cd) { begin(intent, null) }
            else begin(intent, null)
            return
        }

        val urls = Cfg.ytUrls(this)
        if (urls.isEmpty()) {
            Toast.makeText(this, "Falta la clave de YouTube: pégala en la app Vórtice", Toast.LENGTH_LONG).show()
            stopRecording()
            return
        }
        Toast.makeText(this, "Conectando con YouTube…", Toast.LENGTH_SHORT).show()
        Thread({
            var pub: RtmpPublisher? = null
            var err = "sin conexión"
            for (u in urls) {
                val p = RtmpPublisher { why -> main.post { onLiveError(why) } }
                try {
                    p.connect(u, 8000)
                    pub = p
                    break
                } catch (ex: Exception) {
                    err = ex.message ?: ex.toString()
                }
            }
            main.post {
                if (stopping) {
                    pub?.close()
                } else if (pub == null) {
                    Toast.makeText(this, "No se pudo conectar con YouTube: $err", Toast.LENGTH_LONG).show()
                    stopRecording()
                } else {
                    publisher = pub
                    begin(intent, pub)
                }
            }
        }, "yt-connect").start()
    }

    private fun onLiveError(why: String) {
        if (stopping || !recording) return
        Toast.makeText(this, why, Toast.LENGTH_LONG).show()
        stopRecording()
    }

    private fun begin(intent: Intent, rtmp: RtmpPublisher?) {
        val micAllowed = micOk
        try {
            val code = intent.getIntExtra(EXTRA_CODE, 0)
            val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)
            }
            if (data == null) throw IllegalStateException("Sin permiso de captura")

            val mpm = getSystemService(MediaProjectionManager::class.java)
            val proj = mpm.getMediaProjection(code, data)
            // Obligatorio en Android 14: registrar el callback antes de crear la pantalla virtual.
            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    main.post { stopRecording() }
                }
            }, main)
            projection = proj

            // Tamaño de la grabación según el ajuste (sin ampliar nunca la pantalla real)
            val dm = DisplayMetrics()
            val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            @Suppress("DEPRECATION") display.getRealMetrics(dm)
            val shortSide = min(dm.widthPixels, dm.heightPixels)
            val scale = min(1f, Cfg.resolution(this).toFloat() / shortSide)
            val w = align16(dm.widthPixels * scale)
            val h = align16(dm.heightPixels * scale)

            // Archivo de salida en Movies/Vortice (no hace falta si se transmite en vivo)
            if (rtmp == null) {
                val o = Store.createVideo(this)
                out = o
                pfd = o.pfd
            }

            val audioGranted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            val rec = Recorder(
                projection = proj,
                fd = pfd?.fileDescriptor,
                width = w,
                height = h,
                dpi = dm.densityDpi,
                fps = Cfg.fps(this),
                videoBitrate = Cfg.videoKbps(this) * 1000,
                withAudio = Cfg.audioOn(this) && audioGranted && Build.VERSION.SDK_INT >= 29,
                withMic = micAllowed,
                audioBitrate = Cfg.audioKbps(this) * 1000,
                rtmp = rtmp,
            )
            rec.start()
            recorder = rec
            live = rtmp != null
            startedAt = SystemClock.elapsedRealtime()
            pausedAcc = 0L
            pausedSince = 0L
            paused = false
            autoLimitMs = Cfg.autoStopMin(this) * 60_000L
            setState(true)
            scheduleAutoStop()
            updateNotification()
        } catch (e: Exception) {
            Toast.makeText(this, "No se pudo iniciar: ${e.message}", Toast.LENGTH_LONG).show()
            stopRecording()
        }
    }

    private fun stopRecording() {
        if (stopping) return
        stopping = true
        main.removeCallbacks(autoStop)
        removeCountdown()
        try { recorder?.stop() } catch (ex: Exception) {}
        recorder = null
        try { publisher?.close() } catch (ex: Exception) {}
        if (publisher != null) {
            Toast.makeText(this, "Transmisión terminada", Toast.LENGTH_SHORT).show()
        }
        publisher = null
        live = false
        paused = false
        pausedSince = 0L
        try { projection?.stop() } catch (ex: Exception) {}
        projection = null
        pfd = null
        out?.let {
            Store.finish(this, it, "video/mp4")
            Toast.makeText(this, "Grabación guardada en Movies/Vortice", Toast.LENGTH_LONG).show()
        }
        out = null
        setState(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (recording) {
            stopping = false
            stopRecording()
        }
    }

    private fun buildNotification(): Notification {
        fun pi(action: String, req: Int) = PendingIntent.getService(
            this, req, Intent(this, RecordService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
        val title = if (liveNotif) "En vivo en YouTube" else "Grabando pantalla"
        if (recording) {
            val el = elapsedMs()
            if (paused) {
                b.setContentTitle("Grabación en pausa").setContentText(format(el))
                b.setUsesChronometer(false)
            } else {
                b.setContentTitle(title).setContentText("Toca «Detener» para terminar")
                b.setShowWhen(true).setWhen(System.currentTimeMillis() - el).setUsesChronometer(true)
            }
            if (!live) {
                b.addAction(Notification.Action.Builder(
                    Icon.createWithResource(this, if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause),
                    if (paused) "Reanudar" else "Pausar",
                    pi(if (paused) ACTION_RESUME else ACTION_PAUSE, 1)
                ).build())
            }
        } else {
            b.setContentTitle(if (counting) "Empezando a grabar…" else title)
                .setContentText("Toca «Detener» para cancelar")
        }
        b.addAction(Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Detener", pi(ACTION_STOP, 0)
        ).build())
        return b.build()
    }

    private fun updateNotification() {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
        } catch (ex: Exception) {}
    }

    /** Devuelve true si se pudo usar el micrófono en el servicio. */
    private fun startForegroundNow(mic: Boolean): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Grabación", NotificationManager.IMPORTANCE_LOW))
        val n = buildNotification()
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(NOTIF_ID, n)   // sin tipos antes de Android 10
            return mic
        }
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        val micType = Build.VERSION.SDK_INT >= 30 && mic
        if (micType) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        return try {
            startForeground(NOTIF_ID, n, type)
            // En Android 10 no hay tipo «micrófono»: el micrófono se puede usar igual.
            mic
        } catch (ex: SecurityException) {
            if (!micType) throw ex
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            false
        }
    }

    private fun align16(v: Float): Int = maxOf(16, ((v + 8f) / 16f).toInt() * 16)
}
