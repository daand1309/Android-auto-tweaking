package com.daand.drivemusic

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.LruCache
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

/**
 * The owner's car in 3D: a full turn rendered from a 3D model of the 2010-2012 ASX (titanium grey, no roof
 * rails - see docs/ASX_CAR_RESEARCH.md), 72 frames 5 degrees apart in assets/car3d. Drag to spin it, a
 * flick keeps it turning; it spins slowly by itself until touched (never with animations off). Frames are
 * decoded on demand with a small cache, so memory stays low.
 */
open class Car3DView(context: Context) : CarStage(context) {
    private val names = frameNames(context)
    private val cache = object : LruCache<Int, Bitmap>(Car3D.CACHE_FRAMES) {}
    /** Position in frames (fractional while turning). */
    protected var pos = Car3D.START_FRAME.toFloat()
    /** False = no turning by itself (Drive Mode while driving: nothing moves on screen). */
    var autoSpin = true
    protected val frameCount get() = names.size
    private var touchedAt = 0L
    private var downX = 0f
    private var downPos = 0f
    private var dragging = false
    private var velocity: VelocityTracker? = null
    private var fling: ValueAnimator? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()

    init {
        contentDescription = "Your car in 3D. Drag sideways to turn it."
        isClickable = true
    }

    override fun nudge() = spinBy(Car3D.FRAMES_PER_NUDGE.toFloat())

    private fun frame(i: Int): Bitmap? {
        cache.get(i)?.let { return it }
        val b = runCatching { context.assets.open("car3d/" + names[i]).use { BitmapFactory.decodeStream(it) } }.getOrNull() ?: return null
        cache.put(i, b)
        return b
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        touchedAt = System.currentTimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                fling?.cancel(); downX = e.x; downPos = pos; dragging = false
                velocity?.recycle(); velocity = VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                val dx = e.x - downX
                if (!dragging && abs(dx) > slop) { dragging = true; parent?.requestDisallowInterceptTouchEvent(true) }
                if (dragging) { pos = downPos + Car3D.dragToFrames(dx, width); invalidate() }
            }
            MotionEvent.ACTION_UP -> {
                velocity?.addMovement(e)
                if (dragging) {
                    velocity?.computeCurrentVelocity(1000)
                    val vx = velocity?.xVelocity ?: 0f
                    if (abs(vx) > 400 && Motion.enabled) spinBy(Car3D.dragToFrames(vx * 0.35f, width))
                } else { onTap?.invoke(); performClick() }
                velocity?.recycle(); velocity = null; dragging = false
            }
            MotionEvent.ACTION_CANCEL -> { velocity?.recycle(); velocity = null; dragging = false }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    /** Turn the shortest way to [frame] (e.g. the front three-quarter view when you drive off). */
    fun glideTo(frame: Int) {
        if (names.isEmpty()) return
        val n = names.size
        val d = Car3D.shortestTurn(pos, frame, n)
        if (Math.abs(d) < 0.5f) return
        // Never against your finger: not while dragging or turning, nor in the seconds after a touch.
        if (fling?.isRunning == true || dragging || System.currentTimeMillis() - touchedAt < GLIDE_AFTER_TOUCH_MS) return
        spinBy(d)
    }

    protected fun spinBy(frames: Float) {
        fling?.cancel()
        if (!Motion.enabled) { pos += frames; invalidate(); return }
        val from = pos
        fling = ValueAnimator.ofFloat(0f, frames).apply {
            duration = 900; interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { pos = from + it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private val spinTick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            if (autoSpin && Motion.enabled && fling?.isRunning != true && !dragging &&
                System.currentTimeMillis() - touchedAt > Car3D.AUTO_PAUSE_MS) { pos += 1f; invalidate() }
            postDelayed(this, Car3D.AUTO_FRAME_MS)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); postDelayed(spinTick, Car3D.AUTO_START_MS) }
    override fun onDetachedFromWindow() { removeCallbacks(spinTick); fling?.cancel(); cache.evictAll(); super.onDetachedFromWindow() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, topInset + (w * 0.52f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (names.isEmpty()) return
        val b = frame(Car3D.frameAt(pos, names.size)) ?: return
        val area = RectF(0f, topInset.toFloat(), width.toFloat(), height.toFloat())
        val scale = minOf(area.width() / b.width, area.height() / b.height)
        val w = b.width * scale; val h = b.height * scale
        dst.set(area.centerX() - w / 2, area.bottom - h, area.centerX() + w / 2, area.bottom)
        drawUnder(canvas, dst)
        canvas.drawBitmap(b, null, dst, paint)
        drawOver(canvas, dst, Car3D.frameAt(pos, names.size))
    }

    /** Hooks for a view that adds to the car (Drive Mode): [dst] is where the frame is drawn. */
    protected open fun drawUnder(canvas: Canvas, dst: RectF) {}
    protected open fun drawOver(canvas: Canvas, dst: RectF, frame: Int) {}

    companion object {
        const val GLIDE_AFTER_TOUCH_MS = 8_000L
        fun frameNames(context: Context): List<String> =
            runCatching { context.assets.list("car3d")?.filter { it.endsWith(".webp") }?.sorted() }.getOrNull().orEmpty()
    }
}

/** The 3D turntable's pure parts (tested). */
object Car3D {
    const val MIN_FRAMES = 24
    /** 72 frames, 5 degrees apart; frame 6 (30 degrees) is the front three-quarter view. */
    const val START_FRAME = 6
    const val CACHE_FRAMES = 18
    /** Auto spin: one frame every 110 ms (a full turn in ~8 s), after 2 s, and 15 s after a touch. */
    const val AUTO_FRAME_MS = 110L
    const val AUTO_START_MS = 2_000L
    const val AUTO_PAUSE_MS = 15_000L
    const val FRAMES_PER_NUDGE = 9
    /** A drag across the whole view turns the car half way round (36 frames). */
    fun dragToFrames(dx: Float, width: Int): Float = if (width <= 0) 0f else -dx / width * 36f
    fun frameAt(pos: Float, n: Int): Int = if (n <= 0) 0 else Math.floorMod(Math.round(pos), n)
    /** Frames to turn from [pos] to [frame] the short way round (negative = the other direction). */
    fun shortestTurn(pos: Float, frame: Int, n: Int): Float {
        if (n <= 0) return 0f
        var d = (frame - pos) % n
        if (d > n / 2f) d -= n
        if (d < -n / 2f) d += n
        return d
    }
}
