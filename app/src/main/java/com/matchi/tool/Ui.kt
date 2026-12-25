package com.matchi.tool

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

object Ui {
    val bg = Color.parseColor("#0A1226")
    val card = 0x0FFFFFFF
    val cardStroke = 0x1CFFFFFF
    val inner = Color.parseColor("#0A1120")
    val innerStroke = Color.parseColor("#1A2842")
    val divider = Color.parseColor("#16223A")
    val text = Color.parseColor("#F5F8FF")
    val muted = Color.parseColor("#8FA3C2")
    val blue = Color.parseColor("#1478F0")
    val blueLight = Color.parseColor("#5DB0FF")
    val green = Color.parseColor("#7ED348")
    val ok = Color.parseColor("#2EE09A")
    val warn = Color.parseColor("#F5B84B")
    val bad = Color.parseColor("#FF6B7A")

    fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density + 0.5f).toInt()
    fun dpf(c: Context, v: Float): Float = v * c.resources.displayMetrics.density

    fun rounded(c: Context, fill: Int, stroke: Int = 0, radiusDp: Float = 16f, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dpf(c, radiusDp)
            if (stroke != 0) setStroke(dp(c, strokeDp), stroke)
        }

    fun withRipple(c: Context, content: Drawable, radiusDp: Float): Drawable =
        RippleDrawable(ColorStateList.valueOf(0x28FFFFFF), content, rounded(c, Color.WHITE, 0, radiusDp))

    fun label(c: Context, s: String, sp: Float, color: Int, bold: Boolean = false): TextView = TextView(c).apply {
        text = s
        textSize = sp
        setTextColor(color)
        typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.BOLD) else Typeface.DEFAULT
        includeFontPadding = false
    }

    fun icon(c: Context, res: Int, tint: Int, sizeDp: Int): ImageView = ImageView(c).apply {
        setImageResource(res)
        setColorFilter(tint)
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
    }

    fun iconTile(c: Context, res: Int, tint: Int, fill: Int, sizeDp: Int = 40): FrameLayout = FrameLayout(c).apply {
        background = rounded(c, fill, 0, 12f)
        addView(icon(c, res, tint, sizeDp / 2 + 2).also {
            it.layoutParams = FrameLayout.LayoutParams(dp(c, sizeDp / 2 + 2), dp(c, sizeDp / 2 + 2), Gravity.CENTER)
        })
        layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
    }

    fun pill(c: Context, s: String, textColor: Int, fill: Int, stroke: Int): TextView = label(c, s, 12f, textColor, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(c, 11), dp(c, 5), dp(c, 11), dp(c, 5))
        background = rounded(c, fill, stroke, 20f)
    }

    fun lp(w: Int, h: Int, top: Int = 0, c: Context? = null): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h).apply { if (c != null) topMargin = dp(c, top) }
}

class GlowLayout(c: Context) : FrameLayout(c) {
    init { setBackgroundColor(Ui.bg) }
}

class StatusPill(c: Context) : LinearLayout(c) {
    private val dot = View(c)
    private val txt = Ui.label(c, "", 12f, Ui.ok, true)
    init {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.dp(c, 11), Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6))
        addView(dot, LinearLayout.LayoutParams(Ui.dp(c, 8), Ui.dp(c, 8)).apply { rightMargin = Ui.dp(c, 7) })
        addView(txt)
        set("Starting…", Ui.muted)
    }
    fun set(s: String, color: Int) {
        txt.text = s
        txt.setTextColor(color)
        dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        background = Ui.rounded(context, Color.argb(36, Color.red(color), Color.green(color), Color.blue(color)),
            Color.argb(90, Color.red(color), Color.green(color), Color.blue(color)), 20f)
    }
}
