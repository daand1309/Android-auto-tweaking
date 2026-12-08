package com.daand.drivemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongProgressTest {
    @Test fun playingMovesOnWithTheClock() {
        val p = SongProgress(positionMs = 60_000, atMs = 1_000, speed = 1f, durationMs = 240_000, playing = true)
        assertEquals(0.25f, p.fraction(1_000)!!, 1e-4f)
        assertEquals(0.5f, p.fraction(61_000)!!, 1e-4f)
        assertEquals("never past the end", 1f, p.fraction(10_000_000)!!, 1e-4f)
    }

    @Test fun pausedStaysPut() {
        val p = SongProgress(60_000, 1_000, 1f, 240_000, playing = false)
        assertEquals(0.25f, p.fraction(500_000)!!, 1e-4f)
    }

    @Test fun noLengthNoLine() {
        assertNull(SongProgress(10_000, 0, 1f, 0, true).fraction(5_000))
    }
}
