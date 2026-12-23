package com.daand.drivemusic.brain

import com.daand.drivemusic.DriveHold
import com.daand.drivemusic.brain.DriveBrain.Command
import com.daand.drivemusic.brain.DriveBrain.Event
import com.daand.drivemusic.brain.DriveBrain.Tm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Slice 1: the drive starts, Android Auto drops and returns, the ignition goes off, the drive ends. */
class DriveBrainConnectionTest {
    private val PLAYING = DriveBrain.STATE_PLAYING
    private val PAUSED = android.media.session.PlaybackState.STATE_PAUSED

    private fun harness(config: FakeWorld.() -> Unit = {}) = Harness(FakeWorld().apply(config))
    private fun Harness.starts() = all<Command.BeginStart>()

    @Test fun connectLogsOpensDriveModeAndGreetsBeforeTheMusic() {
        val h = harness()
        h.car(true)
        assertEquals("=== CAR: Android Auto connected ===", h.log[h.log.indexOfFirst { it.startsWith("===") }])
        assertTrue(h.logged("Drive Mode: opening (Android Auto connected)"))
        assertEquals(1, h.all<Command.OpenDriveMode>().size)
        assertTrue(h.all<Command.StartObd>().isNotEmpty())
        assertTrue(h.starts().isEmpty())
        h.advance(2_999)
        assertTrue(h.all<Command.Welcome>().isEmpty())
        h.advance(1)
        val welcome = h.all<Command.Welcome>().single()
        assertFalse(welcome.pausedForWelcome)
        assertEquals(h.brain.connectGen, welcome.gen)
        // the music waits for the greeting to finish
        assertTrue(h.starts().isEmpty())
        h.send(Event.WelcomeDone(welcome.gen, welcome.pausedForWelcome, welcome.other))
        assertEquals("Android Auto connected", h.starts().single().reason)
        assertTrue(h.logged("START: trying to start YouTube Music (Android Auto connected)"))
    }

    @Test fun noGreetingStartsAfterTheDelay() {
        val h = harness { greetingEnabled = false; startDelaySec = 2 }
        h.car(true)
        h.advance(1_999); assertTrue(h.starts().isEmpty())
        h.advance(1); assertEquals(1, h.starts().size)
    }

    @Test fun aGreetingInTheLastTenMinutesIsSkipped() {
        val h = harness { lastGreetingAt = 1_000_000_000L - 5 * 60_000L }
        h.car(true)
        assertTrue(h.logged("GREETING: skipped (already greeted in the last 10 min)"))
        h.advance(3_000)
        assertTrue(h.all<Command.Welcome>().isEmpty())
        assertEquals(1, h.starts().size)
    }

    @Test fun autoStartOffOrAnotherAppPlayingLeavesTheMusicAlone() {
        val off = harness { greetingEnabled = false; autoStart = false }
        off.car(true); off.advance(3_000)
        assertTrue(off.logged("Auto-start is turned off in settings")); assertTrue(off.starts().isEmpty())
        val other = harness { greetingEnabled = false; other = "org.videolan.vlc" }
        other.car(true); other.advance(3_000)
        assertTrue(other.logged("START: skipped - org.videolan.vlc is already playing, not taking over"))
        assertTrue(other.starts().isEmpty())
    }

    @Test fun theRadioThatWasOnComesBackInsteadOfYouTubeMusic() {
        val h = harness { greetingEnabled = false; radioWasOn = true }
        h.car(true); h.advance(3_000)
        assertTrue(h.logged("START: the radio was on when you parked - starting it again"))
        assertEquals(1, h.all<Command.RadioPlayLast>().size)
        assertTrue(h.starts().isEmpty())
    }

    @Test fun musicAlreadyPlayingIsPausedForTheWelcomeAndPutBackWhenAutoStartWontRun() {
        val h = harness { ytm = PLAYING; autoStart = false }
        h.car(true); h.advance(3_000)
        assertTrue(h.logged("GREETING: music already playing (Android Auto auto-start?) - pausing it for the welcome"))
        assertEquals(1, h.all<Command.PauseMusic>().size)
        val w = h.all<Command.Welcome>().single()
        assertTrue(w.pausedForWelcome)
        assertTrue(h.brain.suppressPauseUntil > h.now)   // its stop is not a pause
        h.send(Event.WelcomeDone(w.gen, true, null))
        assertEquals(0L, h.brain.suppressPauseUntil)
        assertTrue(h.logged("GREETING: done - resumed the music we paused"))
        assertEquals(1, h.all<Command.PlayMusicController>().size)
    }

    @Test fun aGreetingFromAnOlderConnectionNeverStartsTheMusic() {
        val h = harness()
        h.car(true)
        h.car(false)
        h.advance(4_000)
        assertTrue(h.all<Command.Welcome>().isEmpty())
        assertTrue(h.starts().isEmpty())
        // ...and a welcome that was already running cannot start it either
        h.send(Event.WelcomeDone(1, false, null))
        assertTrue(h.starts().isEmpty())
    }

    @Test fun theSongAnnouncementIsPlannedOnlyWhenNothingElseIsPlayingAndTheSongIsUnknown() {
        val h = harness()
        h.car(true); h.advance(3_000)
        assertTrue(h.brain.announceSongAfterStart)
        val known = harness { song = DriveBrain.SongRef("Title - Artist", Any()) }
        known.car(true); known.advance(3_000)
        assertFalse(known.brain.announceSongAfterStart)
        assertTrue(known.logged("Queued song: Title - Artist"))
    }

    @Test fun aMonitorStartedMidDriveDoesNotTouchThePlayback() {
        val h = harness { ytmExists = true }
        h.car(true, first = true)
        assertTrue(h.logged("Drive Mode: monitor started mid-drive - not opening it again"))
        assertTrue(h.logged("Monitor started mid-drive - not changing what's playing"))
        assertTrue(h.all<Command.OpenDriveMode>().isEmpty())
        h.advance(60_000)
        assertTrue(h.all<Command.Welcome>().isEmpty()); assertTrue(h.starts().isEmpty())
    }

    @Test fun anUpdateRestartPutsTheMusicBackWithinThreeMinutes() {
        val h = harness { ytmExists = true; updateMidDriveAt = 1_000_000_000L - 60_000L }
        h.car(true, first = true)
        assertTrue(h.logged("Monitor started mid-drive after an update - putting the music back on"))
        assertEquals(1, h.all<Command.ClearUpdateMidDrive>().size)
        val s = h.starts().single()
        assertEquals("after the update", s.reason); assertEquals(1500L, s.delayMs)
        assertTrue(h.brain.musicStartedThisDrive)
        assertTrue(h.logged("START: trying to start YouTube Music (after the update) in 1s"))
    }

    @Test fun anUpdateRestartTooLongAgoOnlyClearsTheStamp() {
        val h = harness { ytmExists = true; updateMidDriveAt = 1_000_000_000L - 4 * 60_000L }
        h.car(true, first = true)
        assertTrue(h.starts().isEmpty())
        assertEquals(1, h.all<Command.ClearUpdateMidDrive>().size)
        assertTrue(h.logged("Monitor started mid-drive - not changing what's playing"))
    }

    @Test fun driveModeOpensOncePerDriveWhoeverAnnouncesTheCarFirst() {
        val h = harness()
        h.send(Event.AdapterLinked)
        assertEquals(1, h.all<Command.OpenDriveMode>().size)
        h.now += 10_000
        h.car(true)
        assertEquals(1, h.all<Command.OpenDriveMode>().size)
        assertTrue(h.logged("Drive Mode: already opened for this drive (Android Auto connected)"))
    }

    @Test fun twoRequestsInThreeSecondsAreOne() {
        val h = harness()
        h.car(true)
        h.w.driveModeUp = false
        h.now += 1_000
        h.send(Event.ScreenOff)
        assertTrue(h.logged("Drive Mode: screen went off with Drive Mode not on screen - opening it now"))
        assertTrue(h.logged("Drive Mode: request already on its way - not asking again"))
        assertEquals(1, h.all<Command.OpenDriveMode>().size)
    }

    @Test fun theScreenGoingOffRetriesDriveModeThreeTimesAtMostAndOnlyUntilItIsSeen() {
        val h = harness()
        h.car(true)
        repeat(5) { h.now += 4_000; h.send(Event.ScreenOff) }
        assertEquals(1 + 3, h.all<Command.OpenDriveMode>().size)
        val seen = harness()
        seen.car(true)
        seen.send(Event.DriveModeOnScreen)
        seen.now += 4_000; seen.send(Event.ScreenOff)
        assertEquals(1, seen.all<Command.OpenDriveMode>().size)
        val late = harness()
        late.car(true); late.now += 6 * 60_000; late.send(Event.ScreenOff)
        assertEquals(1, late.all<Command.OpenDriveMode>().size)
    }

    @Test fun driveModeNotOnScreenAfterTheCheckFallsBackToTheNotification() {
        val h = harness()
        h.car(true)
        val gen = h.brain.connectGen
        h.send(Event.Timer(Tm.DriveModeCheck(gen, opened = true)))
        assertEquals(1, h.all<Command.PostDriveModeNotification>().size)
        h.w.driveModeUp = true
        h.send(Event.Timer(Tm.DriveModeCheck(gen, opened = true)))
        assertTrue(h.logged("Drive Mode: opened directly"))
        h.send(Event.Timer(Tm.DriveModeCheck(gen - 1, opened = false)))   // stale
        assertEquals(1, h.all<Command.PostDriveModeNotification>().size)
    }

    // ---------------------------------------------------------------- hold, return, end

    @Test fun androidAutoDroppingHoldsTheDriveAndEndsItAfterTheWaitWithoutObd() {
        val h = harness()
        h.car(true); h.car(false)
        assertTrue(h.brain.inDrive)
        assertTrue(h.logged("CAR: Android Auto dropped - holding the drive in case it's a stall/restart (no OBD: waiting ${DriveHold.holdWithoutObdMs / 1000}s)"))
        assertTrue(h.cmds.contains(Command.SetLastCarState(DriveHold.STATE)))
        h.advance(DriveHold.holdWithoutObdMs - 1)
        assertTrue(h.brain.inDrive)
        h.advance(3_000)
        assertFalse(h.brain.inDrive)
        assertTrue(h.log.any { it.startsWith("=== CAR: drive ended (Android Auto didn't come back) after ") })
        assertEquals(1, h.all<Command.WrapUp>().size)
        assertTrue(h.brain.driveEnded)
    }

    @Test fun withObdTheIgnitionDecidesHoldOrEnd() {
        val h = harness { obdUp = true }
        h.car(true); h.car(false)
        assertTrue(h.logged("CAR: Android Auto dropped - holding the drive in case it's a stall/restart (OBD will tell if the ignition is off)"))
        h.advance(30_000); assertTrue(h.brain.inDrive)
        h.w.ecuSilent = DriveHold.IGNITION_OFF_AFTER_MS
        h.advance(3_000)
        assertFalse(h.brain.inDrive)
        assertTrue(h.log.any { it.startsWith("=== CAR: drive ended (ignition is off) after ") })
    }

    @Test fun whatIsSaidAsTheDriveEndsIsNotCutOff() {
        val h = harness { obdUp = true }
        h.car(true); h.car(false)
        h.w.ecuSilent = DriveHold.IGNITION_OFF_AFTER_MS
        h.advance(3_000)
        val end = h.cmds.indexOfFirst { it is Command.WrapUp }
        assertTrue(end > 0)
        h.advance(60_000); h.car(false)
        assertTrue("the voice is stopped before the goodbye, never after it", h.cmds.drop(end).none { it is Command.VoiceStop })
    }

    @Test fun androidAutoBackWithinTheHoldIsTheSameDriveWithNoNewGreeting() {
        val h = harness()
        h.car(true); h.advance(3_000); h.clear()
        h.car(false)
        h.now += 20_000
        h.car(true)
        assertTrue(h.logged("=== CAR: Android Auto is back after 20s - same drive continues (no new greeting) ==="))
        assertFalse(h.log.any { it.startsWith("=== CAR: Android Auto connected") })
        assertTrue(h.all<Command.StartObd>().isEmpty())
        assertEquals(h.brain.reconnectedAt, h.now)
        assertTrue(h.cmds.contains(Command.SetLastCarState("Android Auto connected")))
    }

    @Test fun musicPausedAtTheDropIsPlayedFiveSecondsAfterTheReturn() {
        val h = harness { ytm = PLAYING; greetingEnabled = false; autoStart = false }
        h.car(true)
        h.car(false)
        assertTrue(h.logged("Paused music because you left the car (or Android Auto dropped)"))
        assertEquals(1, h.all<Command.PauseMusicFresh>().size)
        assertTrue(h.brain.pausedAtDrop)
        h.car(true)
        assertFalse(h.brain.pausedAtDrop)
        h.advance(4_999); assertTrue(h.all<Command.PlayMusicController>().isEmpty())
        h.advance(1)
        assertEquals(1, h.all<Command.PlayMusicController>().size)
        assertTrue(h.logged("Music resumed after Android Auto came back"))
    }

    @Test fun aPauseRightAfterTheReturnStaysAPause() {
        for (started in listOf(true, false)) {   // the music that was on, and music that had yet to start
            val h = harness { ytm = if (started) PLAYING else null; greetingEnabled = false; autoStart = true; startDelaySec = 60 }
            h.car(true); h.car(false); h.car(true)
            h.advance(1_000)
            h.send(Event.UserPause)
            h.advance(10_000)
            assertTrue(h.all<Command.PlayMusicController>().isEmpty()); assertTrue(h.all<Command.BeginStart>().isEmpty())
        }
    }

    @Test fun musicThatStoppedItselfJustBeforeTheDropComesBackWithAndroidAuto() {
        val h = harness { ytm = PLAYING; greetingEnabled = false; autoStart = false }
        h.car(true); h.ytm(PLAYING)
        h.now += 10_000
        h.ytm(PAUSED)               // YouTube Music stops itself first...
        h.now += 240; h.car(false)  // ...then Android Auto drops
        assertTrue(h.brain.pausedAtDrop)
        assertTrue(h.all<Command.PauseMusicFresh>().isEmpty())
        h.now += 26_000; h.car(true)
        h.advance(5_000)
        assertEquals(1, h.all<Command.PlayMusicController>().size)
    }

    @Test fun aStopLongBeforeTheDropStaysStopped() {
        val h = harness { ytm = PLAYING; greetingEnabled = false; autoStart = false }
        h.car(true); h.ytm(PLAYING)
        h.now += 10_000; h.ytm(PAUSED)
        h.now += 5_000; h.car(false)
        assertFalse(h.brain.pausedAtDrop)
    }

    @Test fun nothingIsPausedAtTheDropWhenTheSettingIsOff() {
        val h = harness { ytm = PLAYING; pauseOnDisconnect = false }
        h.car(true); h.car(false)
        assertTrue(h.all<Command.PauseMusicFresh>().isEmpty())
        assertFalse(h.brain.pausedAtDrop)
    }

    @Test fun musicThatNeverStartedIsStartedThreeSecondsAfterTheReturn() {
        val h = harness { greetingEnabled = false; autoStart = true; startDelaySec = 60 }
        h.car(true); h.car(false); h.car(true)
        h.advance(3_000)
        assertEquals("Android Auto came back", h.starts().single().reason)
    }

    @Test fun musicThatNeverStartedIsLeftWhenYouPausedOrAnotherAppPlays() {
        val paused = harness { greetingEnabled = false; startDelaySec = 60 }
        paused.car(true); paused.brain.userPausedViaUi = true; paused.car(false); paused.car(true); paused.advance(3_000)
        assertTrue(paused.starts().isEmpty())
        val other = harness { greetingEnabled = false; startDelaySec = 60; other = "x.y" }
        other.car(true); other.car(false); other.car(true); other.advance(3_000)
        assertTrue(other.starts().isEmpty())
    }

    @Test fun theRadioThatWasOnWhenAndroidAutoDroppedComesBackThreeSecondsAfterTheReturn() {
        val h = harness { greetingEnabled = false; startDelaySec = 60 }
        h.car(true); h.car(false)
        h.w.radioWasOn = true
        h.car(true)
        h.advance(2_999); assertTrue(h.all<Command.RadioPlayLast>().isEmpty())
        h.advance(1)
        assertTrue(h.logged("START: the radio was on before Android Auto dropped - back on"))
        assertEquals(1, h.all<Command.RadioPlayLast>().size)
    }

    @Test fun androidAutoDroppingAfterTheDriveEndedHasNothingToHold() {
        val h = harness()
        h.car(true)
        h.send(Event.IgnitionOff(10 * 60_000L))
        assertTrue(h.brain.driveEnded)
        h.car(true)   // Android Auto still up -> a "new" connection for the brain
        h.car(false)
        // a fresh connect resets driveEnded, so end it again and drop
        h.send(Event.IgnitionOff(10 * 60_000L))
        h.clear()
        h.brain.carConnected = true
        h.send(Event.CarState(false, "not connected"))
        assertTrue(h.logged("CAR: Android Auto dropped after the drive had already ended"))
        assertEquals(0L, h.brain.holdingSince)
    }

    @Test fun theIgnitionCheckLogsOnceAndWrapsUpAfterTenQuietMinutes() {
        val h = harness { obdUp = true }
        h.car(true)
        h.w.carOffFor = 20_000L
        h.advance(15_000)
        assertEquals(1, h.log.count { it.startsWith("=== CAR: switched off (the car's computer has been quiet for 20s) ===") })
        assertEquals(1, h.all<Command.ParkingRememberDropSpot>().size)
        h.advance(30_000)
        assertEquals(1, h.log.count { it.startsWith("=== CAR: switched off") })
        h.w.carOffFor = 10 * 60_000L
        h.advance(15_000)
        assertTrue(h.logged("=== CAR: quiet for 10 min - wrapping up the drive (Android Auto stayed connected) ==="))
        assertTrue(h.log.any { it.startsWith("=== CAR: drive ended (ignition is off) after ") })
        assertFalse(h.brain.carConnected)
        assertTrue(h.brain.driveEnded)
    }

    @Test fun theCarComingBackOnForgetsTheSpotAndTheDriveContinues() {
        val h = harness()
        h.car(true)
        h.w.carOffFor = 20_000L; h.advance(15_000)
        h.w.carOffFor = 0L; h.advance(15_000)
        assertEquals(1, h.all<Command.ParkingForgetDropSpot>().size)
        assertTrue(h.brain.carConnected)
    }

    @Test fun switchedOffPausesTheMusicWhenTheSettingIsOn() {
        val h = harness { ytm = PLAYING }
        h.car(true)
        h.send(Event.IgnitionOff(10 * 60_000L))
        assertTrue(h.logged("Paused music because the car was switched off"))
        assertEquals(1, h.all<Command.PauseMusicFresh>().size)
    }

    @Test fun theDriveEndsOnlyOnceAndLogsTheCounts() {
        val h = harness()
        h.car(true)
        h.brain.pausesThisDrive = 2; h.brain.resumesThisDrive = 1; h.brain.briefInterruptions = 3
        h.now += 5 * 60_000
        h.send(Event.EndDrive("test"))
        assertTrue(h.logged("=== CAR: drive ended (test) after 5 min. Pauses: 2, auto-resumes: 1, 3 brief blip(s) ignored ==="))
        val wrap = h.all<Command.WrapUp>().single()
        assertEquals(5L, wrap.mins)
        h.send(Event.EndDrive("again"))
        assertEquals(1, h.all<Command.WrapUp>().size)
        assertEquals(1, h.log.count { it.startsWith("=== CAR: drive ended") })
    }

    @Test fun aNewDriveStartsCleanAfterOneEnded() {
        val h = harness()
        h.car(true)
        h.brain.pausesThisDrive = 4; h.brain.userPausedViaUi = true; h.brain.resumeThisDrive = false
        h.send(Event.IgnitionOff(10 * 60_000L))
        assertEquals(null, h.brain.resumeThisDrive)
        h.car(true)
        assertEquals(0, h.brain.pausesThisDrive)
        assertFalse(h.brain.userPausedViaUi)
        assertFalse(h.brain.driveEnded)
        assertTrue(h.brain.carConnected)
    }

    // ---------------------------------------------------------------- ask Android Auto directly

    @Test fun afterADropAndroidAutoIsAskedEveryTwentySecondsAndAnAnswerBringsTheDriveBack() {
        val h = harness()
        h.car(true); h.car(false)
        h.clear()
        h.advance(20_000)
        assertEquals(1, h.all<Command.AskCarState>().size)
        h.advance(20_000)
        assertEquals(2, h.all<Command.AskCarState>().size)
        h.send(Event.CarCheckAnswer(true, "Android Auto connected"))
        assertTrue(h.logged("CAR: Android Auto is connected (asked it directly) - its announcement never came; carrying on"))
        assertTrue(h.brain.carConnected)
        assertEquals(0L, h.brain.carCheckSince)
        assertFalse(h.pendingTimers().contains(Tm.CarCheck))
    }

    @Test fun anAnswerWhileConnectedIsIgnoredAndTheAskingStopsAfterHalfAnHour() {
        val h = harness()
        h.car(true)
        h.send(Event.CarCheckAnswer(true, "Android Auto connected"))
        assertFalse(h.log.any { it.startsWith("CAR: Android Auto is connected (asked") })
        h.car(false)
        h.advance(31 * 60_000L)
        val asked = h.all<Command.AskCarState>().size
        h.advance(5 * 60_000L)
        assertEquals(asked, h.all<Command.AskCarState>().size)
    }

    // ---------------------------------------------------------------- the music watchdog and minute line

    @Test fun theMinuteLineRunsOnlyInADrive() {
        val h = harness()
        h.car(true)
        h.advance(60_000)
        assertEquals(1, h.all<Command.LogMusicStatus>().size)
        h.advance(60_000)
        assertEquals(2, h.all<Command.LogMusicStatus>().size)
        h.send(Event.EndDrive("x"))
        h.advance(180_000)
        assertEquals(2, h.all<Command.LogMusicStatus>().size)
    }

    @Test fun twoSilentLooksInARowPressPlayAndFiveAreTheLimit() {
        val h = harness { greetingEnabled = false; startDelaySec = 3_600; silent = true }
        h.car(true)
        h.brain.musicStartedThisDrive = true
        h.advance(10_000); assertTrue(h.starts().isEmpty())
        h.advance(10_000)
        assertEquals("watchdog", h.starts().single().reason)
        assertTrue(h.logged("MUSIC: silent ~20s with nothing bringing it back - pressing play (watchdog, 1 of 5 in 10 min)"))
        repeat(40) { h.advance(10_000) }
        assertEquals(5, h.starts().count { it.reason == "watchdog" })
        assertEquals(1, h.log.count { it.startsWith("MUSIC: watchdog pressed play 5 times in 10 min") })
    }

    @Test fun theWatchdogStaysQuietWhileWeSpeakOrBeforeTheMusicStartedOrWhenSomethingExplainsIt() {
        val h = harness { greetingEnabled = false; startDelaySec = 3_600; silent = true; speaking = true }
        h.car(true); h.brain.musicStartedThisDrive = true
        h.advance(60_000); assertTrue(h.starts().isEmpty())
        h.w.speaking = false; h.w.silent = false
        h.advance(60_000); assertTrue(h.starts().isEmpty())
        h.w.silent = true; h.brain.musicStartedThisDrive = false
        h.advance(60_000); assertTrue(h.starts().isEmpty())
    }

    @Test fun startingWhileTheRadioPlaysIsSkippedUnlessYouAskedForIt() {
        val h = harness { radio = true }
        h.send(Event.StartMusic("auto-resume after pause"))
        assertTrue(h.logged("START: skipped (auto-resume after pause) - the radio is on"))
        assertTrue(h.starts().isEmpty())
        h.send(Event.StartMusic("car screen play", requireCar = false))
        assertEquals("car screen play", h.starts().single().reason)
    }
}
