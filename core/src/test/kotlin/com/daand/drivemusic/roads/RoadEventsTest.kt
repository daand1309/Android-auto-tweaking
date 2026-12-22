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

    /** A quarter of a circle or less, [everyM] between the map's points. */
    private fun curve(radius: Double, everyM: Double): Pair<List<Double>, List<Double>> {
        val a = (0..(240 / everyM).toInt()).map { it * everyM / radius }
        return a.map { radius * (1 - Math.cos(it)) } to a.map { radius * Math.sin(it) }
    }

    @Test fun aWideCurveDrawnWithFewPointsIsNoSharpBend() {
        // 22 Dec 2026: "Lift off, bend in 90 m" where the owner drove on at 79. The map draws a wide curve with a point
        // every 40-50 m; each small corner was taken for a whole bend (250 m radius, fine at 80, read as 60-65).
        val (xs, ys) = curve(250.0, 45.0)
        assertEquals(emptyList<Int>(), RoadEvents.find(xs, ys, listOf(0.0 to 80), null).slow.map { it.kmh })
        // A real bend drawn the same way still counts.
        val (bx, by) = curve(100.0, 28.0)
        val b = RoadEvents.find(bx, by, listOf(0.0 to 80), null).slow
        assertTrue("a bend of 100 m radius, got ${b.map { it.kmh }}", b.isNotEmpty() && b.all { it.kind == RoadEvents.BEND && it.kmh in 45..60 })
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
