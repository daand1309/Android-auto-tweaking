package com.daand.drivemusic.brain

import android.media.session.PlaybackState
import com.daand.drivemusic.brain.DriveBrain.Command
import com.daand.drivemusic.brain.DriveBrain.Event
import com.daand.drivemusic.brain.DriveBrain.Tm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Slices 2 and 3: the music watch / resume rules and our own speech, on a virtual clock. */
class DriveBrainMusicTest {
    private val PLAYING = PlaybackState.STATE_PLAYING
    private val PAUSED = PlaybackState.STATE_PAUSED
    private val STOPPED = PlaybackState.STATE_STOPPED
    private val ERROR = PlaybackState.STATE_ERROR
    private val BUFFERING = PlaybackState.STATE_BUFFERING

    /** In the car, the music playing, nothing scheduled, the start bounce and settle windows out of the way. */
    private fun driving(config: FakeWorld.() -> Unit = {}): Harness {
        val h = Harness(FakeWorld().apply { greetingEnabled = false; startDelaySec = 3_600; startBounceMs = 0L; playBounceMs = 0L; ytmExists = true; apply(config) })
        h.car(true)
        h.ytm(PLAYING)
        h.advance(60_000)
        h.clear()
        return h
    }
    private fun Harness.starts() = all<Command.BeginStart>()

    @Test fun stateNamesMatchAndroidsNumbers() {
        assertEquals(PlaybackState.STATE_NONE, DriveBrain.STATE_NONE)
        assertEquals(PlaybackState.STATE_STOPPED, DriveBrain.STATE_STOPPED)
        assertEquals(PlaybackState.STATE_PAUSED, DriveBrain.STATE_PAUSED)
        assertEquals(PlaybackState.STATE_PLAYING, DriveBrain.STATE_PLAYING)
        assertEquals(PlaybackState.STATE_BUFFERING, DriveBrain.STATE_BUFFERING)
        assertEquals(PlaybackState.STATE_ERROR, DriveBrain.STATE_ERROR)
        assertEquals(PlaybackState.STATE_CONNECTING, DriveBrain.STATE_CONNECTING)
        assertEquals(PlaybackState.STATE_SKIPPING_TO_NEXT, DriveBrain.STATE_SKIPPING_TO_NEXT)
        assertEquals(PlaybackState.STATE_SKIPPING_TO_PREVIOUS, DriveBrain.STATE_SKIPPING_TO_PREVIOUS)
        assertEquals(PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM, DriveBrain.STATE_SKIPPING_TO_QUEUE_ITEM)
        assertEquals("PLAYING", DriveBrain.stateName(PLAYING)); assertEquals("no session", DriveBrain.stateName(null))
        assertEquals("state42", DriveBrain.stateName(42))
    }

    @Test fun everyStateChangeIsLoggedOnlyInTheCar() {
        val h = driving()
        h.ytm(BUFFERING)
        assertTrue(h.logged("YouTube Music: PLAYING -> BUFFERING"))
        h.send(Event.CarState(false, "not connected"))
        h.clear()
        h.ytm(PLAYING)
        assertTrue(h.log.none { it.startsWith("YouTube Music:") })
    }

    @Test fun aStopThatLastsPastTheGraceIsAPauseWithItsClues() {
        val h = driving { clues = listOf("CALL in progress") }
        h.ytm(PAUSED)
        assertTrue(h.brain.pendingPause)
        h.advance(2_999); assertEquals(0, h.brain.pausesThisDrive)
        h.advance(1)
        assertEquals(1, h.brain.pausesThisDrive)
        assertTrue(h.logged("!!! PAUSE #1 while driving. Clues: CALL in progress"))
        assertEquals("CALL in progress", h.brain.lastPauseClue)
        assertTrue(h.logged("RESUME: will try to resume in 8s if still paused"))
        assertTrue(h.brain.resumePending)
        h.advance(8_000)
        assertTrue(h.logged("RESUME: auto-resuming YouTube Music"))
        assertEquals("auto-resume after pause", h.starts().single().reason)
        assertEquals(1, h.brain.resumesThisDrive)
    }

    @Test fun noCluesSaysSoInTheSameWordsAsBefore() {
        val h = driving()
        h.ytm(PAUSED); h.advance(3_000)
        assertTrue(h.logged("!!! PAUSE #1 while driving. Clues: no clues (pause button / steering wheel / Hey Google?)"))
    }

    /** Owner, 22 Dec 2026: "if I pause it, it should stay paused". 19 Dec 19:58:46: a pause mid-song was undone after 11 s. */
    @Test fun aPauseWithNothingToExplainItIsYoursAndStays() {
        val h = driving()
        h.ytm(PAUSED); h.advance(3_000)
        assertTrue(h.logged("You paused the music - leaving it paused until you press play"))
        assertTrue("the watchdog has to know", h.brain.userPausedViaUi)
        h.advance(20 * 60_000)
        assertTrue(h.starts().isEmpty())
        assertEquals(0, h.brain.resumesThisDrive)
    }

    @Test fun afterYourPauseAndPlayTheAppStillUndoesTheMusicAppsOwnStops() {
        val h = driving()
        h.ytm(PAUSED); h.advance(60_000); h.ytm(PLAYING); h.advance(60_000)
        h.ytm(STOPPED); h.advance(3_000 + 8_000)
        assertEquals("auto-resume after pause", h.starts().single().reason)
    }

    /** YouTube Music only says STOPPED or ERROR when it stops by itself: a pause button gives PAUSED. */
    @Test fun aStopThatIsNoPauseIsNeverYours() {
        for (stop in listOf(STOPPED, ERROR)) {
            val h = driving()
            h.ytm(stop, "x"); h.advance(1_000); h.ytm(PAUSED); h.advance(12_000 + 8_000)
            assertFalse(h.brain.userPausedViaUi)
            assertEquals("auto-resume after pause", h.starts().single().reason)
        }
    }

    /** More stops right after a play than the quick replays allow: still the music app, so not left silent. */
    @Test fun aFourthBounceIsNotTakenForYourPause() {
        val h = driving { playBounceMs = 2_500L }
        repeat(4) { h.ytm(PLAYING); h.advance(1_000); h.ytm(PAUSED); h.advance(4_500) }
        assertFalse(h.brain.userPausedViaUi)
        h.advance(8_000)
        assertEquals("auto-resume after pause", h.starts().single().reason)
    }

    @Test fun aStopThatComesBackWithinTheGraceIsABriefInterruption() {
        val h = driving()
        h.ytm(PAUSED); h.advance(1_000); h.ytm(PLAYING)
        assertTrue(h.logged("Brief interruption - playback recovered on its own (not counted)"))
        assertEquals(1, h.brain.briefInterruptions)
        h.advance(10_000)
        assertEquals(0, h.brain.pausesThisDrive)
        assertTrue(h.log.none { it.startsWith("!!!") })
    }

    @Test fun anErrorStopWaitsTwelveSecondsAndAnErrorAfterAPauseExtendsTheGrace() {
        val h = driving()
        h.ytm(ERROR, "Premium needed")
        assertTrue(h.logged("YouTube Music: PLAYING -> ERROR error='Premium needed'"))
        assertTrue(h.logged("HINT: YouTube Music says this needs Premium - YouTube checking the patched app. It goes with the short stops while you drive; Bijrijder puts the music back on. If a newer Morphe patch comes out, updating may stop them."))
        h.advance(11_999); assertEquals(0, h.brain.pausesThisDrive)
        h.advance(1); assertEquals(1, h.brain.pausesThisDrive)
        // a PAUSED that turns into ERROR: the longer grace starts again
        val g = driving()
        g.ytm(PAUSED); g.advance(2_000); g.ytm(ERROR, "x")
        g.advance(11_000); assertEquals(0, g.brain.pausesThisDrive)
        g.advance(1_000); assertEquals(1, g.brain.pausesThisDrive)
    }

    @Test fun theHintIsGivenOncePerDrive() {
        val h = driving()
        h.ytm(ERROR, "needs Premium"); h.ytm(PLAYING); h.ytm(ERROR, "needs Premium")
        assertEquals(1, h.log.count { it.startsWith("HINT: YouTube Music says this needs Premium") })
    }

    @Test fun pausedFromTheCarScreenIsNotAnInterruption() {
        val h = driving()
        h.send(Event.UserPause)
        h.ytm(PAUSED)
        assertFalse(h.brain.pendingPause)
        h.advance(30_000)
        assertEquals(0, h.brain.pausesThisDrive)
        assertTrue(h.log.none { it.startsWith("RESUME") })
    }

    @Test fun aStopThatSlipsInBeforeTheUserPauseWasSeenStaysPaused() {
        val h = driving()
        h.ytm(PAUSED)
        h.send(Event.UserPause)   // pressed during the grace
        h.advance(3_000)
        assertTrue(h.logged("Paused from the car screen - leaving it paused"))
        assertTrue("or the watchdog presses play over it", h.brain.userPausedViaUi)
        assertEquals(0, h.brain.pausesThisDrive)
    }

    @Test fun autoResumeOffInSettingsOrForThisDriveLeavesItPaused() {
        val off = driving { autoResume = false }
        off.ytm(PAUSED); off.advance(3_000)
        assertTrue(off.logged("Auto-resume is off - leaving it paused"))
        val drive = driving()
        drive.brain.resumeThisDrive = false
        drive.ytm(PAUSED); drive.advance(3_000)
        assertTrue(drive.logged("Auto-resume paused for this drive - leaving it paused"))
        assertTrue(drive.starts().isEmpty())
    }

    @Test fun theRadioPlayingLeavesYouTubeMusicPaused() {
        val h = driving { radio = true }
        h.ytm(PAUSED); h.advance(3_000)
        assertTrue(h.logged("The radio is on - leaving YouTube Music paused"))
    }

    @Test fun theResumeDelayFollowsTheSettingWithinTwoAndOneTwentySeconds() {
        val slow = driving { resumeDelaySec = 500 }
        slow.ytm(STOPPED); slow.advance(3_000)
        assertTrue(slow.logged("RESUME: will try to resume in 120s if still paused"))
        val quick = driving { resumeDelaySec = 0 }
        quick.ytm(STOPPED); quick.advance(3_000)
        assertTrue(quick.logged("RESUME: will try to resume in 2s if still paused"))
    }

    @Test fun musicBackBeforeTheResumeFiresNeedsNoResume() {
        val h = driving { clues = listOf("x") }
        h.ytm(PAUSED); h.advance(3_000)
        h.advance(2_000); h.ytm(PLAYING)
        assertTrue(h.logged("Music came back by itself - auto-resume not needed"))
        assertFalse(h.brain.resumePending)
        h.advance(30_000)
        assertTrue(h.starts().isEmpty())
    }

    @Test fun aPauseWithNoCluesThatPlaysOnByItselfIsUncounted() {
        val h = driving()
        h.ytm(PAUSED); h.advance(3_000)
        assertEquals(1, h.brain.pausesThisDrive)
        h.advance(4_000); h.w.ytm = PAUSED; h.ytm(PLAYING)
        assertTrue(h.log.any { it.startsWith("Music came back by itself after 4s - a music app hiccup, not counted as a pause after all") })
        assertEquals(0, h.brain.pausesThisDrive)
        assertEquals(1, h.brain.briefInterruptions)
        assertTrue(h.brain.selfRecoveredAt > 0)
    }

    @Test fun aStopRightAfterTheSelfRecoveryIsResumedInOneAndAHalfSeconds() {
        val h = driving()
        h.ytm(PAUSED); h.advance(3_000); h.advance(1_000); h.ytm(PLAYING)
        h.advance(1_000); h.ytm(PAUSED); h.advance(3_000)
        assertTrue(h.logged("Music stopped again right after coming back by itself - pressing play in 1.5s (not counted)"))
        assertTrue(h.logged("RESUME: will try to resume in 1.5s if still paused"))
        assertEquals(0L, h.brain.selfRecoveredAt)
    }

    @Test fun aWaitingResumeGivesWayToACallAndSaysSoOnceThenEveryTwentyWaits() {
        val h = driving { blocker = "phone/VoIP call in progress" }
        h.ytm(STOPPED); h.advance(3_000); h.advance(8_000)
        assertEquals(1, h.log.count { it == "RESUME: waiting - phone/VoIP call in progress" })
        h.advance(3_000 * 18)
        assertEquals(1, h.log.count { it == "RESUME: waiting - phone/VoIP call in progress" })
        h.advance(3_000)
        assertEquals(2, h.log.count { it == "RESUME: waiting - phone/VoIP call in progress" })
        h.w.blocker = null
        h.advance(3_000)
        assertEquals("auto-resume after pause", h.starts().single().reason)
    }

    @Test fun aResumeThatWaitsFifteenMinutesGivesUp() {
        val h = driving { blocker = "another app is playing (x)" }
        h.ytm(STOPPED); h.advance(3_000)
        h.advance(8_000 + 3_000L * 305)
        assertTrue(h.logged("RESUME: gave up - another app is playing (x) for too long"))
        assertFalse(h.brain.resumePending)
    }

    @Test fun fourAutoResumesInTenMinutesIsTheLimit() {
        val h = driving { clues = listOf("x") }
        repeat(4) {
            h.w.ytm = PLAYING
            h.ytm(PAUSED); h.advance(3_000 + 8_000)
            h.w.ytm = PLAYING; h.ytm(PLAYING)   // the start it asked for worked
            h.advance(10_000)
        }
        assertEquals(4, h.brain.resumesThisDrive)
        h.ytm(PAUSED); h.advance(3_000 + 8_000)
        assertTrue(h.logged("RESUME: skipped - already auto-resumed 4 times in 10 min (maybe you paused on purpose?)"))
        assertEquals(4, h.brain.resumesThisDrive)
    }

    // ---------------------------------------------------------------- the bounces

    @Test fun aStopRightAfterTheStartIsAStartBounceNotCountedThreeTimesAtMost() {
        val h = driving { startBounceMs = 6_000L }
        h.send(Event.StartMusic("Android Auto connected"))
        assertTrue(h.brain.startActive)
        repeat(3) { n ->
            h.w.ytm = PAUSED
            h.ytm(PLAYING)   // the start loop's own success path reports through the state callback
            h.advance(1_000); h.ytm(PAUSED); h.advance(3_000)
            assertTrue(h.logged("Music stopped right after starting - pressing play again in 1.5s (not counted, ${n + 1} of 3)"))
            h.advance(1_500)
            h.send(Event.StartMusic("auto-resume after pause"))
        }
        assertEquals(0, h.brain.pausesThisDrive)
    }

    /** 22 Dec 2026, both drives: stopped half a second after the start, back 5 s later. The first time is quick now. */
    @Test fun theFirstStartBounceIsBackInTwoSecondsTheNextOnesWaitAsBefore() {
        val h = driving { startBounceMs = 6_000L }
        repeat(2) { n ->
            h.send(Event.StartMusic("x"))
            h.w.ytm = PAUSED
            h.ytm(PLAYING)
            h.advance(500); h.ytm(PAUSED); h.advance(600)
            assertEquals("stop ${n + 1}", n == 0, h.logged("Music stopped right after starting - pressing play again in 1.5s (not counted, ${n + 1} of 3)"))
            h.advance(4_000)
        }
    }

    /** The music was meant to be on: a stop YouTube Music makes by itself right after the start is undone, setting or not. */
    @Test fun aStartBounceIsUndoneWithAutoResumeOffToo() {
        val h = driving { startBounceMs = 6_000L; playBounceMs = 2_500L; autoResume = false }
        h.send(Event.StartMusic("x"))
        h.w.ytm = STOPPED
        h.ytm(PLAYING)
        h.advance(500); h.ytm(STOPPED); h.advance(4_000)
        assertEquals(1, h.all<Command.PlayFreshAfterBounce>().size)
    }

    @Test fun theStartSuccessEventClosesTheStartAndCountsTheFirstStart() {
        val h = driving()
        h.send(Event.StartMusic("x"))
        h.ytm(PAUSED); h.ytm(PLAYING)
        assertTrue(h.logged("START: success - YouTube Music is playing"))
        assertFalse(h.brain.startActive)
        assertTrue(h.cmds.contains(Command.CancelStart))
        assertEquals(h.now, h.brain.firstStartAt)
    }

    @Test fun aStopRightAfterAPlayIsYouTubeMusicUndoingItAndReplayedOnce() {
        val h = driving { playBounceMs = 2_500L }
        h.ytm(STOPPED); h.advance(3_000); h.advance(8_000); h.ytm(PLAYING)   // resumed
        h.clear()
        h.advance(1_000); h.ytm(PAUSED); h.advance(3_000)
        assertTrue(h.log.any { it.startsWith("Music stopped 1.0s after it started - pressing play again in 1.5s (not counted, 1 of 3)") })
        assertTrue(h.brain.bounceReplayPending)
        h.advance(1_500)
        assertEquals(1, h.all<Command.PlayFreshAfterBounce>().size)
        assertFalse(h.brain.bounceReplayPending)
    }

    @Test fun theBounceReplayDoesNothingWhenYouPausedOrTheRadioIsOn() {
        val h = driving { playBounceMs = 2_500L }
        h.ytm(STOPPED); h.advance(3_000); h.advance(8_000); h.ytm(PLAYING)
        h.advance(1_000); h.ytm(PAUSED); h.advance(3_000)
        h.send(Event.UserPause)
        h.advance(1_500)
        assertTrue(h.all<Command.PlayFreshAfterBounce>().isEmpty())
    }

    @Test fun afterOurOwnVoiceAStopIsPutBackWithoutCounting() {
        val h = driving()
        h.brain.playingBeforeOwnSpeech = true
        h.send(Event.OwnSpeechDone("car alert"))
        h.advance(1_000); h.ytm(PAUSED); h.advance(3_000)
        assertTrue(h.logged("Music stopped right after our voice finished - pressing play again in 1.5s (not counted)"))
        assertEquals(0, h.brain.pausesThisDrive)
    }

    @Test fun aStopWhileAndroidAutoSettlesIsResumedInTwoSeconds() {
        val h = driving()
        h.car(false); h.car(true)
        h.ytm(PLAYING)
        h.advance(5_000); h.ytm(PAUSED); h.advance(3_000)
        assertTrue(h.logged("Pause while Android Auto settles after reconnecting - resuming in 2s (not counted)"))
        assertTrue(h.logged("RESUME: will try to resume in 2s if still paused"))
        assertEquals(0L, h.brain.reconnectedAt)
    }

    // ---------------------------------------------------------------- own speech

    @Test fun anOwnSpeechThatLeftTheMusicStoppedPutsItBackAfterOneAndAHalfSeconds() {
        val h = driving()
        h.brain.playingBeforeOwnSpeech = true
        h.brain.suppressPauseUntil = h.now + 60_000
        h.send(Event.OwnSpeechDone("update"))
        assertEquals(0L, h.brain.suppressPauseUntil)
        h.w.ytm = PAUSED
        h.advance(1_500)
        assertTrue(h.logged("Music stopped while we were speaking (update) - putting it back on (not counted)"))
        assertTrue(h.logged("RESUME: will try to resume in 1.5s if still paused"))
    }

    @Test fun theOwnSpeechCheckLeavesItAloneWhenYouPausedOrNothingWasPlayingOrSomethingElseIsPending() {
        fun check(setup: Harness.() -> Unit): Harness {
            val h = driving(); h.brain.playingBeforeOwnSpeech = true
            h.send(Event.OwnSpeechDone("x")); h.w.ytm = PAUSED; h.setup(); h.advance(1_500); return h
        }
        assertTrue(check { brain.userPausedViaUi = true }.log.none { it.startsWith("Music stopped while we") })
        assertTrue(check { brain.playingBeforeOwnSpeech = false }.log.none { it.startsWith("Music stopped while we") })
        assertTrue(check { brain.musicStartedThisDrive = false }.log.none { it.startsWith("Music stopped while we") })
        assertTrue(check { brain.pendingPause = true }.log.none { it.startsWith("Music stopped while we") })
        assertTrue(check { w.ytm = null }.log.none { it.startsWith("Music stopped while we") })
        val playing = driving(); playing.brain.playingBeforeOwnSpeech = true
        playing.send(Event.OwnSpeechDone("x")); playing.advance(1_500)
        assertTrue(playing.log.none { it.startsWith("Music stopped while we") })
    }

    @Test fun aSpeechFromAnOlderConnectionNoLongerCountsAsDone() {
        val h = driving()
        val old = h.brain.connectGen
        h.car(false); h.car(true)
        h.brain.suppressPauseUntil = h.now + 10_000
        h.send(Event.OwnSpeechDone("song announcement", gen = old))
        assertTrue(h.brain.suppressPauseUntil > h.now)
    }

    @Test fun theDriveEndingCancelsThePendingOwnSpeechCheck() {
        val h = driving()
        h.send(Event.OwnSpeechDone("x"))
        assertTrue(h.pendingTimers().contains(Tm.OwnSpeechCheck))
        h.send(Event.EndDrive("test"))
        assertFalse(h.pendingTimers().contains(Tm.OwnSpeechCheck))
    }

    @Test fun theSongIsAnnouncedAfterTheStartOnceTheVoiceIsFree() {
        val h = driving { speaking = true; song = DriveBrain.SongRef("T - A", "handle") }
        h.brain.announceSongAfterStart = true
        h.send(Event.StartLoopSucceeded)
        assertFalse(h.brain.announceSongAfterStart)
        h.advance(2_500); assertTrue(h.all<Command.AnnounceSong>().isEmpty())
        h.advance(500 * 39); assertTrue(h.all<Command.AnnounceSong>().isEmpty())
        h.w.speaking = false
        h.advance(500)
        val a = h.all<Command.AnnounceSong>().single()
        assertEquals("handle", a.song)
        assertTrue(h.brain.suppressPauseUntil > h.now)
        assertTrue(h.brain.playingBeforeOwnSpeech)
        assertEquals("song announcement", h.brain.ownSpeechWhat)
        h.send(Event.OwnSpeechDone("song announcement", a.gen))
        assertEquals(0L, h.brain.suppressPauseUntil)
    }

    @Test fun theSongAnnouncementGivesUpWaitingForTheVoiceAfterTwentySeconds() {
        val h = driving { speaking = true; song = DriveBrain.SongRef("T - A", "handle") }
        h.brain.announceSongAfterStart = true
        h.send(Event.StartLoopSucceeded)
        h.advance(2_500 + 500 * 40)
        assertEquals(1, h.all<Command.AnnounceSong>().size)
    }

    @Test fun noSongMeansNothingIsAnnounced() {
        val h = driving()
        h.brain.announceSongAfterStart = true
        h.send(Event.StartLoopSucceeded)
        h.advance(5_000)
        assertTrue(h.all<Command.AnnounceSong>().isEmpty())
    }

    @Test fun aStopSuppressedByOurSpeechIsNotWatchedAtAll() {
        val h = driving()
        h.brain.suppressPauseUntil = h.now + 60_000
        h.ytm(PAUSED)
        assertFalse(h.brain.pendingPause)
        assertTrue(h.all<Command.LogOtherSound>().isEmpty())
    }

    @Test fun aStopLogsWhatElseIsSoundingAndAsksDiagnoseWhetherWeWereTalking() {
        val h = driving()
        h.ytm(PAUSED)
        assertEquals(1, h.all<Command.LogOtherSound>().size)
        h.advance(3_000)
        assertEquals(false, h.w.cluesAskedSuppressed)
    }

    /** 19 Dec 2026, 09:17: play was pressed again and again while Google Assistant and the navigation voice talked. */
    @Test fun theBounceReplayWaitsWhileSomeoneIsTalking() {
        val h = driving { playBounceMs = 2_500L }
        h.ytm(STOPPED); h.advance(3_000); h.advance(8_000); h.ytm(PLAYING)
        h.advance(1_000); h.ytm(PAUSED); h.advance(3_000)
        h.w.blocker = "Google Assistant is talking"
        h.advance(1_500); h.advance(3_000)
        assertTrue("not over someone's voice", h.all<Command.PlayFreshAfterBounce>().isEmpty())
        assertTrue(h.brain.bounceReplayPending)
        h.w.blocker = null
        h.advance(3_000)
        assertEquals("once they are done", 1, h.all<Command.PlayFreshAfterBounce>().size)
    }
}
