package com.example.screenrec

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Mosaico de Ajustes rápidos: un toque inicia o detiene la grabación. */
class QuickTileService : TileService() {

    override fun onStartListening() = refresh()

    private fun refresh() {
        val t = qsTile ?: return
        val on = RecordService.recording || RecordService.counting
        t.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "Vórtice"
        if (Build.VERSION.SDK_INT >= 29) {
            t.subtitle = when {
                RecordService.counting -> "Empezando…"
                RecordService.paused -> "En pausa"
                RecordService.recording -> RecordService.format(RecordService.elapsedMs())
                else -> "Grabar pantalla"
            }
        }
        t.icon = Icon.createWithResource(this, R.drawable.ic_tile_rec)
        t.updateTile()
    }

    override fun onClick() {
        if (RecordService.recording || RecordService.counting) {
            startService(Intent(this, RecordService::class.java).setAction(RecordService.ACTION_STOP))
            refresh()
            return
        }
        val i = Intent(this, CaptureRequestActivity::class.java)
            .putExtra("mode", "record")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        unlockAndRun {
            if (Build.VERSION.SDK_INT >= 34) {
                val pi = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(i)
            }
        }
    }
}
