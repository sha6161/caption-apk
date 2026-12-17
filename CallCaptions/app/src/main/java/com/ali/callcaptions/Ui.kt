package com.ali.callcaptions

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/** Small design system so every screen looks the same. */
object Ui {
    val BG_TOP = Color.parseColor("#0B1020")
    val BG_BOTTOM = Color.parseColor("#1A1240")
    val CARD = Color.parseColor("#151B33")
    val CARD_STROKE = Color.parseColor("#262F55")
    val TEXT = Color.parseColor("#F4F6FF")
    val MUTED = Color.parseColor("#9AA3C7")
    val ACCENT_A = Color.parseColor("#7C5CFF")
    val ACCENT_B = Color.parseColor("#00C2FF")
    val GREEN = Color.parseColor("#34D399")
    val RED = Color.parseColor("#F87171")
    val AMBER = Color.parseColor("#FBBF24")
    val ZH_A = Color.parseColor("#F43F5E")
    val ZH_B = Color.parseColor("#FB923C")
    val EN_A = Color.parseColor("#3B82F6")
    val EN_B = Color.parseColor("#06B6D4")

    fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    fun Context.dpf(v: Int) = v * resources.displayMetrics.density

    fun background(): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(BG_TOP, BG_BOTTOM))

    fun Context.rounded(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dpf(radiusDp)
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    fun Context.gradient(a: Int, b: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(a, b)).apply {
            cornerRadius = dpf(radiusDp)
        }

    fun Activity.styleWindow() {
        window.statusBarColor = BG_TOP
        window.navigationBarColor = BG_BOTTOM
    }

    fun Context.text(
        s: String, size: Float, color: Int = TEXT, bold: Boolean = false,
    ) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setLineSpacing(0f, 1.15f)
    }

    fun Context.card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, 22, CARD_STROKE)
        setPadding(dp(18), dp(18), dp(18), dp(18))
        elevation = dpf(4)
    }

    /** Big gradient pill button. */
    fun Context.bigButton(label: String, a: Int = ACCENT_A, b: Int = ACCENT_B, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), gradient(a, b, 28), null)
            setPadding(dp(16), dp(15), dp(16), dp(15))
            isClickable = true
            setOnClickListener { onClick() }
        }

    /** Quiet outlined button. */
    fun Context.ghostButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(TEXT)
            background = RippleDrawable(
                ColorStateList.valueOf(Color.argb(40, 255, 255, 255)),
                rounded(Color.argb(20, 255, 255, 255), 28, Color.argb(70, 255, 255, 255)), null
            )
            setPadding(dp(16), dp(13), dp(16), dp(13))
            isClickable = true
            setOnClickListener { onClick() }
        }

    /** Small rounded label like "● ON". */
    fun Context.chip(label: String, color: Int): TextView = TextView(this).apply {
        text = label
        textSize = 12f
        setTextColor(color)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        background = rounded(Color.argb(38, Color.red(color), Color.green(color), Color.blue(color)), 14)
        setPadding(dp(10), dp(4), dp(10), dp(4))
    }

    fun Context.space(hDp: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(hDp))
    }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(w, h)
}
