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
    private fun read(a: FloatArray): List<Stroke> {
        val out = ArrayList<Stroke>(); var i = 0
        while (i < a.size) { val n = a[i + 7].toInt(); out += Stroke(a.copyOfRange(i, i + 8), a.copyOfRange(i + 8, i + 8 + 2 * n)); i += 8 + 2 * n }
        assertEquals("nothing left over", a.size, i)
        return out
    }

    @Test fun theRouteLiesOverTheOtherRoadsWithItsLinesOnTop() {
        val other = RoadAhead.Ring(listOf(RoadAhead.Pt(-40f, -20f), RoadAhead.Pt(40f, -20f)), 6f, 2, 1, false)
        val r = RoadAhead.Result((0..20).map { RoadAhead.Pt(1.75f, 50f - it * 10f) }, 5, 3, false, false, false, false, false,
            2, 1, 3.5f, 7f, 1.75f, 80, 0.0, emptyList(), network = listOf(other))
        val s = read(ScenePicture.of(r))
        val colours = s.map { it.h[0].toInt() }
        assertEquals("the outlines of ours and the other; the other's tarmac and faint line; our tarmac and middle line",
            listOf(Ink.EDGE.ordinal, Ink.EDGE.ordinal, Ink.ROAD.ordinal, Ink.FAINT_LINE.ordinal, Ink.ROAD.ordinal, Ink.LINE.ordinal + 64), colours)
        // In the car's own lane, 1.75 m of road to the right of the car and 5.25 m to the left.
        assertEquals(5.25f, s[4].h[1], 1e-3f); assertEquals(-1.75f, s[4].h[2], 1e-3f)
        assertTrue(s[4].pts.filterIndexed { i, _ -> i % 2 == 0 }.all { Math.abs(it) < 1e-3f })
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
        assertEquals(listOf(Ink.WATER, Ink.WATER_EDGE, Ink.WALK, Ink.EDGE, Ink.ROAD, Ink.JAM_SLOW), s.take(6).map { Ink.entries[it.h[0].toInt()] })
        assertEquals("the water's edge goes all the way round", 5, s[1].h[7].toInt())
        val jam = s[5].pts
        assertEquals("the queue from 20 to 50 m ahead", listOf(-20f, -50f), listOf(jam[1], jam.last()))
        val (paint, house, trees) = s.takeLast(3)
        assertEquals(Ink.PAINT.ordinal, paint.h[0].toInt())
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
