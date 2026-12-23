package com.daand.drivemusic.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.isGone
import com.daand.drivemusic.Motion
import com.daand.drivemusic.R
import com.daand.drivemusic.Style

/**
 * A column whose parts can be folded: only [part] of a child's height counts, what is under that is cut off and the rest
 * moves up. As a card ([lines]) it draws the hairlines between its rows itself, so they fold along.
 */
@SuppressLint("ViewConstructor")
open class Stack(ctx: Context, private val lines: Boolean = false) : LinearLayout(ctx) {
    init { orientation = VERTICAL }

    /** Where the hairlines start (px): after the icons, when the rows have them. */
    var lineFrom = 0
    private val box = Rect()
    private val pen = Paint().apply { color = Style.HAIRLINE }

    fun part(v: View): Float = v.getTag(R.id.part) as? Float ?: 1f
    fun part(v: View, p: Float) {
        v.setTag(R.id.part, p)
        v.visibility = if (p <= 0f) GONE else VISIBLE   // folded away is gone for taps and TalkBack too
        v.alpha = minOf(p, 1f)
        v.requestLayout()
    }

    /** [v] folds open or shut from where it is now. */
    fun fold(v: View, open: Boolean, end: () -> Unit = {}) {
        val from = part(v); val to = if (open) 1f else 0f
        Motion.slot(v, R.id.motion_fold, Motion.play(FOLD_MS, 0, Motion.OUT, { part(v, from + (to - from) * it) }, end))
    }

    /** [v] got other words: the room for them goes from [was] px to what they need now. */
    fun room(v: View, was: Int) {
        v.measure(MeasureSpec.makeMeasureSpec(v.width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        val from = was / v.measuredHeight.coerceAtLeast(1).toFloat()
        Motion.slot(v, R.id.motion_fold, Motion.play(FOLD_MS, 0, Motion.OUT, { v.setTag(R.id.part, from + (1 - from) * it); v.requestLayout() }))
    }

    /** What isn't there of [v]'s height (less than nothing while it still has more room than it needs). */
    private fun hidden(v: View): Int {
        val p = part(v)
        if (p == 1f || v.isGone) return 0
        val m = v.layoutParams as MarginLayoutParams
        return Math.round((v.measuredHeight + m.topMargin + m.bottomMargin) * (1 - p))
    }

    override fun onMeasure(w: Int, h: Int) {
        super.onMeasure(w, h)
        var less = 0
        for (i in 0 until childCount) less += hidden(getChildAt(i))
        if (less != 0 && MeasureSpec.getMode(h) != MeasureSpec.EXACTLY) setMeasuredDimension(measuredWidth, measuredHeight - less)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        var up = 0
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.isGone) continue
            if (up != 0) v.offsetTopAndBottom(-up)
            val cut = hidden(v)
            if (cut > 0) { box.set(0, 0, v.width, maxOf(0, v.height - cut)); v.clipBounds = box } else if (v.getClipBounds(box)) v.clipBounds = null
            up += cut
        }
    }

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        if (!lines) return
        val thick = maxOf(1f, resources.displayMetrics.density * 0.8f)
        var first = true
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.isGone) continue
            if (!first && v.getTag(R.id.no_line) == null) c.drawRect(lineFrom.toFloat(), v.top.toFloat(), width.toFloat(), v.top + thick, pen)
            first = false
        }
    }

    /** What is folding away can't be tapped any more. */
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        for (i in 0 until childCount) getChildAt(i).let { if (it.getTag(R.id.leaving) == true && e.y >= it.top && e.y < it.bottom) return true }
        return super.onInterceptTouchEvent(e)
    }

    private companion object { const val FOLD_MS = 360L }
}
