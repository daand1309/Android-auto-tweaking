package com.daand.drivemusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * The fuel gauge on the home header, drawn like the battery in a car maker's app: a solid dark body with a
 * small tip, filled in soft grey - amber under 25%, red under 12%.
 */
class FuelBarView(context: Context) : View(context) {
    /** 0..100, or null when unknown (an empty body). */
    var pct: Int? = null
        set(v) { field = v?.coerceIn(0, 100); contentDescription = v?.let { "Fuel $it percent" } ?: "Fuel unknown"; invalidate() }
    private val d = resources.displayMetrics.density
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val inner = RectF()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((40 * d).toInt(), (18 * d).toInt())

    private val tipRect = RectF()

    override fun onDraw(canvas: Canvas) {
        val tip = 3 * d
        r.set(0f, 0f, width - tip - 1 * d, height.toFloat())
        body.color = BODY
        canvas.drawRoundRect(r, 4 * d, 4 * d, body)
        // The tip, like a battery's: a small rounded nub on the right.
        tipRect.set(r.right + 1 * d, height * 0.32f, width.toFloat(), height * 0.68f)
        canvas.drawRoundRect(tipRect, 1.2f * d, 1.2f * d, body)
        val p = pct ?: return
        fill.color = colorFor(p)
        inner.set(r.left + 3 * d, r.top + 3 * d, r.right - 3 * d, r.bottom - 3 * d)
        inner.right = inner.left + (inner.width() * p / 100f).coerceAtLeast(2 * d)
        canvas.drawRoundRect(inner, 2 * d, 2 * d, fill)
    }

    companion object {
        /** The body: a dark grey a step lighter than the background. */
        private const val BODY = 0xFF3A3B3E.toInt()
        /** The fill and the number beside it: soft grey, like the rest of the header's quiet text. */
        const val QUIET = 0xFFB4B5B8.toInt()
        fun colorFor(pct: Int) = when { pct < 12 -> CarDash.HOT; pct < 25 -> DriveCar.AMBER; else -> QUIET }
    }
}
