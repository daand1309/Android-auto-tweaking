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
class LineIcon(val kind: Kind, color: Int, private val strokeDp: Float = 1.7f) : Drawable() {
    enum class Kind {
        PLAY, STOP, MIC, PIN, CHART, CLOCK, WARN, WRENCH, CAR,
        PAUSE, PREV, NEXT, MUSIC, RADIO, SPEAKER, NAV, FUEL, HOME, WORK, PHONE, GAUGE, BATTERY, THERMO,
        PALETTE, CHECK, CLOSE, DOWNLOAD, SAVE, LIST, HELP, SCREEN, PULSE, BOLT, CAP, COMPASS, GEAR,
        SHIELD, REFRESH, SHARE, TRASH, CALENDAR, PERSON, CLOUD, BELL, PLUS, MINUS, CHEVRON, INFO, LOCK, KEY,
        SEARCH, STAR, THUMB_UP, THUMB_DOWN, REPEAT, HAT, SPARK,
        TREE, BUILDING, WATER, BIKE, ROAD, SIGN, LIGHTS, PARKING,
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; this.color = color
    }
    private val path = Path()
    private val oval = RectF()
    /** How much of it has been drawn, 0..1 ([Motion.drawIn]). */
    var drawn = 1f
        set(v) { if (field != v) { field = v; invalidateSelf() } }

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
            Kind.PAUSE -> { path.moveTo(9f, 6f); path.lineTo(9f, 18f); path.moveTo(15f, 6f); path.lineTo(15f, 18f) }
            Kind.PREV -> { path.moveTo(17f, 6f); path.lineTo(9f, 12f); path.lineTo(17f, 18f); path.close(); path.moveTo(7f, 6f); path.lineTo(7f, 18f) }
            Kind.NEXT -> { path.moveTo(7f, 6f); path.lineTo(15f, 12f); path.lineTo(7f, 18f); path.close(); path.moveTo(17f, 6f); path.lineTo(17f, 18f) }
            Kind.MUSIC -> {
                path.moveTo(9f, 17.5f); path.lineTo(9f, 5.5f); path.lineTo(19f, 3.8f); path.lineTo(19f, 15.5f)
                path.addCircle(6.8f, 17.5f, 2.3f, Path.Direction.CW); path.addCircle(16.8f, 15.5f, 2.3f, Path.Direction.CW)
            }
            Kind.RADIO -> {
                oval.set(3.5f, 8f, 20.5f, 20f); path.addRoundRect(oval, 2.5f, 2.5f, Path.Direction.CW)
                path.moveTo(6f, 8f); path.lineTo(16.5f, 3.5f)
                path.addCircle(15.5f, 14f, 2.6f, Path.Direction.CW)
                path.moveTo(7f, 12f); path.lineTo(10f, 12f); path.moveTo(7f, 15.5f); path.lineTo(10f, 15.5f)
            }
            Kind.SPEAKER -> {
                path.moveTo(4f, 9.5f); path.lineTo(7.5f, 9.5f); path.lineTo(12f, 5.5f); path.lineTo(12f, 18.5f); path.lineTo(7.5f, 14.5f)
                path.lineTo(4f, 14.5f); path.close()
                path.moveTo(15.5f, 9f); path.cubicTo(17f, 10.5f, 17f, 13.5f, 15.5f, 15f)
                path.moveTo(18f, 6.5f); path.cubicTo(21f, 9.5f, 21f, 14.5f, 18f, 17.5f)
            }
            Kind.NAV -> { path.moveTo(12f, 3.5f); path.lineTo(19f, 20f); path.lineTo(12f, 16f); path.lineTo(5f, 20f); path.close() }
            Kind.FUEL -> {
                oval.set(4.5f, 4f, 13.5f, 20.5f); path.addRoundRect(oval, 1.8f, 1.8f, Path.Direction.CW)
                path.moveTo(6.8f, 9f); path.lineTo(11.2f, 9f)
                path.moveTo(13.5f, 11f); path.lineTo(15.5f, 11f); path.lineTo(15.5f, 17f); path.cubicTo(15.5f, 18.6f, 18.5f, 18.6f, 18.5f, 17f)
                path.lineTo(18.5f, 8.5f); path.lineTo(16f, 6f)
            }
            Kind.TREE -> { path.addCircle(12f, 9.5f, 6f, Path.Direction.CW); path.moveTo(12f, 21f); path.lineTo(12f, 9.5f); path.moveTo(12f, 13.5f); path.lineTo(14.8f, 11f) }
            Kind.BUILDING -> {
                path.moveTo(4f, 20.5f); path.lineTo(20f, 20.5f); path.moveTo(6f, 20.5f); path.lineTo(6f, 4f); path.lineTo(14f, 4f); path.lineTo(14f, 20.5f)
                path.moveTo(14f, 10f); path.lineTo(18.5f, 10f); path.lineTo(18.5f, 20.5f)
                for (y in 0..2) { path.moveTo(9f, 8f + y * 3.8f); path.lineTo(11f, 8f + y * 3.8f) }
            }
            Kind.WATER -> for (i in 0..2) { val y = 7f + i * 5f; path.moveTo(3.5f, y); path.quadTo(6.3f, y - 3f, 9.2f, y); path.quadTo(12f, y + 3f, 14.8f, y); path.quadTo(17.7f, y - 3f, 20.5f, y) }
            Kind.BIKE -> {
                path.addCircle(6f, 15.5f, 3.6f, Path.Direction.CW); path.addCircle(18f, 15.5f, 3.6f, Path.Direction.CW)
                path.moveTo(6f, 15.5f); path.lineTo(9f, 9f); path.lineTo(15.5f, 9f); path.lineTo(11.5f, 15.5f); path.lineTo(6f, 15.5f)
                path.moveTo(9f, 9f); path.lineTo(11.5f, 15.5f); path.moveTo(18f, 15.5f); path.lineTo(14.8f, 6f); path.lineTo(17.3f, 6f); path.moveTo(7.6f, 6.6f); path.lineTo(10.2f, 6.6f)
            }
            Kind.ROAD -> {
                path.moveTo(9f, 4f); path.lineTo(4f, 20.5f); path.moveTo(15f, 4f); path.lineTo(20f, 20.5f)
                path.moveTo(12f, 4.5f); path.lineTo(12f, 7f); path.moveTo(12f, 10.5f); path.lineTo(12f, 13.5f); path.moveTo(12f, 17f); path.lineTo(12f, 20.5f)
            }
            Kind.SIGN -> { path.addCircle(12f, 8.5f, 5.2f, Path.Direction.CW); path.moveTo(12f, 13.7f); path.lineTo(12f, 21f); path.moveTo(9.3f, 8.5f); path.lineTo(14.7f, 8.5f) }
            Kind.LIGHTS -> {
                oval.set(7.5f, 3f, 16.5f, 21f); path.addRoundRect(oval, 3f, 3f, Path.Direction.CW)
                for (y in 0..2) path.addCircle(12f, 7.2f + y * 4.8f, 1.5f, Path.Direction.CW)
            }
            Kind.PARKING -> {
                oval.set(4f, 4f, 20f, 20f); path.addRoundRect(oval, 3.5f, 3.5f, Path.Direction.CW)
                path.moveTo(9.8f, 16.5f); path.lineTo(9.8f, 7.5f); path.lineTo(12.4f, 7.5f); path.cubicTo(16.2f, 7.5f, 16.2f, 13f, 12.4f, 13f); path.lineTo(9.8f, 13f)
            }
            Kind.HOME -> {
                path.moveTo(3.5f, 11f); path.lineTo(12f, 4f); path.lineTo(20.5f, 11f)
                path.moveTo(6f, 9.5f); path.lineTo(6f, 20f); path.lineTo(18f, 20f); path.lineTo(18f, 9.5f)
                path.moveTo(10f, 20f); path.lineTo(10f, 14.5f); path.lineTo(14f, 14.5f); path.lineTo(14f, 20f)
            }
            Kind.WORK -> {
                oval.set(3.5f, 7.5f, 20.5f, 19.5f); path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
                path.moveTo(9f, 7.5f); path.lineTo(9f, 5f); path.lineTo(15f, 5f); path.lineTo(15f, 7.5f)
                path.moveTo(3.5f, 12.5f); path.lineTo(20.5f, 12.5f)
            }
            Kind.PHONE -> {
                path.moveTo(6f, 4f); path.lineTo(9.5f, 4f); path.lineTo(11f, 8.5f); path.lineTo(8.8f, 10f)
                path.cubicTo(9.8f, 12.2f, 11.8f, 14.2f, 14f, 15.2f); path.lineTo(15.5f, 13f); path.lineTo(20f, 14.5f); path.lineTo(20f, 18f)
                path.cubicTo(20f, 19.2f, 19.2f, 20f, 18f, 20f); path.cubicTo(10.5f, 19.5f, 4.5f, 13.5f, 4f, 6f); path.cubicTo(4f, 4.8f, 4.8f, 4f, 6f, 4f); path.close()
            }
            Kind.GAUGE -> {
                path.moveTo(4.6f, 17.5f); path.cubicTo(1.8f, 10f, 8f, 4.5f, 12f, 4.5f); path.cubicTo(16f, 4.5f, 22.2f, 10f, 19.4f, 17.5f)
                path.moveTo(12f, 14f); path.lineTo(16f, 9f)
                path.addCircle(12f, 14.5f, 1.2f, Path.Direction.CW)
            }
            Kind.BATTERY -> {
                oval.set(3f, 7.5f, 19f, 16.5f); path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
                path.moveTo(21f, 10.5f); path.lineTo(21f, 13.5f)
                path.moveTo(6.5f, 10.5f); path.lineTo(6.5f, 13.5f); path.moveTo(9.5f, 10.5f); path.lineTo(9.5f, 13.5f)
            }
            Kind.THERMO -> {
                path.moveTo(10f, 14f); path.lineTo(10f, 5.5f); path.cubicTo(10f, 3.5f, 14f, 3.5f, 14f, 5.5f); path.lineTo(14f, 14f)
                path.cubicTo(17f, 16f, 15.5f, 20.5f, 12f, 20.5f); path.cubicTo(8.5f, 20.5f, 7f, 16f, 10f, 14f)
                path.moveTo(12f, 16.5f); path.lineTo(12f, 10f)
            }
            Kind.PALETTE -> {
                path.moveTo(12f, 3.5f); path.cubicTo(6.5f, 3.5f, 3.5f, 7.5f, 3.5f, 12f); path.cubicTo(3.5f, 17f, 7.5f, 20.5f, 12f, 20.5f)
                path.cubicTo(13.5f, 20.5f, 14f, 19.5f, 13.3f, 18.3f); path.cubicTo(12.5f, 17f, 13.3f, 15.5f, 15f, 15.5f); path.lineTo(17f, 15.5f)
                path.cubicTo(19.2f, 15.5f, 20.5f, 14f, 20.5f, 12f); path.cubicTo(20.5f, 7f, 16.5f, 3.5f, 12f, 3.5f); path.close()
                path.addCircle(8f, 11f, 1f, Path.Direction.CW); path.addCircle(11f, 7.5f, 1f, Path.Direction.CW); path.addCircle(15.5f, 8.5f, 1f, Path.Direction.CW)
            }
            Kind.CHECK -> { path.moveTo(5f, 12.5f); path.lineTo(10f, 17.5f); path.lineTo(19f, 7f) }
            Kind.CLOSE -> { path.moveTo(6f, 6f); path.lineTo(18f, 18f); path.moveTo(18f, 6f); path.lineTo(6f, 18f) }
            Kind.DOWNLOAD -> {
                path.moveTo(12f, 4f); path.lineTo(12f, 15f); path.moveTo(7.5f, 10.5f); path.lineTo(12f, 15f); path.lineTo(16.5f, 10.5f)
                path.moveTo(5f, 19.5f); path.lineTo(19f, 19.5f)
            }
            Kind.SAVE -> {
                path.moveTo(5f, 4f); path.lineTo(16f, 4f); path.lineTo(20f, 8f); path.lineTo(20f, 20f); path.lineTo(4f, 20f); path.lineTo(4f, 5f)
                path.cubicTo(4f, 4.4f, 4.4f, 4f, 5f, 4f); path.close()
                path.moveTo(8f, 4f); path.lineTo(8f, 8.5f); path.lineTo(15f, 8.5f); path.lineTo(15f, 4f)
                path.moveTo(7.5f, 20f); path.lineTo(7.5f, 13.5f); path.lineTo(16.5f, 13.5f); path.lineTo(16.5f, 20f)
            }
            Kind.LIST -> {
                for (y in floatArrayOf(6.5f, 12f, 17.5f)) { path.moveTo(9f, y); path.lineTo(20f, y); path.moveTo(4.5f, y); path.lineTo(4.6f, y) }
            }
            Kind.HELP -> {
                path.addCircle(12f, 12f, 8.5f, Path.Direction.CW)
                path.moveTo(9.5f, 9.5f); path.cubicTo(9.5f, 6.5f, 14.5f, 6.5f, 14.5f, 9.5f); path.cubicTo(14.5f, 11.5f, 12f, 11.5f, 12f, 13.8f)
                path.moveTo(12f, 16.8f); path.lineTo(12f, 16.9f)
            }
            Kind.SCREEN -> {
                oval.set(3f, 4.5f, 21f, 16.5f); path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
                path.moveTo(8.5f, 20f); path.lineTo(15.5f, 20f); path.moveTo(12f, 16.5f); path.lineTo(12f, 20f)
            }
            Kind.PULSE -> { path.moveTo(3f, 12.5f); path.lineTo(7.5f, 12.5f); path.lineTo(10f, 6f); path.lineTo(14f, 18.5f); path.lineTo(16.5f, 12.5f); path.lineTo(21f, 12.5f) }
            Kind.BOLT -> { path.moveTo(13.5f, 3f); path.lineTo(5.5f, 13.5f); path.lineTo(11.5f, 13.5f); path.lineTo(10.5f, 21f); path.lineTo(18.5f, 10.5f); path.lineTo(12.5f, 10.5f); path.close() }
            Kind.CAP -> {
                path.moveTo(2.5f, 9.5f); path.lineTo(12f, 5f); path.lineTo(21.5f, 9.5f); path.lineTo(12f, 14f); path.close()
                path.moveTo(6.5f, 11.5f); path.lineTo(6.5f, 16f); path.cubicTo(9f, 19f, 15f, 19f, 17.5f, 16f); path.lineTo(17.5f, 11.5f)
                path.moveTo(21.5f, 9.5f); path.lineTo(21.5f, 15f)
            }
            Kind.COMPASS -> {
                path.addCircle(12f, 12f, 8.5f, Path.Direction.CW)
                path.moveTo(15.5f, 8.5f); path.lineTo(13.4f, 13.4f); path.lineTo(8.5f, 15.5f); path.lineTo(10.6f, 10.6f); path.close()
            }
            Kind.GEAR -> {
                path.addCircle(12f, 12f, 3f, Path.Direction.CW)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val c = Math.cos(a).toFloat(); val sn = Math.sin(a).toFloat()
                    path.moveTo(12f + 6.2f * c, 12f + 6.2f * sn); path.lineTo(12f + 8.8f * c, 12f + 8.8f * sn)
                }
                path.addCircle(12f, 12f, 6.2f, Path.Direction.CW)
            }
            Kind.SHIELD -> {
                path.moveTo(12f, 3.5f); path.lineTo(19f, 6.5f); path.lineTo(19f, 11.5f); path.cubicTo(19f, 16f, 16f, 19f, 12f, 20.5f)
                path.cubicTo(8f, 19f, 5f, 16f, 5f, 11.5f); path.lineTo(5f, 6.5f); path.close()
            }
            Kind.REFRESH -> {
                oval.set(4.5f, 4.5f, 19.5f, 19.5f); path.addArc(oval, -60f, 300f)
                path.moveTo(15.8f, 3.6f); path.lineTo(15.8f, 7.6f); path.lineTo(19.6f, 7.6f)
            }
            Kind.SHARE -> {
                path.moveTo(12f, 15f); path.lineTo(12f, 3.5f); path.moveTo(8f, 7.5f); path.lineTo(12f, 3.5f); path.lineTo(16f, 7.5f)
                path.moveTo(8f, 11f); path.lineTo(5.5f, 11f); path.lineTo(5.5f, 20.5f); path.lineTo(18.5f, 20.5f); path.lineTo(18.5f, 11f); path.lineTo(16f, 11f)
            }
            Kind.TRASH -> {
                path.moveTo(4f, 6.5f); path.lineTo(20f, 6.5f); path.moveTo(9f, 6.5f); path.lineTo(9f, 4f); path.lineTo(15f, 4f); path.lineTo(15f, 6.5f)
                path.moveTo(6f, 6.5f); path.lineTo(7f, 20f); path.lineTo(17f, 20f); path.lineTo(18f, 6.5f)
                path.moveTo(10f, 10.5f); path.lineTo(10f, 16f); path.moveTo(14f, 10.5f); path.lineTo(14f, 16f)
            }
            Kind.CALENDAR -> {
                oval.set(3.5f, 5.5f, 20.5f, 20f); path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
                path.moveTo(3.5f, 10f); path.lineTo(20.5f, 10f); path.moveTo(8f, 3.5f); path.lineTo(8f, 7f); path.moveTo(16f, 3.5f); path.lineTo(16f, 7f)
            }
            Kind.PERSON -> {
                path.addCircle(12f, 8f, 3.8f, Path.Direction.CW)
                path.moveTo(4.5f, 20f); path.cubicTo(5f, 15.5f, 8f, 13.5f, 12f, 13.5f); path.cubicTo(16f, 13.5f, 19f, 15.5f, 19.5f, 20f)
            }
            Kind.CLOUD -> {
                path.moveTo(7f, 18.5f); path.cubicTo(3.5f, 18.5f, 2.8f, 13.5f, 6.3f, 12.6f); path.cubicTo(6.5f, 7.5f, 13.5f, 6f, 15.5f, 10.5f)
                path.cubicTo(19.5f, 9.8f, 21.8f, 14f, 19.8f, 16.8f); path.cubicTo(19f, 18f, 18f, 18.5f, 17f, 18.5f); path.close()
            }
            Kind.BELL -> {
                path.moveTo(6f, 16.5f); path.lineTo(6f, 11f); path.cubicTo(6f, 7.2f, 8.6f, 4.5f, 12f, 4.5f); path.cubicTo(15.4f, 4.5f, 18f, 7.2f, 18f, 11f)
                path.lineTo(18f, 16.5f); path.lineTo(19.5f, 18f); path.lineTo(4.5f, 18f); path.close()
                path.moveTo(10f, 20.5f); path.lineTo(14f, 20.5f)
            }
            Kind.PLUS -> { path.moveTo(12f, 5f); path.lineTo(12f, 19f); path.moveTo(5f, 12f); path.lineTo(19f, 12f) }
            Kind.MINUS -> { path.moveTo(5f, 12f); path.lineTo(19f, 12f) }
            Kind.CHEVRON -> { path.moveTo(9.5f, 5.5f); path.lineTo(16f, 12f); path.lineTo(9.5f, 18.5f) }
            Kind.INFO -> {
                path.addCircle(12f, 12f, 8.5f, Path.Direction.CW)
                path.moveTo(12f, 11f); path.lineTo(12f, 16.5f); path.moveTo(12f, 7.8f); path.lineTo(12f, 7.9f)
            }
            Kind.LOCK -> {
                oval.set(5f, 10.5f, 19f, 20.5f); path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
                path.moveTo(8f, 10.5f); path.lineTo(8f, 7.5f); path.cubicTo(8f, 2.5f, 16f, 2.5f, 16f, 7.5f); path.lineTo(16f, 10.5f)
            }
            Kind.KEY -> {
                path.addCircle(8f, 15f, 4f, Path.Direction.CW)
                path.moveTo(10.8f, 12.2f); path.lineTo(19.5f, 3.5f); path.moveTo(16.5f, 6.5f); path.lineTo(19f, 9f); path.moveTo(14.5f, 8.5f); path.lineTo(16.5f, 10.5f)
            }
            Kind.SEARCH -> { path.addCircle(10.5f, 10.5f, 6.5f, Path.Direction.CW); path.moveTo(15.2f, 15.2f); path.lineTo(20f, 20f) }
            Kind.STAR -> {
                for (i in 0 until 10) {
                    val a = Math.toRadians(-90.0 + i * 36.0); val r = if (i % 2 == 0) 9f else 3.9f
                    val x = 12f + r * Math.cos(a).toFloat(); val y = 12.6f + r * Math.sin(a).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
            Kind.THUMB_UP, Kind.THUMB_DOWN -> {
                if (kind == Kind.THUMB_DOWN) { canvas.scale(1f, -1f, 12f, 12f) }
                oval.set(3.5f, 10.5f, 7f, 20f); path.addRoundRect(oval, 1f, 1f, Path.Direction.CW)
                path.moveTo(7f, 11f); path.lineTo(11f, 4f); path.cubicTo(12.8f, 4f, 13.8f, 5.3f, 13.3f, 7f); path.lineTo(12.5f, 9.5f)
                path.lineTo(18f, 9.5f); path.cubicTo(19.6f, 9.5f, 20.6f, 11f, 20.2f, 12.5f); path.lineTo(18.6f, 18.5f)
                path.cubicTo(18.3f, 19.4f, 17.6f, 20f, 16.6f, 20f); path.lineTo(7f, 20f)
            }
            Kind.REPEAT -> {
                path.moveTo(4.5f, 11f); path.lineTo(4.5f, 9f); path.cubicTo(4.5f, 7.6f, 5.6f, 6.5f, 7f, 6.5f); path.lineTo(19f, 6.5f)
                path.moveTo(16f, 3.5f); path.lineTo(19f, 6.5f); path.lineTo(16f, 9.5f)
                path.moveTo(19.5f, 13f); path.lineTo(19.5f, 15f); path.cubicTo(19.5f, 16.4f, 18.4f, 17.5f, 17f, 17.5f); path.lineTo(5f, 17.5f)
                path.moveTo(8f, 14.5f); path.lineTo(5f, 17.5f); path.lineTo(8f, 20.5f)
            }
            Kind.HAT -> {
                path.moveTo(3f, 17f); path.cubicTo(6f, 19.5f, 18f, 19.5f, 21f, 17f)
                path.moveTo(7f, 17.8f); path.lineTo(7.5f, 6f); path.cubicTo(9f, 4.5f, 15f, 4.5f, 16.5f, 6f); path.lineTo(17f, 17.8f)
                path.moveTo(7.2f, 13.5f); path.cubicTo(10f, 14.5f, 14f, 14.5f, 16.8f, 13.5f)
            }
            Kind.SPARK -> {
                path.moveTo(12f, 3f); path.cubicTo(12.6f, 8.5f, 15.5f, 11.4f, 21f, 12f); path.cubicTo(15.5f, 12.6f, 12.6f, 15.5f, 12f, 21f)
                path.cubicTo(11.4f, 15.5f, 8.5f, 12.6f, 3f, 12f); path.cubicTo(8.5f, 11.4f, 11.4f, 8.5f, 12f, 3f); path.close()
            }
        }
        if (drawn >= 1f) canvas.drawPath(path, paint) else if (drawn > 0f) {
            // Every line of it grows at the same time.
            val pen = android.graphics.PathMeasure(path, false); val some = Path()
            do { pen.getSegment(0f, pen.length * drawn, some, true) } while (pen.nextContour())
            canvas.drawPath(some, paint)
        }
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
