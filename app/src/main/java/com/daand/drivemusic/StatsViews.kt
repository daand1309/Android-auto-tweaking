package com.daand.drivemusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/*
 * The Trips page's stats header, drawn like a car maker's stats screen: the drive's speed as one line,
 * the week as a row of days (a tick where you drove), and the km per month as rounded bars. Only drawn;
 * the numbers come from obd.TripStats (tested).
 */

/** The last drive's speed from start to end: one white line across the screen, a glow under it, the highest speed at its top. */
class SpeedLineView(context: Context) : View(context) {
    var speeds: List<Int> = emptyList()
        set(v) { field = v; contentDescription = "Speed during the last drive, at most ${v.maxOrNull() ?: 0} km/h"; invalidate() }
    var dutch = false
    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND; color = Style.TEXT }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.TEXT; typeface = Ui.MEDIUM; textSize = 14f * resources.displayMetrics.scaledDensity }
    private val path = Path()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        glow.shader = android.graphics.LinearGradient(0f, 34 * d, 0f, h.toFloat(), 0x59FFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val top = speeds.maxOrNull()?.takeIf { it > 0 && speeds.size > 1 } ?: return
        val up = 34 * d; val foot = height - 2 * d
        fun x(i: Int) = width * i / (speeds.size - 1f)
        fun y(v: Int) = foot - (foot - up) * v / top
        path.rewind(); path.moveTo(0f, y(speeds[0]))
        // Rounded: every reading is a bend's control point, the curve runs through the middles.
        for (i in 1 until speeds.size) path.quadTo(x(i - 1), y(speeds[i - 1]), (x(i - 1) + x(i)) / 2, (y(speeds[i - 1]) + y(speeds[i])) / 2)
        path.lineTo(width.toFloat(), y(speeds.last()))
        canvas.drawPath(path, line)
        path.lineTo(width.toFloat(), height.toFloat()); path.lineTo(0f, height.toFloat()); path.close()
        canvas.drawPath(path, glow)
        val t = "$top km/" + if (dutch) "u" else "h"; val w = label.measureText(t)
        canvas.drawText(t, (x(speeds.indexOf(top)) - w / 2).coerceIn(24 * d, width - w - 24 * d), up - 12 * d, label)
    }
}

/** Monday to Sunday: a filled circle with a tick on the days you drove, a small dot on the others; names under. */
class WeekDotsView(context: Context) : View(context) {
    var days = BooleanArray(7); set(v) { field = v; invalidate() }
    /** 0 = Monday. Days after today are always just a dot. */
    var today = 0; set(v) { field = v; invalidate() }
    var dutch = false; set(v) { field = v; invalidate() }
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = 0xFFFFFFFF.toInt()
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.SOFT; textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM }
    private val path = Path()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (78 * d).toInt())

    private val streak = RectF()

    override fun onDraw(canvas: Canvas) {
        val col = width / 7f
        val cy = 24 * d; val rad = 15 * d
        // A soft band behind the run of days driven up to today, like the streak bar it stands for.
        var start = today
        while (start >= 0 && days[start]) start--
        start++
        if (start <= today && days[today]) {
            fill.color = (Style.PRIMARY and 0x00FFFFFF) or 0x2E000000
            streak.set(start * col + col / 2 - rad - 6 * d, cy - rad - 5 * d, today * col + col / 2 + rad + 6 * d, cy + rad + 5 * d)
            canvas.drawRoundRect(streak, rad + 5 * d, rad + 5 * d, fill)
        }
        tick.strokeWidth = 2.2f * d
        label.textSize = 12 * resources.displayMetrics.scaledDensity
        for (i in 0 until 7) {
            val cx = i * col + col / 2
            if (days[i] && i <= today) {
                fill.color = Style.PRIMARY
                canvas.drawCircle(cx, cy, rad, fill)
                path.reset()
                path.moveTo(cx - 6 * d, cy + 0.5f * d); path.lineTo(cx - 1.8f * d, cy + 4.5f * d); path.lineTo(cx + 6 * d, cy - 4 * d)
                canvas.drawPath(path, tick)
            } else {
                fill.color = 0xFF3A3B3E.toInt()
                canvas.drawCircle(cx, cy, 3 * d, fill)
            }
            label.color = if (i == today) Style.TEXT else Style.TEXT2
            canvas.drawText(NAMES[if (dutch) 1 else 0][i], cx, 66 * d, label)
        }
    }

    companion object {
        private val NAMES = arrayOf(arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"), arrayOf("ma", "di", "wo", "do", "vr", "za", "zo"))
    }
}

/** Km per month as rounded bars on a light dashed scale; this month in white with its km on a chip above it. */
class MonthBarsView(context: Context) : View(context) {
    var months: List<Pair<YearMonth, Double>> = emptyList()
        set(v) {
            field = v; invalidate()
            contentDescription = v.joinToString(", ") { (ym, km) -> "${ym.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} %.0f km".format(Locale.ROOT, km) }
        }
    var scaleTop = 100; set(v) { field = v; invalidate() }
    var dutch = false; set(v) { field = v; invalidate() }
    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFF2C2D30.toInt(); pathEffect = DashPathEffect(floatArrayOf(4f, 4f), 0f)
    }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.SOFT; textAlign = Paint.Align.RIGHT; typeface = Ui.MEDIUM }
    private val month = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2C2D30.toInt() }
    private val chipText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Style.TEXT; textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM
        fontFeatureSettings = Style.TABULAR
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (220 * d).toInt())

    private val barRect = RectF()
    private val chipRect = RectF()
    private val monthLocNl = Locale("nl")

    override fun onDraw(canvas: Canvas) {
        if (months.isEmpty()) return
        axis.textSize = 12 * sp; month.textSize = 14 * sp; chipText.textSize = 13 * sp
        grid.strokeWidth = 1 * d
        val left = axis.measureText("%d km".format(Locale.ROOT, scaleTop)) + 12 * d
        val chartTop = 34 * d; val chartBottom = height - 30 * d
        for (i in 0..4) {
            val y = chartBottom - (chartBottom - chartTop) * i / 4f
            canvas.drawLine(left, y, width.toFloat(), y, grid)
            canvas.drawText("%d km".format(Locale.ROOT, scaleTop * i / 4), left - 10 * d, y + 4 * d, axis)
        }
        val col = (width - left) / months.size
        val bw = minOf(col * 0.36f, 26 * d)
        val loc = if (dutch) monthLocNl else Locale.ENGLISH
        val maxKm = months.maxOf { it.second }
        months.forEachIndexed { i, (ym, km) ->
            val cx = left + col * i + col / 2
            val current = i == months.lastIndex
            val h = ((chartBottom - chartTop) * (km / scaleTop)).toFloat().coerceAtLeast(if (km > 0) 4 * d else 0f)
            bar.color = when { current -> 0xFFFFFFFF.toInt(); km == maxKm && km > 0 -> 0xFF8E8F93.toInt(); else -> 0xFF4A4B4F.toInt() }
            if (h > 0) { barRect.set(cx - bw / 2, chartBottom - h, cx + bw / 2, chartBottom); canvas.drawRoundRect(barRect, 4 * d, 4 * d, bar) }
            month.color = if (current) Style.TEXT else Style.TEXT2
            canvas.drawText(ym.month.getDisplayName(TextStyle.SHORT, loc).removeSuffix("."), cx, height - 8 * d, month)
            if (current && km > 0) {
                val t = "%.0f km".format(Locale.ROOT, km)
                val tw = chipText.measureText(t) + 16 * d
                val cyTop = (chartBottom - h - 30 * d).coerceAtLeast(0f)
                val rect = chipRect.apply { set(cx - tw / 2, cyTop, cx + tw / 2, cyTop + 24 * d) }
                rect.offset(-maxOf(0f, rect.right - width), 0f)
                canvas.drawRoundRect(rect, 6 * d, 6 * d, chip)
                canvas.drawText(t, rect.centerX(), rect.centerY() - (chipText.descent() + chipText.ascent()) / 2, chipText)
            }
        }
    }
}
