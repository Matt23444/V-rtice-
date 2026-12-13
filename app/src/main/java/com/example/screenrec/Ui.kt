package com.example.screenrec

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Sistema de diseño de Vórtice: minimalista, oscuro por defecto y claro si el teléfono está en tema claro.
 * Todo se dibuja con vistas normales (sin librerías de interfaz pesadas) para que abrir y mover
 * pantallas sea instantáneo incluso en teléfonos modestos.
 *
 * Uso: val c = Ui.colors(context); luego Ui.primary(...), Ui.tonal(...), Ui.card(...), etc.
 */
object Ui {

    class Colors(
        val dark: Boolean,
        val bg: Int,        // fondo de pantalla
        val surface: Int,   // tarjetas
        val surface2: Int,  // elementos sobre tarjetas (botones tonales, chips)
        val text: Int,
        val dim: Int,       // texto secundario
        val accent: Int,
        val onAccent: Int,
        val danger: Int,
        val line: Int,
    )

    private val DARK = Colors(
        dark = true,
        bg = 0xFF0B0D10.toInt(), surface = 0xFF14171C.toInt(), surface2 = 0xFF1F242B.toInt(),
        text = 0xFFE8EAED.toInt(), dim = 0xFF9AA0A6.toInt(),
        accent = 0xFF7AA2FF.toInt(), onAccent = 0xFF0B0D10.toInt(),
        danger = 0xFFFF5C5C.toInt(), line = 0xFF262B33.toInt(),
    )
    private val LIGHT = Colors(
        dark = false,
        bg = 0xFFF6F7F9.toInt(), surface = 0xFFFFFFFF.toInt(), surface2 = 0xFFEBEDF1.toInt(),
        text = 0xFF14171C.toInt(), dim = 0xFF5F6368.toInt(),
        accent = 0xFF2F5BFF.toInt(), onAccent = 0xFFFFFFFF.toInt(),
        danger = 0xFFD93025.toInt(), line = 0xFFDDE0E6.toInt(),
    )

    /** Colores según el tema actual del sistema (claro u oscuro). */
    fun colors(c: Context): Colors {
        val night = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return if (night == Configuration.UI_MODE_NIGHT_NO) LIGHT else DARK
    }

    fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density + 0.5f).toInt()
    fun dpf(c: Context, v: Float): Float = v * c.resources.displayMetrics.density

    fun round(color: Int, radiusPx: Float, strokeColor: Int = 0, strokePx: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx
        if (strokePx > 0) setStroke(strokePx, strokeColor)
    }

    private fun ripple(base: android.graphics.drawable.Drawable, color: Int) =
        RippleDrawable(ColorStateList.valueOf(color and 0x33FFFFFF or 0x22000000), base, null)

    // ------------------------------------------------------------ texto

    fun title(c: Context, text: String, sizeSp: Float = 28f) = TextView(c).apply {
        this.text = text
        setTextColor(colors(c).text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = -0.01f
    }

    fun body(c: Context, text: String, sizeSp: Float = 14f, dim: Boolean = false) = TextView(c).apply {
        this.text = text
        setTextColor(if (dim) colors(c).dim else colors(c).text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setLineSpacing(0f, 1.15f)
    }

    /** Título pequeño de sección, en mayúsculas y con color atenuado. */
    fun label(c: Context, text: String) = TextView(c).apply {
        this.text = text.uppercase()
        setTextColor(colors(c).dim)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        letterSpacing = 0.12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    // ------------------------------------------------------------ contenedores y botones

    /** Tarjeta vertical redondeada. Se le añaden hijos con addView. */
    fun card(c: Context, padDp: Int = 16) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        val k = colors(c)
        background = round(k.surface, dpf(c, 20f), k.line, 1)
        val p = dp(c, padDp)
        setPadding(p, p, p, p)
    }

    private fun baseButton(c: Context, text: String, bg: Int, fg: Int, onClick: () -> Unit) = Button(c).apply {
        this.text = text
        isAllCaps = false
        setTextColor(fg)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        stateListAnimator = null
        elevation = 0f
        minHeight = 0
        minimumHeight = dp(c, 48)
        setPadding(dp(c, 18), dp(c, 8), dp(c, 18), dp(c, 8))
        background = ripple(round(bg, dpf(c, 14f)), fg)
        setOnClickListener { onClick() }
    }

    /** Botón principal (color de acento). */
    fun primary(c: Context, text: String, onClick: () -> Unit): Button {
        val k = colors(c)
        return baseButton(c, text, k.accent, k.onAccent, onClick)
    }

    /** Botón de acción peligrosa o de grabar (rojo). */
    fun danger(c: Context, text: String, onClick: () -> Unit): Button {
        val k = colors(c)
        return baseButton(c, text, k.danger, Color.WHITE, onClick)
    }

    /** Botón secundario (gris suave). */
    fun tonal(c: Context, text: String, onClick: () -> Unit): Button {
        val k = colors(c)
        return baseButton(c, text, k.surface2, k.text, onClick)
    }

    /** Fila de ajuste: nombre a la izquierda y valor a la derecha; un toque cambia el valor. */
    fun settingRow(c: Context, name: String, value: String, onClick: () -> Unit): LinearLayout {
        val k = colors(c)
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(c, 4), dp(c, 12), dp(c, 4), dp(c, 12))
            background = ripple(round(Color.TRANSPARENT, dpf(c, 12f)), k.text)
            setOnClickListener { onClick() }
        }
        row.addView(TextView(c).apply {
            text = name
            setTextColor(k.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(c).apply {
            tag = "value"
            text = value
            setTextColor(k.accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        return row
    }

    /** Cambia el texto del valor de una fila creada con settingRow. */
    fun setRowValue(row: View, value: String) {
        row.findViewWithTag<TextView>("value")?.text = value
    }

    /** Separador fino entre filas. */
    fun divider(c: Context) = View(c).apply {
        setBackgroundColor(colors(c).line)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    fun space(c: Context, h: Int) = View(c).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, h))
    }
}
