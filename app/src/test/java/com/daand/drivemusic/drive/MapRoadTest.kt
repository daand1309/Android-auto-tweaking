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
        val line = MapRoad.aheadLine(road(), MapRoad.pose(road(), 0f))
        assertEquals(0f, line.first().x, 1e-3f); assertEquals(0f, line.first().y, 1e-3f)
        assertTrue(line.all { Math.abs(it.x) < 1e-3f && it.y <= 0f })
        assertEquals(-150f, line.last().y, 1e-3f)
    }

    @Test fun mapMovesOnWithTheCar() {
        val line = MapRoad.aheadLine(road(), MapRoad.pose(road(), 12f))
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
        val out = MapRoad.sideRoads(road(sides = listOf(s)), MapRoad.pose(road(), 10f))
        assertEquals(1, out.size); assertEquals(-20f, out[0].centre[1], 1e-4f); assertEquals(3f, out[0].halfWidth, 1e-4f)
    }

    /** A road bending right round a circle of radius [rad] (centre to the car's right), its middle 1.75 m left of the car. */
    private fun bend(rad: Float): RoadAhead.Result {
        val pts = (0..60).map { i ->
            val a = (i - 10) * 3f / rad                       // arc from 30 m behind to 150 m ahead, 3 m apart
            val r = rad + 1.75f
            RoadAhead.Pt(-rad + r * kotlin.math.cos(a), -r * kotlin.math.sin(a))
        }
        return RoadAhead.Result(pts, 10, 3, false, false, false, false, false, 2, 1, 3.5f, 7f, 1.75f, 50, 0.0, emptyList())
    }

    @Test fun inABendTheMapIsDrivenRoundNotSlidThrough() {
        // 50 m round a 100 m right-hand bend: the car has turned 0.5 rad right and is ~48 m on, ~12 m to the right.
        val p = MapRoad.pose(bend(100f), 50f)
        assertEquals(0.5f, p.turn, 0.03f)
        assertEquals(-12.2f, p.ox, 0.6f); assertEquals(-47.9f, p.oy, 0.6f)
        // The lane ahead now starts at the car, straight ahead of it.
        val line = MapRoad.aheadLine(bend(100f), p)
        assertEquals(0f, line.first().x, 0.15f); assertEquals(0f, line.first().y, 1e-3f)
        assertEquals(0f, line[2].x, 0.4f)
        // Sliding straight back (the old way) would have put the lane ~12 m off to the side.
        assertTrue(Math.abs(MapRoad.aheadLine(bend(100f), MapRoad.Pose(0f, -50f, 0f))[1].x) > 8f)
    }

    @Test fun roadsAroundGetAnEdgeLineAndLaneLines() {
        fun piece(lanes: Int, perDir: Int, oneway: Boolean) = RoadAhead.Ring(
            (0..10).map { RoadAhead.Pt(30f, 20f - it * 10f) }, lanes * 3.5f, lanes, perDir, oneway)
        fun res(vararg p: RoadAhead.Ring) = road().let { b ->
            RoadAhead.Result(b.centre, 5, 3, false, false, false, false, false, 2, 1, 3.5f, 7f, 1.75f, 80, 0.0, emptyList(), network = p.toList())
        }
        val r = res(piece(2, 1, false), piece(4, 2, false), piece(3, 3, true), piece(1, 1, false))
        val art = MapRoad.networkArt(r)
        assertTrue(art === MapRoad.networkArt(r))                         // made once per picture
        assertEquals(4, art.surface.size); assertEquals(4, art.edges.size)
        // Outlines: the edge ribbon is wider than the surface by the edge line each side (x: the road runs along y).
        for (k in art.surface.indices) {
            val s = art.surface[k]; val e = art.edges[k]
            assertEquals(s.size, e.size)
            fun width(a: FloatArray): Float { var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE; for (i in 0 until a.size / 2) { lo = minOf(lo, a[2 * i]); hi = maxOf(hi, a[2 * i]) }; return hi - lo }
            assertEquals(2 * MapRoad.AROUND_EDGE_M, width(e) - width(s), 1e-3f)
        }
        assertEquals(art.edges, MapRoad.networkEdges(r))
        // Lane lines: the 4-lane two-way road has a solid middle line; dashed lines on the 2-lane road (the middle),
        // the 4-lane (one each side of the middle) and the 3-lane one-way road (two); none on the single lane.
        assertEquals(1, art.solid.size)
        assertTrue(art.dashes.isNotEmpty())
        assertTrue(art.dashes.all { it.size >= 4 })
        // The solid middle line is the road's centre (x = 30), two-way.
        assertTrue(art.solid[0].toList().chunked(2).all { Math.abs(it[0] - 30f) < 0.05f })
    }
}
