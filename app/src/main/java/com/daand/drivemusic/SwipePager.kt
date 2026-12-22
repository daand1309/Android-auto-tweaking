package com.daand.drivemusic

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Tabs you swipe between (left/right), like a phone's home screens. Works even when the swipe starts
 * on a big button: a clearly sideways drag is taken over from the button, a tap still presses it.
 */
class SwipePager(context: Context) : FrameLayout(context) {
    private val pages = mutableListOf<View>()
    var current = 0; private set
    var onPageChanged: (Int) -> Unit = {}
    /** Where the pages stand, all the way through a swipe: 0 = the first, 0.5 = halfway to the second. */
    var onMoved: (Float) -> Unit = {}
    private fun moved() { if (width > 0) pages.getOrNull(current)?.let { onMoved(current - it.translationX / width) } }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val density = resources.displayMetrics.density
    private var downX = 0f
    private var downY = 0f
    /** Where the finger was when the swipe was recognised, and how far the page already was then. */
    private var dragFromX = 0f
    private var dragBase = 0f
    private var dragging = false
    private var settling = false
    private var tracker: VelocityTracker? = null

    val pageCount get() = pages.size

    fun addPage(v: View) {
        pages += v
        addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        place(0f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        place(0f)
    }

    /** Pages at [dragDx] from their rest: only the current one and the one it's being dragged towards are drawn. */
    private fun place(dragDx: Float) {
        if (dragDx == 0f) settling = false
        val toward = when { dragDx < 0 -> current + 1; dragDx > 0 -> current - 1; else -> current }
        pages.forEachIndexed { i, v ->
            (v.getTag(R.id.motion_enter) as? Motion.Handle)?.cancel()
            v.translationX = (i - current) * width + dragDx
            v.visibility = if (i == current || i == toward) View.VISIBLE else View.INVISIBLE
        }
        moved()
    }

    /** Is this movement a sideways swipe (not a tap, not a vertical scroll)? */
    private fun isSideways(ev: MotionEvent): Boolean {
        val dx = ev.x - downX
        val dy = ev.y - downY
        return abs(dx) > slop * 2 && abs(dx) > abs(dy) * 1.5f
    }

    /** The swipe is recognised here: from now on the page follows the finger exactly, without a jump. */
    private fun startDrag(ev: MotionEvent) {
        dragging = true
        dragFromX = ev.x
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun down(ev: MotionEvent) {
        downX = ev.x; downY = ev.y; dragging = false
        tracker?.recycle(); tracker = VelocityTracker.obtain().also { it.addMovement(ev) }
        // Caught while still settling: hold it where it is, a drag carries on from there.
        dragBase = if (settling) pages.getOrNull(current)?.translationX ?: 0f else 0f
        if (settling) { settling = false; place(dragBase); dragging = true; dragFromX = ev.x }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { down(ev); if (dragging) return true }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(ev)
                if (isSideways(ev)) { startDrag(ev); return true }
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        // A DOWN caught mid-settle was already handled in onInterceptTouchEvent: running down() again
        // would forget where the page was and make it jump back to rest on the first move.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) { if (!dragging) down(ev) } else tracker?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && isSideways(ev)) startDrag(ev)
                if (dragging) {
                    var dx = dragBase + ev.x - dragFromX
                    // Resist at the first/last tab so it's clear there's nothing further.
                    if ((current == 0 && dx > 0) || (current == pages.size - 1 && dx < 0)) dx /= 3
                    place(dx)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    val dx = dragBase + ev.x - dragFromX
                    tracker?.computeCurrentVelocity(1000)
                    val vx = (tracker?.xVelocity ?: 0f) / density   // dp per second
                    // A clear flick decides on its own (even back the way it came); otherwise past a quarter.
                    val target = when {
                        vx < -FLING_DP && current < pages.size - 1 -> current + 1
                        vx > FLING_DP && current > 0 -> current - 1
                        abs(vx) > FLING_DP -> current
                        dx < -width * 0.25f && current < pages.size - 1 -> current + 1
                        dx > width * 0.25f && current > 0 -> current - 1
                        else -> current
                    }
                    goTo(target)
                }
                dragging = false
                tracker?.recycle(); tracker = null
            }
        }
        return true
    }

    /** Go to a tab (animated: quicker the less there is left to go). */
    fun goTo(index: Int, animate: Boolean = true) {
        val old = current
        current = index.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
        val left = pages.getOrNull(current)?.translationX?.let { abs(it) } ?: 0f
        val ms = if (width > 0) (140 + 160 * (left / width)).toLong().coerceIn(140, 300) else 0L
        if (animate && width > 0) settling = true
        pages.forEachIndexed { i, v ->
            val target = ((i - current) * width).toFloat()
            val moving = i == current || i == old || abs(v.translationX) < width
            v.visibility = if (moving) View.VISIBLE else View.INVISIBLE
            if (animate && width > 0 && moving) {
                val from = v.translationX
                (v.getTag(R.id.motion_enter) as? Motion.Handle)?.cancel()
                v.setTag(R.id.motion_enter, Motion.play(ms, update = { f -> v.translationX = from + (target - from) * f; if (i == current) moved() },
                    end = { if (i != current) v.visibility = View.INVISIBLE; if (i == current) settling = false }))
            }
            else { (v.getTag(R.id.motion_enter) as? Motion.Handle)?.cancel(); v.translationX = target; v.visibility = if (i == current) View.VISIBLE else View.INVISIBLE }
        }
        if (!animate || width == 0) settling = false
        moved()
        if (old != current) {
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            onPageChanged(current)
        }
    }

    private companion object {
        /** A flick faster than this (dp/s) turns the page whatever the distance. */
        const val FLING_DP = 450f
    }
}
