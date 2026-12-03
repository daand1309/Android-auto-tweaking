package com.daand.drivemusic

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * Thin line icons, one stroke weight and one colour, in place of emoji (which come in every colour and
 * style the phone likes): the calm look of a car's own screen. Drawn on a 24 x 24 grid, scaled to the bounds.
 */
class LineIcon(private val kind: Kind, color: Int, private val strokeDp: Float = 1.7f) : Drawable() {
    enum class Kind { PLAY, STOP, MIC, PIN, CHART, CLOCK, WARN, WRENCH, CAR }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; this.color = color
    }
    private val path = Path()
    private val oval = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()) / 24f
        canvas.save()
        canvas.translate(b.exactCenterX() - 12 * s, b.exactCenterY() - 12 * s)
        canvas.scale(s, s)
        // Stroke in grid units, so it is [strokeDp] dp on screen whatever the icon size.
        paint.strokeWidth = strokeDp * 24f / maxOf(1f, minOf(b.width(), b.height()) / density())
        path.reset()
        when (kind) {
            Kind.PLAY -> { path.moveTo(8f, 5.5f); path.lineTo(18.5f, 12f); path.lineTo(8f, 18.5f); path.close() }
            Kind.STOP -> { oval.set(6.5f, 6.5f, 17.5f, 17.5f); path.addRoundRect(oval, 2f, 2f, Path.Direction.CW) }
            Kind.MIC -> {
                oval.set(9f, 3.5f, 15f, 14.5f); path.addRoundRect(oval, 3f, 3f, Path.Direction.CW)
                path.moveTo(6f, 11.5f); path.cubicTo(6f, 19.5f, 18f, 19.5f, 18f, 11.5f)
                path.moveTo(12f, 17.5f); path.lineTo(12f, 20.5f)
            }
            Kind.PIN -> {
                path.moveTo(12f, 21f); path.cubicTo(7f, 15.5f, 5f, 12.5f, 5f, 9.5f)
                path.cubicTo(5f, 5.4f, 8.2f, 3f, 12f, 3f); path.cubicTo(15.8f, 3f, 19f, 5.4f, 19f, 9.5f)
                path.cubicTo(19f, 12.5f, 17f, 15.5f, 12f, 21f); path.close()
                path.addCircle(12f, 9.5f, 2.5f, Path.Direction.CW)
            }
            Kind.CHART -> {
                path.moveTo(4f, 20f); path.lineTo(20f, 20f)
                path.moveTo(7f, 16.5f); path.lineTo(7f, 12f)
                path.moveTo(12f, 16.5f); path.lineTo(12f, 6f)
                path.moveTo(17f, 16.5f); path.lineTo(17f, 9.5f)
            }
            Kind.CLOCK -> {
                path.addCircle(12f, 12f, 8.5f, Path.Direction.CW)
                path.moveTo(12f, 7.5f); path.lineTo(12f, 12f); path.lineTo(15f, 14f)
            }
            Kind.WARN -> {
                path.moveTo(12f, 4f); path.lineTo(21f, 19.5f); path.lineTo(3f, 19.5f); path.close()
                path.moveTo(12f, 10f); path.lineTo(12f, 14f)
                path.moveTo(12f, 16.8f); path.lineTo(12f, 16.9f)
            }
            Kind.WRENCH -> {
                // A spanner, corner to corner: an open jaw top right, the handle down to the bottom left.
                path.moveTo(5f, 19f); path.lineTo(12.6f, 11.4f)
                path.moveTo(12.6f, 11.4f); path.cubicTo(11.6f, 8.4f, 13.6f, 4.8f, 17.2f, 4.6f)
                path.lineTo(15f, 7.6f); path.lineTo(16.4f, 9.6f); path.lineTo(19.4f, 6.8f)
                path.cubicTo(19.6f, 10.4f, 16f, 12.4f, 12.6f, 11.4f)
            }
            Kind.CAR -> {
                // Side view: body, glasshouse, two wheels.
                path.moveTo(3.5f, 16f); path.lineTo(3.5f, 13f); path.lineTo(6.5f, 12f); path.lineTo(9f, 8.5f)
                path.lineTo(15.5f, 8.5f); path.lineTo(18.5f, 12f); path.lineTo(20.5f, 12.8f); path.lineTo(20.5f, 16f)
                path.moveTo(9.5f, 16f); path.lineTo(14.5f, 16f)
                path.moveTo(6.5f, 12f); path.lineTo(18.5f, 12f)
                path.addCircle(7.5f, 16.5f, 2f, Path.Direction.CW)
                path.addCircle(16.5f, 16.5f, 2f, Path.Direction.CW)
            }
        }
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    private fun density() = android.content.res.Resources.getSystem().displayMetrics.density

    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth() = (24 * density()).toInt()
    override fun getIntrinsicHeight() = (24 * density()).toInt()
}
