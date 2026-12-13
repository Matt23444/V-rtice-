package com.example.screenrec

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * Actividad transparente: pide los permisos que falten, muestra el diálogo del sistema para permitir
 * la captura y arranca el servicio que corresponda según el extra «mode»:
 * record (por defecto), live (YouTube), stream (red local) o shot (captura de pantalla).
 */
class CaptureRequestActivity : Activity() {

    private var mode = "record"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent.getStringExtra("mode") ?: "record"

        // Con una grabación en curso, la captura sale de la misma pantalla virtual: sin pedir permiso.
        if (mode == "shot" && RecordService.recording) {
            startService(Intent(this, RecordService::class.java).setAction(RecordService.ACTION_SHOT))
            finish()
            return
        }
        if (savedInstanceState == null && !askPermissions()) return
        askCapture()
    }

    private fun missing(p: String) = checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED

    /** Devuelve true si no hace falta pedir nada (se puede seguir). */
    private fun askPermissions(): Boolean {
        val need = ArrayList<String>()
        if (mode != "shot") {
            val wantsAudio = if (mode == "stream") Cfg.streamAudioOn(this) else (Cfg.audioOn(this) || Cfg.micOn(this))
            if (wantsAudio && missing(Manifest.permission.RECORD_AUDIO)) need += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT <= 28 && (mode == "record" || mode == "shot") &&
            missing(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        ) need += Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (Build.VERSION.SDK_INT >= 33 && missing(Manifest.permission.POST_NOTIFICATIONS)) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        if (need.isEmpty()) return true
        requestPermissions(need.toTypedArray(), 7)
        return false
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Se sigue aunque alguno se rechace: se graba sin audio o en la carpeta de la app.
        askCapture()
    }

    private fun askCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK && data != null) {
            val target = when (mode) {
                "stream" -> StreamService::class.java
                "shot" -> ShotService::class.java
                else -> RecordService::class.java
            }
            val action = when (mode) {
                "stream" -> StreamService.ACTION_START
                "shot" -> ShotService.ACTION_SHOT
                else -> RecordService.ACTION_START
            }
            val i = Intent(this, target)
                .setAction(action)
                .putExtra(RecordService.EXTRA_CODE, resultCode)
                .putExtra(RecordService.EXTRA_DATA, data)
                .putExtra(RecordService.EXTRA_LIVE, mode == "live")
            startForegroundService(i)
        } else {
            Toast.makeText(this, "Captura cancelada", Toast.LENGTH_SHORT).show()
            if (mode == "shot") ShotService.onFinished?.invoke()
        }
        finish()
    }
}
