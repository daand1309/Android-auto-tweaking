package com.daand.drivemusic.roads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lane changes on a three-lane motorway, followed by the gyroscope's dead reckoning (owner, 9 Dec 2026: "on the
 * highway I might switch lanes"). The car's own position is simulated as the phone's would be: a steady heading error,
 * a little noise, a fix a second.
 */
class LaneTrackerTest {
    private val lane = 3.5f

    /** Drives [seconds] at [speedMs]; [across] (metres left of the rightmost lane's middle) over time; returns lanes seen per fix. */
    private class Drive(val t: LaneTracker, val headingErrDeg: Double = 0.6, val roadTurnDegS: Double = 0.0) {
        var time = 0L
        var bearing = 10.0
        var crossPrev = 0.0
        val rnd = java.util.Random(7)
        fun run(seconds: Int, speedMs: Double, indicator: (Long) -> Int = { 0 }, across: (Double) -> Double): List<Float> {
            val out = ArrayList<Float>()
            val start = time
            for (s in 1..seconds) {
                time += 1000
                val nowCross = across((time - start) / 1000.0)
                val side = nowCross - crossPrev
                crossPrev = nowCross
                // The road turning evenly: the car moves along the chord between last second's and this second's bearing.
                val before = bearing
                bearing += roadTurnDegS
                val mid = Math.toRadians((before + bearing) / 2 + headingErrDeg)
                val f = speedMs + rnd.nextGaussian() * 0.05
                val l = side + rnd.nextGaussian() * 0.03
                // Forward (sin, cos) and left (-cos, sin) of the bearing, east / north.
                val e = f * sin(mid) - l * cos(mid)
                val n = f * cos(mid) + l * sin(mid)
                out += t.onFix(bearing, 3, 3.5f, e, n, 1000, indicator(time - start), time)
            }
            return out
        }
    }

    /** A lane change's sideways path: smooth, [durS] long, from 0 to [dist]. */
    private fun change(t: Double, at: Double, durS: Double, dist: Double): Double {
        val k = ((t - at) / durS).coerceIn(0.0, 1.0)
        return dist * (1 - cos(PI * k)) / 2
    }

    @Test fun aLaneChangeLeftAndBackIsFollowed() {
        val t = LaneTracker()
        val d = Drive(t)
        d.run(60, 30.0) { 0.0 }                                   // settle: the heading error is learned
        assertEquals(0, t.lane)
        val left = d.run(15, 30.0, { if (it in 0..5000) -1 else 0 }) { change(it, 2.0, 4.0, 3.5) }
        assertEquals("lane after moving left", 1, t.lane)
        assertEquals(3.5f, left.last(), 0.8f)
        // The road was drawn following the car across, never snapping back to the rightmost lane on the way.
        for (i in 1 until left.size) assertTrue("step ${left[i - 1]} -> ${left[i]}", kotlin.math.abs(left[i] - left[i - 1]) < 1.8f)
        d.run(30, 30.0) { 3.5 }
        assertEquals(1, t.lane)
        d.run(15, 30.0, { if (it in 0..5000) 1 else 0 }) { 3.5 - change(it, 2.0, 4.0, 3.5) }
        assertEquals("back in the right lane", 0, t.lane)
        assertEquals(2, t.changes)
    }

    @Test fun twoLanesOverWithoutTheIndicator() {
        val t = LaneTracker()
        val d = Drive(t)
        d.run(60, 30.0) { 0.0 }
        d.run(20, 30.0) { change(it, 2.0, 5.0, 3.5) + change(it, 10.0, 5.0, 3.5) }
        assertEquals(2, t.lane)
        // Can't go further than the leftmost lane.
        d.run(20, 30.0) { 7.0 + change(it, 2.0, 5.0, 3.5) }
        assertEquals(2, t.lane)
    }

    @Test fun noLaneChangeOverTenMinutesStraightOrInALongBend() {
        for ((err, turn) in listOf(0.6 to 0.0, -1.0 to 0.0, 0.4 to 1.7, 0.0 to -1.2)) {
            val t = LaneTracker()
            val d = Drive(t, headingErrDeg = err, roadTurnDegS = turn)
            val seen = d.run(600, 30.0) { 0.0 }
            assertEquals("heading error $err, road turning $turn deg/s", 0, t.changes)
            assertTrue("drawn within half a lane: ${seen.maxOf { kotlin.math.abs(it) }}", seen.drop(30).all { kotlin.math.abs(it) < 1.75f })
        }
    }

    @Test fun oneLaneRoadsAlwaysTheRightmost() {
        val t = LaneTracker()
        assertEquals(0f, t.onFix(0.0, 1, 3.5f, -3.0, 30.0, 1000, -1, 1000), 0f)
        assertEquals(0, t.lane)
    }

    @Test fun aLaneDroppedKeepsTheCarOnTheRoad() {
        val t = LaneTracker()
        val d = Drive(t)
        d.run(60, 30.0) { 0.0 }
        d.run(20, 30.0) { change(it, 2.0, 5.0, 3.5) + change(it, 10.0, 5.0, 3.5) }
        assertEquals(2, t.lane)
        // The road narrows to two lanes: the car is in the leftmost that is left.
        t.onFix(d.bearing, 2, lane, 0.0, 30.0, 1000, 0, d.time + 1000)
        assertEquals(1, t.lane)
    }
}
