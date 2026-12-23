package com.daand.drivemusic

import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.TextView

/**
 * The app's animations, kept short and in one place.
 *
 * They run on their own frame clock (Choreographer) instead of Android's animators, because those
 * are switched off entirely when the phone's animations are off (Samsung "Remove animations",
 * developer animation scale 0) - then nothing in the app would ever move. The app's own switch
 * ([enabled], Drive Mode settings) turns them off instead.
 */
object Motion {
    private val ease = DecelerateInterpolator(2f)
    /** How the menus move: off at once, a soft landing. */
    val OUT: Interpolator = Bezier(0.2f, 0.8f, 0.2f, 1f)
    /** The same with a touch too far and back: thumbs, frames, what you let go of. */
    val SPRING: Interpolator = Bezier(0.3f, 1.25f, 0.4f, 1f)

    /** A curve as CSS has them, from (0,0) to (1,1), worked out here: Android's own needs its native graphics (not in the unit tests). */
    class Bezier(private val x1: Float, private val y1: Float, private val x2: Float, private val y2: Float) : Interpolator {
        private fun at(a: Float, b: Float, t: Float) = ((1 + 3 * a - 3 * b) * t + 3 * b - 6 * a) * t * t + 3 * a * t
        override fun getInterpolation(x: Float): Float {
            if (x <= 0f) return 0f
            if (x >= 1f) return 1f
            var lo = 0f; var hi = 1f
            repeat(18) { val m = (lo + hi) / 2; if (at(x1, x2, m) < x) lo = m else hi = m }
            return at(y1, y2, (lo + hi) / 2)
        }
    }

    /** The app's own setting (on by default); off = everything jumps straight to its end. */
    @Volatile var enabled = true

    /** A running animation; [cancel] stops it where it is (without calling its end). */
    class Handle internal constructor(
        private val durationMs: Long, private val delayMs: Long, private val interp: Interpolator?,
        private val repeat: Boolean, private val update: (Float) -> Unit, private val end: () -> Unit,
    ) : Choreographer.FrameCallback {
        private var startNs = 0L
        @Volatile var cancelled = false; private set
        internal fun start() {
            if (!enabled) { update(1f); over = true; end(); return }
            startNs = (android.os.SystemClock.uptimeMillis() + delayMs) * 1_000_000   // the clock the frames are stamped with
            // Where it is now: at its start while it waits, and part of the way when it began before this ([delayMs] < 0).
            if (delayMs > 0) update(0f)
            else if (delayMs < 0) (-delayMs / durationMs.toFloat()).coerceAtMost(1f).let { update(interp?.getInterpolation(it) ?: it) }
            Choreographer.getInstance().postFrameCallback(this)
        }
        override fun doFrame(frameTimeNanos: Long) {
            if (cancelled) return
            val now = frameTimeNanos   // when this picture is shown, so every step is as long as the screen's
            if (now < startNs) { Choreographer.getInstance().postFrameCallback(this); return }
            val raw = ((now - startNs) / 1_000_000.0 / durationMs).toFloat()
            if (repeat) {
                update(raw % 1f)
                Choreographer.getInstance().postFrameCallback(this)
                return
            }
            val t = raw.coerceIn(0f, 1f)
            update(interp?.getInterpolation(t) ?: t)
            if (t < 1f) Choreographer.getInstance().postFrameCallback(this) else { over = true; end() }
        }
        fun cancel() { cancelled = true; Choreographer.getInstance().removeFrameCallback(this) }
        private var over = false
        /** Straight to where it was going. */
        fun finish() { if (cancelled || over) return; cancel(); update(1f); over = true; end() }
    }

    /** Runs [update] with 0..1 (eased) every frame for [durationMs], then [end]. Main thread. */
    fun play(durationMs: Long, delayMs: Long = 0, interp: Interpolator? = ease, update: (Float) -> Unit, end: () -> Unit = {}): Handle =
        Handle(durationMs, delayMs, interp, false, update, end).also { it.start() }

    /** One animation per view and [slot]: a new one replaces (cancels) the old one in that slot. */
    internal fun slot(v: View, slot: Int, h: Handle?) {
        (v.getTag(slot) as? Handle)?.cancel()
        v.setTag(slot, h)
    }

    /**
     * A page appears: its blocks rise one after another and the line icons draw themselves. [gone] = how long ago that began,
     * for a page built again halfway. Only the first few wait their turn, so a long page is there as soon as a short one.
     */
    fun enter(root: ViewGroup, gone: Long = 0) {
        val up = 30 * root.resources.displayMetrics.density
        for (i in 0 until root.childCount) {
            val v = root.getChildAt(i)
            v.alpha = 0f; v.translationY = up
            slot(v, R.id.motion_enter, play(RISE_MS, FIRST_MS + minOf(i, MAX_STAGGER) * STAGGER_MS - gone, OUT, update = { f -> v.alpha = f; v.translationY = (1 - f) * up }))
        }
        var n = 0
        icons(root) { if ((it.drawable as LineIcon).kind != LineIcon.Kind.CHEVRON) drawIn(it, 150 + minOf(n++, 12) * 45 - gone) }
    }
    /** How long [enter] takes, all in all. */
    const val ENTER_MS = 1_300L

    private fun icons(v: View, each: (ImageView) -> Unit) {
        if (v is ImageView && v.drawable is LineIcon) each(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) icons(v.getChildAt(i), each)
    }

    /** A line icon draws itself, as with a pen. */
    fun drawIn(v: ImageView, delayMs: Long = 0, durationMs: Long = 620) {
        val icon = v.drawable as? LineIcon ?: return
        slot(v, R.id.motion_draw, play(durationMs, delayMs, update = { icon.drawn = it }))
    }

    /** Going back: a quick, plain fade (no stagger - you've seen this page already). */
    fun fadeIn(root: View) {
        root.alpha = 0f
        slot(root, R.id.motion_enter, play(180, update = { root.alpha = it }))
    }

    /** [v] turns to [degrees] from how it stands now. */
    fun turn(v: View, degrees: Float) {
        val from = v.rotation
        slot(v, R.id.motion_scale, play(300, interp = OUT, update = { v.rotation = from + (degrees - from) * it }))
    }

    /** To another strength, from the one it has. */
    fun fadeTo(v: View, alpha: Float) {
        val from = v.alpha
        slot(v, R.id.motion_enter, play(300, update = { v.alpha = from + (alpha - from) * it }))
    }

    /** A gentle, endless pulse (the "Driving" dot). */
    fun pulse(v: View) = loop(v, 1800) { f -> v.alpha = 0.72f + 0.28f * Math.cos(f * 2 * Math.PI).toFloat() }

    /** [update] gets 0..1 over and over, every [periodMs], for as long as the view is on a screen. */
    fun loop(v: View, periodMs: Long, update: (Float) -> Unit) {
        fun start() { if (enabled) slot(v, R.id.motion_loop, Handle(periodMs, 0, null, true, update) {}.also { it.start() }) }
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = start()
            override fun onViewDetachedFromWindow(view: View) { slot(view, R.id.motion_loop, null); view.alpha = 1f }
        })
        if (v.isAttachedToWindow) start()
    }

    /** A slow settle-in zoom for a photo (like a camera easing back). Runs alongside the page's glide-in. */
    fun settle(v: View) {
        slot(v, R.id.motion_scale, play(1100, update = { f -> val s = 1.08f - 0.08f * f; v.scaleX = s; v.scaleY = s }))
    }

    /** New text slides in from below while the old fades (song title changing). */
    fun swapText(tv: TextView, text: CharSequence) {
        if (tv.text == text) return
        if (tv.text.isNullOrEmpty() || !tv.isAttachedToWindow || !enabled) { tv.text = text; return }
        val d = tv.resources.displayMetrics.density
        val a0 = tv.alpha   // a swap cut short mid-way carries on from where it was, no flash back to full
        slot(tv, R.id.motion_enter, play(120, update = { f -> tv.alpha = a0 * (1 - f); tv.translationY = -8 * d * f }, end = {
            tv.text = text
            slot(tv, R.id.motion_enter, play(220, update = { f -> tv.alpha = f; tv.translationY = 10 * d * (1 - f) }))
        }))
    }

    /** A small, quiet nudge: a chosen tab settling in (scale 0.94 -> 1). */
    fun nudge(v: View) {
        slot(v, R.id.motion_scale, play(240, update = { f -> val s = 0.94f + 0.06f * f; v.scaleX = s; v.scaleY = s }))
    }

    /**
     * Shows or hides [v] gently: in, it slides down a little while fading in; out, it fades then goes. Nothing
     * happens if it already is (or is already heading) that way, so it can be called on every update.
     */
    fun showIf(v: View, show: Boolean) {
        val heading = v.getTag(R.id.motion_show) as? Boolean ?: (v.visibility == View.VISIBLE)
        if (heading == show) return
        v.setTag(R.id.motion_show, show)
        if (!enabled || !v.isAttachedToWindow) {
            slot(v, R.id.motion_fade, null)
            v.visibility = if (show) View.VISIBLE else View.GONE; v.alpha = 1f; v.translationY = 0f
            return
        }
        val d = v.resources.displayMetrics.density
        val from = if (v.visibility == View.VISIBLE) v.alpha else 0f
        if (show) {
            v.visibility = View.VISIBLE
            slot(v, R.id.motion_fade, play(240, update = { f ->
                v.alpha = from + (1 - from) * f; v.translationY = -8 * d * (1 - f)
            }))
        } else {
            slot(v, R.id.motion_fade, play(180, update = { f -> v.alpha = from * (1 - f) },
                end = { v.visibility = View.GONE; v.alpha = 1f; v.translationY = 0f }))
        }
    }

    /** A quick pop - the play/pause icon flipping. */
    fun pop(v: View) {
        slot(v, R.id.motion_scale, play(280, interp = OvershootInterpolator(2.5f), update = { f ->
            val s = 0.82f + 0.18f * f; v.scaleX = s; v.scaleY = s; v.rotation = -12f * (1 - f)
        }))
    }

    /** Press feedback: shrink a little while held, spring back on release. */
    fun press(v: View, scale: Float, down: Boolean) {
        val from = v.scaleX
        val to = if (down) scale else 1f
        slot(v, R.id.motion_scale, play(if (down) 80 else 140, update = { f -> val s = from + (to - from) * f; v.scaleX = s; v.scaleY = s }))
    }

    /**
     * Dashboard self-test feel: a number counts up from 0 to its value ("72", "2350", "88 °C", "14.1 V",
     * "≈ 385 km"). Text without a number is just set.
     */
    fun countUp(tv: TextView, text: String, durationMs: Long = 650) {
        val m = NUMBER.find(text)
        val target = m?.value?.toDoubleOrNull()
        if (m == null || target == null || target <= 0) { tv.text = text; return }
        val decimals = m.value.substringAfter('.', "").length
        val before = text.substring(0, m.range.first); val after = text.substring(m.range.last + 1)
        stop(tv)
        tv.setTag(R.id.count_target, text)
        tv.setTag(R.id.count_anim, play(durationMs, update = { f ->
            val v = target * f
            tv.text = before + (if (decimals > 0) "%.${decimals}f".format(java.util.Locale.ROOT, v) else Math.round(v).toString()) + after
        }, end = { tv.setTag(R.id.count_anim, null); tv.setTag(R.id.count_target, null); tv.text = text }))
    }

    /**
     * A number that changed rolls to its new value (speed 48 -> 52 passes 49, 50, 51) instead of jumping, like
     * a car's own display; from wherever it is now if it was still rolling. Anything that isn't the same
     * number in the same words (units, decimals) is just set.
     */
    fun rollTo(tv: TextView, text: String, durationMs: Long = 320) {
        val shown = tv.text.toString()
        val a = NUMBER.find(shown); val b = NUMBER.find(text)
        val from = a?.value?.toDoubleOrNull(); val to = b?.value?.toDoubleOrNull()
        val decimals = b?.value?.substringAfter('.', "")?.length ?: 0
        if (a == null || b == null || from == null || to == null || from == to ||
            shown.substring(0, a.range.first) != text.substring(0, b.range.first) ||
            shown.substring(a.range.last + 1) != text.substring(b.range.last + 1) ||
            (a.value.substringAfter('.', "").length) != decimals) { stop(tv); tv.text = text; return }
        val before = text.substring(0, b.range.first); val after = text.substring(b.range.last + 1)
        stop(tv)
        tv.setTag(R.id.count_target, text)
        tv.setTag(R.id.count_anim, play(durationMs, update = { f ->
            val v = from + (to - from) * f
            val t = before + (if (decimals > 0) "%.${decimals}f".format(java.util.Locale.ROOT, v) else Math.round(v).toString()) + after
            if (tv.text.toString() != t) tv.text = t
        }, end = { tv.setTag(R.id.count_anim, null); tv.setTag(R.id.count_target, null); tv.text = text }))
    }

    /** What a TextView shows - or is counting up to. */
    fun target(tv: TextView): CharSequence = (tv.getTag(R.id.count_target) as? CharSequence) ?: tv.text

    /** Stops a count-up in progress (a newer value arrived): the caller sets the new text right after. */
    fun stop(tv: TextView) {
        (tv.getTag(R.id.count_anim) as? Handle)?.cancel()
        tv.setTag(R.id.count_anim, null); tv.setTag(R.id.count_target, null)
    }

    private val NUMBER = Regex("""\d+(\.\d+)?""")
    private const val MAX_STAGGER = 7
    private const val STAGGER_MS = 55L
    private const val FIRST_MS = 70L
    private const val RISE_MS = 520L
}
