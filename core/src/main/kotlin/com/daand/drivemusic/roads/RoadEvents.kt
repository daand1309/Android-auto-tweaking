package com.daand.drivemusic.roads

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * What is coming on the road ahead, for the gear advice ("lift off, a 50 zone in 300 m"): read from the predicted
 * road (the walk ahead of [RoadAhead], up to [RoadAhead.PLAN_AHEAD_M]): lower speed limits, bends and turns (from
 * the road's shape: the speed it takes comfortably), a roundabout, traffic lights. And the first higher limit
 * (no point shifting up just before speeding up anyway). Pure, unit tested.
 */
object RoadEvents {
    const val LIMIT = 0
    const val BEND = 1
    const val TURN = 2
    const val ROUNDABOUT = 3
    const val LIGHTS = 4

    /** A place [aheadM] metres on where the car will want to be at [kmh] or slower (why: [kind]). */
    class Slow(val aheadM: Float, val kmh: Int, val kind: Int) {
        fun movedOn(m: Float) = Slow(aheadM - m, kmh, kind)
    }

    /** [slow]: nearest first. [faster]: the first stretch with a higher limit, if any. */
    class Coming(val slow: List<Slow>, val faster: Slow?) {
        /** The same, [m] metres further on (driven since it was worked out); the places passed dropped. */
        fun movedOn(m: Float): Coming = if (m <= 0f) this else
            Coming(slow.map { it.movedOn(m) }.filter { it.aheadM > -5f }, faster?.movedOn(m)?.takeIf { it.aheadM > -5f })
        companion object { val NONE = Coming(emptyList(), null) }
    }

    /** Sideways grip taken through a bend in normal, unhurried driving (m/s²): a bend's speed = sqrt(this x radius). */
    const val COMFORT_LATERAL = 2.0
    /** The stretch a bend's turn is measured over (m), and the steps the road is sampled at. */
    private const val WINDOW_M = 30.0
    private const val STEP_M = 5.0
    /** A bend is only worth a mention when it asks this much less than the road's limit. */
    private const val BEND_BELOW_LIMIT = 10
    /**
     * How far the map's line may lie off the real curve (m): the packs drop points within 1 m, and mappers draw roughly.
     * Points d apart on a curve of radius R lie d²/8R off it and turn d/R there, so a corner stands for at most 8 x this / its turn.
     */
    private const val MAP_OFF_M = 2.0
    /** Turning this much within the window: a turn (at a junction), not a bend. */
    private const val TURN_DEG = 60.0
    /** Bends this close together count as one (the slowest point). */
    private const val GROUP_M = 40f
    /** Curves this close before / after where the road runs onto a roundabout belong to it (m). */
    private const val RING_BEFORE_M = 25.0
    private const val RING_AFTER_M = 70.0
    /** The speed to be at by a roundabout or a junction light (km/h). */
    const val ROUNDABOUT_KMH = 30
    const val LIGHTS_KMH = 30

    /**
     * [xs], [ys]: the road ahead from the car, metres east / north. [limits]: (metres along, the limit from there;
     * 0 = not known), the first at 0. [roundaboutAtM]: where the road runs onto a roundabout, null if it doesn't.
     * [lightsAtM]: traffic lights on the road, metres along.
     */
    fun find(xs: List<Double>, ys: List<Double>, limits: List<Pair<Double, Int>>, roundaboutAtM: Double?,
             lightsAtM: List<Double> = emptyList()): Coming {
        val out = ArrayList<Slow>()
        var faster: Slow? = null
        var prev = limits.firstOrNull()?.second ?: 0
        for ((d, k) in limits.drop(1)) {
            if (k <= 0) continue
            if (prev > 0 && k < prev) out += Slow(d.toFloat(), k, LIMIT)
            else if (prev > 0 && k > prev && faster == null) faster = Slow(d.toFloat(), k, LIMIT)
            prev = k
        }
        fun limitAt(m: Double): Int {
            var l = 0
            for ((d, k) in limits) { if (d > m) break; if (k > 0) l = k }
            return if (l > 0) l else 130
        }
        bends(xs, ys) { at, kmh, turn ->
            // The roundabout's own curves (in, round, out) are the roundabout, not a turn before it.
            val ofRing = roundaboutAtM != null && at in roundaboutAtM - RING_BEFORE_M..roundaboutAtM + RING_AFTER_M
            if (!ofRing && kmh <= limitAt(at) - BEND_BELOW_LIMIT) out += Slow(at.toFloat(), kmh, if (turn) TURN else BEND)
        }
        roundaboutAtM?.let { out += Slow(it.toFloat(), ROUNDABOUT_KMH, ROUNDABOUT) }
        lightsAtM.forEach { out += Slow(it.toFloat(), LIGHTS_KMH, LIGHTS) }
        out.sortBy { it.aheadM }
        // Bends close together: the slowest one stands for the group, where the group starts.
        val merged = ArrayList<Slow>()
        for (s in out) {
            val last = merged.lastOrNull()
            if (last != null && s.kind in BEND..TURN && last.kind in BEND..TURN && s.aheadM - last.aheadM < GROUP_M) {
                if (s.kmh < last.kmh) merged[merged.lastIndex] = Slow(last.aheadM, s.kmh, maxOf(s.kind, last.kind))
            } else merged += s
        }
        return Coming(merged, faster)
    }

    /**
     * The road's direction every [STEP_M]; for each place, the turn over the next [WINDOW_M] → (where, km/h, a turn?).
     * The map draws a curve as straight pieces with a corner between them: each corner's turn is spread along the pieces
     * beside it, as the curve it stands for (a sharp corner stays sharp, see [MAP_OFF_M]).
     */
    private fun bends(xs: List<Double>, ys: List<Double>, found: (Double, Int, Boolean) -> Unit) {
        val from = ArrayList<Double>(); val dir = ArrayList<Double>()   // of each straight piece
        var total = 0.0
        for (i in 1 until xs.size) {
            val dx = xs[i] - xs[i - 1]; val dy = ys[i] - ys[i - 1]
            val len = hypot(dx, dy)
            if (len < 1e-6) continue
            from += total; dir += atan2(dy, dx); total += len
        }
        // (A road of 250 m is 50 steps, also when it adds up to a hair less: the last bend came and went with the rounding.)
        val heading = DoubleArray((total / STEP_M + 1e-6).toInt())
        for (k in 1 until dir.size) {
            val turn = wrap(dir[k] - dir[k - 1])
            if (turn == 0.0) continue
            val reach = 8 * MAP_OFF_M / abs(turn)
            // The first and last piece run on past what is known here.
            val before = (if (k == 1) reach else minOf(reach, from[k] - from[k - 1])) / 2
            val after = (if (k == dir.lastIndex) reach else minOf(reach, from[k + 1] - from[k])) / 2
            for (j in heading.indices)
                heading[j] += turn * (((j + 0.5) * STEP_M - (from[k] - before)) / (before + after)).coerceIn(0.0, 1.0)
        }
        val span = (WINDOW_M / STEP_M).toInt()
        for (i in 0..heading.size - span) {
            val a = abs(heading[i + span - 1] - heading[i])
            if (a > 0.15) {
                val radius = WINDOW_M / a
                val kmh = (sqrt(COMFORT_LATERAL * radius) * 3.6 / 5).toInt() * 5
                found(i * STEP_M + WINDOW_M / 2, kmh.coerceAtLeast(10), Math.toDegrees(a) >= TURN_DEG)   // the middle of the turn
            }
        }
    }

    private fun wrap(a: Double): Double {
        var x = a
        while (x > Math.PI) x -= 2 * Math.PI
        while (x < -Math.PI) x += 2 * Math.PI
        return x
    }
}
