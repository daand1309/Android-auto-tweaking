package com.daand.drivemusic

import org.junit.Assert.assertEquals
import org.junit.Test

class CarScreenTest {
    @Test fun tileTexts() {
        assertEquals("12.6 V", CarScreen.volts(12.62))
        assertEquals("–", CarScreen.volts(null))
        assertEquals("29-04-2027", CarScreen.apk("2027-04-29"))
        assertEquals("–", CarScreen.apk(""))
        val now = 10L * 24 * 3_600_000
        assertEquals("5 min", CarScreen.since(now - 5 * 60_000, now))
        assertEquals("3 h", CarScreen.since(now - 3 * 3_600_000, now))
        assertEquals("2 d", CarScreen.since(now - 50L * 3_600_000, now))
        assertEquals("a clock running behind isn't negative", "0 min", CarScreen.since(now + 60_000, now))
    }

    @Test fun walkingAroundTheCarWraps() {
        assertEquals(1, CarViews.step(0, 1, 6))
        assertEquals(0, CarViews.step(5, 1, 6))
        assertEquals(5, CarViews.step(0, -1, 6))
        assertEquals(0, CarViews.step(3, 1, 0))
        assertEquals("six views: front, front-left, rear-left, rear, rear-right, side", 6, CarViews.RES.size)
    }
}
