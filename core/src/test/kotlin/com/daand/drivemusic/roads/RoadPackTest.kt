package com.daand.drivemusic.roads

import com.daand.drivemusic.roads.TestScene.near
import com.daand.drivemusic.roads.TestScene.xy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class RoadPackTest {
    @Test fun headerSaysWhatTheBuilderWrote() {
        val p = TestScene.pack
        assertEquals(3, p.version)
        assertEquals(20261203, p.buildDate)
        assertEquals(11, p.wayCount)   // 10 roads + the car park aisle
        assertEquals(10000, p.tileLat)
        assertEquals(15000, p.tileLon)
        assertTrue(p.tileCount >= 4)
        assertTrue(p.covers(TestScene.lat(0.0), TestScene.lon(0.0)))
        assertFalse(p.covers(48.0, 2.0))
    }

    @Test fun laneMarkingsComeBackFromVersionTwo() {
        val m = near(-300.0, 0.0, 10.0).single().marks
        assertEquals(listOf(LaneMarks.TURN_LEFT or LaneMarks.TURN_THROUGH), m.turnForward!!.map { it.toInt() })
        assertEquals(listOf(LaneMarks.TURN_THROUGH or LaneMarks.TURN_RIGHT), m.turnBackward!!.map { it.toInt() })
        assertEquals(LaneMarks.CYCLE_LANE, m.cycleRight); assertEquals(LaneMarks.CYCLE_LANE, m.cycleLeft)
        assertTrue(m.busRight); assertFalse(m.busLeft); assertFalse(m.shoulderRight)
        val motorway = near(1000.0, 0.0, 3.0).first { it.cls == RoadWay.CLASS_MOTORWAY }
        assertTrue(motorway.marks.shoulderRight)
        assertEquals(listOf(LaneMarks.TURN_THROUGH, LaneMarks.TURN_THROUGH or LaneMarks.TURN_RIGHT), motorway.marks.turnForward!!.map { it.toInt() })
        // A road without any: the shared empty value.
        assertTrue(near(-200.0, 75.0, 3.0).single().marks.isEmpty)
    }

    @Test fun streetNamesComeBackFromVersionThree() {
        assertEquals("Curve", near(-300.0, 0.0, 10.0).single().name)
        // No name: the road number.
        assertEquals("A99", near(1000.0, 0.0, 3.0).first { it.cls == RoadWay.CLASS_MOTORWAY }.name)
        // Neither: none.
        assertEquals(null, near(-200.0, 75.0, 3.0).single().name)
    }

    @Test fun aVersionTwoPackStillReads() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("roads-test-v2.bin")!!.readBytes()
        val p = RoadPack.fromBytes(bytes)!!
        assertEquals(2, p.version)
        val curve = p.waysNear(TestScene.lat(0.0), TestScene.lon(-300.0), 10.0)
        assertTrue(curve.isNotEmpty())
        assertTrue(curve.all { it.name == null })
        assertFalse(curve.first().marks.isEmpty)
    }

    @Test fun aVersionOnePackStillReads() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("roads-test-v1.bin")!!.readBytes()
        val p = RoadPack.fromBytes(bytes)!!
        assertEquals(1, p.version)
        val lat = TestScene.lat(0.0); val lon = TestScene.lon(-300.0)
        val ways = p.waysNear(lat, lon, 10.0)
        assertEquals(1, ways.size)
        assertTrue(ways.single().marks.isEmpty)
        assertEquals(2, ways.single().lanes)
    }

    @Test fun curveRoundTripsCoordinatesAndAttributes() {
        val curve = near(-300.0, 0.0, 10.0).single()
        assertEquals(RoadWay.CLASS_SECONDARY, curve.cls)
        assertEquals(2, curve.lanes)
        assertEquals(50, curve.maxSpeedKmh)
        assertEquals(RoadWay.ONEWAY_NO, curve.oneway)
        val pts = xy(curve)
        // Ends are exact (to the 1e-6 degree grid, ~0.11 m).
        assertEquals(-400.0, pts.first().first, 0.2); assertEquals(0.0, pts.first().second, 0.2)
        assertEquals(150.0, pts.last().first, 0.2); assertEquals(400.0, pts.last().second, 0.2)
        // The arc: every stored arc vertex lies on the R = 150 m circle around (0, 150), and the 1 m
        // simplification kept enough of them that the chord never strays more than ~1 m from the circle.
        val arc = pts.filter { it.first in 1.0..149.0 && it.second in 1.0..149.0 }
        assertTrue(arc.size in 3..17)
        arc.forEach { assertEquals(150.0, hypot(it.first, it.second - 150.0), 0.3) }
        // ...and the true circle stays within ~1 m of the stored polyline.
        for (deg in 0..90 step 3) {
            val cx = 150.0 * Math.sin(Math.toRadians(deg.toDouble())); val cy = 150.0 - 150.0 * Math.cos(Math.toRadians(deg.toDouble()))
            assertTrue("deg $deg", distToPolyline(cx, cy, pts) < 1.3)
        }
        // Simplified: far fewer than the 20 + 20 + 18 + 25 source vertices.
        assertTrue("kept ${pts.size}", pts.size < 30)
    }

    @Test fun junctionVertexIsKept() {
        // (-200, 0) is shared with the side road, so Douglas-Peucker must not drop it from the (straight) main road.
        val curve = near(-300.0, 0.0, 10.0).single()
        assertTrue(xy(curve).any { Math.abs(it.first + 200.0) < 0.2 && Math.abs(it.second) < 0.2 })
        val side = near(-200.0, 100.0, 5.0).single()
        assertEquals(RoadWay.CLASS_RESIDENTIAL, side.cls)
        assertEquals(30, side.maxSpeedKmh)
        val s = xy(side)
        assertEquals(-200.0, s.first().first, 0.2); assertEquals(0.0, s.first().second, 0.2)
        assertEquals(150.0, s.last().second, 0.2)
        // Same quantised point -> exact equality is how roads connect.
        val c = xy(curve).first { Math.abs(it.first + 200.0) < 0.2 }
        assertEquals(c.first, s.first().first, 1e-9); assertEquals(c.second, s.first().second, 1e-9)
    }

    @Test fun reverseOnewayAndAttributes() {
        val w = near(300.0, -250.0, 5.0).single()
        assertEquals(RoadWay.ONEWAY_REVERSE, w.oneway)
        assertEquals(1, w.lanes)
        assertEquals(45, w.widthDm)
        assertEquals(30, w.maxSpeedKmh)
        assertFalse(w.allowsForward); assertTrue(w.allowsBackward)
    }

    @Test fun dualCarriagewayIsTwoOnewayWaysEvenAcrossTiles() {
        // The motorway runs from y=-700 to 500, across a latitude tile edge and a longitude tile edge from the curve road.
        val ways = near(994.0, -300.0, 12.0)
        assertEquals(2, ways.size)                      // each way once, although it is stored in several tiles
        assertEquals(2, ways.map { it.id }.toSet().size)
        assertTrue(ways.all { it.cls == RoadWay.CLASS_MOTORWAY && it.oneway == RoadWay.ONEWAY_FORWARD && it.lanes == 2 })
        val north = ways.first { xy(it).first().second < 0 }
        val south = ways.first { xy(it).first().second > 0 }
        assertEquals(1000.0, xy(north).first().first, 0.2)
        assertEquals(988.0, xy(south).first().first, 0.2)
        assertEquals(500.0, xy(north).last().second, 0.2)
        assertEquals(-700.0, xy(south).last().second, 0.2)
        // Same way seen from the far end of the (long) road.
        assertEquals(ways.map { it.id }.toSet(), near(994.0, 400.0, 12.0).map { it.id }.toSet())
    }

    @Test fun roundaboutIsFlaggedAndOneway() {
        val ring = near(-1000.0, -20.0, 3.0).first { it.roundabout }
        assertEquals(RoadWay.ONEWAY_FORWARD, ring.oneway)
        assertEquals(RoadWay.CLASS_RESIDENTIAL, ring.cls)
        val p = xy(ring)
        assertEquals(p.first(), p.last())                       // closed ring
        p.forEach { assertEquals(20.0, hypot(it.first + 1000.0, it.second), 0.2) }
    }

    @Test fun buildersFiltersKeptTheRightRoads() {
        // driveway (510), private road (520), footway (540), area (560-600), construction (580) are not in the pack
        assertTrue(near(510.0, 30.0, 4.0).isEmpty())
        assertTrue(near(520.0, 30.0, 8.0).isEmpty())
        assertTrue(near(540.0, 30.0, 8.0).isEmpty())
        assertTrue(near(580.0, 20.0, 15.0).isEmpty())
        assertTrue(near(580.0, 130.0, 15.0).isEmpty())
        // a car park's aisle is (owner, 9 Dec 2026: car parks drawn, the car still on the map in one)
        assertEquals(RoadWay.CLASS_SERVICE, near(500.0, 30.0, 3.0).single().cls)
        // a plain service road (no service=*) is kept
        val service = near(-200.0, 15.0, 3.0).first { it.cls == RoadWay.CLASS_SERVICE }
        assertEquals(RoadWay.CLASS_SERVICE, service.cls)
    }

    @Test fun waysNearSortsByDistanceAndRespectsRadius() {
        val ways = near(-200.0, 5.0, 40.0)   // curve (5 m), service road (10 m), side road (0 m at x=-200)
        assertEquals(3, ways.size)
        assertEquals(RoadWay.CLASS_RESIDENTIAL, ways[0].cls)   // the side road passes right through x = -200
        assertTrue(near(5000.0, 5000.0, 100.0).isEmpty())
    }

    @Test fun smallCacheGivesTheSameAnswers() {
        val bytes = TestScene::class.java.getResourceAsStream("/roads-test.bin")!!.use { it.readBytes() }
        val tiny = RoadPack.fromBytes(bytes, cacheTiles = 1)!!
        repeat(3) {
            assertEquals(near(994.0, -300.0, 12.0).map { it.id }.toSet(), near(994.0, -300.0, 12.0, tiny).map { it.id }.toSet())
            assertEquals(near(-300.0, 0.0, 10.0).single().id, near(-300.0, 0.0, 10.0, tiny).single().id)
        }
    }

    @Test fun garbageIsRejected() {
        assertNull(RoadPack.fromBytes(ByteArray(10)))
        assertNull(RoadPack.fromBytes(ByteArray(100)))
        val bytes = TestScene::class.java.getResourceAsStream("/roads-test.bin")!!.use { it.readBytes() }
        assertNotNull(RoadPack.fromBytes(bytes))
        bytes[4] = 9   // unsupported version
        assertNull(RoadPack.fromBytes(bytes))
    }

    @Test fun damagedTileGivesNoRoadsInsteadOfACrash() {
        val bytes = TestScene::class.java.getResourceAsStream("/roads-test.bin")!!.use { it.readBytes() }
        val pack = RoadPack.fromBytes(bytes)!!
        val cutAt = RoadPack.HEADER_SIZE + RoadPack.INDEX_ENTRY * pack.tileCount + 3
        val damaged = RoadPack.fromBytes(bytes.copyOf(cutAt))!!   // blobs cut off: offsets point past the end
        assertTrue(near(-300.0, 0.0, 10.0, damaged).isEmpty())
    }

    private fun distToPolyline(x: Double, y: Double, p: List<Pair<Double, Double>>): Double {
        var best = Double.MAX_VALUE
        for (i in 1 until p.size) {
            val dx = p[i].first - p[i - 1].first; val dy = p[i].second - p[i - 1].second
            val s2 = dx * dx + dy * dy
            val t = if (s2 == 0.0) 0.0 else (((x - p[i - 1].first) * dx + (y - p[i - 1].second) * dy) / s2).coerceIn(0.0, 1.0)
            best = minOf(best, hypot(x - (p[i - 1].first + t * dx), y - (p[i - 1].second + t * dy)))
        }
        return best
    }

    @Test fun sidewalkPackReads() {
        // sidewalk-test.bin (the road scene, --sidewalks): two public sidewalks kept, the private one dropped.
        val bytes = javaClass.classLoader!!.getResourceAsStream("sidewalk-test.bin")!!.readBytes()
        assertNull("a road-pack reader doesn't take it", RoadPack.fromBytes(bytes))
        assertNull("nor the cycle-path reader", RoadPack.fromBytes(bytes, magic = RoadPack.CYCLE_MAGIC))
        assertEquals("DMSW", String(bytes, 0, 4, Charsets.ISO_8859_1))
        val walks = RoadPack.fromBytes(bytes, magic = RoadPack.SIDEWALK_MAGIC)!!
        val ways = walks.waysNear(TestScene.LAT0, TestScene.LON0, 2000.0)
        assertEquals(2, ways.size)
        assertTrue(ways.all { it.cls == RoadWay.SIDEWALK })
        // One of the two has its width mapped (2 m), the other not.
        assertEquals(listOf(0, 20), ways.map { it.widthDm }.sorted())
    }

    @Test fun everyPackThisAppReadsCountsAsInstalled() {
        // The store's "is a map on the phone?" check must take every version the reader takes.
        fun res(name: String) = java.io.File(RoadPackTest::class.java.getResource("/$name")!!.toURI())
        for (name in listOf("roads-test-v1.bin", "roads-test-v2.bin", "roads-test.bin"))
            org.junit.Assert.assertNotNull(name, RoadPack.peek(res(name)))
        org.junit.Assert.assertNotNull(RoadPack.peek(res("cycle-test.bin"), RoadPack.CYCLE_MAGIC))
        org.junit.Assert.assertNotNull(RoadPack.peek(res("sidewalk-test.bin"), RoadPack.SIDEWALK_MAGIC))
        org.junit.Assert.assertNull("the cycle reader doesn't take a sidewalk pack", RoadPack.peek(res("sidewalk-test.bin"), RoadPack.CYCLE_MAGIC))
        org.junit.Assert.assertNotNull(SignalPack.peek(res("signals-test.bin")))
        org.junit.Assert.assertNotNull(RoadMarks.peek(res("markings-test.bin")))
        org.junit.Assert.assertNotNull(SignPack.peek(res("signs-test.bin")))
    }
}
