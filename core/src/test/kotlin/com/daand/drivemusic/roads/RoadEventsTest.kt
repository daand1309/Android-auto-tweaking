package com.daand.drivemusic.roads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is coming on the road ahead: slower limits, bends and turns from the road's shape, a roundabout. */
class RoadEventsTest {
    private fun straight(m: Double) = listOf(0.0, 0.0) to listOf(0.0, m)

    @Test fun aLowerLimitAheadAndAHigherOne() {
        val (xs, ys) = straight(250.0)
        val c = RoadEvents.find(xs, ys, listOf(0.0 to 80, 120.0 to 0, 140.0 to 50, 230.0 to 80), null)
        assertEquals(1, c.slow.size)
        assertEquals(140f, c.slow[0].aheadM); assertEquals(50, c.slow[0].kmh); assertEquals(RoadEvents.LIMIT, c.slow[0].kind)
        assertEquals(230f, c.faster!!.aheadM); assertEquals(80, c.faster!!.kmh)
    }

    @Test fun aStraightRoadHasNoBends() {
        val (xs, ys) = straight(250.0)
        assertTrue(RoadEvents.find(xs, ys, listOf(0.0 to 80), null).slow.isEmpty())
    }

    @Test fun aRightTurnAtAJunction() {
        // North 100 m, then east: a 90 degree corner.
        val c = RoadEvents.find(listOf(0.0, 0.0, 120.0), listOf(0.0, 100.0, 100.0), listOf(0.0 to 50), null)
        assertEquals(1, c.slow.size)
        val t = c.slow[0]
        assertEquals(RoadEvents.TURN, t.kind)
        assertTrue("near the corner, got ${t.aheadM}", t.aheadM in 85f..100f)
        assertTrue("a slow turn, got ${t.kmh}", t.kmh in 10..30)
    }

    @Test fun aGentleBendIsNotWorthAWordOnASlowRoad() {
        // 20 degrees over 100 m on a 50 road.
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
        for (i in 0..50) { val a = Math.toRadians(20.0 * i / 50); xs += 286.0 * (1 - Math.cos(a)); ys += 286.0 * Math.sin(a) }
        assertTrue(RoadEvents.find(xs, ys, listOf(0.0 to 50), null).slow.isEmpty())
    }

    @Test fun aRoundaboutAndMovingOn() {
        val (xs, ys) = straight(250.0)
        val c = RoadEvents.find(xs, ys, listOf(0.0 to 50), 180.0, listOf(60.0))
        assertEquals(listOf(RoadEvents.LIGHTS, RoadEvents.ROUNDABOUT), c.slow.map { it.kind })
        val later = c.movedOn(100f)
        assertEquals(1, later.slow.size)                 // the lights are behind now
        assertEquals(80f, later.slow[0].aheadM)
        assertNull(later.faster)
    }

    @Test fun theRoundaboutsOwnCurvesAreTheRoundaboutNotATurn() {
        // North 100 m onto a roundabout, then round to the right (east): only "roundabout", no "turn" just before it.
        val c = RoadEvents.find(listOf(0.0, 0.0, 120.0), listOf(0.0, 100.0, 100.0), listOf(0.0 to 50), 100.0)
        assertEquals(listOf(RoadEvents.ROUNDABOUT), c.slow.map { it.kind })
        // The same corner without a roundabout is still a turn.
        assertEquals(listOf(RoadEvents.TURN), RoadEvents.find(listOf(0.0, 0.0, 120.0), listOf(0.0, 100.0, 100.0), listOf(0.0 to 50), null).slow.map { it.kind })
    }
}
