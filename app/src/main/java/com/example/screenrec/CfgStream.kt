package com.example.screenrec

import android.content.Context

/** Ajustes propios de la transmisión por red. */
object CfgStream {
    private fun prefs(c: Context) = c.getSharedPreferences("stream", Context.MODE_PRIVATE)

    /** true = H.264 ligero (recomendado); false = compatible (MJPEG). */
    fun h264(c: Context) = prefs(c).getBoolean("h264", true)
    fun toggleH264(c: Context) { prefs(c).edit().putBoolean("h264", !h264(c)).apply() }

    /** Bajar la calidad sola cuando la red no da abasto. */
    fun adaptive(c: Context) = prefs(c).getBoolean("adaptive", true)
    fun toggleAdaptive(c: Context) { prefs(c).edit().putBoolean("adaptive", !adaptive(c)).apply() }

    /** Bits por segundo según tamaño, fotogramas y la calidad elegida. */
    fun bitrate(c: Context, w: Int, h: Int, fps: Int): Int {
        val bpp = floatArrayOf(0.07f, 0.11f, 0.16f, 0.24f)[Cfg.idx(c, "sq", Cfg.DEF_SQ).coerceIn(0, 3)]
        return (w * h * fps * bpp).toInt().coerceIn(300_000, 8_000_000)
    }
}
