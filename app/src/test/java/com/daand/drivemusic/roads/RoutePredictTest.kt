package com.daand.drivemusic.roads

import com.daand.drivemusic.roads.TestScene.fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The route the road ahead predicts (RoadAhead's walk deciding at junctions) on the invented test scene:
 * roundabouts left by the likely exit (straight on, or the next one when indicating right) and drawn whole,
 * the indicator taking the next road off to that side, straight on otherwise.
 */
class RoutePredictTest {
    /** The road ahead from (x, y) heading [bearing]; the end of the road ahead back in scene metres (east, north). */
    private fun end(x: Double, y: Double, bearing: Double, hint: Int = 0, aheadM: Double = RoadAhead.AHEAD_M): Pair<Double, Double> {
        return end(MapMatcher(TestScene.pack).update(fix(x, y, bearing))!!, result(x, y, bearing, hint, aheadM))
    }

    private fun end(m: MapMatcher.Match, r: RoadAhead.Result): Pair<Double, Double> {
        val p = r.centre.last()
        // Undo the car frame (RoadAhead's car()): heading th, x = left, y = behind, shifted by carOffset.
        val th = Math.toRadians(r.headingDeg); val sn = Math.sin(th); val cs = Math.cos(th)
        val px = (p.x - r.carOffsetM).toDouble(); val py = p.y.toDouble()
        val e = -cs * px - sn * py; val n = sn * px - cs * py
        val f = LocalFrame(TestScene.LAT0, TestScene.LON0)
        return (f.east(m.lon) + e) to (f.north(m.lat) + n)
    }

    private fun result(x: Double, y: Double, bearing: Double, hint: Int = 0, aheadM: Double = RoadAhead.AHEAD_M): RoadAhead.Result {
        val m = MapMatcher(TestScene.pack).update(fix(x, y, bearing))!!
        return RoadAhead.compute(TestScene.pack, m, bearing, aheadM = aheadM, hint = hint)
    }

    private fun near(p: Pair<Double, Double>, x: Double, y: Double, tol: Double) =
        assertTrue("ended at (${"%.1f".format(p.first)}, ${"%.1f".format(p.second)}), expected near ($x, $y)",
            Math.hypot(p.first - x, p.second - y) < tol)

    @Test fun aRoundaboutIsLeftStraightOnNotCircled() {
        // West arm, driving east: 80 m of arm, half way round (61 m), out on the east arm: 9 m along it.
        near(end(-1100.0, 1.4, 90.0), -971.0, 0.0, 6.0)
    }

    @Test fun indicatingRightTakesTheNextExitIndicatingLeftALaterOne() {
        // North arm, driving south: the next exit counter-clockwise is the west arm, the east arm comes last.
        near(end(-999.3, 120.0, 180.0, hint = 1, aheadM = 250.0), -1139.0, 1.4, 8.0)   // 100 m arm, 31 m ring, 119 m west
        near(end(-999.3, 120.0, 180.0, hint = -1, aheadM = 250.0), -925.0, 0.0, 8.0)
    }

    @Test fun onTheRingItselfTheExitStraightOnFromTheWayInIsKept() {
        // Matched on the ring's south side (heading east), having come in from the west arm: out east.
        val m = MapMatcher(TestScene.pack).update(fix(-1000.0, -20.0, 90.0, acc = 3.0))!!
        assertTrue(m.way.roundabout)
        val r = RoadAhead.compute(TestScene.pack, m, 90.0, entryHeadingDeg = 90.0)
        val p = r.centre.last()
        // 150 m on: through the east exit (~31 m round), then well along the east arm: far ahead, near the arm's line.
        assertTrue("end ${p.x}, ${p.y}", p.y < -100f)
    }

    @Test fun pastTheExitStraightOnTheNextOneIsTakenNotTheSameOneAgain() {
        // In from the west arm, now on the ring's north-east side: past the east exit, the north arm comes next. The
        // road was drawn nearly a whole lap round, back to the east exit (Leiden's Kooiplein, 22 Dec 2026).
        val m = MapMatcher(TestScene.pack).update(fix(-985.9, 14.1, 315.0, acc = 3.0))!!
        assertTrue(m.way.roundabout)
        near(end(m, RoadAhead.compute(TestScene.pack, m, 315.0, entryHeadingDeg = 90.0)), -999.3, 155.0, 4.0)
        // Past the north arm as well (the ring's north-west side): the west arm, still not round again.
        val w = MapMatcher(TestScene.pack).update(fix(-1014.1, 14.1, 225.0, acc = 3.0))!!
        near(end(w, RoadAhead.compute(TestScene.pack, w, 225.0, entryHeadingDeg = 90.0)), -1155.0, 1.4, 6.0)
    }

    @Test fun theRoundaboutIsDrawnWhole() {
        val r = result(-1100.0, 1.4, 90.0)
        assertEquals(1, r.rings.size)
        assertTrue(r.rings[0].points.size >= 16)       // every vertex of the ring, not just the part driven
        assertTrue(r.rings[0].widthM > 2f)
        // A road that never reaches one: none.
        assertTrue(result(-300.0, 0.0, 90.0).rings.isEmpty())
    }

    @Test fun indicatingLeftTurnsIntoTheSideRoad() {
        // The residential road leaves the curve road to the north (the car's left) at x = -200.
        near(end(-260.0, 0.0, 90.0, hint = -1), -200.0, 90.0, 3.0)
        // Indicating right there: nothing goes off right, so straight on (the end is round the curve, not up the side road).
        near(end(-260.0, 0.0, 90.0, hint = 1), -110.0, 0.0, 1.5)
        // Without the indicator: straight on.
        near(end(-260.0, 0.0, 90.0), -110.0, 0.0, 1.5)
    }

    @Test fun theIndicatorOnlyCountsForTheNextSeventyMetres() {
        // The side road is 100 m ahead: too far for the indicator to mean it.
        val p = end(-300.0, 0.0, 90.0, hint = -1)
        assertFalse(Math.abs(p.first + 200.0) < 3.0 && p.second > 20.0)
    }

    @Test fun aTurnAlreadyStartingIsTakenAtTheJunctionJustAhead() {
        // The car's heading already 15 deg off the road that way: it is leaving it (the road here runs east, 90).
        fun turning(x: Double, t: Int, carHeading: Double = 90.0 + 15.0 * t): Pair<Double, Double> {
            val m = MapMatcher(TestScene.pack).update(fix(x, 0.0, 90.0))!!
            val r = RoadAhead.compute(TestScene.pack, m, carHeading, turning = t)
            // The route's end, east/north (the picture is turned to the car's heading, now off the road's).
            val p = r.centre.last()
            val th = Math.toRadians(r.headingDeg); val sn = Math.sin(th); val cs = Math.cos(th)
            val px = (p.x - r.carOffsetM).toDouble(); val py = p.y.toDouble()
            return (x + (-cs * px - sn * py)) to (sn * px - cs * py)
        }
        // 15 m before the side road, the car already turning left: up it.
        assertTrue(turning(-215.0, -1).second > 60.0)
        // 60 m before: a bend in the road, not this junction.
        assertTrue(Math.abs(turning(-260.0, -1).second) < 2.0)
        // Turning right: nothing goes off right there.
        assertTrue(Math.abs(turning(-215.0, 1).second) < 2.0)
        // Turning just as much but still along the road (its own bend, the car's heading on it): not up the side road.
        assertTrue(Math.abs(turning(-215.0, -1, carHeading = 90.0).second) < 2.0)
    }
}
