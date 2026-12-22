package com.daand.drivemusic.roads

import com.daand.drivemusic.roads.TestScene.fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapMatcherTest {
    private fun matcher() = MapMatcher(TestScene.pack)

    @Test fun picksTheNorthboundCarriagewayByHeading() {
        // x = 994 is exactly between the carriageways (6 m from each).
        val north = matcher().update(fix(994.0, 0.0, bearing = 0.0))!!
        assertEquals(RoadWay.ONEWAY_FORWARD, north.way.oneway)
        assertEquals(1000.0, TestScene.xy(north.way).first().first, 0.2)
        assertTrue(north.forward)
        assertEquals(0.0, north.bearingDeg, 1.0)
        assertEquals(6.0, north.distanceM, 0.3)
    }

    @Test fun picksTheSouthboundCarriagewayByHeading() {
        val south = matcher().update(fix(994.0, 0.0, bearing = 180.0))!!
        assertEquals(988.0, TestScene.xy(south.way).first().first, 0.2)
        assertTrue(south.forward)                 // the way is drawn southwards
        assertEquals(180.0, south.bearingDeg, 1.0)
    }

    @Test fun staysOnItsCarriagewayWhenGpsIsClosestToTheOtherOne() {
        // The car is on the northbound side; GPS puts it at x = 992.5, closer to the southbound way (4.5 m vs 7.5 m).
        val m = matcher()
        assertEquals(1000.0, TestScene.xy(m.update(fix(1000.0, -50.0, 0.0))!!.way).first().first, 0.2)
        val noisy = m.update(fix(992.5, -40.0, 0.0))!!
        assertEquals(1000.0, TestScene.xy(noisy.way).first().first, 0.2)   // heading rules out the one-way the other way
    }

    @Test fun noHeadingFallsBackToDistanceAndOnewayDirection() {
        val m = matcher().update(fix(1001.0, 0.0, bearing = null, speed = 0.0))!!
        assertEquals(1000.0, TestScene.xy(m.way).first().first, 0.2)
        assertTrue(m.forward)   // one-way: direction is known without a heading
        assertTrue(m.directionKnown)
    }

    @Test fun twoWayRoadDirectionComesFromTheHeading() {
        val east = matcher().update(fix(-300.0, 1.0, 90.0))!!
        val west = matcher().update(fix(-300.0, 1.0, 270.0))!!
        assertEquals(east.way.id, west.way.id)
        assertTrue(east.forward); assertFalse(west.forward)
        assertEquals(90.0, east.bearingDeg, 1.0)
        assertEquals(270.0, west.bearingDeg, 1.0)
        assertTrue(east.directionKnown && west.directionKnown)
        // Projected onto the centreline, 1 m south of the fix.
        assertEquals(TestScene.lat(0.0), east.lat, 2e-6)
        // No heading: a guess, and it says so.
        assertFalse(matcher().update(fix(-300.0, 1.0, null, speed = 0.0))!!.directionKnown)
    }

    @Test fun headingKeepsTheCrossingRoadAtBay() {
        // Car on the main road at the T-junction, GPS 4 m north: the side road is nearer (0 m) but crosses at 90 degrees.
        val m = matcher().update(fix(-200.0, 4.0, 90.0))!!
        assertEquals(RoadWay.CLASS_SECONDARY, m.way.cls)
    }

    @Test fun hysteresisDoesNotFlickerAtTheJunction() {
        val m = matcher()
        assertEquals(RoadWay.CLASS_SECONDARY, m.update(fix(-230.0, 0.0, 90.0))!!.way.cls)
        // Passing the T with the bearing missing (a bad GPS moment) and a position that wanders right over the
        // side road: without hysteresis the nearer side road would win several times.
        val track = listOf(-215.0 to 3.0, -208.0 to 2.5, -203.0 to 2.0, -200.0 to 2.5, -197.0 to 3.0, -192.0 to 2.0, -185.0 to 3.0)
        for ((x, y) in track) {
            val r = m.update(fix(x, y, bearing = null, speed = 0.5))!!
            assertEquals("at x=$x", RoadWay.CLASS_SECONDARY, r.way.cls)
        }
    }

    @Test fun turningIntoTheSideRoadSwitchesOnce() {
        val m = matcher()
        var switches = 0
        var prev = m.update(fix(-230.0, 0.0, 90.0))!!.way.id
        // Drive east to the T, then north up the side road (heading follows).
        val track = listOf(Triple(-210.0, 0.0, 90.0), Triple(-203.0, 1.0, 60.0), Triple(-200.0, 8.0, 5.0),
            Triple(-200.0, 20.0, 0.0), Triple(-200.0, 40.0, 0.0), Triple(-200.0, 70.0, 0.0))
        for ((x, y, h) in track) {
            val id = m.update(fix(x, y, h))!!.way.id
            if (id != prev) switches++
            prev = id
        }
        assertEquals(1, switches)
        assertEquals(RoadWay.CLASS_RESIDENTIAL, m.last!!.way.cls)
    }

    @Test fun parallelServiceRoadDoesNotStealTheMatch() {
        // Main road at y = 0, a service road at y = 15. A car on the main road with GPS wandering 6-9 m north.
        val m = matcher()
        assertEquals(RoadWay.CLASS_SECONDARY, m.update(fix(-300.0, 0.0, 90.0))!!.way.cls)
        for (i in 0 until 30) {
            val y = 6.0 + (i % 4)             // 6, 7, 8, 9, 6, ...
            val r = m.update(fix(-300.0 + i * 3, y, 90.0, acc = 8.0))!!
            assertEquals("fix $i", RoadWay.CLASS_SECONDARY, r.way.cls)
        }
    }

    @Test fun aServiceRoadLosesAtEqualDistanceWithoutHistory() {
        // Exactly between the main road (y=0) and the service road (y=15).
        val r = matcher().update(fix(-300.0, 7.5, 90.0))!!
        assertEquals(RoadWay.CLASS_SECONDARY, r.way.cls)
    }

    @Test fun nothingNearbyGivesNull() {
        val m = matcher()
        assertNotNull(m.update(fix(-300.0, 0.0, 90.0)))
        assertNull(m.update(fix(2000.0, 2000.0, 90.0)))
        assertNull(m.last)
    }

    @Test fun poorAccuracyWidensTheSearch() {
        // 28 m from the main road: out of reach with 5 m accuracy, in reach with 20 m.
        assertNull(matcher().update(fix(-300.0, -28.0, 90.0, acc = 5.0)))
        assertNotNull(matcher().update(fix(-300.0, -28.0, 90.0, acc = 20.0)))
    }

    @Test fun followsTheRoundaboutDirection() {
        // The ring is one-way counter-clockwise; at its east side that is northwards.
        val r = matcher().update(fix(-980.0, 0.0, 0.0, acc = 3.0))
        assertNotNull(r)
        assertTrue(r!!.way.roundabout)       // not the arm that also starts at this vertex
        assertTrue(r.forward)
        // Going the wrong way round (heading south at the east side) is not forbidden outright - GPS can be wrong -
        // but the arm leaving east is then the better answer.
        assertFalse(matcher().update(fix(-980.0, 0.0, 180.0, acc = 3.0))!!.way.roundabout)
    }

    /** A small map of its own: ways as x (east) / y (north) metres in the test scene's frame. */
    private fun way(id: Int, vararg xy: Pair<Double, Double>, ring: Boolean = false) = RoadWay(id, RoadWay.CLASS_SECONDARY, false, ring,
        false, false, if (ring) RoadWay.ONEWAY_FORWARD else RoadWay.ONEWAY_NO, 0, 0, 0, 50,
        IntArray(xy.size) { Math.round(TestScene.lat(xy[it].second) * 1e6).toInt() }, IntArray(xy.size) { Math.round(TestScene.lon(xy[it].first) * 1e6).toInt() })
    private fun matcher(vararg ways: RoadWay) = MapMatcher(object : RoadSource {
        override fun waysNear(latDeg: Double, lonDeg: Double, radiusM: Double) = ways.toList()
    })

    @Test fun aRoadThatEndsIsLeftForTheOneItRunsInto() {
        // One street in two pieces (the map cuts a road where its lanes change). Past the cut the car stayed on the old
        // piece for up to 13 m, held at its end while it drove on: the whole drawn world hung back, then caught up.
        val m = matcher(way(1, -200.0 to 0.0, 0.0 to 0.0), way(2, 0.0 to 0.0, 200.0 to 0.0))
        assertEquals(1, m.update(fix(-9.0, 0.0, 90.0))!!.way.id)
        val on = m.update(fix(5.0, 1.0, 90.0))!!
        assertEquals(2, on.way.id)
        assertEquals(TestScene.lon(5.0), on.lon, 2e-6)
        // The same the other way along (the way is drawn against the car's direction).
        val back = matcher(way(1, -200.0 to 0.0, 0.0 to 0.0), way(2, 0.0 to 0.0, 200.0 to 0.0))
        assertEquals(2, back.update(fix(9.0, 0.0, 270.0))!!.way.id)
        assertEquals(1, back.update(fix(-5.0, 1.0, 270.0))!!.way.id)
    }

    @Test fun aRoundaboutIsLeftAtItsExit() {
        // Leiden's Kooiplein (22 Dec 2026): a ring runs every way somewhere, so a second out on the exit road a piece of
        // it still pointed the car's way and held the match - and the road ahead was drawn round the ring once more.
        val ring = Array(17) { val a = Math.toRadians(it * -22.5); 10 * Math.sin(a) to 10 * Math.cos(a) }
        val m = matcher(way(1, *ring, ring = true), way(2, ring[2], -14.0 to 3.0, -22.0 to 1.0, -200.0 to 0.0))
        assertTrue(m.update(fix(-3.8, 9.2, 250.0))!!.way.roundabout)
        assertEquals(2, m.update(fix(-14.5, 2.9, 250.0))!!.way.id)
    }
}
