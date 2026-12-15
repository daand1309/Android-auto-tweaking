package com.daand.drivemusic

import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.CarState
import com.daand.drivemusic.obd.Nap
import com.daand.drivemusic.obd.ObdConnection
import com.daand.drivemusic.obd.ObdManager
import com.daand.drivemusic.obd.ObdPoller
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The timings tuned on real drives, pinned on a virtual clock (no adapter needed). */
@OptIn(ExperimentalCoroutinesApi::class)
class ObdTimingsTest {
    @Test fun theTunedNumbersStay() {
        assertEquals(150L, ObdPoller.QUICK_EVERY_MS)
        assertEquals(3_000L, ObdConnection.QUICK_RETRY_MS)
        assertEquals(20_000L, ObdManager.RETRY_MS)
        assertEquals(60_000L, ObdManager.SLOW_RETRY_MS)
        assertEquals(3_000L, ObdPoller.bodyEveryMs(speedKmh = 50))
        assertEquals(2_000L, ObdPoller.bodyEveryMs(speedKmh = 0))
    }

    @Test fun retryIsThreeSecondsAfterAWorkingLinkThenTwentyThenOnceAMinute() {
        assertEquals(3_000L, ObdConnection.retryDelayMs(wasWorking = true, tries = 1))
        assertEquals(3_000L, ObdConnection.retryDelayMs(wasWorking = true, tries = 40))
        for (t in 1 until ObdManager.CONNECT_TRIES) assertEquals(20_000L, ObdConnection.retryDelayMs(false, t))
        assertEquals(60_000L, ObdConnection.retryDelayMs(false, ObdManager.CONNECT_TRIES))
        assertEquals(60_000L, ObdConnection.retryDelayMs(false, 99))
    }

    @Test fun quickQuestionsAreAtLeast150MsApartAndStopNearTheEndOfTheRound() = runTest {
        val at = mutableListOf<Long>()
        ObdPoller.quickLaneLoop(until = 1_000L, now = { currentTime }, alive = { true }, pause = { delay(it) }) { at += currentTime; true }
        assertEquals(listOf(0L, 150, 300, 450, 600, 750), at)
    }

    @Test fun aSlowAnswerEatsIntoThePauseNotOnTopOfIt() = runTest {
        val at = mutableListOf<Long>()
        ObdPoller.quickLaneLoop(1_000L, { currentTime }, { true }, { delay(it) }) { at += currentTime; delay(100); true }
        assertEquals(listOf(0L, 150, 300, 450, 600, 750), at)   // 100 ms answer + 50 ms pause
        val slow = mutableListOf<Long>()
        ObdPoller.quickLaneLoop(currentTime + 1_000L, { currentTime }, { true }, { delay(it) }) { slow += currentTime; delay(400); true }
        assertTrue("no pause when the answer took longer than 150 ms", slow.zipWithNext().all { (a, b) -> b - a == 400L })
    }

    @Test fun twoMissesInARowEndTheQuickLaneButOneDoesNot() = runTest {
        var asked = 0
        val answers = listOf(false, true, false, false, true)
        ObdPoller.quickLaneLoop(10_000L, { currentTime }, { true }, { delay(it) }) { answers[asked++] }
        assertEquals(4, asked)
        asked = 0
        ObdPoller.quickLaneLoop(10_000L, { currentTime }, { true }, { delay(it) }) { asked++; null }
        assertEquals(1, asked)
    }

    @Test fun stoppingEndsTheQuickLaneAtOnce() = runTest {
        var asked = 0
        var alive = true
        ObdPoller.quickLaneLoop(10_000L, { currentTime }, { alive }, { delay(it) }) { asked++; if (asked == 3) alive = false; true }
        assertEquals(3, asked)
    }

    @Test fun theNapEndsOnTimeOrWhenWoken() = runTest {
        val nap = Nap()
        nap.nap(3_500L)
        assertEquals(3_500L, currentTime)
        launch { delay(300); nap.wake() }
        nap.nap(3_500L)
        assertEquals(3_800L, currentTime)
        nap.wake(); nap.wake()          // before anyone waits: the next nap returns at once, once
        nap.nap(3_500L)
        assertEquals(3_800L, currentTime)
        nap.nap(1_000L)
        assertEquals(4_800L, currentTime)
    }

    @Test fun theNewestReadingIsAFlowBehindTheOldGetters() {
        ObdManager.setLiveForTest(null)
        assertNull(CarState.live.value)
        val snap = CarSnapshot(at = System.currentTimeMillis(), rpm = 1500, speedKmh = 50)
        ObdManager.setLiveForTest(snap)
        assertEquals(snap, CarState.live.value)
        assertEquals(snap, ObdManager.latest)
        ObdManager.setLiveForTest(null)
    }
}
