package com.daand.drivemusic.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FpsMeterTest {
    @Test fun sixtyFramesASecondReadsSixty() {
        val m = FpsMeter()
        for (i in 0..120) m.frame(i * 1000L / 60, false)
        assertEquals(60f, m.fps(2000L), 2f)
        assertTrue(m.summary(), m.summary().startsWith("driving, let go 60 fps"))
    }

    @Test fun heldAndLetGoAreToldApart() {
        val m = FpsMeter()
        var t = 0L
        repeat(120) { t += 8; m.frame(t, true) }      // ~120 fps with a finger on the car
        repeat(10) { t += 200; m.frame(t, false) }    // 5 fps after letting go
        val s = m.summary()
        assertTrue(s, s.contains("finger on the car 12") && s.contains("let go 5 fps") && s.contains("worst gap 200 ms"))
    }

    @Test fun parkedFramesAreNotCountedAndTheDrawCostIs() {
        val m = FpsMeter()
        var t = 0L
        repeat(20) { t += 250; m.frame(t, false, driving = false); m.cost(1_000_000) }   // parked: 4 fps by design
        repeat(60) { t += 16; m.frame(t, false); m.cost(3_000_000) }
        val s = m.summary()
        assertTrue(s, s.startsWith("driving, let go 63 fps") && s.contains("drawing 3.0 ms each"))
    }

    @Test fun aLongRestIsNotASlowFrame() {
        val m = FpsMeter()
        m.frame(0, false); m.frame(16, false); m.frame(60_000, false); m.frame(60_016, false)
        assertTrue(m.summary(), m.summary().contains("worst gap 16 ms"))
    }

    @Test fun screenTicksAreReportedWhenCounted() {
        val m = FpsMeter()
        for (i in 0..30) m.tick(i * 100L, false); for (i in 0..30) m.frame(i * 100L, false)
        assertTrue(m.summary(), m.summary().contains("screen refreshed 10x a second"))
    }

    @Test fun theGraphicsChipsTimeIsAveragedOverTheDrawsItAnsweredFor() {
        val m = FpsMeter("its own thread")
        var t = 1000L
        repeat(60) { t += 16; m.frame(t, false); m.cost(1_000_000); if (it % 3 == 0) m.gpu(4_000_000) }
        assertTrue(m.summary(), Regex("GPU 4[.,]0 ms").containsMatchIn(m.summary()))
    }
}
