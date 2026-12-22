package com.daand.drivemusic.roads

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

/**
 * Decides which road the car is on from successive GPS fixes. Pure: no Android, no I/O, so it is unit
 * tested on the test pack.
 *
 * Each candidate road (any part within max(20 m, 2 x accuracy)) is scored in "metres" - lower is better:
 *   distance to the road
 * + heading penalty   0 when the road runs the way the car points, 25 m when it crosses at 90 degrees, up to
 *                     ~80 m for a one-way road driven the wrong way (only when speed is high enough for the
 *                     GPS bearing to mean something)
 * + class penalty     small, so a parallel service road loses against the road beside it
 * - continuity bonus  8 m for the road matched last time, 3 m for a road connected to it
 * and the previous road is only left when another beats it by [SWITCH_MARGIN] (more when standing still).
 * That hysteresis is what stops the match flickering between two parallel roads or at a junction. Off the end of the
 * previous road, or leaving a roundabout, there is none (a road is cut into pieces, a ring points every way somewhere).
 *
 * Not thread-safe; use one per drive and call [update] from one thread.
 */
class MapMatcher(private val source: RoadSource) {
    class Fix(
        val lat: Double,
        val lon: Double,
        /** GPS bearing in degrees clockwise from north, or null if the fix has none. */
        val bearingDeg: Double?,
        val speedMps: Double,
        val accuracyM: Double,
        /**
         * [bearingDeg] is the car's own heading (the gyro's, [com.daand.drivemusic.drive.CarMotion]), good at any
         * speed - not a GPS bearing, which means nothing standing still. Without this the road was drawn the wrong
         * way round when parked or pulling away, until 7 km/h.
         */
        val headingTrusted: Boolean = false,
    )

    class Match(
        val way: RoadWay,
        /** The matched stretch is from vertex [segment] to [segment] + 1 (in drawing order). */
        val segment: Int,
        /** 0..1 along that stretch. */
        val t: Double,
        /** The fix projected onto the road centreline. */
        val lat: Double,
        val lon: Double,
        /** True if the car travels in the way's drawing direction (increasing vertex index). */
        val forward: Boolean,
        /** False when the road is two-way and there was no usable heading to tell the direction (forward is a guess). */
        val directionKnown: Boolean,
        /** Direction of travel along the road here, degrees clockwise from north. */
        val bearingDeg: Double,
        /** Distance from the fix to the road, metres. */
        val distanceM: Double,
        /** Score of this match (lower is better); handy for deciding whether to trust it. */
        val cost: Double,
    )

    var last: Match? = null
        private set

    fun reset() { last = null }

    /** Matches [fix]; null if no road is close enough (then the previous match is forgotten). */
    fun update(fix: Fix): Match? {
        val radius = max(MIN_RADIUS_M, 2 * fix.accuracyM)
        val frame = LocalFrame(fix.lat, fix.lon)
        val prev = last
        val usable = fix.bearingDeg != null && (fix.headingTrusted || fix.speedMps >= MIN_SPEED_FOR_HEADING)
        val best = HashMap<Int, Match>()
        for (way in source.waysNear(fix.lat, fix.lon, radius)) {
            val m = scoreWay(way, frame, fix, usable, prev, radius) ?: continue
            best[way.id] = m
        }
        if (best.isEmpty()) { last = null; return null }
        var winner = best.values.minByOrNull { it.cost }!!
        if (prev != null && winner.way.id != prev.way.id) {
            val old = best[prev.way.id]
            if (old != null) {
                val margin = when {
                    fix.speedMps < STANDING_SPEED -> SWITCH_MARGIN_STANDING
                    // Some piece of a ring always points the car's way, also once it has left; and off a road's end
                    // there is nothing left to stay on. Holding on there kept the car back up to 13 m.
                    prev.way.roundabout || offEnd(old.way, old.segment, old.t, old.forward) -> 0.0
                    else -> SWITCH_MARGIN
                }
                if (winner.cost + margin >= old.cost) winner = old
            }
        }
        last = winner
        return winner
    }

    private fun scoreWay(way: RoadWay, f: LocalFrame, fix: Fix, usableHeading: Boolean, prev: Match?, radius: Double): Match? {
        var best: Match? = null
        var px = f.eastE6(way.lonE6[0]); var py = f.northE6(way.latE6[0])
        for (i in 1 until way.size) {
            val x = f.eastE6(way.lonE6[i]); val y = f.northE6(way.latE6[i])
            val dx = x - px; val dy = y - py
            val s2 = dx * dx + dy * dy
            if (s2 > 0.0) {
                val t = (-(px * dx + py * dy) / s2).coerceIn(0.0, 1.0)
                val qx = px + t * dx; val qy = py + t * dy
                val d = hypot(qx, qy)
                if (d <= radius) {
                    val segBearing = bearing(dx, dy)
                    // Which way along this stretch is the car going, and what does that cost?
                    var forward: Boolean
                    var known = true
                    var penalty = 0.0
                    if (usableHeading) {
                        val h = fix.bearingDeg!!
                        val pf = if (way.allowsForward) headingPenalty(angleDiff(h, segBearing)) else Double.MAX_VALUE
                        val pb = if (way.allowsBackward) headingPenalty(angleDiff(h, segBearing + 180.0)) else Double.MAX_VALUE
                        forward = pf <= pb
                        penalty = if (forward) pf else pb
                    } else {
                        // No heading: one-way roads say it themselves; otherwise keep going the way we were.
                        forward = when {
                            !way.allowsBackward -> true
                            !way.allowsForward -> false
                            prev != null && prev.way.id == way.id -> prev.forward
                            else -> { known = false; true }
                        }
                    }
                    penalty += classPenalty(way)
                    var cost = d + penalty
                    if (prev != null) {
                        if (prev.way.id == way.id) cost -= if (offEnd(way, i - 1, t, forward)) CONNECTED_BONUS else SAME_WAY_BONUS
                        else if (connected(prev.way, way)) cost -= CONNECTED_BONUS
                    }
                    if (best == null || cost < best.cost) {
                        best = Match(
                            way, i - 1, t, f.lat(qy), f.lon(qx), forward, known,
                            norm360(if (forward) segBearing else segBearing + 180.0), d, cost,
                        )
                    }
                }
            }
            px = x; py = y
        }
        return best
    }

    /** The car is at or past the end of the way it was driving along: no longer on it, only beside its neighbours. */
    private fun offEnd(way: RoadWay, segment: Int, t: Double, forward: Boolean): Boolean =
        if (forward) segment == way.size - 2 && t >= 1.0 else segment == 0 && t <= 0.0

    private fun headingPenalty(diff: Double): Double =
        if (diff <= 90.0) HEADING_WEIGHT * diff / 90.0
        else HEADING_WEIGHT + WRONG_WAY_EXTRA + 40.0 * (diff - 90.0) / 90.0

    /** Small roads lose against a bigger road beside them (parking lots, back alleys next to a street). */
    private fun classPenalty(w: RoadWay): Double = when (w.cls) {
        RoadWay.CLASS_SERVICE -> 5.0
        RoadWay.CLASS_LIVING_STREET -> 3.0
        else -> 0.0
    }

    companion object {
        const val MIN_RADIUS_M = 20.0
        const val MIN_SPEED_FOR_HEADING = 2.0
        const val STANDING_SPEED = 1.0
        const val HEADING_WEIGHT = 25.0
        const val WRONG_WAY_EXTRA = 15.0
        const val SAME_WAY_BONUS = 8.0
        const val CONNECTED_BONUS = 3.0
        const val SWITCH_MARGIN = 8.0
        const val SWITCH_MARGIN_STANDING = 20.0

        /** Degrees clockwise from north of the vector (east, north). */
        fun bearing(eastM: Double, northM: Double): Double = norm360(Math.toDegrees(atan2(eastM, northM)))

        fun norm360(a: Double): Double { val r = a % 360.0; return if (r < 0) r + 360.0 else r }

        /** Smallest angle between two bearings, 0..180. */
        fun angleDiff(a: Double, b: Double): Double {
            val d = abs(norm360(a) - norm360(b))
            return if (d > 180.0) 360.0 - d else d
        }

        /** Do the two ways touch (an end of one is a vertex of the other)? */
        fun connected(a: RoadWay, b: RoadWay): Boolean =
            endTouches(a, b) || endTouches(b, a)

        private fun endTouches(a: RoadWay, b: RoadWay): Boolean {
            val e0lat = a.latE6[0]; val e0lon = a.lonE6[0]
            val e1lat = a.latE6[a.size - 1]; val e1lon = a.lonE6[a.size - 1]
            for (i in 0 until b.size) {
                val la = b.latE6[i]; val lo = b.lonE6[i]
                if ((la == e0lat && lo == e0lon) || (la == e1lat && lo == e1lon)) return true
            }
            return false
        }
    }
}
