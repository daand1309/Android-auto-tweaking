package com.daand.drivemusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** The fuel gauge on the home header: a slim rounded bar, amber under 25%, red under 12%. */
class FuelBarView(context: Context) : View(context) {
    /** 0..100, or null when unknown (an empty outline). */
    var pct: Int? = null
        set(v) { field = v?.coerceIn(0, 100); contentDescription = v?.let { "Fuel $it percent" } ?: "Fuel unknown"; invalidate() }
    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((34 * d).toInt(), (14 * d).toInt())

    override fun onDraw(canvas: Canvas) {
        val pad = 1.5f * d
        r.set(pad, pad, width - pad, height - pad)
        track.style = Paint.Style.STROKE; track.strokeWidth = 1.5f * d; track.color = Style.TEXT2
        canvas.drawRoundRect(r, 3 * d, 3 * d, track)
        val p = pct ?: return
        fill.color = colorFor(p)
        val inner = RectF(r.left + 2 * d, r.top + 2 * d, r.right - 2 * d, r.bottom - 2 * d)
        inner.right = inner.left + (inner.width() * p / 100f).coerceAtLeast(2 * d)
        canvas.drawRoundRect(inner, 1.5f * d, 1.5f * d, fill)
    }

    companion object {
        fun colorFor(pct: Int) = when { pct < 12 -> CarDash.HOT; pct < 25 -> DriveCar.AMBER; else -> Style.TEXT }
    }
}
