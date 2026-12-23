package com.daand.drivemusic.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.core.graphics.withClip
import com.daand.drivemusic.LineIcon
import com.daand.drivemusic.Motion
import com.daand.drivemusic.R
import com.daand.drivemusic.Style

private fun View.d(v: Float) = v * resources.displayMetrics.density

/** On or off: the colour grows from the middle, the thumb glides over and stretches under a finger. */
@SuppressLint("ViewConstructor")
class OnOff(ctx: Context, on: Boolean, private val color: Int = Style.PRIMARY, private val thumb: Int = Style.ON_PRIMARY) : View(ctx), Keeps {
    var on = on; private set
    private var at = if (on) 1f else 0f
    private var held = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    fun set(v: Boolean) { on = v; glide() }
    private fun glide() {
        val from = at; val to = if (on) 1f else 0f
        if (from != to) Motion.slot(this, R.id.motion_enter, Motion.play(340, interp = Motion.SPRING, update = { at = from + (to - from) * it; invalidate() }))
    }
    override fun take(old: View) { at = (old as OnOff).at; held = old.held; glide(); hold(false) }

    override fun setPressed(pressed: Boolean) { super.setPressed(pressed); hold(pressed) }
    private fun hold(down: Boolean) {
        val from = held; val to = if (down) 1f else 0f
        if (from != to) Motion.slot(this, R.id.motion_scale, Motion.play(160, update = { held = from + (to - from) * it; invalidate() }))
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(d(56f).toInt(), resolveSize(d(56f).toInt(), h))

    override fun onDraw(c: Canvas) {
        val l = d(2f); val t = height / 2f - d(15f); val w = d(52f); val h = d(30f)
        fun pill(k: Float, color: Int, alpha: Float) {
            r.set(l, t, l + w, t + h); r.inset(w * (1 - k) / 2, h * (1 - k) / 2)
            p.color = color; p.alpha = Math.round(android.graphics.Color.alpha(color) * alpha)
            c.drawRoundRect(r, r.height() / 2, r.height() / 2, p)
        }
        val a = at.coerceIn(0f, 1f)
        pill(1f, 0x2BFFFFFF, 1f)
        pill(0.55f + 0.45f * a, color, a)
        val tw = d(22f + 6f * held); val x0 = l + d(4f); val x1 = l + w - d(4f) - tw
        val x = x0 + (x1 - x0) * at; val y = height / 2f - d(11f)
        r.set(x, y, x + tw, y + d(22f))
        r.offset(0f, d(1f)); p.color = 0x40000000; c.drawRoundRect(r, d(11f), d(11f), p)
        r.offset(0f, -d(1f)); p.color = com.daand.drivemusic.drive.Daylight.mix(0xFFC9CBD0.toInt(), thumb, a)
        c.drawRoundRect(r, d(11f), d(11f), p)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"; info.isCheckable = true
        @Suppress("DEPRECATION") info.isChecked = on
    }
}

/** One line of text that rolls to its new value: up when it grows, down when it gets less. */
@SuppressLint("AppCompatCustomView")
class Roll(ctx: Context) : TextView(ctx), Keeps {
    private var was: String? = null
    private var way = 1
    private var f = 1f
    init { maxLines = 1; fontFeatureSettings = Style.TABULAR; includeFontPadding = false }

    override fun take(old: View) {
        val before = (old as TextView).text.toString(); val now = text.toString()
        if (before == now || '\n' in before || '\n' in now) return
        fun number(s: String) = Regex("""-?\d+(\.\d+)?""").find(s.replace(",", ""))?.value?.toDoubleOrNull()
        val a = number(before); val b = number(now)
        was = before; way = if (a != null && b != null && b < a) -1 else 1
        Motion.slot(this, R.id.motion_enter, Motion.play(280, interp = Motion.OUT, update = { f = it; invalidate() }, end = { was = null }))
    }

    override fun onDraw(c: Canvas) {
        val old = was ?: return super.onDraw(c)
        c.withClip(0, 0, width, height) {
            val n = saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), Math.round(255 * f)); translate(0f, way * height * (1 - f)); super.onDraw(this); restoreToCount(n)
            val w = paint.measureText(old)
            val x = when (Gravity.getAbsoluteGravity(gravity, layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK) {
                Gravity.END and Gravity.HORIZONTAL_GRAVITY_MASK -> width - paddingRight - w
                Gravity.CENTER_HORIZONTAL -> (width - w) / 2
                else -> paddingLeft.toFloat()
            }
            paint.color = currentTextColor; paint.alpha = Math.round(255 * (1 - f))
            drawText(old, x, baseline - way * height * f, paint)
        }
    }
}

/** A choice between tiles, [columns] next to each other: one frame with a tick glides to the chosen one. */
@SuppressLint("ViewConstructor")
class Choices(ctx: Context, private val columns: Int, private val chosen: Int) : ViewGroup(ctx), Keeps {
    private val at = RectF()
    private var glide = 1f
    private val from = RectF()
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tick = LineIcon(LineIcon.Kind.CHECK, Style.ON_PRIMARY, 2.4f)
    private val gap = d(10f).toInt()

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        val one = MeasureSpec.makeMeasureSpec((w - gap * (columns - 1)) / columns, MeasureSpec.EXACTLY)
        var h = 0
        for (row in Morph.parts(this).chunked(columns)) {
            row.forEach { it.measure(one, MeasureSpec.UNSPECIFIED) }
            val tall = row.maxOf { it.measuredHeight }
            row.forEach { it.measure(one, MeasureSpec.makeMeasureSpec(tall, MeasureSpec.EXACTLY)) }
            h += tall + gap
        }
        setMeasuredDimension(w, h - gap)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var y = 0
        for (row in Morph.parts(this).chunked(columns)) {
            row.forEachIndexed { i, v -> val x = i * (v.measuredWidth + gap); v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight) }
            y += row[0].measuredHeight + gap
        }
    }

    override fun take(old: View) {
        old as Choices
        if (old.chosen == chosen && old.glide >= 1f || old.at.isEmpty) return
        from.set(old.at)
        Motion.slot(this, R.id.motion_enter, Motion.play(460, interp = Motion.SPRING, update = { glide = it; invalidate() }))
        Motion.play(320, 220, update = { tick.drawn = it; invalidate() })
    }

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        val v = getChildAt(chosen) ?: return
        fun on(a: Float, b: Float) = if (from.isEmpty) b else a + (b - a) * glide
        at.set(on(from.left, v.left.toFloat()), on(from.top, v.top.toFloat()), on(from.right, v.right.toFloat()), on(from.bottom, v.bottom.toFloat()))
        val line = d(2.5f); val r = d(Style.R_GLASS.toFloat())
        pen.style = Paint.Style.STROKE; pen.strokeWidth = line; pen.color = Style.PRIMARY
        c.drawRoundRect(at.left + line / 2, at.top + line / 2, at.right - line / 2, at.bottom - line / 2, r, r, pen)
        val x = at.right - d(23f); val y = at.top + d(23f)
        pen.style = Paint.Style.FILL; c.drawCircle(x, y, d(12f), pen)
        val s = d(8f).toInt(); tick.setBounds((x - s).toInt(), (y - s).toInt(), (x + s).toInt(), (y + s).toInt()); tick.draw(c)
    }
}

/** How far along: a ring that fills ([to]: further). */
@SuppressLint("ViewConstructor")
class Ring(ctx: Context, private var share: Float, private val color: Int = Style.GREEN) : View(ctx), Keeps {
    private var f = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    init { fill(0f, 380) }
    fun to(s: Float) { if (s != share) { share = s; fill(f, 0) } }
    private fun fill(from: Float, delay: Long) = Motion.slot(this, R.id.motion_enter, Motion.play(900, delay, Motion.OUT, { f = from + (share - from) * it; invalidate() }))
    override fun take(old: View) = fill((old as Ring).f, 0)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(resolveSize(d(92f).toInt(), w), resolveSize(d(92f).toInt(), h))
    override fun onDraw(c: Canvas) {
        val m = d(6f); p.strokeWidth = d(7f)
        p.color = 0x1FFFFFFF; c.drawArc(m, m, width - m, height - m, 0f, 360f, false, p)
        p.color = color; if (f > 0f) c.drawArc(m, m, width - m, height - m, -90f, 360f * f, false, p)
    }
}

/** Busy: an arc going round. */
@SuppressLint("ViewConstructor")
class Spinner(ctx: Context, private val color: Int) : View(ctx) {
    private var turn = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    init { Motion.loop(this, 800) { turn = it; invalidate() } }
    override fun onDraw(c: Canvas) {
        val m = d(2f); p.strokeWidth = d(2.5f); p.color = color
        p.alpha = 50; c.drawArc(m, m, width - m, height - m, 0f, 360f, false, p)
        p.alpha = 255; c.drawArc(m, m, width - m, height - m, 360f * turn, 90f, false, p)
    }
}

/** Someone is talking: four bars dancing. */
class Bars(ctx: Context) : View(ctx) {
    private var t = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.TEXT; strokeCap = Paint.Cap.ROUND }
    init { Motion.loop(this, 2_000) { t = it; invalidate() } }
    override fun onDraw(c: Canvas) {
        p.strokeWidth = d(3f)
        for (i in 0..3) {
            val tall = d(9f) * (0.65f + 0.35f * Math.sin(2 * Math.PI * (t * (i + 2) + i * 0.3)).toFloat())
            val x = width / 2f + d((i - 1.5f) * 6f)
            c.drawLine(x, height / 2f - tall, x, height / 2f + tall, p)
        }
    }
}
