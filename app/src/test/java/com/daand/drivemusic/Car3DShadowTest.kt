package com.daand.drivemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 3D car's shadow fades out before the frame's edge (it showed as a hard line over the road), the car stays. */
class Car3DShadowTest {
    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun shadowFadesToNothingAtTheEdgeAndIsKeptInside() {
        val w = 100; val h = 60
        val px = IntArray(w * h) { argb(128, 0, 0, 0) }     // half-dark shadow everywhere, as at the bottom edge
        assertTrue(Car3D.featherShadow(px, w, h))
        val edge = px[(h - 1) * w + 50] ushr 24
        val inside = px[(h / 2) * w + 50] ushr 24
        assertTrue("almost nothing left at the edge, got $edge", edge <= 4)
        assertEquals(128, inside)
        // Growing smoothly towards the middle: no step anywhere along the way.
        var last = -1
        for (y in h - 1 downTo h / 2) {
            val a = px[y * w + 50] ushr 24
            assertTrue(a >= last); assertTrue(a - maxOf(last, 0) <= 16); last = a
        }
    }

    @Test fun theCarItselfIsNeverFaded() {
        val w = 40; val h = 40
        val car = argb(255, 90, 92, 95)
        val tyre = argb(255, 34, 34, 36)
        val px = IntArray(w * h) { if (it % 2 == 0) car else tyre }
        assertFalse(Car3D.featherShadow(px, w, h))
        assertEquals(car, px[0]); assertEquals(tyre, px[1])
    }

    @Test fun speckleIsDropped() {
        val w = 80; val h = 80
        val px = IntArray(w * h)
        px[40 * w + 40] = argb(3, 0, 0, 0)
        assertTrue(Car3D.featherShadow(px, w, h))
        assertEquals(0, px[40 * w + 40])
    }
}
