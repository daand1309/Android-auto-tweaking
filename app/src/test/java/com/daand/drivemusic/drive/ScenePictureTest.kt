package com.daand.drivemusic.drive

import com.daand.drivemusic.roads.RoadAhead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What Rust reads (rust/render/src/picture.rs): 8 numbers, the last the number of points, then those points. */
@RunWith(RobolectricTestRunner::class)   // MapRoad
class ScenePictureTest {
    private class Stroke(val h: FloatArray, val pts: FloatArray)
    private val SURFACES = 7f
    private fun read(a: FloatArray, surfaces: Boolean = false): List<Stroke> {
        val out = ArrayList<Stroke>(); var i = 0
        while (i < a.size) { val n = a[i + 7].toInt(); out += Stroke(a.copyOfRange(i, i + 8), a.copyOfRange(i + 8, i + 8 + 2 * n)); i += 8 + 2 * n }
        assertEquals("nothing left over", a.size, i)
        return out.filter { it.h[5] != SURFACES || surfaces }
    }

    private fun road(network: List<RoadAhead.Ring>) = RoadAhead.Result((0..20).map { RoadAhead.Pt(1.75f, 50f - it * 10f) }, 5, 3, false, false, false, false, false,
        2, 1, 3.5f, 7f, 1.75f, 80, 0.0, emptyList(), network = network)
    private fun piece(fromY: Float, toY: Float, x: Float, width: Float, oneway: Boolean, limit: Int = 50, level: Int = 0) =
        RoadAhead.Ring(listOf(RoadAhead.Pt(x, fromY), RoadAhead.Pt(x, toY)), width, if (oneway) 1 else 2, 1, oneway, cls = 4, maxSpeedKmh = limit, alongM = 7f, level = level)

    /** Owner, 23 Dec 2026: a road that splits round an island before a roundabout was drawn as two roads of two lanes each. */
    @Test fun whereARoadSplitsEachHalfIsDrawnAsWhatItIs() {
        val s = read(ScenePicture.of(road(listOf(piece(50f, -40f, 1.75f, 7f, false), piece(-40f, -90f, 0f, 4.5f, true), piece(-90f, -40f, 6f, 4.5f, true)))))
        val lines = s.filter { it.h[0].toInt() == Ink.LINE.ordinal }
        assertEquals("one middle line, only on the undivided part", listOf(listOf(50f, -40f)), lines.map { listOf(it.pts[1], it.pts[3]) })
        assertEquals("its dashes counted along its way", 7f, lines[0].h[6], 0f)
        assertTrue("no road of our own over them all", s.filter { it.h[0].toInt() == Ink.ROAD.ordinal }.all { it.h[7] == 2f })
        val half = s.filter { it.h[0].toInt() == Ink.ROAD.ordinal && it.pts[0] == 0f }
        assertTrue(half.isNotEmpty() && half.all { it.h[1] == 2.25f && it.h[2] == -2.25f })
    }

    @Test fun theMiddleLineStopsWhereItsRoadEndsOnAnother() {
        val through = RoadAhead.Ring(listOf(RoadAhead.Pt(-30f, 0f), RoadAhead.Pt(0f, 0f), RoadAhead.Pt(30f, 0f)), 8f, 2, 1, false, cls = 4, maxSpeedKmh = 50)
        val s = read(ScenePicture.of(road(listOf(through, piece(40f, 0f, 0f, 7f, false))))).filter { it.h[0].toInt() == Ink.LINE.ordinal }
        assertEquals("ours to the other's edge, the other's right through", listOf(listOf(-30f, 0f, 0f, 0f, 30f, 0f), listOf(0f, 40f, 0f, 4f)), s.map { it.pts.toList() })
    }

    @Test fun aCountryRoadsEdgeLinesDoNotCrossASideRoad() {
        val order = read(ScenePicture.of(road(listOf(piece(50f, -90f, 1.75f, 7f, false, limit = 80), piece(-20f, -21f, 30f, 5f, false))))).map { Ink.entries[it.h[0].toInt()] }
        val edge = order.indexOf(Ink.LINE)
        assertEquals("tarmac again over the edge lines, the side road's too", listOf(Ink.ROAD, Ink.ROAD), order.subList(edge + 1, edge + 3))
        assertEquals("then the double middle line", listOf(Ink.LINE, Ink.LINE), order.drop(edge + 3))
    }

    @Test fun whatGoesOverOurRoadLiesUnderItLinesAndAll() {
        val over = RoadAhead.Ring(listOf(RoadAhead.Pt(-30f, -20f), RoadAhead.Pt(30f, -20f)), 7f, 2, 1, false, cls = 4, maxSpeedKmh = 80, level = 1)
        val s = read(ScenePicture.of(road(listOf(piece(50f, -90f, 1.75f, 7f, false), over))))
        val (theirs, ours) = s.withIndex().partition { it.value.pts[0] == -30f }
        val last = theirs.last { it.value.h[0].toInt() == Ink.LINE.ordinal }.index
        assertEquals("our tarmac again, then our line", listOf(Ink.ROAD.ordinal, Ink.LINE.ordinal), ours.filter { it.index > last }.map { it.value.h[0].toInt() }.distinct())
        assertTrue(theirs.all { it.index <= last })
    }

    /** `SURFACES` in rust/render/src/picture.rs: what goes over or under us, the real roads instead of ours, then our lines, then what lies beside the roads. */
    @Test fun theRealSurfacesTakeThePlaceOfTheRoadsButNotOfTheirMiddleLines() {
        val r = road(listOf(piece(50f, -90f, 1.75f, 7f, false, limit = 80), piece(0f, -9f, 30f, 5f, false)))
        val s = read(ScenePicture.of(r), surfaces = true)
        val (others, roads, rest) = s.filter { it.h[5] == SURFACES }
        assertEquals(listOf(0f, 1f, 2f), listOf(others.h[0], roads.h[0], rest.h[0]))
        assertTrue("all of ours in between is left out", s[others.h[1].toInt() + 1] === roads)
        assertEquals("ten colours, the road's and the lines' in their places", listOf(20f / 4, Ink.ROAD.ordinal.toFloat(), Ink.LINE.ordinal.toFloat()), listOf(roads.h[7], roads.pts[1], roads.pts[9]))
        val at = s.indexOf(roads); val after = s.drop(at + 1 + roads.h[1].toInt())
        assertEquals("only the middle lines stay", listOf(Ink.LINE.ordinal, Ink.LINE.ordinal), after.takeWhile { it !== rest }.map { it.h[0].toInt() })
        assertEquals("nothing is left out with the second", 0f, rest.h[1], 0f)
    }

    @Test fun ourOwnRoadAloneWhenNoOtherIsKnown() {
        val s = read(ScenePicture.of(road(emptyList())))
        assertEquals("its outline, tarmac and middle line", listOf(Ink.EDGE.ordinal, Ink.ROAD.ordinal, Ink.LINE.ordinal + 64), s.map { it.h[0].toInt() })
        // In the car's own lane, 1.75 m of road to the right of the car and 5.25 m to the left.
        assertEquals(5.25f, s[1].h[1], 1e-3f); assertEquals(-1.75f, s[1].h[2], 1e-3f)
        assertTrue(s[1].pts.filterIndexed { i, _ -> i % 2 == 0 }.all { Math.abs(it) < 1e-3f })
        val middle = s.last().h
        assertEquals(1.75f, (middle[1] + middle[2]) / 2, 1e-3f)
        assertTrue("dashed", middle[3] > 0f)
        assertEquals("counted from the car, 50 m back", -50f, middle[6], 1e-3f)
    }

    @Test fun everythingElseIsUnderOrOverTheRoadsWhereItBelongs() {
        val square = floatArrayOf(0f, 0f, 10f, 0f, 10f, 10f, 0f, 10f)
        val r = RoadAhead.Result((0..20).map { RoadAhead.Pt(1.75f, 50f - it * 10f) }, 5, 3, false, false, false, false, false,
            2, 1, 3.5f, 7f, 1.75f, 80, 0.0, emptyList(), buildings = listOf(RoadAhead.Footprint(square, 9f)), trees = floatArrayOf(3f, 4f, 5f, 6f),
            land = com.daand.drivemusic.roads.LandAround(listOf(square), emptyList(), emptyList()),
            marks = com.daand.drivemusic.roads.MarksAround(white = listOf(square), sidewalk = listOf(square)))
        val s = read(ScenePicture.of(r, com.daand.drivemusic.traffic.JamAhead(20f, 30, 60, com.daand.drivemusic.traffic.Jam.SLOW, 20f, 50f)))
        assertEquals(listOf(Ink.WATER, Ink.WATER_EDGE, Ink.WALK, Ink.EDGE, Ink.ROAD), s.take(5).map { Ink.entries[it.h[0].toInt()] })
        assertEquals("the water's edge goes all the way round", 5, s[1].h[7].toInt())
        val jam = s.single { it.h[0].toInt() == Ink.JAM_SLOW.ordinal }.pts
        assertEquals("the queue from 20 to 50 m ahead", listOf(-20f, -50f), listOf(jam[1], jam.last()))
        val (paint, queue, house, trees) = s.takeLast(4)
        assertEquals("a tint over the lines", listOf(Ink.PAINT, Ink.JAM_SLOW), listOf(paint, queue).map { Ink.entries[it.h[0].toInt()] })
        assertEquals(listOf(3f, 9f), listOf(house.h[5], house.h[1])); assertEquals(listOf(4f, 2f), listOf(trees.h[5], trees.h[7]))
    }

    @Test fun everyColourFitsInRustsList() {
        assertEquals("rust/render/src/lib.rs, PAVED", 12, Ink.PARKING.ordinal)
        assertTrue(Ink.entries.size <= 32)
        assertEquals(listOf(Ink.SKY_TOP, Ink.SKY_MID, Ink.SKY_LOW, Ink.GROUND, Ink.WALL, Ink.ROOF, Ink.TRUNK, Ink.CROWN), Ink.entries.take(8))
        assertTrue("nothing sees through but lines and tints", Ink.entries.filter { Ink.colours(Daylight.NIGHT)[it.ordinal] ushr 24 < 255 }
            .all { it in setOf(Ink.PARKING_EDGE, Ink.FAINT_LINE, Ink.STOP_LINE, Ink.JAM_SLOW, Ink.JAM) })
    }

    @Test fun eachDifferentSignIsDrawnOnceAndDroppedAPictureAfterItIsGone() {
        fun picture(vararg places: String) = RoadAhead.Result((0..20).map { RoadAhead.Pt(0f, 50f - it * 10f) }, 5, 3, false, false, false, false, false,
            2, 1, 3.5f, 7f, 0f, 80, 0.0, emptyList(), places = places.mapIndexed { i, n -> RoadAhead.Spot(20f, -10f * i, 1, n) })
        val b = com.daand.drivemusic.drive.scene.SceneBoards(2f)
        fun changes() = generateSequence { b.changes.poll() }.map { it.key to (it.bitmap != null) }.toList()
        val first = read(b.of(picture("Shell", "Shell", "Bakker")))
        assertEquals("two of the same share a drawing", listOf(1f, 1f, 2f), first.map { it.pts[4] })
        assertTrue(first.all { it.h[5] == ScenePicture.BOARD && it.h[2] == 1f && it.pts.size == 8 })
        assertEquals(listOf(1 to true, 2 to true), changes())
        b.of(picture("Bakker")); assertEquals("the last picture may still show", emptyList<Any>(), changes())
        b.of(picture("Bakker")); assertEquals(listOf(1 to false), changes())
        b.forget(); assertEquals(listOf(2 to false), changes())
        b.of(picture("Bakker")); assertEquals("under a new number: the old one's end may come after it", listOf(3 to true), changes())
    }
}
