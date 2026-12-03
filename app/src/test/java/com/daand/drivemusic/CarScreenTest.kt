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

    @Test fun theHomeCardShowsThe3dCarFirst() {
        assertEquals("a photo added earlier doesn't hide the 3D car", false, CarScreen.showOwnPhoto(true, false, true))
        assertEquals("chosen: the own photo", true, CarScreen.showOwnPhoto(true, true, true))
        assertEquals("turning car hidden: the own photo", true, CarScreen.showOwnPhoto(true, false, false))
        assertEquals("no photo: never", false, CarScreen.showOwnPhoto(false, true, false))
    }

    @Test fun walkingAroundTheCarWraps() {
        assertEquals(1, CarViews.step(0, 1, 6))
        assertEquals(0, CarViews.step(5, 1, 6))
        assertEquals(5, CarViews.step(0, -1, 6))
        assertEquals(0, CarViews.step(3, 1, 0))
        assertEquals("six views: front, front-left, rear-left, rear, rear-right, side", 6, CarViews.RES.size)
    }

    @Test fun spinningThe3dCar() {
        assertEquals(6, Car3D.frameAt(6f, 72))
        assertEquals("wraps forwards", 2, Car3D.frameAt(74f, 72))
        assertEquals("and backwards", 70, Car3D.frameAt(-2f, 72))
        assertEquals(7, Car3D.frameAt(6.6f, 72))
        // Dragging left across the whole view turns it half way (36 frames) one way, right the other way.
        assertEquals(36f, Car3D.dragToFrames(-1080f, 1080), 0.001f)
        assertEquals(-18f, Car3D.dragToFrames(540f, 1080), 0.001f)
        assertEquals(0f, Car3D.dragToFrames(100f, 0), 0.001f)
    }
}
