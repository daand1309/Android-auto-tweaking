package com.daand.drivemusic.roads

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Road markings round the car, as flat polygons on the ground (car frame, metres, x y pairs, not closed), one list
 * per paint: [white] (lane arrows, zebra bars, shark's teeth, stop lines), [cycle] (red cycle lanes), [cycleShared]
 * (cycle suggestion lanes, a softer red), [bus] (bus lanes) and [shoulder] (hard shoulders: road surface beyond the
 * edge). Only what the map knows; solid or dashed lane lines are not in open data, so they stay as [RoadAhead] lays
 * them out from the lane count.
 */
class MarksAround(
    val white: List<FloatArray> = emptyList(),
    val cycle: List<FloatArray> = emptyList(),
    val cycleShared: List<FloatArray> = emptyList(),
    val bus: List<FloatArray> = emptyList(),
    val shoulder: List<FloatArray> = emptyList(),
    /** Separate cycle paths beside the roads (the cycle-path map), drawn under the roads. */
    val cyclePath: List<FloatArray> = emptyList(),
    /** Sidewalks beside the roads (the sidewalk map), drawn over the cycle paths and under the roads. */
    val sidewalk: List<FloatArray> = emptyList(),
) {
    val isEmpty get() = white.isEmpty() && cycle.isEmpty() && cycleShared.isEmpty() && bus.isEmpty() && shoulder.isEmpty() && cyclePath.isEmpty() && sidewalk.isEmpty()
    val count get() = white.size + cycle.size + cycleShared.size + bus.size + shoulder.size + cyclePath.size + sidewalk.size

    companion object { val NONE = MarksAround() }
}

/**
 * Builds [MarksAround] in metres east / north of the picture's origin; [car] turns those into the car frame.
 * Directions are unit vectors (east, north); "right" of a direction (dx, dy) is (dy, -dx). Stops adding once
 * [maxPoints] are used, so a dense town can't slow the drawing down.
 */
internal class MarkBuilder(private val car: (Double, Double) -> RoadAhead.Pt, private val maxPoints: Int = MAX_POINTS) {
    val white = ArrayList<FloatArray>()
    val cycle = ArrayList<FloatArray>()
    val cycleShared = ArrayList<FloatArray>()
    val bus = ArrayList<FloatArray>()
    val shoulder = ArrayList<FloatArray>()
    val cyclePath = ArrayList<FloatArray>()
    val sidewalk = ArrayList<FloatArray>()
    private var points = 0
    val full get() = points >= maxPoints

    fun build() = MarksAround(white, cycle, cycleShared, bus, shoulder, cyclePath)

    /** A polygon from (u, v) pairs in the local frame at ([px], [py]) facing ([dx], [dy]): u forward, v to the right. */
    fun local(into: MutableList<FloatArray>, px: Double, py: Double, dx: Double, dy: Double, vararg uv: Double) {
        if (full) return
        val n = uv.size / 2
        val out = FloatArray(n * 2)
        for (i in 0 until n) {
            val u = uv[2 * i]; val v = uv[2 * i + 1]
            val p = car(px + dx * u + dy * v, py + dy * u - dx * v)
            out[2 * i] = p.x; out[2 * i + 1] = p.y
        }
        into += out; points += n
    }

    /**
     * A strip along a polyline ([xs], [ys], vertices [from]..[to]) between [a] and [b] metres to the right of its
     * drawing direction (negative = left).
     */
    fun strip(into: MutableList<FloatArray>, xs: DoubleArray, ys: DoubleArray, from: Int, to: Int, a: Double, b: Double) {
        if (full || to - from < 1) return
        val n = to - from + 1
        val out = FloatArray(n * 4)
        for (k in 0 until n) {
            val i = from + k
            // The normal at a vertex: the mean of the stretches either side (a mitre, kept from spiking on sharp bends).
            val (nx, ny) = normal(xs, ys, i, from, to)
            val pa = car(xs[i] + nx * a, ys[i] + ny * a)
            val pb = car(xs[i] + nx * b, ys[i] + ny * b)
            out[2 * k] = pa.x; out[2 * k + 1] = pa.y
            out[4 * n - 2 - 2 * k] = pb.x; out[4 * n - 1 - 2 * k] = pb.y
        }
        into += out; points += 2 * n
    }

    private fun normal(xs: DoubleArray, ys: DoubleArray, i: Int, from: Int, to: Int): Pair<Double, Double> {
        var sx = 0.0; var sy = 0.0
        if (i > from) { val l = hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]); if (l > 1e-6) { sx += (xs[i] - xs[i - 1]) / l; sy += (ys[i] - ys[i - 1]) / l } }
        if (i < to) { val l = hypot(xs[i + 1] - xs[i], ys[i + 1] - ys[i]); if (l > 1e-6) { sx += (xs[i + 1] - xs[i]) / l; sy += (ys[i + 1] - ys[i]) / l } }
        val l = hypot(sx, sy)
        if (l < 1e-6) return 0.0 to 0.0
        val dx = sx / l; val dy = sy / l
        // Right of (dx, dy), lengthened at a bend so the strip keeps its width (at most 2x).
        var scale = 1.0
        if (i > from && i < to) {
            val l1 = hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            if (l1 > 1e-6) {
                val c = ((xs[i] - xs[i - 1]) / l1) * dx + ((ys[i] - ys[i - 1]) / l1) * dy
                if (c > 0.5) scale = 1.0 / c
            }
        }
        return dy * scale to -dx * scale
    }

    /** A painted lane arrow, its tip at (u = 0, v = 0) of the frame: [bits] [LaneMarks.TURN_LEFT] etc. */
    fun arrow(px: Double, py: Double, dx: Double, dy: Double, bits: Int) {
        val turns = bits and (LaneMarks.TURN_LEFT or LaneMarks.TURN_THROUGH or LaneMarks.TURN_RIGHT)
        if (turns == 0) return
        val sw = ARROW_SHAFT / 2
        // The shaft up to where the turns branch off; straight on carries it to the head.
        local(white, px, py, dx, dy, -ARROW_LEN, -sw, -ARROW_LEN, sw, BRANCH_U, sw, BRANCH_U, -sw)
        if (turns and LaneMarks.TURN_THROUGH != 0) {
            local(white, px, py, dx, dy, BRANCH_U, -sw, BRANCH_U, sw, -HEAD_LEN, sw, -HEAD_LEN, -sw)
            local(white, px, py, dx, dy, -HEAD_LEN, -HEAD_W / 2, -HEAD_LEN, HEAD_W / 2, 0.0, 0.0)
        }
        for (side in intArrayOf(-1, 1)) {
            if (turns and (if (side < 0) LaneMarks.TURN_LEFT else LaneMarks.TURN_RIGHT) == 0) continue
            // A stub off the shaft at 45 degrees, then its head.
            val bu = 0.7071; val bv = 0.7071 * side
            val su = BRANCH_U; val eu = su + bu * STUB_LEN; val ev = bv * STUB_LEN
            // Perpendicular to the stub in (u, v): (-bv, bu).
            val pu = -bv * sw; val pv = bu * sw
            local(white, px, py, dx, dy, su - pu, -pv, su + pu, pv, eu + pu, ev + pv, eu - pu, ev - pv)
            val hu = -bv * HEAD_W / 2; val hv = bu * HEAD_W / 2
            local(white, px, py, dx, dy, eu - hu, ev - hv, eu + hu, ev + hv, eu + bu * HEAD_LEN, ev + bv * HEAD_LEN)
        }
    }

    /** Zebra bars across a road [widthM] wide (along the road, as in the Netherlands), centred on the point. */
    fun zebra(px: Double, py: Double, dx: Double, dy: Double, widthM: Double) {
        val half = widthM / 2
        var v = -half + ZEBRA_GAP / 2
        while (v + ZEBRA_BAR <= half) {
            local(white, px, py, dx, dy, -ZEBRA_DEPTH / 2, v, -ZEBRA_DEPTH / 2, v + ZEBRA_BAR, ZEBRA_DEPTH / 2, v + ZEBRA_BAR, ZEBRA_DEPTH / 2, v)
            v += ZEBRA_BAR + ZEBRA_GAP
        }
    }

    /**
     * Shark's teeth (give way) across [v0]..[v1] (to the right of the travel direction ([dx], [dy])), their base on
     * the line through the point and the points facing the traffic that has to give way.
     */
    fun teeth(px: Double, py: Double, dx: Double, dy: Double, v0: Double, v1: Double) {
        var v = v0 + TOOTH_STEP / 2
        while (v <= v1 - TOOTH_BASE / 2) {
            local(white, px, py, dx, dy, 0.0, v - TOOTH_BASE / 2, 0.0, v + TOOTH_BASE / 2, -TOOTH_HEIGHT, v)
            v += TOOTH_STEP
        }
    }

    /** A solid stop line across [v0]..[v1], its far side on the line through the point. */
    fun stopLine(px: Double, py: Double, dx: Double, dy: Double, v0: Double, v1: Double) =
        local(white, px, py, dx, dy, -STOP_W, v0, -STOP_W, v1, 0.0, v1, 0.0, v0)

    companion object {
        const val MAX_POINTS = 5000
        // Dutch road paint (RVV / CROW sizes, rounded).
        const val ARROW_LEN = 5.0
        const val ARROW_SHAFT = 0.2
        const val HEAD_LEN = 1.3
        const val HEAD_W = 0.8
        const val BRANCH_U = -2.6
        const val STUB_LEN = 0.9
        const val ZEBRA_BAR = 0.5
        const val ZEBRA_GAP = 0.5
        const val ZEBRA_DEPTH = 4.0
        const val TOOTH_BASE = 0.45
        const val TOOTH_HEIGHT = 0.6
        const val TOOTH_STEP = 0.9
        const val STOP_W = 0.3

        /** The point [back] metres before the end of a polyline (travel towards the last point, or the first if not [toEnd]): x, y, dx, dy. */
        fun before(xs: DoubleArray, ys: DoubleArray, toEnd: Boolean, back: Double): DoubleArray? {
            val n = xs.size
            if (n < 2) return null
            var left = back
            for (k in 0 until n - 1) {
                // Walking back from the end: the stretch from i (nearer the end) to j.
                val i = if (toEnd) n - 1 - k else k
                val j = if (toEnd) i - 1 else i + 1
                val l = hypot(xs[i] - xs[j], ys[i] - ys[j])
                if (l < 1e-6) continue
                // Travel direction: from j to i.
                val dx = (xs[i] - xs[j]) / l; val dy = (ys[i] - ys[j]) / l
                if (left <= l) return doubleArrayOf(xs[i] - dx * left, ys[i] - dy * left, dx, dy)
                left -= l
            }
            return null
        }

        /** Unit vector of a compass bearing (degrees clockwise from north), east / north. */
        fun dirOf(deg: Double) = Math.toRadians(deg).let { sin(it) to cos(it) }
    }
}
