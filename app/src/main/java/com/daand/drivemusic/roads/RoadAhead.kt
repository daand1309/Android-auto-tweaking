package com.daand.drivemusic.roads

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * What the road looks like around a matched car, in the CAR FRAME that Drive Mode draws in:
 * metres, the car at (0, 0) pointing "up", **x positive = the car's LEFT, y negative = AHEAD** (y positive
 * is behind). A road that curves left therefore has x increasing as y decreases. Pure and unit tested.
 *
 * - [Result.centre] is the road's centreline, ordered from 50 m behind to 150 m ahead (y decreasing). It
 *   follows the matched way, then at the end of a way carries on along the best-aligned connected way
 *   (the straightest continuation that a car may drive; dead ends and U-turns stop it).
 * - The car is assumed to drive in the rightmost lane of its direction ([Result.carOffsetM] to the right of
 *   the centreline), so the centreline is drawn that far to the car's left: the whole picture is shifted.
 * - [Result.sideRoads] are roads that branch off within 60 m ahead, 30 m of each, for drawing junctions.
 * - The attributes (lanes, width, ...) are those of the matched way; the polyline may run on into
 *   neighbouring ways with other widths.
 */
object RoadAhead {
    const val AHEAD_M = 150.0
    const val BACK_M = 50.0
    const val SIDE_WITHIN_M = 60.0
    const val SIDE_LENGTH_M = 30.0
    /** Ways within this radius of the match are loaded: enough for the 150 m ahead and 50 m behind with margin. */
    private const val LOAD_RADIUS_M = 260.0
    private const val MAX_TURN_DEG = 100.0
    private const val MAX_SIDE_ROADS = 8
    private const val MAX_HOPS = 40

    /** A point in the car frame (metres). */
    class Pt(val x: Float, val y: Float)

    class SideRoad(
        val roadClass: Int,
        val widthM: Float,
        val oneway: Boolean,
        /** Starts at the junction, in the car frame. */
        val points: List<Pt>,
        /** How far ahead of the car the junction is, metres. */
        val aheadM: Float,
    )

    /** A building round the car: its outline (car frame, metres, x y pairs, not closed) and its height. */
    class Footprint(val pts: FloatArray, val heightM: Float)

    /**
     * A traffic light on the road ahead: the point on the road's centreline level with it ([x], [y], car frame),
     * the road's direction there ([dx], [dy], a unit vector in the car frame), how far along the road it is
     * ([aheadM], a little negative just after passing it) and its [kind] ([TrafficSignal.JUNCTION] / CROSSING).
     */
    class Signal(val x: Float, val y: Float, val dx: Float, val dy: Float, val aheadM: Float, val kind: Int)

    /** Lights at most this far ahead along the road (the road ahead is [AHEAD_M]: the picture ends there). */
    const val SIGNALS_AHEAD_M = 150.0
    /** Lights within this much of one another along the road are one junction: only the first is kept. */
    const val SIGNAL_GROUP_M = 25.0
    /** A light this far beyond the road's edge is on something else (a side road's approach, a cycle path). */
    private const val SIGNAL_OFF_ROAD_M = 3.0
    /** A light that faces more than this away from the car's way is for the other direction. */
    private const val SIGNAL_FACING_DEG = 60.0
    private const val MAX_SIGNALS = 4

    /** Buildings this far round the car are looked up (the drawing fades out well before). */
    const val BUILDINGS_RADIUS_M = 190.0
    const val MAX_BUILDINGS = 220

    class Result(
        /** Centreline, rear to front. */
        val centre: List<Pt>,
        /** Index in [centre] of the point level with the car (y = 0). */
        val carIndex: Int,
        val roadClass: Int,
        val link: Boolean,
        val roundabout: Boolean,
        val bridge: Boolean,
        val tunnel: Boolean,
        val oneway: Boolean,
        /** Lanes in both directions (one-way: in the carriageway). */
        val lanesTotal: Int,
        /** Lanes in the car's direction. */
        val lanesPerDirection: Int,
        val laneWidthM: Float,
        /** The whole road surface, both directions (one-way: the carriageway). */
        val widthM: Float,
        /** The car's lane centre is this far to the right of the centreline (the whole drawing is shifted by it). */
        val carOffsetM: Float,
        val maxSpeedKmh: Int,
        /** The heading the frame was rotated to, degrees clockwise from north. */
        val headingDeg: Double,
        val sideRoads: List<SideRoad>,
        /** The buildings round the car, nearest first (empty without a buildings map). */
        val buildings: List<Footprint> = emptyList(),
        /**
         * Where the picture's frame is anchored (the fix snapped onto the road), degrees: only to hand one picture
         * over to the next smoothly ([com.daand.drivemusic.drive.MapRoad.carry]). Memory only, never logged or kept.
         */
        val originLat: Double = Double.NaN,
        val originLon: Double = Double.NaN,
        /** The traffic lights on the road ahead, nearest first (empty without a traffic-lights map). */
        val signals: List<Signal> = emptyList(),
    )

    /** Lane/width figures for a road: from its tags where known, from [Defaults] where not. */
    class Profile(val lanesTotal: Int, val lanesPerDirection: Int, val laneWidthM: Double, val widthM: Double, val carOffsetM: Double)

    /**
     * Defaults when the map has no lanes / width (most Dutch residential streets), per class:
     * lanes in EACH direction and the width of one lane, in metres; [totalWidth] overrides lanes x width for the
     * narrow classes where a single track is shared. Typical Dutch figures, not measurements.
     */
    object Defaults {
        // class:            lanes/dir  lane width  total width (0 = lanes x lane width x 2)
        //  motorway             2         3.5            -
        //  trunk                2         3.5            -
        //  primary              1         3.25           -
        //  secondary            1         3.0            -
        //  tertiary             1         2.9            -
        //  unclassified         1         2.5          5.0
        //  residential          1         2.75         5.5
        //  living_street        1         2.25         4.5   (shared street, one track)
        //  service              1         1.75         3.5
        //  *_link               1 lane, one-way, 4.0 m
        private val lanesPerDir = intArrayOf(2, 2, 1, 1, 1, 1, 1, 1, 1)
        private val laneWidth = doubleArrayOf(3.5, 3.5, 3.25, 3.0, 2.9, 2.5, 2.75, 2.25, 1.75)
        private val totalWidth = doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 5.0, 5.5, 4.5, 3.5)
        const val LINK_WIDTH_M = 4.0

        fun lanesPerDirection(cls: Int) = lanesPerDir[cls.coerceIn(0, 8)]
        fun laneWidth(cls: Int) = laneWidth[cls.coerceIn(0, 8)]
        fun totalWidth(cls: Int) = totalWidth[cls.coerceIn(0, 8)]
    }

    fun profile(w: RoadWay): Profile {
        val c = w.cls.coerceIn(0, 8)
        val oneway = w.isOneway
        val linkOneLane = w.link && w.lanes == 0
        val lanesTotal = when {
            w.lanes > 0 -> w.lanes
            linkOneLane -> 1
            oneway -> Defaults.lanesPerDirection(c)
            else -> 2 * Defaults.lanesPerDirection(c)
        }
        val perDir = if (oneway) lanesTotal else max(1, lanesTotal / 2)
        val width = when {
            w.widthDm > 0 -> w.widthDm / 10.0
            linkOneLane -> Defaults.LINK_WIDTH_M
            w.lanes > 0 -> w.lanes * Defaults.laneWidth(c)
            Defaults.totalWidth(c) > 0.0 -> if (oneway) Defaults.totalWidth(c) / 2 else Defaults.totalWidth(c)
            else -> lanesTotal * Defaults.laneWidth(c)
        }
        val lane = (width / lanesTotal).coerceIn(1.5, 4.2)
        // The rightmost lane of the car's direction. Two-way: lanes run from the centreline outwards; one-way:
        // the carriageway is centred on the line.
        val offset = if (oneway) (lanesTotal - 1) / 2.0 * lane else (perDir - 0.5) * lane
        return Profile(lanesTotal, perDir, lane, width, offset)
    }

    fun compute(
        source: RoadSource,
        match: MapMatcher.Match,
        carHeadingDeg: Double? = null,
        aheadM: Double = AHEAD_M,
        backM: Double = BACK_M,
        buildings: BuildingSource? = null,
        signals: SignalSource? = null,
    ): Result {
        val frame = LocalFrame(match.lat, match.lon)
        val net = Net(source.waysNear(match.lat, match.lon, LOAD_RADIUS_M), frame)
        var start = net.indexOf(match.way.id)
        if (start < 0) start = net.add(match.way)

        // Heading of the picture: the car's own bearing if it agrees with the road, otherwise the road's.
        val heading = if (carHeadingDeg != null && MapMatcher.angleDiff(carHeadingDeg, match.bearingDeg) <= 35.0)
            carHeadingDeg else match.bearingDeg

        val used = HashSet<Long>()   // edges (way, lower vertex) the centreline runs along
        used += edge(start, match.segment)
        val ahead = net.walk(start, match.segment, match.forward, aheadM, against = false, used = used, recordJunctions = true)
        val behind = net.walk(start, match.segment, !match.forward, backM, against = true, used = used, recordJunctions = false)

        val p = profile(match.way)
        val shift = p.carOffsetM
        val th = Math.toRadians(heading)
        val sn = sin(th); val cs = cos(th)
        fun car(e: Double, n: Double) = Pt(((-e * cs + n * sn) + shift).toFloat(), (-(e * sn + n * cs)).toFloat())

        val centre = ArrayList<Pt>()
        for (i in behind.size - 1 downTo 1) centre += car(behind.xs[i], behind.ys[i])
        val carIndex = centre.size
        for (i in 0 until ahead.size) centre += car(ahead.xs[i], ahead.ys[i])

        // Side roads: at each vertex of the ahead path within 60 m, the other ways that touch it.
        val sides = ArrayList<SideRoad>()
        for (j in ahead.junctions) {
            if (j.dist > SIDE_WITHIN_M || sides.size >= MAX_SIDE_ROADS) continue
            for (ref in net.refsAt(j.key)) {
                for (d in intArrayOf(1, -1)) {
                    val nv = ref.vertex + d
                    val w = net.ways[ref.way]
                    if (nv < 0 || nv >= w.size) continue
                    if (edge(ref.way, min(ref.vertex, nv)) in used) continue
                    val pts = net.piece(ref.way, ref.vertex, d, SIDE_LENGTH_M)
                    if (pts.size < 2) continue
                    val prof = profile(w)
                    sides += SideRoad(w.cls, prof.widthM.toFloat(), w.isOneway,
                        pts.map { car(it.first, it.second) }, j.dist.toFloat())
                    used += edge(ref.way, min(ref.vertex, nv))   // the other end of a loop must not repeat it
                    if (sides.size >= MAX_SIDE_ROADS) break
                }
            }
        }

        val blocks = ArrayList<Footprint>()
        if (buildings != null) {
            for (b in runCatching { buildings.buildingsNear(match.lat, match.lon, BUILDINGS_RADIUS_M) }.getOrDefault(emptyList())) {
                val c = car(frame.eastE6(b.centreLonE6), frame.northE6(b.centreLatE6))
                if (c.y > 70f || kotlin.math.abs(c.x) > 150f) continue      // well behind, or far off to the side
                blocks += Footprint(FloatArray(b.size * 2).also { a ->
                    for (i in 0 until b.size) {
                        val p = car(frame.eastE6(b.lonE6[i]), frame.northE6(b.latE6[i]))
                        a[2 * i] = p.x; a[2 * i + 1] = p.y
                    }
                }, b.heightM)
                if (blocks.size >= MAX_BUILDINGS) break
            }
        }

        val lights = if (signals == null) emptyList() else signalsAhead(
            runCatching { signals.signalsNear(match.lat, match.lon, min(aheadM, SIGNALS_AHEAD_M) + 30.0) }.getOrDefault(emptyList()),
            frame, ahead.xs, ahead.ys, p.widthM / 2 + SIGNAL_OFF_ROAD_M, min(aheadM, SIGNALS_AHEAD_M), ::car, sn, cs)

        val w = match.way
        return Result(
            centre, carIndex, w.cls, w.link, w.roundabout, w.bridge, w.tunnel, w.isOneway,
            p.lanesTotal, p.lanesPerDirection, p.laneWidthM.toFloat(), p.widthM.toFloat(), p.carOffsetM.toFloat(),
            w.maxSpeedKmh, heading, sides, blocks, match.lat, match.lon, lights,
        )
    }

    /**
     * Of [all], the lights standing on the road ahead ([xs], [ys]: the path in metres east / north of the match,
     * from the car outwards): within [maxOffM] of it, at most [maxAheadM] along, and for the car's direction
     * when the map says which way they face. One per junction, nearest first. [car] turns east / north into the
     * car frame; [sn] / [cs] the frame's rotation (for directions).
     */
    private fun signalsAhead(all: List<TrafficSignal>, frame: LocalFrame, xs: List<Double>, ys: List<Double>, maxOffM: Double,
                             maxAheadM: Double, car: (Double, Double) -> Pt, sn: Double, cs: Double): List<Signal> {
        if (all.isEmpty() || xs.size < 2) return emptyList()
        class Hit(val along: Double, val e: Double, val n: Double, val ux: Double, val uy: Double, val kind: Int)
        val hits = ArrayList<Hit>()
        for (sg in all) {
            val e = frame.eastE6(sg.lonE6); val n = frame.northE6(sg.latE6)
            var best = Double.MAX_VALUE; var bestAlong = 0.0; var be = 0.0; var bn = 0.0; var bux = 0.0; var buy = 1.0
            var s = 0.0
            for (i in 1 until xs.size) {
                val ax = xs[i - 1]; val ay = ys[i - 1]
                val vx = xs[i] - ax; val vy = ys[i] - ay
                val len = hypot(vx, vy)
                if (len < 1e-6) continue
                val ux = vx / len; val uy = vy / len
                // The first stretch reaches a little behind the car: a light just passed still shows under it.
                // Further behind than that is not on the road ahead at all.
                val raw = (e - ax) * ux + (n - ay) * uy
                if (i == 1 && raw < -5.0) { s += len; continue }
                val t = raw.coerceIn(if (i == 1) -5.0 else 0.0, len)
                val px = ax + ux * t; val py = ay + uy * t
                val off = hypot(e - px, n - py)
                if (off < best) { best = off; bestAlong = s + t; be = px; bn = py; bux = ux; buy = uy }
                s += len
            }
            if (best > maxOffM || bestAlong > maxAheadM || bestAlong < -5.0) continue
            if (!sg.facingDeg.isNaN() && MapMatcher.angleDiff(sg.facingDeg.toDouble(), MapMatcher.bearing(bux, buy)) > SIGNAL_FACING_DEG) continue
            hits += Hit(bestAlong, be, bn, bux, buy, sg.kind)
        }
        hits.sortBy { it.along }
        val out = ArrayList<Signal>()
        var lastAlong = Double.NEGATIVE_INFINITY
        for (h in hits) {
            if (h.along - lastAlong < SIGNAL_GROUP_M) continue
            lastAlong = h.along
            val c = car(h.e, h.n)
            // A direction (east, north) into the car frame: the rotation of car() without its shift.
            val dx = -h.ux * cs + h.uy * sn; val dy = -(h.ux * sn + h.uy * cs)
            out += Signal(c.x, c.y, dx.toFloat(), dy.toFloat(), h.along.toFloat(), h.kind)
            if (out.size >= MAX_SIGNALS) break
        }
        return out
    }

    private fun edge(way: Int, lowerVertex: Int): Long = (way.toLong() shl 32) or lowerVertex.toLong()
    private fun key(latE6: Int, lonE6: Int): Long = (latE6.toLong() shl 32) xor (lonE6.toLong() and 0xFFFFFFFFL)

    private class Ref(val way: Int, val vertex: Int)
    private class Junction(val key: Long, val dist: Double)

    private class Path(val xs: ArrayList<Double>, val ys: ArrayList<Double>, val junctions: List<Junction>) {
        val size get() = xs.size
    }

    /** The ways around the match, projected into metres east/north of the match point. */
    private class Net(ways0: List<RoadWay>, val frame: LocalFrame) {
        val ways = ArrayList<RoadWay>()
        val xs = ArrayList<DoubleArray>()
        val ys = ArrayList<DoubleArray>()
        private val byVertex = HashMap<Long, MutableList<Ref>>()
        private val ids = HashMap<Int, Int>()

        init { ways0.forEach { add(it) } }

        fun add(w: RoadWay): Int {
            val i = ways.size
            ways += w
            xs += DoubleArray(w.size) { frame.eastE6(w.lonE6[it]) }
            ys += DoubleArray(w.size) { frame.northE6(w.latE6[it]) }
            ids[w.id] = i
            for (v in 0 until w.size) byVertex.getOrPut(key(w.latE6[v], w.lonE6[v])) { ArrayList(2) } += Ref(i, v)
            return i
        }

        fun indexOf(id: Int) = ids[id] ?: -1
        fun refsAt(key: Long): List<Ref> = byVertex[key] ?: emptyList()

        /**
         * Walks [limit] metres from the origin (the matched point on stretch [seg] of way [wi]). [forward] says whether
         * the walk goes along the drawing direction. With [against] the car is NOT driving this way (the road
         * behind it), so one-way permissions are judged in the opposite direction.
         */
        fun walk(wi: Int, seg: Int, forward: Boolean, limit: Double, against: Boolean, used: MutableSet<Long>,
                 recordJunctions: Boolean): Path {
            val px = arrayListOf(0.0); val py = arrayListOf(0.0)
            val junctions = ArrayList<Junction>()
            var way = wi
            var step = if (forward) 1 else -1
            var next = if (forward) seg + 1 else seg
            var remaining = limit
            var cx = 0.0; var cy = 0.0
            var travelled = 0.0
            var hops = 0
            while (remaining > 1e-6) {
                val w = ways[way]
                if (next < 0 || next >= w.size) {
                    // End of this way: continue on the straightest connected way, if there is one.
                    val endV = next - step
                    val k = key(w.latE6[endV], w.lonE6[endV])
                    if (++hops > MAX_HOPS) break
                    val heading = recentHeading(px, py) ?: break
                    val c = choose(k, way, endV, heading, against) ?: break
                    way = c.way; step = c.dir; next = c.vertex + c.dir
                    used += edge(way, min(c.vertex, next))
                    continue
                }
                val tx = xs[way][next]; val ty = ys[way][next]
                val len = hypot(tx - cx, ty - cy)
                if (len >= remaining && len > 0.0) {
                    val f = remaining / len
                    px += cx + (tx - cx) * f; py += cy + (ty - cy) * f
                    remaining = 0.0
                    break
                }
                if (len > 0.01) { px += tx; py += ty }
                travelled += len
                remaining -= len
                cx = tx; cy = ty
                if (recordJunctions) junctions += Junction(key(ways[way].latE6[next], ways[way].lonE6[next]), travelled)
                val after = next + step
                if (after in 0 until w.size) used += edge(way, min(next, after))
                next = after
            }
            return Path(px, py, junctions)
        }

        /** Direction of the last ~15 m of the path so far (degrees), or null if there is none. */
        private fun recentHeading(px: List<Double>, py: List<Double>): Double? {
            val n = px.size
            if (n < 2) return null
            val ex = px[n - 1]; val ey = py[n - 1]
            var i = n - 2
            while (i > 0 && hypot(ex - px[i], ey - py[i]) < 15.0) i--
            val dx = ex - px[i]; val dy = ey - py[i]
            if (hypot(dx, dy) < 0.05) return null
            return MapMatcher.bearing(dx, dy)
        }

        private class Choice(val way: Int, val vertex: Int, val dir: Int)

        /** Of the ways that continue from vertex [k], the one whose start points closest to [heading]. */
        private fun choose(k: Long, curWay: Int, curVertex: Int, heading: Double, against: Boolean): Choice? {
            var best: Choice? = null
            var bestDiff = MAX_TURN_DEG
            for (r in refsAt(k)) {
                if (r.way == curWay && r.vertex == curVertex) continue
                val w = ways[r.way]
                for (d in intArrayOf(1, -1)) {
                    val nv = r.vertex + d
                    if (nv < 0 || nv >= w.size) continue
                    // May a car drive from this vertex along d? (Walking the road behind us, the car drove it the other way round.)
                    val drives = if (against) -d else d
                    if (if (drives > 0) !w.allowsForward else !w.allowsBackward) continue
                    val pts = piece(r.way, r.vertex, d, 12.0)
                    if (pts.size < 2) continue
                    val diff = MapMatcher.angleDiff(heading, MapMatcher.bearing(pts.last().first - pts[0].first, pts.last().second - pts[0].second))
                    if (diff < bestDiff) { bestDiff = diff; best = Choice(r.way, r.vertex, d) }
                }
            }
            return best
        }

        /** [length] metres of way [wi] from vertex [v] in direction [d] (+1 / -1), as (east, north) metres. */
        fun piece(wi: Int, v: Int, d: Int, length: Double): List<Pair<Double, Double>> {
            val out = ArrayList<Pair<Double, Double>>()
            var cx = xs[wi][v]; var cy = ys[wi][v]
            out += cx to cy
            var remaining = length
            var i = v + d
            while (i in 0 until ways[wi].size && remaining > 1e-6) {
                val tx = xs[wi][i]; val ty = ys[wi][i]
                val len = hypot(tx - cx, ty - cy)
                if (len >= remaining && len > 0.0) {
                    val f = remaining / len
                    out += (cx + (tx - cx) * f) to (cy + (ty - cy) * f)
                    break
                }
                if (len > 0.01) out += tx to ty
                remaining -= len
                cx = tx; cy = ty
                i += d
            }
            return out
        }
    }
}
