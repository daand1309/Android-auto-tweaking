package com.daand.drivemusic.drive

/**
 * Frames per second the 3D scene really draws, told apart by whether a finger is on the car (owner, 19 Dec 2026:
 * "when i hold the car to look around it is fast, when i release it follows the car at 5 fps"). Fed one call per
 * draw, from one thread. A pause of over [IDLE_MS] between two draws is the scene resting (parked), not a slow frame.
 */
class FpsMeter(private val drawnOn: String = "the main thread") {
    private class Tally { var frames = 0; var ms = 0L; var worstGapMs = 0L; var slow = 0; var costNs = 0L; var worstCostNs = 0L; var ticks = 0; var tickMs = 0L; var gpus = 0; var gpuNs = 0L }
    private val held = Tally(); private val free = Tally()
    private var cur: Tally? = null
    private var last = 0L
    private val recent = LongArray(RING); private var n = 0

    /** One draw; [driving] false (parked, easing to a stop) is not counted: the scene rests then on purpose. */
    fun frame(nowMs: Long, fingerOn: Boolean, driving: Boolean = true) {
        val gap = if (last == 0L) 0L else nowMs - last
        last = nowMs
        recent[n++ % RING] = nowMs
        cur = null
        if (!driving || gap <= 0L || gap > IDLE_MS) return
        val t = if (fingerOn) held else free
        cur = t
        t.frames++; t.ms += gap; t.worstGapMs = maxOf(t.worstGapMs, gap)
        if (gap > SLOW_MS) t.slow++
    }

    private var lastTick = 0L
    /** One screen refresh the app was told about (a Choreographer tick, demo only), told apart like the draws: are the ticks slow, or only the drawing? */
    fun tick(nowMs: Long, fingerOn: Boolean) {
        val gap = if (lastTick == 0L) 0L else nowMs - lastTick
        lastTick = nowMs
        if (gap <= 0L || gap > IDLE_MS) return
        (if (fingerOn) held else free).let { it.ticks++; it.tickMs += gap }
    }

    /** What the draw just counted took on its thread (ns). */
    fun cost(ns: Long) { cur?.let { it.costNs += ns; it.worstCostNs = maxOf(it.worstCostNs, ns) } }

    /** What the graphics chip needed for a draw a few frames back (ns): it answers late. */
    fun gpu(ns: Long) { cur?.let { it.gpus++; it.gpuNs += ns } }

    /** How long a new map picture took before it could be drawn (ms); from any thread. */
    fun picture(ms: Long) { synchronized(this) { pictures++; pictureMs += ms; worstPictureMs = maxOf(worstPictureMs, ms) } }
    private var pictures = 0; private var pictureMs = 0L; private var worstPictureMs = 0L

    /** Draws in the last second. */
    fun fps(nowMs: Long): Float {
        var c = 0
        for (i in 0 until minOf(n, RING)) if (nowMs - recent[i] <= 1000L) c++
        return c.toFloat()
    }

    private fun Tally.text(name: String) = if (frames == 0) null else
        "$name ${"%.0f".format(frames * 1000f / ms)} fps over ${ms / 1000} s (worst gap $worstGapMs ms, $slow frames over $SLOW_MS ms; drawing ${"%.1f".format(costNs / 1e6f / frames)} ms each on $drawnOn, worst ${worstCostNs / 1_000_000} ms" +
        (if (gpus > 0) "; GPU ${"%.1f".format(gpuNs / 1e6f / gpus)} ms" else "") + (if (ticks > 0) "; screen refreshed ${"%.0f".format(ticks * 1000f / tickMs)}x a second" else "") + ")"

    val drew get() = held.frames + free.frames > 0

    /** For the drive log: both states, whichever had frames. */
    fun summary(): String = listOfNotNull(held.text("driving, finger on the car"), free.text("driving, let go")).joinToString("; ").ifEmpty { "no frames drawn" } +
        synchronized(this) { if (pictures > 0) "; a new map picture ready in ${pictureMs / pictures} ms, worst $worstPictureMs ms" else "" }

    companion object { const val RING = 128; const val IDLE_MS = 1000L; const val SLOW_MS = 50L }
}
