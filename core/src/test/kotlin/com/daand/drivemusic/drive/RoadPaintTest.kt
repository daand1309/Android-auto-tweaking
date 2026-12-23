package com.daand.drivemusic.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadPaintTest {
    private fun road(cls: Int, limit: Int, width: Float = 7f, lanes: Int = 2, oneway: Boolean = false, link: Boolean = false, ring: Boolean = false) =
        RoadPaint.of(cls, link, ring, oneway, lanes, if (oneway) lanes else maxOf(1, lanes / 2), width, limit)

    @Test fun aMotorwayHasAHardShoulderBesideItsLanes() {
        val p = road(0, 100, 7.2f, oneway = true)
        assertEquals("as measured: 11.5 m of tarmac, most of the rest on the right", 11.5f, p.left - p.right, 0.05f)
        assertTrue(-p.right > p.left + 2f); assertFalse(p.kerb)
        assertEquals("the edge lines lie beside the lanes", listOf(3.6f, -3.6f), listOf(p.edge!!.left, p.edge.right)); assertEquals(0f, p.edge.dash, 0f)
        assertEquals("one line, between the lanes, long gaps", listOf(Triple(0f, 3f, 9f)), p.lines.map { Triple(it.at, it.dash, it.gap) })
        assertEquals("a slip road of 7.1 m is one lane and a shoulder", 3.6f, road(0, 80, 7.1f, 1, oneway = true, link = true).let { it.edge!!.left - it.edge.right }, 0.01f)
    }

    @Test fun countryRoadsShowTheirLimit() {
        val hundred = road(1, 100, 7.5f)
        assertEquals(listOf(true, false, false), hundred.lines.map { it.green }); assertEquals(0f, hundred.edge!!.dash, 0f)
        val eighty = road(3, 80)
        assertEquals("two unbroken lines in the middle", listOf(0.15f, -0.15f), eighty.lines.map { it.at }); assertTrue(eighty.lines.none { it.dash > 0 })
        assertTrue("broken edge lines", eighty.edge!!.dash > 0); assertFalse(eighty.kerb)
        val sixty = road(5, 60, 5f)
        assertTrue("60: edge lines, no middle line", sixty.lines.isEmpty() && sixty.edge!!.dash > 0)
        val lane = road(5, 60, 3.2f)
        assertNull("a narrow lane has no lines at all", lane.edge); assertTrue(lane.lines.isEmpty())
        assertTrue("an 80 road too narrow for a middle line", road(4, 80, 5f).lines.isEmpty())
    }

    @Test fun inTownOnlyThroughRoadsHaveAMiddleLine() {
        assertEquals(1, road(3, 50).lines.size); assertTrue(road(3, 50).kerb)
        assertTrue("30 km/h", road(4, 30).lines.isEmpty()); assertTrue("a residential street", road(6, 50, 5.5f).lines.isEmpty())
        val four = road(2, 50, 13f, 4)
        assertEquals("four lanes: the middle one unbroken", listOf(3f, 0f, 3f), four.lines.map { it.dash }); assertEquals(0f, four.lines[1].at, 1e-4f)
    }

    /** What the owner saw (23 Dec 2026): the halves of a road before a roundabout drawn as roads of two lanes. */
    @Test fun halfARoadHasNoMiddleLine() {
        for (limit in listOf(0, 30, 50, 60, 80)) assertTrue("$limit", road(4, limit, 4.7f, 1, oneway = true).lines.isEmpty())
        assertTrue("nor has the ring", road(4, 50, 6f, 1, oneway = true, ring = true).lines.isEmpty())
    }
}
