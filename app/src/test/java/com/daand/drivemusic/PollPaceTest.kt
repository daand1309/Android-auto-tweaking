package com.daand.drivemusic

import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.ObdManager
import com.daand.drivemusic.obd.PollPace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PollPaceTest {
    @Test fun everyThreeAndAHalfSecondsNormally() {
        assertEquals(3_500L, PollPace.interval(liveView = false, countingDown = false, silent = 0, slowed = false))
        assertEquals("the Car tab", ObdManager.LIVE_POLL_MS, PollPace.interval(true, false, 0, false))
        assertEquals("counting down to ready", ObdManager.FAST_POLL_MS, PollPace.interval(false, true, 0, false))
        assertEquals("ignition off", ObdManager.QUIET_POLL_MS, PollPace.interval(true, true, 3, false))
    }

    @Test fun aStrugglingAdapterGetsRoom() {
        // 18 Nov: 1366 of 3723 unanswered (37%) - far behind.
        assertTrue(PollPace.fallingBehind(170, 63))
        assertFalse("17 Nov: 0 unanswered", PollPace.fallingBehind(100, 0))
        assertFalse("one miss in a quiet minute isn't a trend", PollPace.fallingBehind(5, 1))
        assertEquals("slowed down wins over the Car tab", 5_000L, PollPace.interval(true, true, 0, slowed = true))
    }

    @Test fun stuckWhileDrivingIsJudgedByTheLastAnswerNotTheClock() {
        // 1 Dec 18:17: rounds took ~30 s each once stuck, so "moved in the last 30 s" never held - no reset.
        assertTrue(PollPace.stuckWhileDriving(silentRounds = 2, movingAtLastAnswer = true, sinceLastResetMs = Long.MAX_VALUE))
        assertTrue("still quiet: again after 2 min", PollPace.stuckWhileDriving(9, true, PollPace.RESET_EVERY_MS + 1))
        assertFalse("not again within 2 min", PollPace.stuckWhileDriving(9, true, 60_000))
        assertFalse("stopped before it went quiet: the ignition", PollPace.stuckWhileDriving(5, false, Long.MAX_VALUE))
        assertFalse("one silent round could be a hiccup", PollPace.stuckWhileDriving(1, true, Long.MAX_VALUE))
    }

    /** 23 Dec 2026, 16:24: "11.57 V (engine running)" - the voltage of the restart, half a minute old, beside the revs of now. */
    @Test fun everythingIsReadAgainWhenTheEngineStartsOrStops() {
        fun due(rpm: Int?, runningAtFull: Boolean?, sinceMs: Long = 4_000) = PollPace.fullDue(sinceMs, runningAtFull, CarSnapshot(at = 0, rpm = rpm))
        assertTrue("every 30 s", due(850, true, sinceMs = ObdManager.FULL_EVERY_MS))
        assertFalse("nothing new", due(850, true))
        assertTrue("stopped", due(0, true))
        assertTrue("started again", due(850, false))
        assertFalse("still cranking", due(250, false))
        assertFalse("no revs in this answer: not known", due(null, true))
        assertFalse("no revs in the last full reading", due(850, null))
        assertFalse("nothing read yet", PollPace.fullDue(4_000, null, null))
    }

    /** 19 Dec 2026, 19:56: "do start the engine whenever you like", at a standstill with the engine running. */
    @Test fun waitingForTheStartNeedsAnEngineThatIsKnownToBeOff() {
        fun waiting(rpm: Int?, volts: Double? = 12.4, ranAlready: Boolean = false, sinceMs: Long = 60_000) =
            PollPace.waitingToStart(CarSnapshot(at = 0, rpm = rpm, volts = volts), silent = 0, ranAlready = ranAlready, sinceConnectMs = sinceMs)
        assertTrue("ignition on, engine off", waiting(rpm = 0))
        assertFalse("no revs in this answer: not known", waiting(rpm = null))
        assertFalse("the engine ran already this drive (a stall, Stop & Go)", waiting(rpm = 0, ranAlready = true))
        assertFalse("charging", waiting(rpm = 0, volts = 13.9))
        assertFalse("only the first 5 minutes", waiting(rpm = 0, sinceMs = 301_000))
        assertFalse(waiting(rpm = 850))
    }
}
