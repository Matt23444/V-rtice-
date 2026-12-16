package com.example.screenrec

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/** El editor siempre es oscuro, como cualquier editor de video: la imagen se juzga mejor así. */
object EdTheme {
    val k = Ui.Colors(
        dark = true,
        bg = 0xFF0A0A0F.toInt(), surface = 0xFF13131A.toInt(), surface2 = 0xFF1E1E29.toInt(),
        text = 0xFFEDEDF2.toInt(), dim = 0xFF9A9AAE.toInt(),
        accent = 0xFF8B5CF6.toInt(), onAccent = 0xFFFFFFFF.toInt(),
        danger = 0xFFFF5C7A.toInt(), line = 0xFF2A2A38.toInt()
    )
}

/** Piezas de interfaz reutilizables del editor. */
object EdUi {
    private val k get() = EdTheme.k

    fun dp(c: Context, v: Int) = Ui.dp(c, v)

    fun round(color: Int, r: Float, stroke: Int = 0, strokePx: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = r
        if (strokePx > 0) setStroke(strokePx, stroke)
    }

    fun text(c: Context, t: String, sp: Float = 13f, color: Int = k.text, bold: Boolean = false) = TextView(c).apply {
        text = t
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun space(c: Context, h: Int) = View(c).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(c, h)) }

    fun section(c: Context, t: String) = text(c, t.uppercase(), 11f, k.dim, true).apply {
        letterSpacing = 0.08f
        setPadding(dp(c, 2), dp(c, 10), 0, dp(c, 4))
    }

    fun pill(c: Context, t: String, active: Boolean, onClick: () -> Unit) = TextView(c).apply {
        text = t
        gravity = Gravity.CENTER
        setTextColor(if (active) k.onAccent else k.text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = round(if (active) k.accent else k.surface2, dp(c, 18).toFloat())
        setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8))
        setOnClickListener { onClick() }
    }

    /** Fila horizontal de opciones; la elegida se resalta. */
    fun chips(c: Context, names: List<String>, selected: Int, onPick: (Int) -> Unit): View {
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(c, 2), dp(c, 2), dp(c, 2), dp(c, 6)) }
        for ((i, n) in names.withIndex()) {
            row.addView(pill(c, n, i == selected) { onPick(i) }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(c, 8) })
        }
        return HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    /** Selector de color. Si `none` es verdadero, el primer círculo significa "sin color" y devuelve 0. */
    fun swatches(c: Context, colors: IntArray, selected: Int, none: Boolean, onPick: (Int) -> Unit): View {
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(c, 2), dp(c, 4), dp(c, 2), dp(c, 8)) }
        val all = if (none) intArrayOf(0) + colors else colors
        for (col in all) {
            val on = col == selected
            val v = TextView(c).apply {
                gravity = Gravity.CENTER
                if (col == 0) { text = "∅"; setTextColor(k.dim) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (col == 0) k.surface2 else col)
                    setStroke(dp(c, if (on) 3 else 1), if (on) Color.WHITE else k.line)
                }
                setOnClickListener { onPick(col) }
            }
            row.addView(v, LinearLayout.LayoutParams(dp(c, 34), dp(c, 34)).apply { rightMargin = dp(c, 10) })
        }
        return HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    fun slider(
        c: Context, label: String, min: Int, max: Int, value: Int, fmt: (Int) -> String,
        onStart: () -> Unit = {}, onChange: (Int) -> Unit, onEnd: () -> Unit = {}
    ): View {
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(c, 2), dp(c, 4), dp(c, 2), dp(c, 2)) }
        val head = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(text(c, label, 13f, k.dim), LinearLayout.LayoutParams(0, -2, 1f))
        val v = text(c, fmt(value), 13f, k.accent, true)
        head.addView(v)
        box.addView(head)
        val bar = SeekBar(c).apply {
            this.max = max - min
            progress = value - min
            progressTintList = ColorStateList.valueOf(k.accent)
            thumbTintList = ColorStateList.valueOf(k.accent)
            progressBackgroundTintList = ColorStateList.valueOf(k.line)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    v.text = fmt(min + p)
                    onChange(min + p)
                }
                override fun onStartTrackingTouch(s: SeekBar?) = onStart()
                override fun onStopTrackingTouch(s: SeekBar?) = onEnd()
            })
        }
        box.addView(bar, LinearLayout.LayoutParams(-1, dp(c, 34)))
        return box
    }

    fun toggle(c: Context, label: String, on: Boolean, onChange: (Boolean) -> Unit): View {
        var state = on
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(c, 2), dp(c, 8), dp(c, 2), dp(c, 8))
        }
        row.addView(text(c, label, 14f), LinearLayout.LayoutParams(0, -2, 1f))
        val knob = View(c)
        val track = LinearLayout(c).apply { setPadding(dp(c, 3), dp(c, 3), dp(c, 3), dp(c, 3)) }
        fun paint() {
            track.background = round(if (state) k.accent else k.surface2, dp(c, 14).toFloat())
            track.gravity = if (state) Gravity.END else Gravity.START
            knob.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        }
        track.addView(knob, LinearLayout.LayoutParams(dp(c, 22), dp(c, 22)))
        row.addView(track, LinearLayout.LayoutParams(dp(c, 52), dp(c, 28)))
        paint()
        row.setOnClickListener { state = !state; paint(); onChange(state) }
        return row
    }

    /** Botón de la barra de herramientas: símbolo en un círculo y nombre debajo. */
    fun tool(c: Context, glyph: String, label: String, active: Boolean = false, danger: Boolean = false, onClick: () -> Unit): View {
        val col = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(c, 4), dp(c, 6), dp(c, 4), dp(c, 4))
            setOnClickListener { onClick() }
        }
        val g = TextView(c).apply {
            text = glyph
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(if (active) k.onAccent else if (danger) k.danger else k.text)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (active) k.accent else k.surface2)
            }
        }
        col.addView(g, LinearLayout.LayoutParams(dp(c, 42), dp(c, 42)))
        col.addView(text(c, label, 10.5f, if (active) k.accent else k.dim).apply {
            gravity = Gravity.CENTER
            maxLines = 1
        }, LinearLayout.LayoutParams(dp(c, 62), -2).apply { topMargin = dp(c, 3) })
        col.layoutParams = LinearLayout.LayoutParams(dp(c, 66), -2)
        return col
    }
}
