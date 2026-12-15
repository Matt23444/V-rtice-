package com.example.screenrec

import android.content.Context

/** Ajustes guardados. Cada opción se guarda como un índice dentro de su lista. */
object Cfg {
    /** Valor de «Nativa»: la resolución real de la pantalla (nunca se amplía). */
    const val NATIVE = 100_000

    val RES = intArrayOf(480, 720, 1080, 1440, NATIVE)   // lado corto, en píxeles
    val FPS = intArrayOf(24, 30, 60)
    val VIDEO_KBPS = intArrayOf(1000, 2000, 3000, 5000, 8000, 12000, 16000, 24000)
    val AUDIO_KBPS = intArrayOf(64, 96, 128, 192, 256, 320)

    // Valores por defecto pensados para un equipo modesto: 720p, 30 fps, 3 Mbps, AAC 96 kbps
    const val DEF_RES = 1
    const val DEF_FPS = 1
    const val DEF_VIDEO = 2
    const val DEF_AUDIO_Q = 1

    private fun prefs(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    fun idx(c: Context, key: String, def: Int): Int = prefs(c).getInt(key, def)

    fun cycle(c: Context, key: String, size: Int, def: Int): Int {
        val next = (idx(c, key, def) + 1) % size
        prefs(c).edit().putInt(key, next).apply()
        return next
    }

    fun audioOn(c: Context): Boolean = prefs(c).getBoolean("audio", true)
    fun toggleAudio(c: Context): Boolean {
        val v = !audioOn(c)
        prefs(c).edit().putBoolean("audio", v).apply()
        return v
    }

    /** Micrófono mezclado con el audio interno (apagado por defecto). */
    fun micOn(c: Context): Boolean = prefs(c).getBoolean("mic", false)
    fun toggleMic(c: Context): Boolean {
        val v = !micOn(c)
        prefs(c).edit().putBoolean("mic", v).apply()
        return v
    }

    /** true = la burbuja se oculta mientras se graba (así no sale en el video). */
    fun hideBubble(c: Context): Boolean = prefs(c).getBoolean("hide", true)
    fun toggleHideBubble(c: Context): Boolean {
        val v = !hideBubble(c)
        prefs(c).edit().putBoolean("hide", v).apply()
        return v
    }

    // --- Transmisión por red local
    val STREAM_RES = intArrayOf(360, 480, 720)
    val STREAM_FPS = intArrayOf(8, 12, 15, 24)
    val STREAM_Q = intArrayOf(40, 55, 70, 85)
    val STREAM_Q_NAMES = arrayOf("Baja", "Media", "Alta", "Máxima")
    const val DEF_SRES = 1
    const val DEF_SFPS = 1
    const val DEF_SQ = 1

    fun streamRes(c: Context) = STREAM_RES[idx(c, "sres", DEF_SRES)]
    fun streamFps(c: Context) = STREAM_FPS[idx(c, "sfps", DEF_SFPS)]
    fun streamQuality(c: Context) = STREAM_Q[idx(c, "sq", DEF_SQ)]
    fun streamQualityName(c: Context) = STREAM_Q_NAMES[idx(c, "sq", DEF_SQ)]
    fun streamAudioOn(c: Context): Boolean = prefs(c).getBoolean("saudio", true)
    fun toggleStreamAudio(c: Context): Boolean {
        val v = !streamAudioOn(c)
        prefs(c).edit().putBoolean("saudio", v).apply()
        return v
    }

    // --- Transmisión en vivo a YouTube
    /** Clave de transmisión (o dirección rtmp:// completa) que pega el usuario. */
    fun ytKey(c: Context): String = prefs(c).getString("ytkey", "")!!.trim()
    fun setYtKey(c: Context, v: String) {
        prefs(c).edit().putString("ytkey", v.trim()).apply()
    }

    /** Direcciones a probar, en orden. */
    fun ytUrls(c: Context): List<String> {
        val k = ytKey(c)
        if (k.isEmpty()) return emptyList()
        if (k.startsWith("rtmp://") || k.startsWith("rtmps://")) return listOf(k)
        return listOf(
            "rtmps://a.rtmps.youtube.com:443/live2/$k",
            "rtmp://a.rtmp.youtube.com/live2/$k"
        )
    }

    // --- Aspecto del overlay
    /** Opacidad de la burbuja en porcentaje (20..100). */
    fun opacity(c: Context) = prefs(c).getInt("opacityPct", 100).coerceIn(20, 100)
    fun setOpacity(c: Context, v: Int) {
        prefs(c).edit().putInt("opacityPct", v.coerceIn(20, 100)).apply()
    }

    /** Para el panel de la burbuja: baja por niveles y vuelve a 100. */
    fun cycleOpacity(c: Context) {
        val now = opacity(c)
        setOpacity(c, intArrayOf(80, 60, 40, 20).firstOrNull { it < now } ?: 100)
    }

    /** true = la burbuja se esconde en el borde más cercano cuando lleva unos segundos sin usarse. */
    fun dockOn(c: Context): Boolean = prefs(c).getBoolean("dock", true)
    fun toggleDock(c: Context): Boolean {
        val v = !dockOn(c)
        prefs(c).edit().putBoolean("dock", v).apply()
        return v
    }

    fun resolution(c: Context) = RES[idx(c, "res", DEF_RES)]
    fun resolutionName(c: Context) = resolution(c).let { if (it == NATIVE) "Nativa" else "${it}p" }
    fun fps(c: Context) = FPS[idx(c, "fps", DEF_FPS)]
    fun videoKbps(c: Context) = VIDEO_KBPS[idx(c, "video", DEF_VIDEO)]
    fun audioKbps(c: Context) = AUDIO_KBPS[idx(c, "audioq", DEF_AUDIO_Q)]

    // --- Grabación: cuenta atrás y parada automática
    val COUNTDOWN = intArrayOf(0, 3, 5)
    fun countdownSec(c: Context) = COUNTDOWN[idx(c, "countdown", 1).coerceIn(0, COUNTDOWN.size - 1)]
    fun countdownName(c: Context) = countdownSec(c).let { if (it == 0) "Apagada" else "$it s" }

    /** Minutos de la parada automática (0 = apagada). */
    val AUTOSTOP = intArrayOf(0, 1, 5, 10, 30, 60)
    fun autoStopMin(c: Context) = AUTOSTOP[idx(c, "autostop", 0).coerceIn(0, AUTOSTOP.size - 1)]
    fun autoStopName(c: Context) = autoStopMin(c).let { if (it == 0) "Apagada" else "$it min" }
}
