package com.daand.drivemusic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.LruCache
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import com.daand.drivemusic.drive.PinchZoom
import kotlin.math.abs

/**
 * The owner's car in 3D: a full turn rendered from a 3D model of the 2010-2012 ASX (titanium grey, no roof
 * rails - see docs/ASX_CAR_RESEARCH.md), 72 frames 5 degrees apart in assets/car3d. Drag to spin it, a
 * flick keeps it turning; it spins slowly by itself until touched (never with animations off). Frames are
 * decoded in the background a few steps ahead, with a cache of half a turn, so turning never waits on one.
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
        set(v) { stopFling(); pos = v; invalidate() }
    /** Room kept free below the car, as a share of the view's height (Drive Mode: the road in front of it). */
    var bottomRoom = 0f
        set(v) { field = v; invalidate() }
    /** How big the car is drawn against fitting the view (Drive Mode zooms out behind the car while driving). */
    protected var zoom = 1f
    /** Pinch value (1 = as is, down to [PinchZoom.MIN_BIRDS]); see [PinchZoom]. Drive Mode only ([pinchEnabled]). */
    private var pinch = 1f
    private var resetting = false
    private var touching = false
    /** A finger is on the car (for the demo's fps readout). */
    internal val held get() = touching
    private var multi = false
    private var lastTapAt = 0L
    protected open val pinchEnabled get() = false
    /** Is there a map to blend into (else the pinch stops at the 3D limit)? */
    protected open val birdsAllowed get() = false
    /** The user's zoom on top of [zoom] (1 = none), and how far the view has become the flat map (0..1). */
    protected val userZoom get() = PinchZoom.userZoom(pinch)
    protected val birdsAmount get() = if (pinchEnabled) PinchZoom.birdsEye(pinch) else 0f
    internal val zoomNow get() = zoom * userZoom
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { resetting = false; parent?.requestDisallowInterceptTouchEvent(true); return pinchEnabled }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            pinch = (pinch * d.scaleFactor).coerceIn(PinchZoom.floor(birdsAllowed), 1f); invalidate(); return true
        }
    })

    /**
     * Eases the pinch back to 1 once double-tapped or [PinchZoom.IDLE_RESET_MS] after the last touch, by [share] of the
     * way (already scaled by frame time); also pulls it up to the 3D limit when the map goes. True while it still moves.
     */
    protected fun easePinch(share: Float, mapShown: Boolean): Boolean {
        if (pinch >= 1f) return false
        if (!touching && !mapShown && pinch < PinchZoom.MIN_3D) pinch = PinchZoom.MIN_3D
        if (!touching && System.currentTimeMillis() - touchedAt > PinchZoom.IDLE_RESET_MS) resetting = true
        if (!resetting || touching) return false
        pinch = if (!Motion.enabled) 1f else (pinch + (1f - pinch) * share).let { if (it > 0.995f) 1f else it }
        if (pinch >= 1f) resetting = false
        return pinch < 1f
    }
    protected val frameCount get() = names.size
    private var touchedAt = 0L
    private var downX = 0f
    private var downPos = 0f
    private var dragging = false
    private var velocity: VelocityTracker? = null
    /** The turn going on by itself, on the app's own clock ([Motion]): Android's animators jump to the end with the phone's animations off. */
    private var fling: Motion.Handle? = null
    private fun stopFling() { fling?.cancel(); fling = null }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()

    init {
        contentDescription = "Your car in 3D. Drag sideways to turn it."
        isClickable = true
    }

    override fun nudge() = spinBy(Car3D.FRAMES_PER_NUDGE.toFloat())

    /** Any thread but the main one, please: tens of milliseconds. */
    internal fun decode(i: Int): Bitmap? = runCatching {
        // Decoded at the size it is shown: a half or a quarter of the frame in a small view (never on the A57's full-width car).
        val probe = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.assets.open("car3d/" + names[i]).use { BitmapFactory.decodeStream(it, null, probe) }
        val sample = Car3D.sampleSize(fitScale(probe.outWidth, probe.outHeight))
        val b = context.assets.open("car3d/" + names[i]).use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inMutable = true; inSampleSize = sample })
        } ?: return@runCatching null
        // The rendered shadow runs into the picture's edges: over the road, the bay or the buildings its cut-off
        // showed as a hard line and the picture's rectangle. Faded out towards the edges instead (car untouched).
        if (b.isMutable) {
            val px = IntArray(b.width * b.height)
            b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
            if (Car3D.featherShadow(px, b.width, b.height, Car3D.SHADOW_FEATHER_PX / sample)) b.setPixels(px, 0, b.width, 0, 0, b.width, b.height)
        }
        b
    }.getOrNull()

    /** A frame, decoded right here if it isn't cached (only for the very first one, or a hand-off). */
    private fun frame(i: Int): Bitmap? {
        cache.get(i)?.let { return it }
        val b = decode(i) ?: return null
        cache.put(i, b)
        return b
    }

    /** Frames being decoded in the background (main thread only). */
    private val loading = HashSet<Int>()

    /** Decode frame [i] in the background, so turning never waits for a picture on the main thread. */
    private fun preload(i: Int) {
        val n = names.size
        if (n == 0) return
        val k = Math.floorMod(i, n)
        if (cache.get(k) != null || !loading.add(k)) return
        LOADER.execute {
            val b = decode(k)
            post { loading.remove(k); if (b != null && isAttachedToWindow) { cache.put(k, b); invalidate() } }
        }
    }

    /** The frame for [i] if it's ready; otherwise the nearest one that is (the next draw has the right one). */
    private fun frameOrNearest(i: Int): Bitmap? {
        cache.get(i)?.let { return it }
        val n = names.size
        // The nearest decoded one, whichever way (19 Dec 2026): swinging round to the chase view the angle moves a step
        // every ~50 ms, faster than one loader thread decodes, and a frame more than 4 steps from any cached one was then
        // decoded right here on the main thread - 100 ms and more each, the demo's 10 fps after letting go of the car.
        for (d in 1..n / 2) {
            cache.get(Math.floorMod(i + d, n))?.let { preload(i); return it }
            cache.get(Math.floorMod(i - d, n))?.let { preload(i); return it }
        }
        return frame(i)   // nothing cached at all: the very first frame
    }

    /** Decode the frames from where the car is turned now to [target] (the shortest way) in the background, in that order. */
    protected fun warm(target: Int) {
        val n = names.size
        if (n == 0) return
        val from = Car3D.frameAt(pos, n)
        val d = Math.round(Car3D.shortestTurn(from.toFloat(), target, n))
        val step = if (d >= 0) 1 else -1
        for (k in 0..Math.abs(d)) preload(from + k * step)
        for (k in 1..Car3D.PRELOAD) { preload(target + k); preload(target - k) }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        touchedAt = System.currentTimeMillis()
        if (pinchEnabled) scaleDetector.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> { multi = true; dragging = false }
            MotionEvent.ACTION_DOWN -> {
                touching = true; multi = false
                stopFling(); downX = e.x; downPos = pos; dragging = false
                velocity?.recycle(); velocity = VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                val dx = e.x - downX
                if (multi) return true   // two fingers pinch, they don't turn the car
                if (!dragging && abs(dx) > slop) { dragging = true; parent?.requestDisallowInterceptTouchEvent(true) }
                if (dragging) { pos = downPos + Car3D.dragToFrames(dx, width); invalidate() }
            }
            MotionEvent.ACTION_UP -> {
                touching = false
                velocity?.addMovement(e)
                if (pinch < 1f) postInvalidateDelayed(PinchZoom.IDLE_RESET_MS + 100L)
                if (multi) { /* the end of a pinch: no turn, no tap */ }
                else if (dragging) {
                    velocity?.computeCurrentVelocity(1000)
                    val vx = velocity?.xVelocity ?: 0f
                    if (abs(vx) > 400 && Motion.enabled) spinBy(Car3D.dragToFrames(vx * 0.35f, width))
                } else if (pinch < 1f && touchedAt - lastTapAt < 300L) { resetting = true; lastTapAt = 0L; invalidate() }   // double tap: back to normal
                else { lastTapAt = touchedAt; onTap?.invoke(); performClick() }
                velocity?.recycle(); velocity = null; dragging = false
            }
            MotionEvent.ACTION_CANCEL -> { touching = false; velocity?.recycle(); velocity = null; dragging = false }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    /** Turn the shortest way to [frame] (e.g. the front three-quarter view when you drive off). */
    fun glideTo(frame: Int, durationMs: Long = 900L) {
        if (names.isEmpty()) return
        val n = names.size
        val d = Car3D.shortestTurn(pos, frame, n)
        if (Math.abs(d) < 0.5f) return
        // Never against your finger: not while dragging or turning, nor in the seconds after a touch.
        if (fling != null || dragging || System.currentTimeMillis() - touchedAt < GLIDE_AFTER_TOUCH_MS) return
        spinBy(d, durationMs)
    }

    protected fun spinBy(frames: Float, durationMs: Long = 900L) {
        stopFling()
        if (!Motion.enabled || durationMs <= 0L) { pos += frames; invalidate(); return }
        val from = pos
        fling = Motion.play(durationMs,
            interp = if (durationMs > 900L) android.view.animation.AccelerateDecelerateInterpolator() else DecelerateInterpolator(1.6f),
            update = { pos = from + frames * it; invalidate() }, end = { fling = null })
    }

    /**
     * Turning by itself runs at the screen's refresh rate (not one frame step every 110 ms): each draw moves
     * the car on by the time since the last one; the nearest frame is drawn ([onDraw]).
     * [lastSpinAt] is the uptime of the last step, 0 while not turning; [spinTick] only checks now and then
     * whether turning should start (after a touch, after the start delay, when allowed again).
     */
    private var lastSpinAt = 0L
    private var attachedAt = 0L
    // Not with the phone's "remove animations" on either: endless motion is what that setting asks to stop
    // (and a view redrawing 60 times a second never lets the emulator tests see the screen settle).
    private fun spinWanted(now: Long) = autoSpin && Motion.enabled && android.animation.ValueAnimator.areAnimatorsEnabled() && fling == null && !dragging && isShown &&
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
        evictLater.removeCallbacksAndMessages(null)
        // The start delay only the first time: the home screen re-adds the same car on every redraw.
        if (attachedAt == 0L) attachedAt = SystemClock.uptimeMillis()
        lastSpinAt = 0L; postDelayed(spinTick, 250L)
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(spinTick); stopFling()
        // Not straight away: the home screen re-adds the same car on every redraw, and dropping the frames
        // then would make the next draw decode one on the main thread. Off screen for a while: free them.
        evictLater.removeCallbacksAndMessages(null)
        evictLater.postDelayed({ if (!isAttachedToWindow) cache.evictAll() }, 3_000L)
        super.onDetachedFromWindow()
    }
    private val evictLater = android.os.Handler(android.os.Looper.getMainLooper())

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
        // One frame, the nearest, always sharp. (Fading the next frame over it left a ghost outline
        // while turning - 3 Dec on the A57; at 5 degrees a step, the steps don't show.)
        val at = Car3D.frameAt(pos, n)
        val b = frameOrNearest(at) ?: return
        // The frames either side, ready before the car gets there.
        for (d in 1..Car3D.PRELOAD) { preload(at + d); preload(at - d) }
        imageRect(b.width, b.height, dst)
        drawUnder(canvas, dst)
        val shake = carShake()
        if (shake != 0f) { canvas.save(); canvas.translate(0f, shake) }
        canvas.drawBitmap(b, null, dst, paint)
        drawOnCar(canvas, dst, at)   // moving with the car (the doors)
        if (shake != 0f) canvas.restore()
        drawOver(canvas, dst, Math.round(pos).toFloat())   // lamps and labels on the frame shown
    }

    /** How much a [bw] x [bh] frame is scaled to fit this view (zoom not included; 0 before the first layout). Read on the loader thread too. */
    private fun fitScale(bw: Int, bh: Int): Float =
        if (width == 0) 0f else minOf(width.toFloat() / bw, (height * (1 - bottomRoom) - topInset) / bh)

    /** Frames decoded for another size are no use: start again (a rotation, a new layout). */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); cache.evictAll() }

    /** Half a turn in memory, a quarter while parked for a while (the car stays put; the frames are decoded again when it moves). */
    fun cacheSmall(small: Boolean) { val n = if (small) Car3D.CACHE_FRAMES / 2 else Car3D.CACHE_FRAMES; if (cache.maxSize() != n) cache.resize(n) }

    /**
     * Where a [bw] x [bh] frame is drawn in this view (fitted, centred, standing on the bottom less [bottomRoom]) - or, on
     * the way from or to the home screen, that far towards where the car stands there ([flyTo], [flown] 1 = there).
     */
    private fun imageRect(bw: Int, bh: Int, out: RectF) {
        val area = RectF(0f, topInset.toFloat(), width.toFloat(), height * (1 - bottomRoom))
        val scale = minOf(area.width() / bw, area.height() / bh) * zoomNow
        val w = bw * scale; val h = bh * scale
        out.set(area.centerX() - w / 2, area.bottom - h, area.centerX() + w / 2, area.bottom)
        val to = there ?: return
        fun mix(a: Float, b: Float) = a + (b - a) * flown
        out.set(mix(out.left, to.left), mix(out.top, to.top), mix(out.right, to.right), mix(out.bottom, to.bottom))
    }

    /** [imageRect] for whoever draws the car instead of this view. */
    protected fun pictureRect(out: RectF) { if (picW > 0) imageRect(picW, picH, out) }
    private val picSize by lazy {
        BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { o -> context.assets.open("car3d/" + names[0]).use { BitmapFactory.decodeStream(it, null, o) } }
    }
    private val picW get() = picSize.outWidth
    private val picH get() = picSize.outHeight

    private var there: RectF? = null
    /** 1 = the car stands where it does on the home screen, 0 = in its own place here. */
    var flown = 0f
        set(v) { field = v; if (v == 0f) there = null; invalidate() }
    /** The home screen's spot for the car's picture, on the screen (before setting [flown]). */
    fun flyTo(onScreen: RectF) {
        val loc = IntArray(2); getLocationOnScreen(loc)
        there = RectF(onScreen).apply { offset(-loc[0].toFloat(), -loc[1].toFloat()) }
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

    /** How far to move the car picture down this frame (Drive Mode: the engine running). */
    protected open fun carShake(): Float = 0f


    /** Hooks for a view that adds to the car (Drive Mode): [dst] is where the frame is drawn, [pos] in frames. */
    protected open fun drawUnder(canvas: Canvas, dst: RectF) {}
    protected open fun drawOver(canvas: Canvas, dst: RectF, pos: Float) {}
    /** Drawn onto the car itself, shaking with it: [frame] is the frame just drawn. */
    protected open fun drawOnCar(canvas: Canvas, dst: RectF, frame: Int) {}

    companion object {
        const val GLIDE_AFTER_TOUCH_MS = 8_000L
        /** One background thread decodes frames for every car on screen, in the order asked. */
        internal val LOADER: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "car3d-frames").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }
        fun frameNames(context: Context): List<String> =
            runCatching { context.assets.list("car3d")?.filter { it.startsWith("f_") }?.sorted() }.getOrNull().orEmpty()
    }
}

/** The 3D turntable's pure parts (tested). */
object Car3D {
    const val MIN_FRAMES = 24
    const val FRAMES = 72
    /** 72 frames, 5 degrees apart; frame 6 (30 degrees) is the front three-quarter view. */
    const val START_FRAME = 6
    /** Half a turn in memory (~0.7 MB a frame). */
    const val CACHE_FRAMES = 36
    /** Decode size divisor for a car shown at [fit] times the frame's width: full size above 0.5, then 1/2, 1/4 (power of two, as the decoder wants). */
    fun sampleSize(fit: Float): Int = when { fit <= 0f || fit > 0.5f -> 1; fit > 0.25f -> 2; else -> 4 }
    /** Frames decoded ahead on each side of the one shown. */
    const val PRELOAD = 3
    /** Auto spin: one frame every 110 ms (a full turn in ~8 s), after 2 s, and 15 s after a touch. */
    const val AUTO_FRAME_MS = 110L
    const val AUTO_START_MS = 2_000L
    const val AUTO_PAUSE_MS = 15_000L
    const val FRAMES_PER_NUDGE = 9
    /** A drag across the whole view turns the car half way round (36 frames). */
    fun dragToFrames(dx: Float, width: Int): Float = if (width <= 0) 0f else -dx / width * 36f
    fun frameAt(pos: Float, n: Int): Int = if (n <= 0) 0 else Math.floorMod(Math.round(pos), n)
    /** The band at each edge of a frame over which its shadow fades to nothing (px of the 600 px frame). */
    const val SHADOW_FEATHER_PX = 24
    /** Shadow is rendered pure black: brighter than this (any channel) is the car itself, never faded. */
    private const val SHADOW_MAX_RGB = 20
    /** How far from the car its shadow is gone, as a share of the frame's width. */
    private const val SHADOW_REACH = 0.14f
    /** Fainter shadow than this is the shadow catcher's speckle: dropped (invisible on black, dots on the road). */
    private const val SHADOW_MIN_ALPHA = 6

    /**
     * Fades the car's shadow in a frame's [px] (ARGB, not premultiplied, [w] x [h]) out towards the frame's edges
     * over [band] px and away from the car itself (its own box, [SHADOW_REACH] of the frame's width), smoothly, and drops
     * speckles: on a light road the whole dark rectangle showed. The car's own (non-black) pixels are left as they are.
     * Returns whether anything changed.
     */
    fun featherShadow(px: IntArray, w: Int, h: Int, band: Int = SHADOW_FEATHER_PX): Boolean {
        var changed = false
        var left = w; var right = -1; var foot = -1
        for (i in px.indices) {
            val c = px[i]
            if (c ushr 24 < 128 || maxOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF) <= SHADOW_MAX_RGB) continue
            val x = i % w; if (x < left) left = x; if (x > right) right = x; foot = i / w
        }
        val reach = w * SHADOW_REACH
        for (y in 0 until h) {
            val below = maxOf(0, y - foot) * 2f   // lying flat, seen from low: half as long towards the eye
            val dy = minOf(y, h - 1 - y)
            for (x in 0 until w) {
                val i = y * w + x
                val c = px[i]
                val a = c ushr 24
                if (a == 0) continue
                if (maxOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF) > SHADOW_MAX_RGB) continue
                val d = minOf(dy, x, w - 1 - x)
                var t = minOf(1f, (d + 0.5f) / band)
                if (right >= 0) t = minOf(t, 1f - Math.hypot(maxOf(0, left - x, x - right).toDouble(), below.toDouble()).toFloat() / reach)
                val na = when {
                    a < SHADOW_MIN_ALPHA || t <= 0f -> 0
                    t >= 1f -> a
                    else -> (a * t * t * (3f - 2f * t) + 0.5f).toInt()
                }
                if (na != a) { px[i] = (na shl 24) or (c and 0xFFFFFF); changed = true }
            }
        }
        return changed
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
