package com.daand.drivemusic.roads

import com.daand.drivemusic.roads.TestScene.fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class RoadAheadTest {
    private fun ahead(x: Double, y: Double, bearing: Double, carHeading: Double? = null): RoadAhead.Result {
        val m = MapMatcher(TestScene.pack).update(fix(x, y, bearing))!!
        return RoadAhead.compute(TestScene.pack, m, carHeading)
    }

    private fun way(cls: Int, oneway: Int = 0, lanes: Int = 0, widthDm: Int = 0, link: Boolean = false) = RoadWay(
        1, cls, link, false, false, false, oneway, 0, lanes, widthDm, 0, intArrayOf(1, 2), intArrayOf(1, 2))

    private fun length(pts: List<RoadAhead.Pt>) = (1 until pts.size).sumOf { hypot((pts[it].x - pts[it - 1].x).toDouble(), (pts[it].y - pts[it - 1].y).toDouble()) }

    @Test fun straightRoadRunsFromFiftyMetresBehindToOneFiftyAhead() {
        val r = ahead(-300.0, 0.4, 90.0)
        // Secondary, lanes=2, no width: 6 m wide, 3 m lanes, the car 1.5 m right of the centreline.
        assertEquals(RoadWay.CLASS_SECONDARY, r.roadClass)
        assertEquals(1, r.lanesPerDirection); assertEquals(2, r.lanesTotal)
        assertEquals(6.0f, r.widthM, 0.01f); assertEquals(3.0f, r.laneWidthM, 0.01f)
        assertEquals(1.5f, r.carOffsetM, 0.01f)
        assertEquals(50, r.maxSpeedKmh)
        assertFalse(r.oneway)
        assertEquals(50.0f, r.centre.first().y, 0.3f)        // y positive = behind
        assertEquals(-150.0f, r.centre.last().y, 0.3f)       // y negative = ahead
        assertEquals(0.0f, r.centre[r.carIndex].y, 0.01f)
        // The road is a straight line to the car's left (x positive = left), 1.5 m away.
        r.centre.forEach { assertEquals(1.5f, it.x, 0.1f) }
        assertTrue((1 until r.centre.size).all { r.centre[it].y < r.centre[it - 1].y })
        assertEquals(200.0, length(r.centre), 0.5)
        assertEquals(90.0, r.headingDeg, 1e-9)
    }

    @Test fun aRoadCurvingLeftHasXIncreasingAhead() {
        // 50 m of straight, then the R = 150 m left curve (towards north).
        val r = ahead(-50.0, 0.0, 90.0)
        val front = r.centre.drop(r.carIndex)
        assertTrue((1 until front.size).all { front[it].x >= front[it - 1].x - 0.05f })   // never swings right
        assertTrue(front.last().x > front[0].x + 25f)                                   // and ends well to the left
        // 100 m round the arc is 38.2 degrees: 150 (1 - cos) = 31.5 m sideways, 150 sin = 92.8 m on.
        assertEquals(1.5 + 31.5, front.last().x.toDouble(), 2.0)
        assertEquals(-(50.0 + 92.8), front.last().y.toDouble(), 2.5)
        assertEquals(150.0, length(front), 0.6)
    }

    @Test fun drivingTheCurveTheOtherWayMakesItCurveRight() {
        // Coming back down north -> west on the same road: the same bend now goes to the car's right (x decreasing).
        val r = ahead(150.0, 100.0, 180.0)   // heading south on the straight part, then the arc turns west
        val front = r.centre.drop(r.carIndex)
        assertTrue(front.last().x < front[0].x - 15f)
        assertTrue((1 until front.size).all { front[it].x <= front[it - 1].x + 0.05f })
    }

    @Test fun oneWayCarriagewayKeepsTheCarInTheRightLane() {
        val r = ahead(1000.0, 0.0, 0.0)
        assertTrue(r.oneway)
        assertEquals(RoadWay.CLASS_MOTORWAY, r.roadClass)
        assertEquals(2, r.lanesPerDirection); assertEquals(2, r.lanesTotal)
        assertEquals(7.0f, r.widthM, 0.01f); assertEquals(3.5f, r.laneWidthM, 0.01f)
        assertEquals(1.75f, r.carOffsetM, 0.01f)      // right lane of a 2-lane carriageway: 1.75 m right of its middle
        r.centre.forEach { assertEquals(1.75f, it.x, 0.1f) }
        assertEquals(100, r.maxSpeedKmh)
    }

    @Test fun theFrameFollowsTheCarsHeadingNotJustTheRoad() {
        // The car points 3 degrees to the right of the road (north): the road drifts to the car's left with distance.
        val straight = ahead(1000.0, 0.0, 0.0)
        val turned = ahead(1000.0, 0.0, 0.0, carHeading = 3.0)
        assertEquals(3.0, turned.headingDeg, 1e-9)
        val dx = turned.centre.last().x - straight.centre.last().x
        assertEquals(150.0 * Math.sin(Math.toRadians(3.0)), dx.toDouble(), 0.3)
        assertTrue(dx > 0)
        // A heading far off the road (a U-turn, a bad bearing) is ignored in favour of the road's.
        assertEquals(0.0, ahead(1000.0, 0.0, 0.0, carHeading = 120.0).headingDeg, 1e-9)
    }

    @Test fun sideRoadAtTheTJunctionIsReturnedWithItsShape() {
        val r = ahead(-250.0, 0.0, 90.0)             // the junction is 50 m ahead; the side road goes north = left
        assertEquals(1, r.sideRoads.size)
        val s = r.sideRoads.single()
        assertEquals(RoadWay.CLASS_RESIDENTIAL, s.roadClass)
        assertEquals(50.0f, s.aheadM, 0.5f)
        assertEquals(5.5f, s.widthM, 0.01f)
        assertEquals(1.5f, s.points.first().x, 0.2f); assertEquals(-50.0f, s.points.first().y, 0.3f)
        assertEquals(31.5f, s.points.last().x, 0.3f); assertEquals(-50.0f, s.points.last().y, 0.3f)   // 30 m long, to the left
        assertEquals(30.0, length(s.points), 0.1)
    }

    @Test fun sideRoadOnTheOtherSideWhenDrivingTheOtherWay() {
        val r = ahead(-150.0, 0.0, 270.0)            // heading west: north is now on the right
        val s = r.sideRoads.single()
        assertEquals(-28.5f, s.points.last().x, 0.4f)
        assertEquals(-50.0f, s.points.last().y, 0.4f)
    }

    @Test fun noSideRoadsBeyondSixtyMetres() {
        assertTrue(ahead(-300.0, 0.0, 90.0).sideRoads.isEmpty())   // the junction is 100 m ahead
        assertTrue(ahead(-150.0, 0.0, 90.0).sideRoads.isEmpty())   // already passed
    }

    @Test fun continuesOntoTheConnectedWayAndStopsAtADeadEnd() {
        // West arm of the roundabout, driving east towards it: 100 m of arm, then the ring (a different way).
        val r = ahead(-1120.0, 1.4, 90.0)
        assertEquals(150.0, length(r.centre.drop(r.carIndex)), 0.6)
        val tail = r.centre.last()
        assertTrue("the path turned onto the ring (${tail.x}, ${tail.y})", tail.y > -148f && Math.abs(tail.x) > 5f)
        // Dead end: the curve road stops at (150, 400); 20 m before it nothing continues.
        val end = ahead(150.0, 380.0, 0.0)
        assertEquals(-20.0f, end.centre.last().y, 0.4f)
    }

    @Test fun reverseOnewayIsDrivenAgainstItsDrawingDirection() {
        val m = MapMatcher(TestScene.pack).update(fix(300.0, -250.0, 180.0))!!
        assertFalse(m.forward)
        val r = RoadAhead.compute(TestScene.pack, m)
        assertEquals(-50.0f, r.centre.last().y, 0.4f)     // 50 m to the end of the road, heading south
        assertEquals(50.0f, r.centre.first().y, 0.4f)     // and 50 m of road behind it
        assertTrue(r.oneway)
        assertEquals(4.5f, r.widthM, 0.01f)
        assertEquals(0.0f, r.carOffsetM, 0.01f)           // one lane: the car is on the middle
    }

    @Test fun drivingTheTwoWayRoadBackwardsStillPutsTheCentrelineOnTheLeft() {
        val r = ahead(-100.0, 0.0, 270.0)
        r.centre.forEach { assertEquals(1.5f, it.x, 0.1f) }
        assertEquals(-150.0f, r.centre.last().y, 0.3f)
    }

    @Test fun defaultsWhenTheMapHasNoLanesOrWidth() {
        val res = RoadAhead.profile(way(RoadWay.CLASS_RESIDENTIAL))
        assertEquals(5.5, res.widthM, 1e-9); assertEquals(2, res.lanesTotal); assertEquals(1, res.lanesPerDirection)
        assertEquals(2.75, res.laneWidthM, 1e-9); assertEquals(1.375, res.carOffsetM, 1e-9)

        val mw = RoadAhead.profile(way(RoadWay.CLASS_MOTORWAY, oneway = RoadWay.ONEWAY_FORWARD))
        assertEquals(2, mw.lanesTotal); assertEquals(7.0, mw.widthM, 1e-9); assertEquals(1.75, mw.carOffsetM, 1e-9)

        val primary = RoadAhead.profile(way(RoadWay.CLASS_PRIMARY))
        assertEquals(6.5, primary.widthM, 1e-9); assertEquals(3.25, primary.laneWidthM, 1e-9)

        // lanes and width from the map win; three lanes both ways -> one lane each way is not assumed
        val three = RoadAhead.profile(way(RoadWay.CLASS_SECONDARY, lanes = 3, widthDm = 105))
        assertEquals(10.5, three.widthM, 1e-9); assertEquals(3, three.lanesTotal); assertEquals(1, three.lanesPerDirection)

        val link = RoadAhead.profile(way(RoadWay.CLASS_MOTORWAY, oneway = RoadWay.ONEWAY_FORWARD, link = true))
        assertEquals(1, link.lanesTotal); assertEquals(4.0, link.widthM, 1e-9); assertEquals(0.0, link.carOffsetM, 1e-9)
    }

    @Test fun standingOnAWaysEndPointTheRoadStillGoesOn() {
        // On the ring's east arm, exactly at its end on the ring (-980, 0), heading west onto the roundabout: the walk
        // had walked nothing yet, so it had no direction and gave up - no road ahead for a whole second.
        val r = ahead(-980.0, 0.0, 270.0, 270.0)
        assertTrue("road ahead: ${r.centre.size - r.carIndex} points", length(r.centre.drop(r.carIndex)) > 30.0)
    }

    @Test fun theGyrosHeadingCountsStandingStill() {
        // Standing on CURVE (drawn eastwards) facing west: a GPS bearing means nothing at 0 km/h, the gyro's does.
        val trusted = MapMatcher(TestScene.pack).update(MapMatcher.Fix(TestScene.lat(0.0), TestScene.lon(-300.0), 270.0, 0.0, 5.0, headingTrusted = true))!!
        assertFalse("drawn the right way round", trusted.forward)
        val gps = MapMatcher(TestScene.pack).update(MapMatcher.Fix(TestScene.lat(0.0), TestScene.lon(-300.0), 270.0, 0.0, 5.0))!!
        assertFalse("a GPS bearing at 0 km/h is still not trusted", gps.directionKnown)
    }

    @Test fun everyRoadWithin300mIsThereNotOnlyTheRoute() {
        // Driving east on CURVE 100 m before the T junction: the side road north and the parallel service road are
        // drawn whole (as far as 300 m), the motorway 1.3 km away is not.
        val r = ahead(-300.0, 0.0, 90.0)
        assertTrue(r.network.isNotEmpty())
        val pts = r.network.flatMap { it.points }
        // The side road runs north from (-200, 0): 100 m ahead of the car and up to 150 m to its left (x = left).
        assertTrue("side road far up", pts.any { it.y in -105f..-95f && it.x > 100f })
        // Nothing beyond the circle by more than one stretch of road.
        assertTrue(pts.all { hypot(it.x.toDouble(), it.y.toDouble()) < RoadAhead.NETWORK_M + 60.0 })
        // The motorway (x = 988 / 1000) is 1.3 km east: not there.
        assertTrue(pts.none { it.y < -1000f })
    }

    @Test fun roadsAroundCarryTheirLanesAndDirection() {
        val r = ahead(-300.0, 0.0, 90.0)
        assertTrue(r.network.isNotEmpty())
        // Every piece has the lanes the route's own rules give its way (profile): the figures are known, never left at 0.
        val expected = TestScene.near(-300.0, 0.0, RoadAhead.NETWORK_M + 60.0).map { RoadAhead.profile(it).let { p -> Triple(p.lanesTotal, p.lanesPerDirection, it.isOneway) } }.toSet()
        for (w in r.network) {
            assertTrue("lanes known", w.lanesTotal >= 1 && w.lanesPerDirection >= 1)
            assertTrue("${w.lanesTotal}/${w.lanesPerDirection}/${w.oneway} is a way's profile", Triple(w.lanesTotal, w.lanesPerDirection, w.oneway) in expected)
        }
        // The route's own road (CURVE: secondary, lanes=2, two-way) is among them with its two lanes.
        assertTrue(r.network.any { it.lanesTotal == 2 && it.lanesPerDirection == 1 && !it.oneway })
    }
}
