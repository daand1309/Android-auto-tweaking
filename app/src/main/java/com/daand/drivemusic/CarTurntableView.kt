package com.daand.drivemusic

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

/**
 * The owner's car - a grey first-generation ASX, from photos of an identical car with the number plate
 * blanked (res/drawable-nodpi/car_view_1..6: front, front-left, rear-left, rear, rear-right, right side) -
 * as a turntable: swipe to walk around it, tap to open [onTap]. Turns slowly by itself until touched
 * (not when animations are off). Tesla-app style, without a 3D model; one can replace it later.
 */
class CarTurntableView(context: Context) : View(context) {
    var onTap: (() -> Unit)? = null
    /** Space kept free above the car (px), for text laid over the top of the view (the home card's title). */
    var topInset = 0
        set(v) { field = v; requestLayout() }

    private val bitmaps: List<Bitmap> = CarViews.RES.mapNotNull { id ->
        runCatching { BitmapFactory.decodeResource(resources, id) }.getOrNull()
    }
    private var index = CarViews.START
    /** -1..1 while turning: how far the next view has slid in (sign = direction). */
    private var shift = 0f
    private var target = 0
    private var animator: ValueAnimator? = null
    private var touchedAt = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dst = RectF()

    init {
        contentDescription = "Your car. Swipe to turn it, tap for car data."
        isClickable = true
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean { onTap?.invoke(); performClick(); return true }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (abs(vx) < abs(vy)) return false
            turn(if (vx < 0) 1 else -1)
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        touchedAt = System.currentTimeMillis()
        return gestures.onTouchEvent(event) || super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    /** Walk one view around the car (+1 = to the next angle). */
    fun turn(dir: Int) {
        if (bitmaps.size < 2) return
        animator?.end()
        target = CarViews.step(index, dir, bitmaps.size)
        if (!Motion.enabled) { index = target; shift = 0f; invalidate(); return }
        animator = ValueAnimator.ofFloat(0f, dir.toFloat()).apply {
            duration = 420; interpolator = DecelerateInterpolator()
            addUpdateListener { shift = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { index = target; shift = 0f; invalidate() }
            })
            start()
        }
    }

    private val autoTurn = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            if (Motion.enabled && System.currentTimeMillis() - touchedAt > CarViews.AUTO_PAUSE_MS) turn(1)
            postDelayed(this, CarViews.AUTO_EVERY_MS)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); postDelayed(autoTurn, CarViews.AUTO_EVERY_MS) }
    override fun onDetachedFromWindow() { removeCallbacks(autoTurn); animator?.cancel(); super.onDetachedFromWindow() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val dotsSpace = (18 * resources.displayMetrics.density).toInt()
        setMeasuredDimension(w, topInset + (w * 0.46f).toInt() + dotsSpace)
    }

    override fun onDraw(canvas: Canvas) {
        if (bitmaps.isEmpty()) return
        val d = resources.displayMetrics.density
        val dotsSpace = 18 * d
        val area = RectF(12 * d, topInset + 8 * d, width - 12 * d, height - dotsSpace)
        fun draw(b: Bitmap, dx: Float, alpha: Float) {
            val scale = minOf(area.width() / b.width, area.height() / b.height)
            val w = b.width * scale; val h = b.height * scale
            val left = area.centerX() - w / 2 + dx; val top = area.bottom - h
            dst.set(left, top, left + w, top + h)
            paint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
            canvas.drawBitmap(b, null, dst, paint)
        }
        if (shift == 0f) draw(bitmaps[index], 0f, 1f)
        else {
            val out = abs(shift)
            val dir = if (shift > 0) 1 else -1
            draw(bitmaps[index], -dir * out * width * 0.25f, 1f - out)
            draw(bitmaps[target], dir * (1 - out) * width * 0.25f, out)
        }
        // Where you are around the car.
        val n = bitmaps.size
        val r = 3 * d; val gap = 12 * d
        val start = width / 2f - (n - 1) * gap / 2
        val current = if (abs(shift) > 0.5f) target else index
        for (i in 0 until n) {
            dot.color = if (i == current) Style.PRIMARY else Style.TEXT2
            dot.alpha = if (i == current) 255 else 90
            canvas.drawCircle(start + i * gap, height - dotsSpace / 2, r, dot)
        }
    }
}

/** The turntable's pure parts (tested). */
object CarViews {
    /** Front, front-left, rear-left, rear, rear-right, right side: a walk around the car. */
    val RES = listOf(R.drawable.car_view_1, R.drawable.car_view_2, R.drawable.car_view_3,
        R.drawable.car_view_4, R.drawable.car_view_5, R.drawable.car_view_6)
    /** Starts at the front three-quarter view (index 1): the car's best side, as car apps show it. */
    const val START = 1
    const val AUTO_EVERY_MS = 3_500L
    /** After you touch it, it stays where you left it this long. */
    const val AUTO_PAUSE_MS = 15_000L
    fun step(index: Int, dir: Int, n: Int): Int = if (n <= 0) 0 else Math.floorMod(index + dir, n)
}
