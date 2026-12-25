package com.example.screenrec

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

/** Un fragmento de video en la pista principal. Todos los tiempos van en milisegundos. */
class Clip(var id: Int, var uri: String, var srcMs: Long, var w: Int, var h: Int, var hasAudio: Boolean) {
    var inMs = 0L
    var outMs = srcMs
    var speed = 1f
    var volume = 1f
    var rot = 0                 // cuartos de vuelta a la derecha
    var flipH = false
    var flipV = false
    var trans = 0               // transición al siguiente: 0 ninguna, 1 por negro, 2 por blanco
    var clean = 0               // limpieza de voz: 0 apagada, 1 suave, 2 fuerte
    var level = false           // parejar el volumen

    /** Duración en la línea de tiempo (ya con la velocidad aplicada). */
    fun lenMs(): Long = ((outMs - inMs) / speed).toLong().coerceAtLeast(MIN_MS)

    /** Tamaño visible tras girar. */
    fun dispW() = if (rot % 2 == 0) w else h
    fun dispH() = if (rot % 2 == 0) h else w

    /** Los giros de pantalla se convierten a giros sobre la imagen original (ejes cambiados si el giro es de 90°). */
    fun srcFlipX() = if (rot % 2 == 0) flipH else flipV
    fun srcFlipY() = if (rot % 2 == 0) flipV else flipH

    fun copy(newId: Int) = Clip(newId, uri, srcMs, w, h, hasAudio).also {
        it.inMs = inMs; it.outMs = outMs; it.speed = speed; it.volume = volume
        it.rot = rot; it.flipH = flipH; it.flipV = flipV; it.trans = trans; it.clean = clean; it.level = level
    }

    fun toJson() = JSONObject().put("id", id).put("uri", uri).put("src", srcMs).put("w", w).put("h", h)
        .put("a", hasAudio).put("in", inMs).put("out", outMs).put("sp", speed.toDouble())
        .put("vol", volume.toDouble()).put("rot", rot).put("fh", flipH).put("fv", flipV).put("tr", trans).put("cl", clean).put("lv", level)

    companion object {
        const val MIN_MS = 200L
        fun from(o: JSONObject) = Clip(o.getInt("id"), o.getString("uri"), o.getLong("src"), o.getInt("w"), o.getInt("h"), o.optBoolean("a", true)).also {
            it.inMs = o.optLong("in"); it.outMs = o.optLong("out", it.srcMs)
            it.speed = o.optDouble("sp", 1.0).toFloat(); it.volume = o.optDouble("vol", 1.0).toFloat()
            it.rot = o.optInt("rot"); it.flipH = o.optBoolean("fh"); it.flipV = o.optBoolean("fv"); it.trans = o.optInt("tr"); it.clean = o.optInt("cl"); it.level = o.optBoolean("lv")
        }
    }
}

/** Fotograma clave de una capa: tiempo relativo al inicio de la capa y su estado. */
class Kf(var tMs: Long, var x: Float, var y: Float, var size: Float, var rot: Float, var opacity: Float)

class Eff(val x: Float, val y: Float, val size: Float, val rot: Float, val opacity: Float)

/** Capa visual: texto, sticker (emoji) o imagen. Posición y tamaño son fracciones del lienzo. */
class Layer(var id: Int, var kind: Int) {
    var text = ""
    var uri = ""
    var startMs = 0L
    var endMs = 3000L
    var x = 0.5f
    var y = 0.5f
    var size = if (kind == KIND_IMAGE) 0.4f else if (kind == KIND_STICKER) 0.18f else 0.09f
    var rot = 0f
    var color = 0xFFFFFFFF.toInt()
    var bg = 0                  // 0 = sin fondo
    var bold = true
    var font = 0                // 0 normal, 1 serif, 2 mono, 3 cursiva, 4 condensada
    var shadow = true
    var outline = false
    var opacity = 1f
    var animIn = 1
    var animOut = 1
    var caption = false         // subtítulo generado automáticamente
    var animLoop = 0            // 0 ninguna, 1 pulso, 2 flotar, 3 temblor, 4 balanceo, 5 parpadeo
    val kfs = ArrayList<Kf>()   // fotogramas clave (vacío = valores fijos)

    /** Estado de la capa en un instante (ms desde su inicio), interpolando los fotogramas clave. */
    fun eff(local: Long): Eff {
        if (kfs.isEmpty()) return Eff(x, y, size, rot, opacity)
        val a = kfs.first()
        val z = kfs.last()
        if (local <= a.tMs) return Eff(a.x, a.y, a.size, a.rot, a.opacity)
        if (local >= z.tMs) return Eff(z.x, z.y, z.size, z.rot, z.opacity)
        for (i in 0 until kfs.size - 1) {
            val p = kfs[i]
            val q = kfs[i + 1]
            if (local in p.tMs..q.tMs) {
                val t = (local - p.tMs).toFloat() / max(1L, q.tMs - p.tMs)
                val s = t * t * (3 - 2 * t)
                fun m(u: Float, v: Float) = u + (v - u) * s
                return Eff(m(p.x, q.x), m(p.y, q.y), m(p.size, q.size), m(p.rot, q.rot), m(p.opacity, q.opacity))
            }
        }
        return Eff(x, y, size, rot, opacity)
    }

    /** Cambia posición, tamaño, giro u opacidad en un instante: sin fotogramas clave cambia el valor fijo; con ellos, crea o actualiza uno. */
    fun edit(local: Long, nx: Float? = null, ny: Float? = null, ns: Float? = null, nr: Float? = null, no: Float? = null) {
        if (kfs.isEmpty()) {
            nx?.let { x = it }; ny?.let { y = it }; ns?.let { size = it }; nr?.let { rot = it }; no?.let { opacity = it }
            return
        }
        val e = eff(local)
        val near = kfs.firstOrNull { Math.abs(it.tMs - local) <= 60 }
        val k = near ?: Kf(local, e.x, e.y, e.size, e.rot, e.opacity).also { kfs += it; kfs.sortBy { f -> f.tMs } }
        nx?.let { k.x = it }; ny?.let { k.y = it }; ns?.let { k.size = it }; nr?.let { k.rot = it }; no?.let { k.opacity = it }
    }

    fun copy(newId: Int) = Layer(newId, kind).also {
        it.text = text; it.uri = uri; it.startMs = startMs; it.endMs = endMs; it.x = (x + 0.04f).coerceAtMost(0.95f)
        it.y = (y + 0.04f).coerceAtMost(0.95f); it.size = size; it.rot = rot; it.color = color; it.bg = bg
        it.bold = bold; it.font = font; it.shadow = shadow; it.outline = outline; it.opacity = opacity
        it.animIn = animIn; it.animOut = animOut; it.caption = caption; it.animLoop = animLoop
        for (k in kfs) it.kfs += Kf(k.tMs, k.x, k.y, k.size, k.rot, k.opacity)
    }

    fun toJson() = JSONObject().put("id", id).put("k", kind).put("t", text).put("u", uri).put("s", startMs)
        .put("e", endMs).put("x", x.toDouble()).put("y", y.toDouble()).put("sz", size.toDouble())
        .put("r", rot.toDouble()).put("c", color).put("bg", bg).put("b", bold).put("f", font)
        .put("sh", shadow).put("ol", outline).put("op", opacity.toDouble()).put("ai", animIn).put("ao", animOut).put("cp", caption).put("lp", animLoop).put("kf", JSONArray().also { a -> for (k in kfs) a.put(JSONArray().put(k.tMs).put(k.x.toDouble()).put(k.y.toDouble()).put(k.size.toDouble()).put(k.rot.toDouble()).put(k.opacity.toDouble())) })

    companion object {
        const val KIND_TEXT = 0
        const val KIND_STICKER = 1
        const val KIND_IMAGE = 2
        fun from(o: JSONObject) = Layer(o.getInt("id"), o.getInt("k")).also {
            it.text = o.optString("t"); it.uri = o.optString("u"); it.startMs = o.optLong("s"); it.endMs = o.optLong("e", 3000)
            it.x = o.optDouble("x", 0.5).toFloat(); it.y = o.optDouble("y", 0.5).toFloat()
            it.size = o.optDouble("sz", 0.1).toFloat(); it.rot = o.optDouble("r").toFloat()
            it.color = o.optInt("c", -1); it.bg = o.optInt("bg"); it.bold = o.optBoolean("b", true)
            it.font = o.optInt("f"); it.shadow = o.optBoolean("sh", true); it.outline = o.optBoolean("ol")
            it.opacity = o.optDouble("op", 1.0).toFloat(); it.animIn = o.optInt("ai"); it.animOut = o.optInt("ao"); it.caption = o.optBoolean("cp"); it.animLoop = o.optInt("lp")
            o.optJSONArray("kf")?.let { a -> for (i in 0 until a.length()) { val r = a.getJSONArray(i); it.kfs += Kf(r.getLong(0), r.getDouble(1).toFloat(), r.getDouble(2).toFloat(), r.getDouble(3).toFloat(), r.getDouble(4).toFloat(), r.getDouble(5).toFloat()) } }
        }
    }
}

/** Pista de audio: música, efectos o narración, colocada en un instante de la línea de tiempo. */
class Track(var id: Int, var uri: String, var name: String, var srcMs: Long, var voice: Boolean) {
    var startMs = 0L
    var inMs = 0L
    var outMs = srcMs
    var volume = 1f
    var fadeInMs = 0L
    var fadeOutMs = 0L
    var clean = 0
    var level = false

    fun lenMs() = (outMs - inMs).coerceAtLeast(Clip.MIN_MS)

    fun copy(newId: Int) = Track(newId, uri, name, srcMs, voice).also {
        it.startMs = startMs; it.inMs = inMs; it.outMs = outMs; it.volume = volume
        it.fadeInMs = fadeInMs; it.fadeOutMs = fadeOutMs; it.clean = clean; it.level = level
    }

    fun toJson() = JSONObject().put("id", id).put("u", uri).put("n", name).put("src", srcMs).put("v", voice)
        .put("s", startMs).put("in", inMs).put("out", outMs).put("vol", volume.toDouble())
        .put("fi", fadeInMs).put("fo", fadeOutMs).put("cl", clean).put("lv", level)

    companion object {
        fun from(o: JSONObject) = Track(o.getInt("id"), o.getString("u"), o.optString("n"), o.getLong("src"), o.optBoolean("v")).also {
            it.startMs = o.optLong("s"); it.inMs = o.optLong("in"); it.outMs = o.optLong("out", it.srcMs)
            it.volume = o.optDouble("vol", 1.0).toFloat(); it.fadeInMs = o.optLong("fi"); it.fadeOutMs = o.optLong("fo"); it.clean = o.optInt("cl"); it.level = o.optBoolean("lv")
        }
    }
}

/** Todo lo que define una edición. Se guarda como JSON para deshacer y para el borrador automático. */
class Project {
    val clips = ArrayList<Clip>()
    val layers = ArrayList<Layer>()
    val tracks = ArrayList<Track>()

    var filter = 0
    var filterAmount = 100       // 0..100
    var brightness = 0           // -100..100
    var contrast = 0
    var saturation = 0
    var warmth = 0
    var tint = 0
    var fade = 0                 // 0..100 negros levantados
    var vignette = 0             // 0..100 (solo vista; en la exportación se aproxima con el contraste)
    var aspect = 0               // índice de Aspects.NAMES
    var fill = false             // true = llenar el lienzo recortando; false = ajustar con bandas
    var fadeInOut = false        // fundido a negro al inicio y al final
    var grain = 0                // grano de película 0..100
    var bars = false             // barras de cine
    private var nextId = 1

    fun newId() = nextId++

    fun totalMs() = clips.sumOf { it.lenMs() }

    fun clipStart(i: Int): Long {
        var t = 0L
        for (k in 0 until i) t += clips[k].lenMs()
        return t
    }

    /** Índice del fragmento que contiene el instante t y el tiempo dentro del fragmento (ya con velocidad). */
    fun locate(t: Long): Pair<Int, Long> {
        var acc = 0L
        for (i in clips.indices) {
            val len = clips[i].lenMs()
            if (t < acc + len || i == clips.lastIndex) return Pair(i, (t - acc).coerceIn(0L, len))
            acc += len
        }
        return Pair(0, 0L)
    }

    /** Posición dentro del archivo original para un instante de la línea de tiempo. */
    fun sourceMs(i: Int, local: Long): Long {
        val c = clips[i]
        return (c.inMs + local * c.speed).toLong().coerceIn(c.inMs, c.outMs)
    }

    /** Tamaño del lienzo en proporción; con "original" sigue al primer fragmento. */
    fun canvasRatio(): Float {
        val r = Aspects.RATIOS[aspect]
        if (r > 0f) return r
        val c = clips.firstOrNull() ?: return 16f / 9f
        return c.dispW().toFloat() / c.dispH()
    }

    fun toJson(): String {
        val o = JSONObject()
        o.put("clips", JSONArray().also { a -> clips.forEach { a.put(it.toJson()) } })
        o.put("layers", JSONArray().also { a -> layers.forEach { a.put(it.toJson()) } })
        o.put("tracks", JSONArray().also { a -> tracks.forEach { a.put(it.toJson()) } })
        o.put("flt", filter).put("fa", filterAmount).put("br", brightness).put("co", contrast)
            .put("sa", saturation).put("wa", warmth).put("ti", tint).put("fd", fade).put("vg", vignette)
            .put("as", aspect).put("fill", fill).put("fio", fadeInOut).put("gr", grain).put("bars", bars).put("next", nextId)
        return o.toString()
    }

    fun load(json: String) {
        val o = JSONObject(json)
        clips.clear(); layers.clear(); tracks.clear()
        o.optJSONArray("clips")?.let { for (i in 0 until it.length()) clips += Clip.from(it.getJSONObject(i)) }
        o.optJSONArray("layers")?.let { for (i in 0 until it.length()) layers += Layer.from(it.getJSONObject(i)) }
        o.optJSONArray("tracks")?.let { for (i in 0 until it.length()) tracks += Track.from(it.getJSONObject(i)) }
        filter = o.optInt("flt"); filterAmount = o.optInt("fa", 100); brightness = o.optInt("br"); contrast = o.optInt("co")
        saturation = o.optInt("sa"); warmth = o.optInt("wa"); tint = o.optInt("ti"); fade = o.optInt("fd")
        vignette = o.optInt("vg"); aspect = o.optInt("as"); fill = o.optBoolean("fill"); fadeInOut = o.optBoolean("fio"); grain = o.optInt("gr"); bars = o.optBoolean("bars")
        nextId = maxOf(o.optInt("next", 1), 1 + (clips.maxOfOrNull { it.id } ?: 0), 1 + (layers.maxOfOrNull { it.id } ?: 0),
            1 + (tracks.maxOfOrNull { it.id } ?: 0))
    }
}

object Aspects {
    val NAMES = arrayOf("Original", "9:16 vertical", "16:9 horizontal", "1:1 cuadrado", "4:5 retrato", "3:4", "21:9 cine")
    val RATIOS = floatArrayOf(0f, 9f / 16f, 16f / 9f, 1f, 4f / 5f, 3f / 4f, 21f / 9f)
}
