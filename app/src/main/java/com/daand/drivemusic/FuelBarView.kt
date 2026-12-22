package com.daand.drivemusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** The fuel level on the home screen: a slim line, white - amber under 25%, red under 12%. As wide as it's laid out. */
class FuelBarView(context: Context) : View(context) {
    /** 0..100, or null when unknown (an empty line). */
    var pct: Int? = null
        set(v) { field = v?.coerceIn(0, 100); contentDescription = v?.let { "Fuel $it percent" } ?: "Fuel unknown"; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        paint.color = 0x33FFFFFF
        canvas.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, paint)
        val p = pct ?: return
        paint.color = colorFor(p)
        canvas.drawRoundRect(0f, 0f, (width * p / 100f).coerceAtLeast(h), h, h / 2, h / 2, paint)
    }

    companion object {
        fun colorFor(pct: Int) = when { pct < 12 -> CarDash.HOT; pct < 25 -> DriveCar.AMBER; else -> Style.TEXT }
    }
}
