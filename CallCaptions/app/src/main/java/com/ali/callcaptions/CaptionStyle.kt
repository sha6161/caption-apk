package com.ali.callcaptions

import android.content.Context

/** Caption look, saved on the phone and shared by the overlay and the main screen. */
object CaptionStyle {
    const val TOP = "top"
    const val MIDDLE = "middle"
    const val BOTTOM = "bottom"
    const val CUSTOM = "custom"

    private const val MIN = 0.7f
    private const val MAX = 2.0f
    private const val STEP = 0.15f

    /** Called when anything changes (overlay re-draws itself). */
    var onChange: (() -> Unit)? = null

    private fun p(c: Context) = c.applicationContext.getSharedPreferences("cc", Context.MODE_PRIVATE)

    fun size(c: Context): Float = p(c).getFloat("size", 1f).coerceIn(MIN, MAX)
    fun transparent(c: Context): Boolean = p(c).getBoolean("transparent", false)
    fun position(c: Context): String = p(c).getString("pos", CUSTOM) ?: CUSTOM
    /** Top offset in px for CUSTOM position (-1 = not set). */
    fun customY(c: Context): Int = p(c).getInt("y", -1)

    fun bigger(c: Context) = setSize(c, size(c) + STEP)
    fun smaller(c: Context) = setSize(c, size(c) - STEP)

    fun setSize(c: Context, v: Float) {
        p(c).edit().putFloat("size", v.coerceIn(MIN, MAX)).apply(); onChange?.invoke()
    }

    fun setTransparent(c: Context, v: Boolean) {
        p(c).edit().putBoolean("transparent", v).apply(); onChange?.invoke()
    }

    fun setPosition(c: Context, pos: String) {
        p(c).edit().putString("pos", pos).apply(); onChange?.invoke()
    }

    /** Remember where the user dragged the box (no redraw needed). */
    fun setCustomY(c: Context, y: Int) {
        p(c).edit().putString("pos", CUSTOM).putInt("y", y).apply()
    }

    fun sizeLabel(c: Context) = "${(size(c) * 100).toInt()}%"
}
