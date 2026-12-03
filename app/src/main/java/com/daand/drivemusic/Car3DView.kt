package com.daand.drivemusic

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.RectF
import android.os.SystemClock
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
    /** Where the car is turned to, in frames (for handing the car from one screen to the next). */
    var position: Float
        get() = pos
        set(v) { fling?.cancel(); pos = v; invalidate() }
    /** Room kept free below the car, as a share of the view's height (Drive Mode: the road in front of it). */
    var bottomRoom = 0f
        set(v) { field = v; invalidate() }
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

    /**
     * Turning by itself runs at the screen's refresh rate (not one frame step every 110 ms): each draw moves
     * the car on by the time since the last one, and the two nearest frames are blended ([onDraw]).
     * [lastSpinAt] is the uptime of the last step, 0 while not turning; [spinTick] only checks now and then
     * whether turning should start (after a touch, after the start delay, when allowed again).
     */
    private var lastSpinAt = 0L
    private var attachedAt = 0L
    // Not with the phone's "remove animations" on either: endless motion is what that setting asks to stop
    // (and a view redrawing 60 times a second never lets the emulator tests see the screen settle).
    private fun spinWanted(now: Long) = autoSpin && Motion.enabled && android.animation.ValueAnimator.areAnimatorsEnabled() && fling?.isRunning != true && !dragging && isShown &&
        System.currentTimeMillis() - touchedAt > Car3D.AUTO_PAUSE_MS && now - attachedAt >= Car3D.AUTO_START_MS

    private val spinTick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            val now = SystemClock.uptimeMillis()
            if (lastSpinAt == 0L && spinWanted(now)) { lastSpinAt = now; postInvalidateOnAnimation() }
            postDelayed(this, 250L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // The start delay only the first time: the home screen re-adds the same car on every redraw.
        if (attachedAt == 0L) attachedAt = SystemClock.uptimeMillis()
        lastSpinAt = 0L; postDelayed(spinTick, 250L)
    }
    override fun onDetachedFromWindow() { removeCallbacks(spinTick); fling?.cancel(); cache.evictAll(); super.onDetachedFromWindow() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, topInset + (w * 0.52f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (names.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        if (lastSpinAt != 0L) {
            if (spinWanted(now)) {
                // A dropped frame or a pause doesn't make it jump: at most 100 ms of turning per draw.
                pos += minOf(now - lastSpinAt, 100L) / Car3D.AUTO_FRAME_MS.toFloat()
                lastSpinAt = now
                postInvalidateOnAnimation()
            } else lastSpinAt = 0L
        }
        val n = names.size
        val (near, far, t) = Car3D.blend(pos, n)
        val b = frame(near) ?: return
        imageRect(b.width, b.height, dst)
        drawUnder(canvas, dst)
        drawReflection(canvas, b, dst)
        val shake = carShake()
        if (shake != 0f) { canvas.save(); canvas.translate(0f, shake) }
        // The nearer frame solid, the other faded over it: smooth between the 5-degree steps, never see-through.
        paint.alpha = 255
        canvas.drawBitmap(b, null, dst, paint)
        if (t > 0.02f && Motion.enabled) frame(far)?.let { paint.alpha = (t * 255).toInt(); canvas.drawBitmap(it, null, dst, paint); paint.alpha = 255 }
        if (shake != 0f) canvas.restore()
        drawOver(canvas, dst, pos)
    }

    /** Where a [bw] x [bh] frame is drawn in this view (fitted, centred, standing on the bottom less [bottomRoom]). */
    private fun imageRect(bw: Int, bh: Int, out: RectF) {
        val area = RectF(0f, topInset.toFloat(), width.toFloat(), height * (1 - bottomRoom))
        val scale = minOf(area.width() / bw, area.height() / bh)
        val w = bw * scale; val h = bh * scale
        out.set(area.centerX() - w / 2, area.bottom - h, area.centerX() + w / 2, area.bottom)
    }

    /**
     * Where the car picture is on the screen right now (moves and scaling included), or null before the first
     * frame is loaded. Used to hand the car from the home screen to Drive Mode at exactly the same spot.
     */
    fun imageOnScreen(): RectF? {
        if (names.isEmpty() || width == 0) return null
        val b = frame(Car3D.frameAt(pos, names.size)) ?: return null
        val r = RectF(); imageRect(b.width, b.height, r)
        val loc = IntArray(2); getLocationOnScreen(loc)
        return RectF(loc[0] + r.left * scaleX, loc[1] + r.top * scaleY, loc[0] + r.right * scaleX, loc[1] + r.bottom * scaleY)
    }

    /** Where the car picture would be with no move or scaling applied (where a hand-off lands). */
    fun imageAtRest(): RectF? {
        val r = imageOnScreen() ?: return null
        val loc = IntArray(2); getLocationOnScreen(loc)
        // Undo this view's own translation and scale (pivot at 0,0 while handing off).
        val ox = loc[0] - translationX; val oy = loc[1] - translationY
        return RectF(ox + (r.left - loc[0]) / scaleX, oy + (r.top - loc[1]) / scaleY, ox + (r.right - loc[0]) / scaleX, oy + (r.bottom - loc[1]) / scaleY)
    }

    /** How far to move the car picture down this frame (Drive Mode: the engine running). */
    protected open fun carShake(): Float = 0f

    /** How strongly the car is mirrored in the floor (0 = not at all): a road under it, say, wants none. */
    protected open fun reflection(): Float = 1f

    private val reflectPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fadePaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var fadeFor = 0f

    /**
     * The car mirrored in a dark, glossy floor, fading out quickly - the showroom look of a car maker's app.
     * Mirrored at the wheels (the frames' solid part ends at [WHEEL_LINE] of their height; under it is the
     * baked-in shadow) and only drawn below that line, behind the car and its shadow.
     */
    private fun drawReflection(canvas: Canvas, b: Bitmap, dst: RectF) {
        val k = reflection()
        if (k <= 0.01f) return
        val line = dst.top + dst.height() * WHEEL_LINE
        val bottom = minOf(height.toFloat(), line + dst.height() * 0.45f)
        if (bottom - line < 2f) return
        if (fadeFor != bottom - line) {
            fadeFor = bottom - line
            fadePaint.shader = LinearGradient(0f, 0f, 0f, fadeFor, intArrayOf(0x55000000, 0x1A000000, 0), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        }
        val layer = canvas.saveLayer(dst.left, line, dst.right, bottom, null)
        canvas.save()
        canvas.scale(1f, -1f, 0f, line)
        reflectPaint.alpha = (k * 255).toInt()
        canvas.drawBitmap(b, null, dst, reflectPaint)
        canvas.restore()
        canvas.translate(0f, line)
        canvas.drawRect(dst.left, 0f, dst.right, fadeFor, fadePaint)
        canvas.restoreToCount(layer)
    }

    /** Hooks for a view that adds to the car (Drive Mode): [dst] is where the frame is drawn, [pos] in frames. */
    protected open fun drawUnder(canvas: Canvas, dst: RectF) {}
    protected open fun drawOver(canvas: Canvas, dst: RectF, pos: Float) {}

    companion object {
        /** Where the car's wheels stand in every frame, as a share of its height (measured: 215 of 282 rows). */
        const val WHEEL_LINE = 0.762f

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
    /**
     * Between two frames: (the nearer frame, the other one, how much of the other to fade in: 0..0.5).
     * The nearer one is drawn solid, so the car is never see-through while it turns.
     */
    fun blend(pos: Float, n: Int): Triple<Int, Int, Float> {
        if (n <= 0) return Triple(0, 0, 0f)
        val lo = Math.floor(pos.toDouble()).toInt()
        val f = pos - lo
        val a = Math.floorMod(lo, n); val b = Math.floorMod(lo + 1, n)
        return if (f < 0.5f) Triple(a, b, f) else Triple(b, a, 1 - f)
    }
    /** Frames to turn from [pos] to [frame] the short way round (negative = the other direction). */
    fun shortestTurn(pos: Float, frame: Int, n: Int): Float {
        if (n <= 0) return 0f
        var d = (frame - pos) % n
        if (d > n / 2f) d -= n
        if (d < -n / 2f) d += n
        return d
    }
}
