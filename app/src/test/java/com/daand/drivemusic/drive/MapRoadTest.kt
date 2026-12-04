package com.daand.drivemusic.drive

import com.daand.drivemusic.roads.RoadAhead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)   // PointF
class MapRoadTest {
    /** A straight two-way road; its middle 1.75 m to the car's left (the car in the right-hand lane). */
    private fun road(oneway: Boolean = false, lanes: Int = 2, perDir: Int = 1, sides: List<RoadAhead.SideRoad> = emptyList()) =
        RoadAhead.Result((0..20).map { RoadAhead.Pt(1.75f, 50f - it * 10f) }, 5, 3, false, false, false, false, oneway,
            lanes, perDir, 3.5f, lanes * 3.5f, 1.75f, 80, 0.0, sides)

    @Test fun aheadLineRunsThroughTheCarsLane() {
        val line = MapRoad.aheadLine(road(), 0f)
        assertEquals(0f, line.first().x, 1e-3f); assertEquals(0f, line.first().y, 1e-3f)
        assertTrue(line.all { Math.abs(it.x) < 1e-3f && it.y <= 0f })
        assertEquals(-150f, line.last().y, 1e-3f)
    }

    @Test fun mapMovesOnWithTheCar() {
        val line = MapRoad.aheadLine(road(), 12f)
        assertEquals(0f, line.first().y, 1e-3f)
        assertEquals(-138f, line.last().y, 1e-3f)
    }

    @Test fun layoutFollowsTheLanes() {
        assertEquals(RoadLayout.TWO_WAY, MapRoad.layout(road()))
        val motorway = MapRoad.layout(road(oneway = true, lanes = 3, perDir = 3))
        assertEquals(2, motorway.lines.size); assertEquals(8.75f, motorway.leftEdge, 1e-4f)
    }

    @Test fun sideRoadsMoveOnToo() {
        val s = RoadAhead.SideRoad(5, 6f, false, listOf(RoadAhead.Pt(5f, -30f), RoadAhead.Pt(30f, -30f)), 30f)
        val out = MapRoad.sideRoads(road(sides = listOf(s)), 10f)
        assertEquals(1, out.size); assertEquals(-20f, out[0].centre[1], 1e-4f); assertEquals(3f, out[0].halfWidth, 1e-4f)
    }
}
