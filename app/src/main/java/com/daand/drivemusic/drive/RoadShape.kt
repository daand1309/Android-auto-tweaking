package com.daand.drivemusic.drive

import android.graphics.PointF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The road centreline around the car, pure maths.
 *
 * Car frame, metres: x positive = car's LEFT, y negative = AHEAD, y positive = behind. The car is at
 * (0,0), heading along -y; the centreline of the car's lane passes through the car. Curvature k is
 * positive when the road bends left (x increases ahead).
 *
 * The centreline is a FloatArray of x,y pairs, ordered from behind to ahead, one point every
 * [STEP] metres from [BEHIND] m behind to [AHEAD] m ahead; the car is point [CAR_INDEX].
 */
object RoadShape {
    const val STEP = 2f
    const val BEHIND = 40f
    const val AHEAD = 120f
    const val CAR_INDEX = 20
    const val POINTS = 81

    /** Curvature decays to straight over this distance ahead (m). */
    const val DECAY_M = 80f
    /** The predicted road never turns more than this far (rad) from the car's heading. */
    const val MAX_TURN = 1.5
    /**
     * Where the map's road takes over from the guess (m ahead). It used to start at 25 m: up close the road then ran
     * on the gyro's guess, straight through a roundabout's island or across a junction while the map went round it
     * (owner's drive, 8 Dec 2026: "roundabouts don't show, roads glitch"). The map's line starts in the car's own lane,
     * so it can take over almost at once.
     */
    const val BLEND_FROM = 2f
    const val BLEND_TO = 10f

    /**
     * @param curvature 1/m, positive = left; null = unknown (straight)
     * @param trail the car's own path, oldest first, ending at (0,0); null = straight behind
     * @param mapAhead map polyline ahead, from the car outward, in the car frame; null = none
     */
    fun build(curvature: Float?, trail: List<PointF>? = null, mapAhead: List<PointF>? = null): FloatArray {
        val out = FloatArray(POINTS * 2)

        // Behind: trail resampled by arc length, else straight.
        val back = trail?.takeIf { it.size >= 2 }?.let { Poly(it.asReversed().map { p -> p.x }, it.asReversed().map { p -> p.y }) }
        for (i in 0 until CAR_INDEX) {
            val d = (CAR_INDEX - i) * STEP
            if (back != null) {
                val p = back.at(d)
                out[i * 2] = p[0]; out[i * 2 + 1] = p[1]
            } else {
                out[i * 2] = 0f; out[i * 2 + 1] = d
            }
        }
        out[CAR_INDEX * 2] = 0f; out[CAR_INDEX * 2 + 1] = 0f

        // Ahead: constant curvature that eases to straight, optionally blended to the map.
        val k0 = (curvature ?: 0f).coerceIn(-0.125f, 0.125f)
        val map = mapAhead?.takeIf { it.isNotEmpty() }?.let { pts ->
            val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
            if (hypot(pts[0].x, pts[0].y) > 0.5f) { xs.add(0f); ys.add(0f) }
            for (p in pts) { xs.add(p.x); ys.add(p.y) }
            Poly(xs, ys)
        }
        var x = 0.0; var y = 0.0; var th = 0.0
        val sub = 8
        val h = STEP.toDouble() / sub
        for (i in CAR_INDEX + 1 until POINTS) {
            for (j in 0 until sub) {
                val s = (i - CAR_INDEX - 1) * STEP + j * h
                val kMid = if (abs(th) >= MAX_TURN) 0.0 else k0 * decay(s + h / 2)
                val thMid = th + kMid * h / 2
                x += sin(thMid) * h
                y -= cos(thMid) * h
                th += kMid * h
            }
            val s = (i - CAR_INDEX) * STEP
            var px = x.toFloat(); var py = y.toFloat()
            if (map != null) {
                val w = smoothstep((s - BLEND_FROM) / (BLEND_TO - BLEND_FROM))
                if (w > 0f) {
                    val m = map.at(s)
                    px += (m[0] - px) * w
                    py += (m[1] - py) * w
                }
            }
            out[i * 2] = px; out[i * 2 + 1] = py
        }

        smooth(out)
        return out
    }

    private fun decay(s: Double): Double =
        if (s >= DECAY_M) 0.0 else 0.5 * (1 + cos(PI * s / DECAY_M))

    private fun smoothstep(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3 - 2 * c)
    }

    /** Light [1 2 1] smoothing, twice, ends kept. Straight lines stay exactly straight. */
    private fun smooth(p: FloatArray) {
        val n = p.size / 2
        repeat(2) {
            var px = p[0]; var py = p[1]
            for (i in 1 until n - 1) {
                val cx = p[i * 2]; val cy = p[i * 2 + 1]
                p[i * 2] = (px + 2 * cx + p[(i + 1) * 2]) / 4
                p[i * 2 + 1] = (py + 2 * cy + p[(i + 1) * 2 + 1]) / 4
                px = cx; py = cy
            }
        }
    }

    class Ribbon(val left: FloatArray, val right: FloatArray)

    /** Left unit normal at point i (x,y pairs), pointing to the car's left. */
    private fun normal(c: FloatArray, i: Int, out: FloatArray) {
        val n = c.size / 2
        val a = maxOf(i - 1, 0); val b = minOf(i + 1, n - 1)
        var tx = c[b * 2] - c[a * 2]
        var ty = c[b * 2 + 1] - c[a * 2 + 1]
        val l = hypot(tx, ty)
        if (l < 1e-6f) { tx = 0f; ty = -1f } else { tx /= l; ty /= l }
        out[0] = -ty; out[1] = tx
    }

    /** Left and right road edges at the given half widths (m) either side of the centreline. */
    fun ribbon(centre: FloatArray, halfWidthLeft: Float, halfWidthRight: Float): Ribbon {
        val n = centre.size / 2
        val l = FloatArray(n * 2); val r = FloatArray(n * 2)
        val nv = FloatArray(2)
        for (i in 0 until n) {
            normal(centre, i, nv)
            l[i * 2] = centre[i * 2] + nv[0] * halfWidthLeft
            l[i * 2 + 1] = centre[i * 2 + 1] + nv[1] * halfWidthLeft
            r[i * 2] = centre[i * 2] - nv[0] * halfWidthRight
            r[i * 2 + 1] = centre[i * 2 + 1] - nv[1] * halfWidthRight
        }
        // Not a closed line (a roundabout's ring): its two ends meet, which isn't a fold.
        val closed = n > 2 && hypot(centre[0] - centre[2 * n - 2], centre[1] - centre[2 * n - 1]) < 1f
        if (!closed) { unloop(l); unloop(r) }
        return Ribbon(l, r)
    }

    /** How far along (points) a fold is looked for: tight corners fold within a few metres. */
    private const val LOOP_SPAN = 12

    /**
     * An edge offset to the inside of a corner tighter than its offset (a left turn at a junction: the road's left
     * edge 5 m inside a corner of a few metres) folds back over itself - drawn as a bow-tie and a flipped triangle
     * of road. Cut the fold: the points between the two crossing pieces collapse onto the crossing.
     */
    internal fun unloop(p: FloatArray) {
        val n = p.size / 2
        var i = 0
        while (i < n - 3) {
            var cut = -1; var cx = 0f; var cy = 0f
            for (j in minOf(i + LOOP_SPAN, n - 2) downTo i + 2) {
                val ax = p[2 * i]; val ay = p[2 * i + 1]; val bx = p[2 * i + 2]; val by = p[2 * i + 3]
                val qx = p[2 * j]; val qy = p[2 * j + 1]; val rx = p[2 * j + 2]; val ry = p[2 * j + 3]
                val d = (bx - ax) * (ry - qy) - (by - ay) * (rx - qx)
                if (abs(d) < 1e-9f) continue
                val t = ((qx - ax) * (ry - qy) - (qy - ay) * (rx - qx)) / d
                val u = ((qx - ax) * (by - ay) - (qy - ay) * (bx - ax)) / d
                if (t > 0f && t < 1f && u > 0f && u < 1f) { cut = j; cx = ax + (bx - ax) * t; cy = ay + (by - ay) * t; break }
            }
            if (cut < 0) { i++; continue }
            for (k in i + 1..cut) { p[2 * k] = cx; p[2 * k + 1] = cy }
            i = cut
        }
    }

    /**
     * The drawing's next shape: [eased] (last frame's, already carried along by [follow]) moved [share] of the way to
     * [target], in place. When the two differ by more than [SNAP_M] anywhere in the first 60 m ahead (a new route
     * after a wrong guess at a junction) it takes [target] at once: easing that far swung the road round through the
     * side for most of a second (the demo drive, 9 Dec 2026: "the roads jump all over the place, the car slides").
     */
    fun ease(eased: FloatArray, target: FloatArray, share: Float): FloatArray {
        if (eased.size != target.size) return target.copyOf()
        var worst = 0f
        val last = minOf(target.size / 2 - 1, CAR_INDEX + (60f / STEP).toInt())
        for (i in CAR_INDEX..last) worst = maxOf(worst, kotlin.math.hypot(eased[2 * i] - target[2 * i], eased[2 * i + 1] - target[2 * i + 1]))
        if (worst > SNAP_M) { System.arraycopy(target, 0, eased, 0, target.size); return eased }
        for (i in eased.indices) eased[i] += (target[i] - eased[i]) * share
        return eased
    }
    const val SNAP_M = 15f

    /**
     * [shape] (as [build] makes it) carried along by what moved under the car since it was made ([step], see
     * [MapRoad.Glide.step]) and laid out again from the car: point [CAR_INDEX] the one nearest the car, the others
     * [STEP] apart along it. The drawing eases from this rather than from where the road was last frame, so in a
     * bend it doesn't trail behind the map (and the side roads, lights and buildings drawn from it) by metres.
     */
    fun follow(shape: FloatArray, step: MapRoad.Pose): FloatArray {
        if (step.isNone) return shape
        val n = shape.size / 2
        val xs = ArrayList<Float>(n); val ys = ArrayList<Float>(n)
        for (i in 0 until n) { xs += step.x(shape[2 * i], shape[2 * i + 1]); ys += step.y(shape[2 * i], shape[2 * i + 1]) }
        val poly = Poly(xs, ys)
        val s0 = poly.nearest(0f, 0f)
        val out = FloatArray(shape.size)
        for (i in 0 until n) {
            val q = poly.at(s0 + (i - CAR_INDEX) * STEP)
            out[2 * i] = q[0]; out[2 * i + 1] = q[1]
        }
        return out
    }

    /**
     * A patch of road surface (closed outline, x y pairs) from [fromM] to [toM] along the centreline (metres from the
     * car's point, ahead positive), across from [rightOff] to [leftOff] (positive = left of the centreline), e.g. the
     * car's own half where a traffic jam is. Null when that stretch isn't on the road drawn.
     */
    fun band(centre: FloatArray, fromM: Float, toM: Float, leftOff: Float, rightOff: Float): FloatArray? {
        val n = centre.size / 2
        if (n < 2 || toM <= fromM) return null
        val u = FloatArray(n)
        for (i in 1 until n) u[i] = u[i - 1] + hypot(centre[i * 2] - centre[(i - 1) * 2], centre[i * 2 + 1] - centre[(i - 1) * 2 + 1])
        val uCar = u[minOf(CAR_INDEX, n - 1)]
        for (i in 0 until n) u[i] -= uCar
        val a = maxOf(fromM, u[0]); val b = minOf(toM, u[n - 1])
        if (b - a < 0.5f) return null
        val rib = ribbon(centre, leftOff, -rightOff)
        val l = ArrayList<Float>(); val r = ArrayList<Float>()
        addAt(rib.left, u, a, l); addAt(rib.right, u, a, r)
        for (i in 0 until n) if (u[i] > a && u[i] < b) {
            l.add(rib.left[i * 2]); l.add(rib.left[i * 2 + 1]); r.add(rib.right[i * 2]); r.add(rib.right[i * 2 + 1])
        }
        addAt(rib.left, u, b, l); addAt(rib.right, u, b, r)
        val out = FloatArray(l.size + r.size)
        for (i in l.indices) out[i] = l[i]
        for (k in 0 until r.size / 2) { val from = r.size / 2 - 1 - k; out[l.size + 2 * k] = r[2 * from]; out[l.size + 2 * k + 1] = r[2 * from + 1] }
        return out
    }

    /**
     * Dashes along the centreline offset sideways by [offsetX] (positive = left, e.g. the lane line).
     * Dash phase follows the distance along the road: the pattern is anchored to [travelledM], so
     * as the car travels the dashes slide towards (and past) the car. Phase is measured along the
     * centreline from the car point. Each dash is a polyline of x,y pairs.
     */
    fun dashes(
        centre: FloatArray, travelledM: Float, dashM: Float = 3f, gapM: Float = 9f, offsetX: Float = 0f,
    ): List<FloatArray> {
        val n = centre.size / 2
        if (n < 2) return emptyList()
        // Cumulative centreline length, zero at the car point.
        val u = FloatArray(n)
        for (i in 1 until n) u[i] = u[i - 1] + hypot(centre[i * 2] - centre[(i - 1) * 2], centre[i * 2 + 1] - centre[(i - 1) * 2 + 1])
        val uCar = u[minOf(CAR_INDEX, n - 1)]
        for (i in 0 until n) u[i] -= uCar
        val off = FloatArray(n * 2)
        val nv = FloatArray(2)
        for (i in 0 until n) {
            normal(centre, i, nv)
            off[i * 2] = centre[i * 2] + nv[0] * offsetX
            off[i * 2 + 1] = centre[i * 2 + 1] + nv[1] * offsetX
        }
        val period = dashM + gapM
        val out = ArrayList<FloatArray>()
        // World coordinate w = u + travelled; dashes cover [m*period, m*period + dashM].
        val first = floor((u[0] + travelledM) / period).toInt()
        var m = first
        while (m * period - travelledM <= u[n - 1]) {
            val a = m * period - travelledM
            val b = a + dashM
            if (b > u[0] && a < u[n - 1]) {
                val pts = ArrayList<Float>()
                val ca = maxOf(a, u[0]); val cb = minOf(b, u[n - 1])
                addAt(off, u, ca, pts)
                for (i in 0 until n) if (u[i] > ca && u[i] < cb) { pts.add(off[i * 2]); pts.add(off[i * 2 + 1]) }
                addAt(off, u, cb, pts)
                out.add(pts.toFloatArray())
            }
            m++
        }
        return out
    }

    private fun addAt(p: FloatArray, u: FloatArray, at: Float, into: MutableList<Float>) {
        val n = u.size
        var i = 1
        while (i < n - 1 && u[i] < at) i++
        val span = u[i] - u[i - 1]
        val t = if (span < 1e-6f) 0f else ((at - u[i - 1]) / span).coerceIn(0f, 1f)
        into.add(p[(i - 1) * 2] + (p[i * 2] - p[(i - 1) * 2]) * t)
        into.add(p[(i - 1) * 2 + 1] + (p[i * 2 + 1] - p[(i - 1) * 2 + 1]) * t)
    }

    /** Polyline with arc-length lookup; beyond either end it continues straight along the end tangent. */
    private class Poly(xs: List<Float>, ys: List<Float>) {
        private val px = ArrayList<Float>()
        private val py = ArrayList<Float>()
        private val cum = ArrayList<Float>()

        init {
            for (i in xs.indices) {
                if (px.isNotEmpty() && hypot(xs[i] - px.last(), ys[i] - py.last()) < 1e-4f) continue
                if (px.isEmpty()) cum.add(0f) else cum.add(cum.last() + hypot(xs[i] - px.last(), ys[i] - py.last()))
                px.add(xs[i]); py.add(ys[i])
            }
        }

        /** Arc length of the point on the line nearest (x, y). */
        fun nearest(x: Float, y: Float): Float {
            var best = 0f; var bestD = Float.MAX_VALUE
            for (i in 1 until px.size) {
                val ax = px[i - 1]; val ay = py[i - 1]; val dx = px[i] - ax; val dy = py[i] - ay
                val l2 = dx * dx + dy * dy
                val t = if (l2 < 1e-9f) 0f else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0f, 1f)
                val d = hypot(ax + dx * t - x, ay + dy * t - y)
                if (d < bestD) { bestD = d; best = cum[i - 1] + (cum[i] - cum[i - 1]) * t }
            }
            return best
        }

        fun at(d: Float): FloatArray {
            val n = px.size
            if (n == 1) return floatArrayOf(px[0], py[0])
            if (d <= 0f) return floatArrayOf(px[0], py[0])
            if (d >= cum[n - 1]) {
                val dx = px[n - 1] - px[n - 2]; val dy = py[n - 1] - py[n - 2]
                val l = hypot(dx, dy)
                val e = d - cum[n - 1]
                return floatArrayOf(px[n - 1] + dx / l * e, py[n - 1] + dy / l * e)
            }
            var i = 1
            while (cum[i] < d) i++
            val t = (d - cum[i - 1]) / (cum[i] - cum[i - 1])
            return floatArrayOf(px[i - 1] + (px[i] - px[i - 1]) * t, py[i - 1] + (py[i] - py[i - 1]) * t)
        }
    }
}
