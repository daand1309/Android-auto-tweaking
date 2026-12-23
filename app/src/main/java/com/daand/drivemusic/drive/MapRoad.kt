package com.daand.drivemusic.drive

import android.content.Context
import android.graphics.PointF
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import android.os.SystemClock
import com.daand.drivemusic.roads.MapMatcher
import com.daand.drivemusic.roads.RoadAhead
import com.daand.drivemusic.roads.RoadTracker

/**
 * The road map's road ([RoadAhead]) in the terms the 3D car's road is drawn in ([RoadShape], [RoadLayout]):
 * pure, unit tested. [RoadAhead] gives the middle of the road, already moved so the car sits in the rightmost
 * lane; the drawing wants the line through the middle of the car's own lane.
 */
object MapRoad {
    /**
     * Where the car is now in a map picture made at the last GPS fix: it drove [MapRoad.pose]'s distance along
     * its lane since. A point p of the picture is now at R(turn) (p - o): moved back by the way driven, and
     * turned the other way by what the road turned (positive [turn] = the road bent right). Following the road
     * like this, a bend between two fixes (they come once a second) is driven round, not slid through.
     */
    class Pose(val ox: Float, val oy: Float, val turn: Float) {
        private val c = kotlin.math.cos(turn); private val s = kotlin.math.sin(turn)
        fun x(px: Float, py: Float) = (px - ox) * c - (py - oy) * s
        fun y(px: Float, py: Float) = (px - ox) * s + (py - oy) * c
        val isNone get() = ox == 0f && oy == 0f && turn == 0f
        companion object { val NONE = Pose(0f, 0f, 0f) }
    }

    /**
     * The step from [a] to [b] (two poses of one picture): the pose D with D(a(p)) = b(p). What moved under the car
     * between two frames: the drawing moves the road it already shows by it before easing ([RoadShape.follow]).
     */
    fun delta(a: Pose, b: Pose): Pose {
        val c = kotlin.math.cos(a.turn); val s = kotlin.math.sin(a.turn)
        val dx = b.ox - a.ox; val dy = b.oy - a.oy
        return Pose(dx * c - dy * s, dx * s + dy * c, b.turn - a.turn)
    }

    /** [after] applied to what [first] gives, as one pose: R(a + b) (p - (o_b + R(-b) o_a)). */
    fun then(first: Pose, after: Pose): Pose {
        if (after.isNone) return first
        if (first.isNone) return after
        val c = kotlin.math.cos(-first.turn); val s = kotlin.math.sin(-first.turn)
        return Pose(first.ox + after.ox * c - after.oy * s, first.oy + after.ox * s + after.oy * c, first.turn + after.turn)
    }

    /**
     * The hand-over from the picture on screen ([old] moved on by [oldPose]) to a newly arrived one ([new], moved on
     * by [newPose] since its own fix, which is always a moment old): what to do after [newPose] to put the new picture
     * exactly where the old one was drawn. Shrunk away over a
     * moment ([Pose.scaled]), the map glides onto the new GPS fix instead of jumping by its few metres of error.
     * Null when it can't be worked out or the two disagree too much to glide (a wrong match: just jump).
     */
    fun carry(old: RoadAhead.Result, oldPose: Pose, new: RoadAhead.Result, newPose: Pose = Pose.NONE): Pose? {
        if (old.originLat.isNaN() || new.originLat.isNaN()) return null
        val frame = com.daand.drivemusic.roads.LocalFrame(old.originLat, old.originLon)
        val de = frame.east(new.originLon); val dn = frame.north(new.originLat)
        // A point of the new picture: to the world (east, north of the new origin), then into the old picture.
        fun toOld(px: Float, py: Float, out: FloatArray) {
            val (e, n) = fromCar(new, px, py)
            val q = toCar(old, e + de, n + dn)
            out[0] = oldPose.x(q[0], q[1]); out[1] = oldPose.y(q[0], q[1])
        }
        val a = FloatArray(2); val b = FloatArray(2)
        toOld(0f, 0f, a); toOld(0f, -20f, b)
        val turn = kotlin.math.atan2(-(b[0] - a[0]), -(b[1] - a[1])).let { -it }   // the angle that takes -y to (b - a)
        // C(p) = R(turn) (p - o) with C(0, 0) = a: o = -R(-turn) a.
        val c = kotlin.math.cos(-turn); val s = kotlin.math.sin(-turn)
        val pose = delta(newPose, Pose(-(a[0] * c - a[1] * s), -(a[0] * s + a[1] * c), turn))
        return pose.takeIf { kotlin.math.hypot(it.ox, it.oy) < CARRY_MAX_M && kotlin.math.abs(it.turn) < CARRY_MAX_RAD }
    }
    /**
     * Glides the map from one GPS fix's picture to the next ([carry], shrunk away by [SHARE_PER_100MS]): ask it
     * for the pose to draw with every frame. One per screen; main thread.
     */
    class Glide {
        private var last: RoadAhead.Result? = null
        private var lastAt = 0L
        private var carry: Pose? = null
        private var carryAt = 0L
        // Dead reckoning in [last]'s picture: where the car is now (dx, dy) and how far it turned (rad, right +).
        private var drX = 0f; private var drY = 0f; private var drTurn = 0f; private var drAt = 0L
        /** The pose drawn last frame (for [step]). */
        private var before: Pose? = null

        /**
         * What moved under the car since the last frame ([delta] of the two poses drawn; at a new fix, of the old
         * picture's): the drawing carries the road it already shows along by it, so its easing only smooths real
         * changes (a new route ahead), never lags behind the car in a bend.
         */
        var step: Pose = Pose.NONE
            private set

        /**
         * The pose to draw [map] (its GPS fix taken at [fixAtMs]) with at [nowMs]: moved on by what the car did since
         * the fix, plus what is left of the hand-over from the picture before it. With [headingDeg] (the gyro's
         * heading now, the one [RoadAhead.Result.headingDeg] was the fix's) by dead reckoning: turned by what the car
         * really turned, so a turn the map didn't see coming (a junction the route went straight past) turns the
         * picture with the car instead of a 90-degree jump at the next fix. Without it, along the map's lane.
         */
        fun shown(map: RoadAhead.Result?, fixAtMs: Long, speedMs: Float, nowMs: Long, headingDeg: Double? = null): Pose {
            if (map == null) { last = null; carry = null; before = null; step = Pose.NONE; return Pose.NONE }
            val prev = last
            var oldNow: Pose? = null
            if (prev != null && prev !== map) {
                // Where the old picture would be drawn right now (as if no new fix had come): the new one starts there.
                oldNow = withCarry(own(prev, lastAt, speedMs, nowMs, headingDeg), nowMs)
            }
            if (prev !== map) startDr(map, fixAtMs, speedMs, nowMs, headingDeg)
            if (prev != null && oldNow != null) {
                carry = carry(prev, oldNow, map, own(map, fixAtMs, speedMs, nowMs, headingDeg)); carryAt = nowMs
            }
            last = map; lastAt = fixAtMs
            val now = withCarry(own(map, fixAtMs, speedMs, nowMs, headingDeg), nowMs)
            val b = before
            step = if (b == null) Pose.NONE else delta(b, oldNow ?: now)
            before = now
            return now
        }

        private fun turnOf(r: RoadAhead.Result, headingDeg: Double) =
            Math.toRadians(((headingDeg - r.headingDeg) % 360.0 + 540.0) % 360.0 - 180.0).toFloat()

        /** Dead reckoning restarts at a new picture: from its fix to now, turning evenly. */
        private fun startDr(r: RoadAhead.Result, fixAtMs: Long, speedMs: Float, nowMs: Long, headingDeg: Double?) {
            drX = 0f; drY = 0f; drTurn = 0f
            val until = minOf(nowMs, fixAtMs + MAX_AGE_MS)
            drAt = fixAtMs
            if (headingDeg != null) advance(turnOf(r, headingDeg), speedMs, until)
            drAt = maxOf(fixAtMs, until)
        }

        private fun advance(turn: Float, speedMs: Float, until: Long) {
            val d = speedMs * (until - drAt).coerceAtLeast(0L) / 1000f
            val mid = (drTurn + turn) / 2
            // Forward, turned right by mid, in the picture (x = left, y = behind): (-sin, -cos).
            drX -= kotlin.math.sin(mid) * d; drY -= kotlin.math.cos(mid) * d
            drTurn = turn
            drAt = maxOf(drAt, until)
        }

        private fun own(r: RoadAhead.Result, fixAtMs: Long, speedMs: Float, nowMs: Long, headingDeg: Double?): Pose {
            if (headingDeg == null) return pose(r, moved(speedMs, nowMs - fixAtMs))
            advance(turnOf(r, headingDeg), speedMs, minOf(nowMs, fixAtMs + MAX_AGE_MS))
            return Pose(drX, drY, drTurn)
        }

        private fun withCarry(own: Pose, nowMs: Long): Pose {
            val c = carry ?: return own
            val k = Math.pow(1.0 - SHARE_PER_100MS, (nowMs - carryAt).coerceAtLeast(0L) / 100.0).toFloat()
            val keep = keepAlong
            if (k < 0.01f && keep <= 0f) { carry = null; return own }
            // Across the road and the turn the hand-over shrinks away (the map knows the lane and the gyro the heading).
            // Along the road a share [keepAlong] of it stays for good: where the car is along the way comes from the
            // speed driven since the last fix and the fix only corrects it a little, instead of every fix's few metres
            // of GPS noise being drawn in full (19 Dec 2026: a house stood 8 m off, and lurched 1.5 m in one frame).
            return then(own, Pose(c.ox * k, c.oy * (keep + (1f - keep) * k), c.turn * k))
        }

        companion object {
            const val SHARE_PER_100MS = 0.3
            /** The share of a fix's along-the-road hand-over that is kept (not corrected): see [withCarry]. */
            @Volatile @JvmStatic internal var keepAlong = 0.8f
            /** Driven since a fix: speed x time, at most [MAX_AGE_MS] (an older picture isn't drawn anyway). */
            fun moved(speedMs: Float, ageMs: Long) = speedMs * ageMs.coerceIn(0L, MAX_AGE_MS) / 1000f
            const val MAX_AGE_MS = 3_000L
        }
    }

    /** A hand-over bigger than this is a different match, not GPS error: jumped, not glided. */
    const val CARRY_MAX_M = 25f
    const val CARRY_MAX_RAD = 0.35f

    private fun heading(r: RoadAhead.Result) = Math.toRadians(r.headingDeg)
    /** A point of [r]'s picture as metres (east, north) of its origin (the inverse of RoadAhead's car()). */
    private fun fromCar(r: RoadAhead.Result, px: Float, py: Float): Pair<Double, Double> {
        val th = heading(r); val sn = kotlin.math.sin(th); val cs = kotlin.math.cos(th)
        val x = (px - r.carOffsetM).toDouble(); val y = py.toDouble()
        return (-cs * x - sn * y) to (sn * x - cs * y)
    }
    internal fun toCar(r: RoadAhead.Result, e: Double, n: Double): FloatArray {
        val th = heading(r); val sn = kotlin.math.sin(th); val cs = kotlin.math.cos(th)
        return floatArrayOf(((-e * cs + n * sn) + r.carOffsetM).toFloat(), (-(e * sn + n * cs)).toFloat())
    }

    /** The line through the car's lane, rear to front (car frame, metres), as the map picture has it. */
    internal fun laneLine(r: RoadAhead.Result): FloatArray {
        laneMemo?.let { if (it.first === r) return it.second }   // asked 30x a second for the same map result
        val arr = FloatArray(r.centre.size * 2)
        r.centre.forEachIndexed { i, p -> arr[2 * i] = p.x; arr[2 * i + 1] = p.y }
        val lane = RoadShape.ribbon(arr, 0f, r.carOffsetM).right
        laneMemo = r to lane
        return lane
    }
    // One pair, so a reader never matches one result with another's line. The line is only read, never changed.
    @Volatile private var laneMemo: Pair<RoadAhead.Result, FloatArray>? = null

    /**
     * Where [lane] (x y pairs, rear to front) passes the car: the piece (i - 1 .. i) and the share along it of the
     * point nearest the car. Not where it crosses the car's level (y = 0): after a turn the road behind can cross
     * that level tens of metres to the side, and where the road turns 90 degrees at the car (a roundabout's exit,
     * a side road) the way out runs sideways and crosses it far off or not at all - the road was then drawn from
     * the wrong place or vanished (simulated: 45 m and 115 m off). Null for a line of one point.
     */
    private fun crossing(lane: FloatArray): Pair<Int, Float>? {
        var best = -1; var bestT = 0f; var bestD = Float.MAX_VALUE
        for (i in 1 until lane.size / 2) {
            val ax = lane[2 * i - 2]; val ay = lane[2 * i - 1]; val vx = lane[2 * i] - ax; val vy = lane[2 * i + 1] - ay
            val l2 = vx * vx + vy * vy
            val t = if (l2 < 1e-9f) 0f else ((-ax * vx - ay * vy) / l2).coerceIn(0f, 1f)
            val d = kotlin.math.hypot(ax + vx * t, ay + vy * t)
            if (d < bestD) { bestD = d; best = i; bestT = t }
        }
        return if (best < 0) null else best to bestT
    }

    /** [movedM] driven along the car's lane since the picture was made (see [Pose]); none for nothing driven. */
    fun pose(r: RoadAhead.Result, movedM: Float): Pose {
        if (r.centre.size < 2 || movedM <= 0f) return Pose.NONE
        val lane = laneLine(r)
        val n = lane.size / 2
        // Arc length along the lane, zero where it passes the car (y = 0).
        val s = FloatArray(n)
        for (i in 1 until n) s[i] = s[i - 1] + kotlin.math.hypot(lane[2 * i] - lane[2 * i - 2], lane[2 * i + 1] - lane[2 * i - 1])
        val s0 = crossing(lane)?.let { (i, t) -> s[i - 1] + (s[i] - s[i - 1]) * t } ?: 0f
        fun at(d: Float, out: FloatArray) {
            val t = d.coerceIn(0f, s[n - 1])
            var i = 1
            while (i < n - 1 && s[i] < t) i++
            val f = if (s[i] - s[i - 1] < 1e-6f) 0f else ((t - s[i - 1]) / (s[i] - s[i - 1])).coerceIn(0f, 1f)
            out[0] = lane[2 * i - 2] + (lane[2 * i] - lane[2 * i - 2]) * f
            out[1] = lane[2 * i - 1] + (lane[2 * i + 1] - lane[2 * i - 1]) * f
        }
        val a = FloatArray(2); val b = FloatArray(2); val p0 = FloatArray(2); val p1 = FloatArray(2)
        fun angle(d: Float): Float {
            at(d - 3f, a); at(d + 3f, b)
            return kotlin.math.atan2(-(b[0] - a[0]), -(b[1] - a[1]))   // 0 = straight ahead (-y), positive = bent right
        }
        at(s0, p0); at(s0 + movedM, p1)
        return Pose(p1[0] - p0[0], p1[1] - p0[1], angle(s0 + movedM) - angle(s0))
    }

    /**
     * The line through the car's lane ahead of the car (car frame, metres, from the car outwards), with the map
     * picture moved on by [pose] (driven since the GPS fix it was made from: fixes come once a second).
     */
    fun aheadLine(r: RoadAhead.Result, pose: Pose): List<PointF> {
        if (r.centre.size < 2) return emptyList()
        val raw = laneLine(r)
        val lane = FloatArray(raw.size)
        for (i in 0 until raw.size / 2) { lane[2 * i] = pose.x(raw[2 * i], raw[2 * i + 1]); lane[2 * i + 1] = pose.y(raw[2 * i], raw[2 * i + 1]) }
        val out = ArrayList<PointF>()
        val n = lane.size / 2
        // Rear to front: from the point nearest the car, then everything after it - also a part that bends back
        // behind the car's level (a hairpin, round a roundabout), which used to be dropped and joined across.
        val (from, t) = crossing(lane) ?: return out
        out += PointF(lane[2 * from - 2] + (lane[2 * from] - lane[2 * from - 2]) * t, lane[2 * from - 1] + (lane[2 * from + 1] - lane[2 * from - 1]) * t)
        for (i in from until n) out += PointF(lane[2 * i], lane[2 * i + 1])
        return out
    }

    /** Lanes across: the car's direction and the other (none on a one-way road), at the map's lane width. */
    fun layout(r: RoadAhead.Result): RoadLayout {
        val mine = r.lanesPerDirection.coerceAtLeast(1)
        val other = if (r.oneway) 0 else (r.lanesTotal - mine).coerceAtLeast(1)
        // Measured widths (Rijkswaterstaat's, from the BGT) make narrow country lanes narrow: down to 1.5 m a lane.
        val lane = r.laneWidthM.takeIf { it in 1.5f..4.5f } ?: RoadLayout.LANE_M
        // In another lane after a lane change: the same share of a lane as the map's lanes (the drawn lanes may differ in width).
        return RoadLayout.of(mine, other, lane, r.laneLeftM * lane / r.laneWidthM.coerceAtLeast(0.5f))
    }

    /**
     * The buildings round the car, ready to draw ([Buildings3D.Block]: outlined anticlockwise, roofs cut into
     * triangles). Made once per map result (the drawing moves them on by itself), so remembered for the last one.
     */
    fun buildings(r: RoadAhead.Result): List<Buildings3D.Block> {
        blocksMemo?.let { if (it.first === r) return it.second }
        val out = r.buildings.mapNotNull { Buildings3D.block(it.pts, it.heightM) }
        blocksMemo = r to out
        return out
    }
    @Volatile private var blocksMemo: Pair<RoadAhead.Result, List<Buildings3D.Block>>? = null

    /**
     * The traffic lights on the road ahead ([RoadAhead.Result.signals]), moved on like [aheadLine] with [drivenM]
     * driven since the fix: each a stop line across the car's own half of the road and the pole at its right
     * edge (Dutch lights stand on the right). Lights passed more than a few metres ago are left out.
     */
    fun signals(r: RoadAhead.Result, pose: Pose, drivenM: Float): List<RoadAround.Signal> {
        if (r.signals.isEmpty()) return emptyList()
        val lay = layout(r)
        val lane = (lay.leftEdge - lay.rightEdge) / (r.lanesPerDirection.coerceAtLeast(1) + (if (r.oneway) 0 else (r.lanesTotal - r.lanesPerDirection).coerceAtLeast(1)))
        val rightM = lay.rightEdge
        val leftM = if (r.oneway) lay.leftEdge else lay.rightEdge + lane * r.lanesPerDirection.coerceAtLeast(1)
        val out = ArrayList<RoadAround.Signal>(r.signals.size)
        for (s in r.signals) {
            val ahead = s.aheadM - drivenM
            if (ahead < -SIGNAL_PASSED_M) continue
            // Left of the road's direction (car frame: x = left): (-dy, dx). The car's lane is carOffsetM right of the centre.
            val lx = -s.dy; val ly = s.dx
            val bx = s.x - lx * r.carOffsetM; val by = s.y - ly * r.carOffsetM
            val h = STOP_LINE_M / 2
            fun put(a: FloatArray, i: Int, across: Float, along: Float) {
                val px = bx + lx * across + s.dx * along; val py = by + ly * across + s.dy * along
                a[2 * i] = pose.x(px, py); a[2 * i + 1] = pose.y(px, py)
            }
            val line = FloatArray(8)
            put(line, 0, rightM, h); put(line, 1, leftM, h); put(line, 2, leftM, -h); put(line, 3, rightM, -h)
            val pole = FloatArray(2)
            put(pole, 0, rightM - POLE_OUT_M, POLE_PAST_M)
            out += RoadAround.Signal(line, pole[0], pole[1], ahead, s.kind)
        }
        return out
    }
    /**
     * The road signs by the road ahead ([RoadAhead.Result.signs]), moved on like [signals]: each on a pole just off
     * the road's right edge (Dutch signs stand on the right). Signs within [SIGN_STACK_M] of the one before share its
     * pole, one above the other ([RoadAround.Sign.level]). Passed signs are left out.
     */
    fun signs(r: RoadAhead.Result, pose: Pose, drivenM: Float): List<RoadAround.Sign> {
        if (r.signs.isEmpty()) return emptyList()
        val rightM = layout(r).rightEdge
        val out = ArrayList<RoadAround.Sign>(r.signs.size)
        var lastAhead = Float.NEGATIVE_INFINITY; var level = 0
        var lastX = 0f; var lastY = 0f
        for (s in r.signs) {
            val ahead = s.aheadM - drivenM
            if (ahead < -SIGNAL_PASSED_M) continue
            val stacked = out.isNotEmpty() && s.aheadM - lastAhead < SIGN_STACK_M && level < 2
            if (stacked) { level++; out += RoadAround.Sign(lastX, lastY, out.last().aheadM, s.code, s.value, s.text, level); continue }
            val lx = -s.dy; val ly = s.dx
            val across = rightM - SIGN_OUT_M - r.carOffsetM
            val px = s.x + lx * across; val py = s.y + ly * across
            lastX = pose.x(px, py); lastY = pose.y(px, py); lastAhead = s.aheadM; level = 0
            out += RoadAround.Sign(lastX, lastY, ahead, s.code, s.value, s.text, 0)
        }
        return out
    }
    /**
     * The trees round the car ([RoadAhead.Result.trees], far to near) moved on by [pose], into one buffer reused
     * between frames (a new one only when the picture's tree count changes): no allocation per frame. Drawn by [com.daand.drivemusic.drive.scene.TreesLayer.draw].
     */
    fun trees(r: RoadAhead.Result, pose: Pose): FloatArray {
        val src = r.trees
        if (src.isEmpty()) return RoadAhead.NO_TREES
        val out = treeBuf.takeIf { it.size == src.size } ?: FloatArray(src.size).also { treeBuf = it }
        var i = 0
        while (i < src.size) { out[i] = pose.x(src[i], src[i + 1]); out[i + 1] = pose.y(src[i], src[i + 1]); i += 2 }
        return out
    }
    private var treeBuf = RoadAhead.NO_TREES

    /** The places ([RoadAhead.Result.places]) moved on by [pose], x y pairs in the same order, one reused buffer. */
    fun places(r: RoadAhead.Result, pose: Pose): FloatArray {
        val src = r.places
        if (src.isEmpty()) return RoadAhead.NO_TREES
        val out = placeBuf.takeIf { it.size == src.size * 2 } ?: FloatArray(src.size * 2).also { placeBuf = it }
        for (i in src.indices) { out[2 * i] = pose.x(src[i].x, src[i].y); out[2 * i + 1] = pose.y(src[i].x, src[i].y) }
        return out
    }
    private var placeBuf = RoadAhead.NO_TREES

    /** Signs closer together than this along the road share one pole. */
    const val SIGN_STACK_M = 6f
    /** A sign's pole stands this far beyond the road's right edge. */
    const val SIGN_OUT_M = 0.9f

    /** A light passed this long ago is no longer drawn. */
    const val SIGNAL_PASSED_M = 4f
    /** The painted stop line's width along the road (CROW: 0.3 m; a touch wider reads better at a distance). */
    const val STOP_LINE_M = 0.45f
    /** The pole stands this far beyond the road's right edge. */
    const val POLE_OUT_M = 1.2f
    /** ... and this far past its stop line (Dutch lights stand just beyond the line, where the driver sees them). */
    const val POLE_PAST_M = 2f

    /** An edge line's width: the roads around are first drawn this much wider each side, in the edge colour. */
    const val AROUND_EDGE_M = 0.15f
    /** Lane lines are only made for road pieces this near the car at the time of the fix (the drawing shows them within ~90 m). */
    const val AROUND_LINES_M = 130f
    /** At most this many dashes per picture (a motorway junction can have thousands of lane lines). */
    const val MAX_AROUND_DASHES = 2500

    /** What the roads around are made of, per map picture (all in the picture's own frame; the drawing moves them on by the pose). */
    class NetworkArt(
        /** Road-surface outlines (closed, x y pairs). */
        val surface: List<FloatArray>,
        /** The same outlines wider by [AROUND_EDGE_M] each side (drawn first, in the edge colour). */
        val edges: List<FloatArray>,
        /** Solid lane lines (polylines). */
        val solid: List<FloatArray>,
        /** Dashed lane lines, one polyline per dash. */
        val dashes: List<FloatArray>,
    )

    private fun outline(line: FloatArray, half: Float): FloatArray {
        val rib = RoadShape.ribbon(line, half, half)
        val o = FloatArray(rib.left.size + rib.right.size)
        System.arraycopy(rib.left, 0, o, 0, rib.left.size)
        val n = rib.right.size / 2
        for (k in 0 until n) { o[rib.left.size + 2 * k] = rib.right[2 * (n - 1 - k)]; o[rib.left.size + 2 * k + 1] = rib.right[2 * (n - 1 - k) + 1] }
        return o
    }

    /**
     * Every road round the car ([RoadAhead.Result.network]), made once per picture (it comes once a second): the
     * surface outlines, the same wider by an edge line (so drawn underneath they leave an outline only round the
     * outside of all the roads together, not across junctions), and the lane lines of pieces with more than one lane,
     * by the route's own rules ([RoadLayout.of]): lines between lanes of one direction dashed, the middle between the
     * two directions dashed on a road of two lanes and solid on wider roads.
     */
    fun networkArt(r: RoadAhead.Result): NetworkArt {
        networkMemo?.let { if (it.first === r) return it.second }
        val surface = ArrayList<FloatArray>(r.network.size)
        val edges = ArrayList<FloatArray>(r.network.size)
        val solid = ArrayList<FloatArray>()
        val dashes = ArrayList<FloatArray>()
        for (w in r.network) {
            if (w.points.size < 2) continue
            val line = FloatArray(w.points.size * 2) { i -> val p = w.points[i / 2]; if (i % 2 == 0) p.x else p.y }
            val half = (w.widthM / 2).coerceIn(2f, 8f)
            surface += outline(line, half)
            edges += outline(line, half + AROUND_EDGE_M)
            val lanes = w.lanesTotal
            if (lanes < 2 || dashes.size >= MAX_AROUND_DASHES || !nearCar(w.points)) continue
            val mine = if (w.oneway) lanes else w.lanesPerDirection.coerceIn(1, lanes - 1)
            val lane = 2 * half / lanes
            // From the right edge (looking along the way) as RoadLayout.of does: line i is i lanes in.
            for (i in 1 until lanes) {
                val offset = -half + i * lane        // positive = to the left of the way's direction
                if (i == mine && !w.oneway && lanes > 2) solid += RoadShape.ribbon(line, offset, 0f).left
                else dashes += RoadShape.dashes(line, 0f, offsetX = offset)
            }
        }
        val art = NetworkArt(surface, edges, solid, dashes)
        networkMemo = r to art
        return art
    }

    private fun nearCar(points: List<RoadAhead.Pt>): Boolean {
        for (p in points) if (kotlin.math.hypot(p.x, p.y) <= AROUND_LINES_M) return true
        return false
    }

    /** Every road round the car as road-surface outlines (closed, x y pairs) in the map picture's own frame. */
    fun network(r: RoadAhead.Result): List<FloatArray> = networkArt(r).surface
    /** The roads' outlines wider by an edge line, in the same order as [network]. */
    fun networkEdges(r: RoadAhead.Result): List<FloatArray> = networkArt(r).edges
    @Volatile private var networkMemo: Pair<RoadAhead.Result, NetworkArt>? = null

    /** The side roads at junctions just ahead, and the roundabouts on the road ahead whole, moved on like [aheadLine]. */
    fun sideRoads(r: RoadAhead.Result, pose: Pose): List<RoadAround.SideRoad> {
        fun moved(points: List<RoadAhead.Pt>) = FloatArray(points.size * 2) { i ->
            val p = points[i / 2]
            if (i % 2 == 0) pose.x(p.x, p.y) else pose.y(p.x, p.y)
        }
        val out = ArrayList<RoadAround.SideRoad>(r.sideRoads.size + r.rings.size)
        for (s in r.sideRoads) if (s.points.size >= 2) out += RoadAround.SideRoad(moved(s.points), (s.widthM / 2).coerceIn(2f, 8f))
        for (g in r.rings) if (g.points.size >= 2) out += RoadAround.SideRoad(moved(g.points), (g.widthM / 2).coerceIn(2.5f, 6f), ring = true)
        return out
    }
}

/**
 * Drive Mode's link to the road map: GPS fixes (also steering [CarMotion]'s heading) matched to the map on a
 * background thread while the screen shows. Positions stay in memory only, never logged or kept.
 */
class MapRoadFeed(context: Context, private val motion: CarMotion) {
    private val ctx = context.applicationContext
    private val feed = LocationFeed(ctx, motion)
    /** One scope on one thread (fixes are matched one at a time, in order): [start] makes it, [stop] cancels it. */
    private var scope: CoroutineScope? = null
    private var exec: java.util.concurrent.ExecutorService? = null
    @Volatile private var tracker: RoadTracker? = null
    /** The road engine in Rust, on the same fixes: its picture is the one drawn, [tracker]'s the spare. */
    @Volatile private var compared: com.daand.drivemusic.roads.RoadsCompared? = null
    /** The owner's usual ways at junctions ("Learn my usual routes"), or null when that is off. */
    @Volatile private var memory: com.daand.drivemusic.roads.RouteMemory? = null
    private var savedAt = 0L
    /** The car's speed at the last fixes (km/h; worker thread only): to see it slowing down. */
    private val speeds = ArrayDeque<Float>()
    /** Bumped by [stop]: a fix still queued on the worker when it stops is dropped, not published. */
    @Volatile private var generation = 0
    /** Live traffic jams on ("Traffic jams on the road ahead"). */
    @Volatile private var jams = false
    /** The garages list ("Car parks and garage spaces"), null when off or not downloaded. */
    @Volatile private var garages: com.daand.drivemusic.roads.GaragePack? = null

    /**
     * The road around the car from one GPS fix: [result], when (elapsed realtime) the fix was taken, and the GPS
     * speed then (m/s, null without one: moves the map on when the car's own speed isn't read). One object, so a
     * frame never reads one fix's picture with another's time.
     */
    class Fixed(val result: RoadAhead.Result, val atMs: Long, val speedMs: Float?,
                /** A live traffic jam on the road ahead (NDW), or null. */
                val jam: com.daand.drivemusic.traffic.JamAhead? = null,
                /** The nearest garage with live free spaces (RDW), or null. */
                val garage: com.daand.drivemusic.traffic.GarageNear? = null)

    @Volatile private var latest: Fixed? = null
    // The dead-reckoned position at the last fix (worker thread only).
    private var lastPos: DoubleArray? = null
    private var lastPosAt = 0L

    // For the drive log (counts only - never where): how the map did this time Drive Mode showed.
    @Volatile private var startedAt = 0L
    @Volatile private var fixes = 0
    @Volatile private var onMap = 0
    @Volatile private var offMapMoving = 0
    @Volatile private var ringsAhead = 0
    @Volatile private var lightsAhead = 0
    @Volatile private var jamsAhead = 0
    @Volatile private var garagesNear = 0
    /** How old the fixes were when used, together (ms): what [Glide] has to make up for. */
    @Volatile private var lateMs = 0L
    private var hadRing = false; private var hadLight = false; private var hadJam = false; private var hadGarage = false

    private val listener = LocationFeed.Listener { lat, lon, bearing, speed, accuracy, atMs ->
        val gen = generation
        scope?.launch {
            val t = tracker ?: return@launch
            val beside = compared ?: return@launch
            if (gen != generation) return@launch
            // The picture is turned to the car's heading: the gyro-smoothed one (CarMotion, nudged by every fix)
            // rather than the raw GPS bearing, which wobbles a few degrees from fix to fix (6 m at 120 m ahead).
            val heading = if (motion.hasHeading()) Math.toDegrees(motion.heading().toDouble()) else bearing?.toDouble()
            // The road is picked with that heading too: the GPS bearing lags about a second behind the car, so turning
            // onto a roundabout or into a side road it kept the car on the road it had just left - the route jumped
            // 39-57 m and back (simulated with a 1 s lag; owner, 9 Dec: "still off around intersections and roundabouts").
            val fix = MapMatcher.Fix(lat, lon, heading, (speed ?: 0f).toDouble(), (accuracy ?: 25f).toDouble(), headingTrusted = motion.hasHeading())
            // The indicator stalk (steady bits, not the blinking lamps; hazards = both or neither): the route ahead turns that way.
            val body = com.daand.drivemusic.obd.ObdManager.body()
            val hint = when { body?.indicatorLeft == true && body.indicatorRight != true -> -1
                body?.indicatorRight == true && body.indicatorLeft != true -> 1; else -> 0 }
            // Already turning (the gyroscope: tighter than a 35 m circle): a junction right ahead is taken that way.
            val k = motion.curvature()
            val turning = when { k == null -> 0; k > TURNING_K -> -1; k < -TURNING_K -> 1; else -> 0 }
            // Slowing down: the brake pedal, or the car's speed down by a clear step over the last two seconds.
            val nowSpeed = com.daand.drivemusic.obd.ObdManager.live()?.speedKmh?.toFloat() ?: speed?.let { it * 3.6f }
            val slowing = nowSpeed != null && nowSpeed > SLOWING_MIN_KMH &&
                (body?.brake == true || speeds.firstOrNull()?.let { it - nowSpeed >= SLOWING_DROP_KMH } == true)
            if (nowSpeed != null) { speeds.addLast(nowSpeed); while (speeds.size > 2) speeds.removeFirst() }
            // The car's own move since the last fix (gyroscope + speed): followed across the road, it says which lane.
            val now0 = SystemClock.elapsedRealtime()
            val pos = motion.position()
            val before = lastPos
            val moved = if (pos != null && before != null) doubleArrayOf(pos[0] - before[0], pos[1] - before[1]) else null
            val movedMs = now0 - lastPosAt
            lastPos = pos; lastPosAt = now0
            if (!DemoDrive.active) TraceRecorder.fix(lat, lon, (accuracy ?: 25f), speed ?: 0f, bearing, heading, hint, turning)
            val r = beside.both(t, { t.onFix(fix, heading, hint, turning, slowing, moved, movedMs, now0) }) {
                it.onFix(fix, heading, hint, turning, slowing, moved, movedMs, now0) }
            // The learned junctions are written now and then (and when Drive Mode closes), not on every pass.
            val now = SystemClock.elapsedRealtime()
            if (now - savedAt > SAVE_EVERY_MS) { savedAt = now; memory?.save() }
            if (gen != generation) return@launch   // stopped while matching
            val jam = if (r == null || !jams) null else com.daand.drivemusic.quietly("finding jams ahead") {
                val queues = com.daand.drivemusic.traffic.TrafficFeed.current()
                com.daand.drivemusic.traffic.TrafficJams.ahead(queues, r)
                    .also { com.daand.drivemusic.traffic.RustTraffic.beside.look(queues, r, it) }
            }
            // Garages near the car with live free spaces: asked for in the background, the nearest known one shown
            // (not at speed: passing a P+R on the motorway is no news).
            val garage = garages?.let { gp ->
                com.daand.drivemusic.quietly("finding garages near") {
                    val near = gp.near(lat, lon, GARAGE_NEAR_M, com.daand.drivemusic.traffic.GarageFeed.MAX_GARAGES)
                    com.daand.drivemusic.traffic.GarageFeed.want(near.map { it.first })
                    if (nowSpeed != null && nowSpeed > GARAGE_MAX_KMH) null
                    else {
                        // One look at the statuses and the clocks, for Kotlin's choice and Rust's.
                        val got = near.associate { it.first.id to com.daand.drivemusic.traffic.GarageFeed.got(it.first.id) }
                        val nowMs = SystemClock.elapsedRealtime(); val nowS = System.currentTimeMillis() / 1000
                        com.daand.drivemusic.traffic.GarageNear.pick(near) { got[it]?.fresh(nowMs, nowS) }
                            .also { com.daand.drivemusic.traffic.RustTraffic.beside.pick(near.map { g -> got[g.first.id] }, nowMs, nowS, it) }
                    }
                }
            }
            // The same picture kept over a fix at a junction (RoadTracker): it stays dated from its own fix, so it is
            // moved on from there and still counts as old after a few seconds.
            val was = latest
            latest = r?.let { if (was != null && was.result === it) Fixed(it, was.atMs, was.speedMs, jam, garage)
                else Fixed(it, if (atMs > 0) atMs else SystemClock.elapsedRealtime(), speed, jam, garage) }
            fixes++
            if (atMs > 0) lateMs += (SystemClock.elapsedRealtime() - atMs).coerceIn(0L, MapRoad.Glide.MAX_AGE_MS)
            if (r != null) onMap++
            else if ((speed ?: 0f) >= OFF_MAP_MOVING_MS) offMapMoving++   // not parked in a car park: a road missing or lost
            if (fixes == 1) com.daand.drivemusic.DriveLog.log("MAP: first GPS fix after ${(SystemClock.elapsedRealtime() - startedAt) / 1000} s - " +
                if (r != null) "on the map" else "not on a mapped road (yet)")
            val ring = r != null && r.rings.isNotEmpty(); if (ring && !hadRing) ringsAhead++; hadRing = ring
            val light = r != null && r.signals.isNotEmpty(); if (light && !hadLight) lightsAhead++; hadLight = light
            jamNow = jam; looking = jams && r != null && com.daand.drivemusic.traffic.TrafficFeed.fresh()
            val j = jam != null; if (j && !hadJam) jamsAhead++; hadJam = j
            val gn = garage != null; if (gn && !hadGarage) garagesNear++; hadGarage = gn
        }
    }

    /** Start (if the owner turned the real road on and a map is installed); false when it didn't. */
    fun start(): Boolean {
        if (scope != null) return true
        val prefs = com.daand.drivemusic.Prefs(ctx)
        if (!prefs.realRoad && !DemoDrive.active) { why("off - 'Real road around the car' is switched off (the app's Drive Mode page)"); return false }
        val pack = com.daand.drivemusic.roads.RoadPackStore.open(ctx)
        if (pack == null) { why("off - no road map on the phone yet (download it on the app's Drive Mode page)"); return false }
        jams = prefs.trafficJams
        if (jams) com.daand.drivemusic.traffic.TrafficFeed.start()
        // The demo drive teaches nothing: the owner's usual routes stay theirs.
        memory = if (prefs.learnRoutes && !DemoDrive.active) com.daand.drivemusic.roads.RouteMemory.get(ctx) else null
        // The owner's own drives only, and only with the setting on: the demo's positions are not worth keeping.
        if (!DemoDrive.active) TraceRecorder.begin(ctx)
        // The first time a map is wanted it is fetched by itself on Wi-Fi; the demo shows whatever is here.
        val files = arrayListOf<String?>(com.daand.drivemusic.roads.RoadPackStore.file(ctx).path)   // in RustRoads.open's order
        fun <T : Any> map(wanted: Boolean, store: com.daand.drivemusic.roads.MapPackStore<T>): T? {
            val pack = if (!wanted && !DemoDrive.active) null else {
                com.daand.drivemusic.quietly("updating ${store.packName}") { store.maybeUpdate(ctx) }
                store.open(ctx)
            }
            files += pack?.let { store.file(ctx).path }
            return pack
        }
        val marks = prefs.roadMarkings || DemoDrive.active
        lastPos = null
        tracker = RoadTracker(pack,
            buildings = map(prefs.buildings3d, com.daand.drivemusic.roads.BuildingPackStore),
            signals = map(prefs.trafficLights, com.daand.drivemusic.roads.SignalPackStore),
            memory = memory,
            parking = map(prefs.parking, com.daand.drivemusic.roads.ParkingPackStore),
            marks = marks,
            markings = map(prefs.roadMarkings, com.daand.drivemusic.roads.MarkingPackStore),
            cycleways = map(prefs.cyclePaths, com.daand.drivemusic.roads.CyclePackStore),
            signs = map(prefs.roadSigns, com.daand.drivemusic.roads.SignPackStore),
            land = map(prefs.landAreas, com.daand.drivemusic.roads.LandPackStore),
            trees = map(prefs.trees, com.daand.drivemusic.roads.TreePackStore),
            sidewalks = map(prefs.sidewalks, com.daand.drivemusic.roads.SidewalkPackStore),
            places = map(prefs.places, com.daand.drivemusic.roads.PlacePackStore))
        val maps = files.toList(); val usual = memory
        compared = com.daand.drivemusic.roads.RoadsCompared {
            if (com.daand.drivemusic.RustEngine.version == null) null else com.daand.drivemusic.roads.RustRoads.open(maps, marks, usual?.text())
        }
        garages = map(prefs.parking, com.daand.drivemusic.roads.GaragePackStore)
        if (garages != null) com.daand.drivemusic.traffic.GarageFeed.start()
        map(prefs.roadSurfaces, com.daand.drivemusic.roads.SurfacePackStore)   // fetched here; RustSceneView opens it
        val ex = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "road-map") }.also { exec = it }
        scope = CoroutineScope(SupervisorJob() + ex.asCoroutineDispatcher())
        startedAt = SystemClock.elapsedRealtime(); fixes = 0; onMap = 0; offMapMoving = 0; ringsAhead = 0; lightsAhead = 0; jamsAhead = 0; lateMs = 0
        garagesNear = 0; hadRing = false; hadLight = false; hadJam = false; hadGarage = false
        feed.addListener(listener)
        val noGps = feed.start()
        why(if (noGps != null) "no GPS - $noGps" else "on - waiting for GPS")
        return true
    }

    /** Why the map is (not) running, in the log once (not again every time Drive Mode comes back the same way). */
    private fun why(s: String) {
        if (s == lastWhy) return
        lastWhy = s
        com.daand.drivemusic.DriveLog.log("MAP: $s")
    }

    fun stop() {
        TraceRecorder.end()
        if (scope != null && fixes > 0) com.daand.drivemusic.DriveLog.log("MAP: $fixes GPS fixes (used ${lateMs / fixes} ms after they were measured), ${onMap * 100 / fixes}% on the map" +
            (if (fixes > onMap) " (off it while driving: ${offMapMoving}x)" else "") + "; " +
            "roundabouts ahead ${ringsAhead}x, traffic lights ahead ${lightsAhead}x, jams ahead ${jamsAhead}x" +
            (if (garages != null) ", garage spaces shown ${garagesNear}x" else "") +
            ", lane changes followed ${tracker?.lanes?.changes ?: 0}x")
        // Under 10 s is Drive Mode reopening over the lock screen, not a GPS problem.
        else if (scope != null && SystemClock.elapsedRealtime() - startedAt > 10_000) com.daand.drivemusic.DriveLog.log("MAP: no GPS fix at all while Drive Mode showed")
        compared?.line()?.let { com.daand.drivemusic.DriveLog.log(it) }
        com.daand.drivemusic.traffic.RustTraffic.beside.line()?.let { com.daand.drivemusic.DriveLog.log(it) }
        generation++
        jamNow = null; looking = false
        tracker = null
        // What was learned this drive: written on the worker thread, after the fix it may be in the middle of. ATOMIC: it
        // still runs when the cancel below comes first; fixes still queued are dropped (cancelled before they start).
        val m = memory; val c = compared
        compared = null
        @OptIn(DelicateCoroutinesApi::class)
        scope?.launch(start = CoroutineStart.ATOMIC) { m?.save(); speeds.clear(); c?.close() }
        feed.stop()
        feed.removeListener(listener)
        com.daand.drivemusic.traffic.TrafficFeed.stop()
        com.daand.drivemusic.traffic.GarageFeed.stop(); garages = null
        scope?.cancel(); scope = null
        exec?.shutdown(); exec = null
        tracker = null
        latest = null
    }

    /** The map's road if it is fresh enough to draw (a fix in the last [FRESH_MS]), else null. */
    fun fresh(): Fixed? = latest?.takeIf { SystemClock.elapsedRealtime() - it.atMs < FRESH_MS }

    companion object {
        /** The jam ahead of the car at the last fix, while the map is on (for the co-driver, [Remarks]). */
        @Volatile var jamNow: com.daand.drivemusic.traffic.JamAhead? = null; private set
        /** Whether there is a jam ahead is known: the map has a fix, the setting is on and the traffic data is fresh. */
        @Volatile var looking = false; private set
        const val FRESH_MS = 3_000L
        /** Garages this near (their car entrance) are asked for their free spaces. */
        const val GARAGE_NEAR_M = 1500.0
        /** Faster than this, no garage chip (on the motorway past a P+R). */
        const val GARAGE_MAX_KMH = 70f
        /** Off the map at this speed (m/s, ~11 km/h) counts as driving, not standing in a car park or driveway. */
        const val OFF_MAP_MOVING_MS = 3f
        @Volatile private var lastWhy: String? = null
        /** Curvature (1/m) above which the car counts as turning: a circle of 35 m, tighter than any road bend at speed. */
        const val TURNING_K = 1f / 35f
        const val SAVE_EVERY_MS = 60_000L
        /** Slowing counts from this speed (crawling in a queue isn't about a junction) and by this much over ~2 s. */
        const val SLOWING_MIN_KMH = 12f
        const val SLOWING_DROP_KMH = 8f
    }
}
