package com.daand.drivemusic.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FpsMeterTest {
    @Test fun sixtyFramesASecondReadsSixty() {
        val m = FpsMeter()
        for (i in 0..120) m.frame(i * 1000L / 60, false)
        assertEquals(60f, m.fps(2000L), 2f)
        assertTrue(m.summary(), m.summary().startsWith("let go 60 fps"))
    }

    @Test fun heldAndLetGoAreToldApart() {
        val m = FpsMeter()
        var t = 0L
        repeat(120) { t += 8; m.frame(t, true) }      // ~120 fps with a finger on the car
        repeat(10) { t += 200; m.frame(t, false) }    // 5 fps after letting go
        val s = m.summary()
        assertTrue(s, s.contains("finger on the car 12") && s.contains("let go 5 fps") && s.contains("worst gap 200 ms"))
    }

    @Test fun aLongRestIsNotASlowFrame() {
        val m = FpsMeter()
        m.frame(0, false); m.frame(16, false); m.frame(60_000, false); m.frame(60_016, false)
        assertTrue(m.summary(), m.summary().contains("worst gap 16 ms"))
    }
}
