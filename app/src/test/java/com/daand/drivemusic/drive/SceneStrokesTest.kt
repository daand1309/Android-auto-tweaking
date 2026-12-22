package com.daand.drivemusic.drive

import com.daand.drivemusic.roads.RoadAhead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What Rust reads (rust/render/src/strokes.rs): 8 numbers, the last the number of points, then those points. */
@RunWith(RobolectricTestRunner::class)   // MapRoad
class SceneStrokesTest {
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
        val s = read(SceneStrokes.of(r))
        val colours = s.map { it.h[0].toInt() }
        assertEquals("the outlines of ours and the other; the other's tarmac and faint line; our tarmac and middle line",
            listOf(SceneStrokes.EDGE, SceneStrokes.EDGE, SceneStrokes.ROAD, SceneStrokes.FAINT_LINE, SceneStrokes.ROAD, SceneStrokes.LINE + 64), colours)
        // In the car's own lane, 1.75 m of road to the right of the car and 5.25 m to the left.
        assertEquals(5.25f, s[4].h[1], 1e-3f); assertEquals(-1.75f, s[4].h[2], 1e-3f)
        assertTrue(s[4].pts.filterIndexed { i, _ -> i % 2 == 0 }.all { Math.abs(it) < 1e-3f })
        val middle = s.last().h
        assertEquals(1.75f, (middle[1] + middle[2]) / 2, 1e-3f)
        assertTrue("dashed", middle[3] > 0f)
        assertEquals("counted from the car, 50 m back", -50f, middle[6], 1e-3f)
    }
}
