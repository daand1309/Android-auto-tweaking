package com.daand.drivemusic.roads

import kotlin.math.hypot

/**
 * Glue for Drive Mode: feed it GPS fixes, get the road around the car in the car frame ([RoadAhead]).
 * Keep one per drive (it remembers the last match for hysteresis); call from one thread.
 *
 * With a [memory] it also learns the owner's usual way at each junction: it watches the next junction on the
 * road ahead, and once the car is a little past it, sees which of the ways out the car is on ([learn]).
 */
class RoadTracker(
    private val source: RoadSource,
    private val buildings: BuildingSource? = null,
    private val signals: SignalSource? = null,
    private val memory: RouteMemory? = null,
    /** The car parks map (drawn on the ground round the car); null = none. */
    private val parking: BuildingSource? = null,
    /** Road markings wanted (lanes from the road map); [markings] adds zebras, give-way and stop lines. */
    private val marks: Boolean = false,
    private val markings: SignalSource? = null,
    /** The cycle-path map; null = none drawn. */
    private val cycleways: RoadSource? = null,
    /** The traffic-signs map (road signs, municipality borders); null = none drawn. */
    private val signs: SignSource? = null,
    /** The water and green map (the buildings pack's format, height byte = kind); null = none drawn. */
    private val land: BuildingSource? = null,
    /** The tree map (points, the traffic-lights pack's layout); null = none drawn. */
    private val trees: SignalSource? = null,
    /** The sidewalk map (the road pack's layout); null = none drawn. */
    private val sidewalks: RoadSource? = null,
    /** The places map (shops, fuel, ...); null = none drawn. */
    private val places: PlaceSource? = null,
) {
    private val matcher = MapMatcher(source)

    /** The latest match, or null if the car is not on a known road. */
    val match: MapMatcher.Match? get() = matcher.last

    /**
     * @param fix  the new GPS fix (bearing null when the fix has none)
     * @param carHeadingDeg  the heading the screen should be oriented to; null = the road's direction
     * @param hint  the indicator (-1 left, 1 right, 0 none): the route ahead takes the next road off that way
     * @param slowing  braking or clearly slowing down: a turn at the next junction is a little likelier
     * @param turning  the car is turning already (gyroscope; -1 left, 1 right, 0 not): a junction right ahead is taken that way
     * @return the road around the car, or null when no road is close enough (draw the generic road then)
     */
    fun onFix(fix: MapMatcher.Fix, carHeadingDeg: Double? = fix.bearingDeg, hint: Int = 0, turning: Int = 0,
              slowing: Boolean = false,
              /** The car's own dead-reckoned move since the last fix (east, north metres; null: not known) and its time. */
              movedEN: DoubleArray? = null, movedMs: Long = 0L, nowMs: Long = 0L): RoadAhead.Result? {
        learned.clear()
        val m = matcher.update(fix) ?: run { shown = null; held = 0; lanes.reset(); return null }
        // Which lane (multi-lane roads): followed sideways by the gyroscope, nudged by the indicator.
        val prof = RoadAhead.profile(m.way)
        val laneLeft = lanes.onFix(m.bearingDeg, prof.lanesPerDirection, prof.laneWidthM.toFloat(), movedEN?.get(0), movedEN?.get(1),
            movedMs, hint, nowMs)
        if (memory != null) learn(m)
        // Remember the heading the car drives onto a roundabout with: its exit straight on is the likeliest.
        if (!m.way.roundabout) beforeRing = m.bearingDeg
        // Leaving a roundabout the right indicator is still on (it signalled the exit) until the wheel straightens:
        // that is not "the next road right". Ignored while it stays on, for up to [EXIT_SIGNAL_FIXES] fixes.
        if (m.way.roundabout) { onRing = true; exitSignal = 0 }
        else if (onRing) { onRing = false; exitSignal = if (hint > 0) EXIT_SIGNAL_FIXES else 0 }
        else if (exitSignal > 0) exitSignal = if (hint > 0) exitSignal - 1 else 0
        val hint = if (exitSignal > 0 && hint > 0) 0 else hint
        val r = RoadAhead.compute(source, m, carHeadingDeg, buildings = buildings, signals = signals, parking = parking, marks = marks, markings = markings, cycleways = cycleways, hint = hint,
            entryHeadingDeg = if (m.way.roundabout) beforeRing else null, turning = turning, memory = memory,
            slowing = slowing, laneLeftM = laneLeft.toDouble(), signs = signs, land = land, trees = trees, sidewalks = sidewalks, places = places)
        if (memory != null) {
            // The junction watched until now is no longer the next one: the car is at it or past it.
            val w = watching
            val n = r.nextJunction
            if (w != null && (n == null || n.latE6 != w.latE6 || n.lonE6 != w.lonE6) && waiting.none { it.j.latE6 == w.latE6 && it.j.lonE6 == w.lonE6 }) {
                waiting += Waiting(w)
                if (waiting.size > 4) waiting.removeAt(0)
            }
            watching = n
        }
        // A fix landing on the junction itself makes the route snap the other way for a second (see
        // [RoadAhead.divergesNearCar]): keep the picture on screen (the drawing moves it on with the car) for up to
        // [MAX_HOLD] fixes, until a fix clearly past the junction settles it. The indicator changing is news: not held.
        val prev = shown
        if (prev != null && hint == shownHint && held < MAX_HOLD && RoadAhead.divergesNearCar(prev, r)) {
            held++
            return prev
        }
        shown = r; shownHint = hint; held = 0
        return r
    }

    /** The car's lane on a multi-lane road (memory only). */
    val lanes = LaneTracker()

    /** The picture last returned, and how many fixes in a row it was kept over a disagreeing one. */
    private var shown: RoadAhead.Result? = null
    private var shownHint = 0
    private var held = 0

    private var onRing = false
    private var exitSignal = 0

    /** The car's heading on the road before the roundabout it is on (memory only: a direction, not a place). */
    private var beforeRing: Double? = null
    private var watching: RoadAhead.NextJunction? = null
    /** Ways taken at junctions, told to [memory] at the last fix (for the comparison with Rust's). */
    val learned = ArrayList<RustRoads.Learned>()
    private class Waiting(val j: RoadAhead.NextJunction) { var fixes = 0 }
    private val waiting = ArrayList<Waiting>()

    /**
     * For each junction the car has reached: once it is [LEARN_FROM_M]..[LEARN_UNTIL_M] from it, the way out it is
     * nearest to (within [ON_BRANCH_M]) is the way it took. Still nearest the road it came in on: not past yet.
     */
    private fun learn(m: MapMatcher.Match) {
        val it = waiting.iterator()
        while (it.hasNext()) {
            val w = it.next()
            val j = w.j
            val f = LocalFrame(j.latE6 / 1e6, j.lonE6 / 1e6)
            val cx = f.east(m.lon); val cy = f.north(m.lat)
            val d = hypot(cx, cy)
            if (d > LEARN_UNTIL_M || ++w.fixes > MAX_FIXES) { it.remove(); continue }
            if (d < LEARN_FROM_M) continue
            val branches = runCatching { RoadAhead.branchesAt(source, j.latE6, j.lonE6) }.getOrDefault(emptyList())
            var best: RoadAhead.Branch? = null; var bestOff = Double.MAX_VALUE
            for (b in branches) {
                val off = offset(b.pts, cx, cy)
                if (off < bestOff - 1e-6) { bestOff = off; best = b }   // (both ways round a small loop: the first)
            }
            if (best == null) { it.remove(); continue }                                     // no roads there
            val b: RoadAhead.Branch = best
            if (bestOff > ON_BRANCH_M) continue                                              // between roads: wait
            val back = MapMatcher.angleDiff(b.bearingDeg, j.inDeg + 180.0) < 30.0
            if (back) continue                                                              // still on the way in
            memory?.record(j.latE6, j.lonE6, j.inDeg, b.bearingDeg)
            learned += RustRoads.Learned(j.latE6, j.lonE6, j.inDeg, b.bearingDeg)
            it.remove()
        }
    }

    /** Distance from (x, y) to the polyline [pts]. */
    private fun offset(pts: List<Pair<Double, Double>>, x: Double, y: Double): Double {
        var best = Double.MAX_VALUE
        for (i in 1 until pts.size) {
            val (ax, ay) = pts[i - 1]; val (bx, by) = pts[i]
            val vx = bx - ax; val vy = by - ay
            val l2 = vx * vx + vy * vy
            val t = if (l2 < 1e-9) 0.0 else (((x - ax) * vx + (y - ay) * vy) / l2).coerceIn(0.0, 1.0)
            best = minOf(best, hypot(x - ax - vx * t, y - ay - vy * t))
        }
        return best
    }

    fun reset() { matcher.reset(); beforeRing = null; watching = null; waiting.clear(); shown = null; held = 0 }

    companion object {
        /** Past a junction by this much, the way the car took is clear (GPS is good to a few metres). */
        const val LEARN_FROM_M = 9.0
        const val LEARN_UNTIL_M = 60.0
        const val ON_BRANCH_M = 6.0
        /** A junction not settled within this many fixes (stopped, wandering) is let go. */
        const val MAX_FIXES = 30
        /** Fixes a picture is kept over one whose route parts right at the car (about 2 s). */
        const val MAX_HOLD = 2
        /** Fixes (about a second each) the exit indicator is ignored after leaving a roundabout. */
        const val EXIT_SIGNAL_FIXES = 4
    }
}
