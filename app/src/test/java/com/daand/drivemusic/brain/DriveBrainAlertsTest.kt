package com.daand.drivemusic.brain

import com.daand.drivemusic.brain.DriveBrain.AlertGate
import com.daand.drivemusic.brain.DriveBrain.Command
import com.daand.drivemusic.brain.DriveBrain.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Slice 4: car alerts, drive updates and the forecast over the music. */
class DriveBrainAlertsTest {
    private fun driving(config: FakeWorld.() -> Unit = {}): Harness {
        val h = Harness(FakeWorld().apply { greetingEnabled = false; startDelaySec = 3_600; ytmExists = true; apply(config) })
        h.car(true)
        h.advance(1_000)
        h.clear()
        return h
    }
    private fun Harness.alert(a: Any = "OVERHEAT", gen: Int = brain.connectGen) = send(Event.Alert(a, gen))

    @Test fun anAlertIsSaidAndTheMusicSuppressionStartsAndEndsWithTheSpeech() {
        val h = driving { ytm = DriveBrain.STATE_PLAYING; urgent = true }
        h.alert()
        assertTrue(h.logged("OBD: \"text of OVERHEAT\""))
        val c = h.all<Command.SpeakAlert>().single()
        assertTrue(c.urgent)
        assertTrue(h.brain.playingBeforeOwnSpeech)
        assertEquals(h.now + 60_000L, h.brain.suppressPauseUntil)
        h.send(Event.OwnSpeechDone("car alert"))
        assertEquals(0L, h.brain.suppressPauseUntil)
    }

    @Test fun anAlertForAnOlderConnectionIsDropped() {
        val h = driving()
        h.alert(gen = h.brain.connectGen - 1)
        assertTrue(h.all<Command.SpeakAlert>().isEmpty()); assertTrue(h.log.isEmpty())
    }

    @Test fun theSettingsGateSkipsQuietlyOrWithItsLogLine() {
        val h = driving { gate = AlertGate.Skip }
        h.alert()
        assertTrue(h.log.isEmpty()); assertTrue(h.all<Command.SpeakAlert>().isEmpty())
        h.w.gate = AlertGate.SkipWithLog("OBD: battery check prompt skipped - the engine is already running")
        h.alert()
        assertEquals(listOf("OBD: battery check prompt skipped - the engine is already running"), h.log)
    }

    @Test fun anAlertDuringAHoldWaitsForAndroidAutoThreeSecondsAtATimeUpToFortyTimes() {
        val h = driving { obdUp = true }   // with the adapter the hold lasts minutes
        h.car(false)
        h.clear()
        h.alert()
        h.advance(3_000 * 39)
        assertTrue(h.log.none { it.contains("not said") })
        h.advance(3_000)
        assertTrue(h.logged("OBD: 'OVERHEAT' not said - the drive ended"))
    }

    @Test fun anAlertWhenTheDriveIsOverIsNotSaid() {
        val h = driving()
        h.send(Event.IgnitionOff(600_000L))
        h.clear()
        h.alert(gen = h.brain.connectGen)
        assertTrue(h.logged("OBD: 'OVERHEAT' not said - the drive ended"))
    }

    @Test fun anAlertCameBackWithAndroidAutoIsSaidAfterTheWait() {
        val h = driving()
        h.car(false)
        h.alert()
        h.advance(6_000)
        h.car(true)
        h.advance(3_000)
        assertEquals(1, h.all<Command.SpeakAlert>().size)
    }

    @Test fun anAlertWaitingForItsMomentSurvivesAShortDropButNotTheNextDrive() {
        val h = driving { blocker = "a call"; urgent = true }
        h.alert()
        h.car(false); h.advance(3_000); h.car(true)
        h.w.blocker = null
        h.advance(15_000)
        assertEquals("still the same drive", 1, h.all<Command.SpeakAlert>().size)

        val next = driving { blocker = "a call"; urgent = true }
        next.alert()
        next.send(Event.IgnitionOff(600_000L))
        next.w.blocker = null
        next.car(false); next.car(true)
        next.advance(60_000)
        assertTrue("last drive's news", next.all<Command.SpeakAlert>().isEmpty())
    }

    @Test fun aTimelyAlertWaitsBehindTheGreetingEveryThreeSecondsThenSaysItOrGivesUp() {
        val h = driving { blocker = "something else is speaking"; timely = true }
        h.alert()
        h.advance(3_000 * 5)
        assertTrue(h.all<Command.SpeakAlert>().isEmpty())
        h.w.blocker = null
        h.advance(3_000)
        assertEquals(1, h.all<Command.SpeakAlert>().size)

        val moving = driving { blocker = "x"; timely = true; speed = 6 }
        moving.alert()
        assertTrue(moving.logged("OBD: 'OVERHEAT' skipped - you're already driving"))

        val late = driving { blocker = "x"; timely = true }
        late.alert()
        late.advance(3_000 * 61)
        assertTrue(late.logged("OBD: 'OVERHEAT' no longer useful - skipped"))
    }

    @Test fun anAlertWithoutAMomentRetriesEveryTwoMinutesOrFifteenSecondsIfUrgentTwentyTimes() {
        val calm = driving { blocker = "phone is ringing" }
        calm.alert()
        calm.advance(119_999); assertTrue(calm.all<Command.SpeakAlert>().isEmpty())
        calm.w.blocker = null; calm.advance(1)
        assertEquals(1, calm.all<Command.SpeakAlert>().size)

        val rush = driving { blocker = "phone is ringing"; urgent = true }
        rush.alert()
        rush.advance(15_000 * 21)
        rush.w.blocker = null
        rush.advance(15_000 * 5)
        assertTrue(rush.all<Command.SpeakAlert>().isEmpty())   // gave up after 20 attempts
        val fresh = driving { blocker = "x"; urgent = true }
        fresh.alert(); fresh.advance(15_000 * 10); fresh.w.blocker = null; fresh.advance(15_000)
        assertEquals(1, fresh.all<Command.SpeakAlert>().size)
    }

    // ---------------------------------------------------------------- drive updates

    @Test fun anUpdateIsSpokenAtOnceWhenNoQuestionIsAsked() {
        val h = driving { ytm = DriveBrain.STATE_PLAYING }
        h.send(Event.UpdateFound("found", h.brain.connectGen))
        assertEquals(Command.SpeakUpdate("found", true), h.cmds.single())
        assertEquals(h.now + 90_000L, h.brain.suppressPauseUntil)
        assertTrue(h.brain.playingBeforeOwnSpeech)
    }

    @Test fun anUpdateAsksFirstWhenTheSettingSaysSoAndTheAnswerDecides() {
        val h = driving { askBeforeUpdates = true }
        h.send(Event.UpdateFound("found", h.brain.connectGen))
        assertEquals(Command.AskUpdate("found", h.brain.connectGen), h.cmds.single())
        h.clear()
        h.send(Event.UpdateAnswered("found", h.brain.connectGen, yes = true))
        assertEquals(Command.SpeakUpdate("found", false), h.cmds.single())
        h.clear()
        h.send(Event.UpdateAnswered("found", h.brain.connectGen, yes = false))
        assertEquals(Command.DeclineUpdate, h.cmds.single())
        h.clear()
        h.send(Event.UpdateAnswered("found", h.brain.connectGen - 1, yes = true))
        assertTrue(h.cmds.isEmpty())
    }

    @Test fun anUpdateWaitsTwoMinutesAtATimeFiveTimesThenIsDropped() {
        val h = driving { blocker = "Google Assistant is talking" }
        h.send(Event.UpdateFound("f", h.brain.connectGen))
        assertTrue(h.logged("UPDATE: waiting - Google Assistant is talking"))
        h.advance(5 * 120_000L)
        assertEquals(5, h.log.count { it == "UPDATE: waiting - Google Assistant is talking" })
        assertTrue(h.logged("UPDATE: dropped - Google Assistant is talking for too long"))
        assertTrue(h.all<Command.SpeakUpdate>().isEmpty() && h.all<Command.AskUpdate>().isEmpty())
    }

    @Test fun anUpdateWaitsWhileTheWelcomeOrAQuestionIsOn() {
        val h = driving { busy = true }
        h.send(Event.UpdateFound("f", h.brain.connectGen))
        assertTrue(h.logged("UPDATE: waiting - something else is speaking"))
        h.w.busy = false
        h.advance(120_000)
        assertEquals(1, h.all<Command.SpeakUpdate>().size)
    }

    // ---------------------------------------------------------------- the forecast over the music

    @Test fun theForecastWaitsForTheVoiceThenSpeaksOverTheMusic() {
        val h = driving { speaking = true }
        h.send(Event.SayOverMusic("rain at 5", "Weather", "forecast"))
        h.advance(500 * 39); assertTrue(h.all<Command.SpeakOverMusic>().isEmpty())
        h.w.speaking = false
        h.advance(500)
        assertEquals(Command.SpeakOverMusic("rain at 5", "Weather", "forecast"), h.cmds.single())
        assertEquals(h.now + 90_000L, h.brain.suppressPauseUntil)
    }

    @Test fun theForecastGivesUpWaitingAfterTwentySecondsAndStillSpeaks() {
        val h = driving { speaking = true }
        h.send(Event.SayOverMusic("t", "T", "w"))
        h.advance(500 * 41)
        assertEquals(1, h.all<Command.SpeakOverMusic>().size)
    }

    @Test fun theForecastRightAfterTheFirstStartCountsTheMusicAsPlaying() {
        val h = driving()
        h.brain.firstStartAt = h.now - 10_000
        h.send(Event.SayOverMusic("t", "T", "w"))
        assertTrue(h.brain.playingBeforeOwnSpeech)
        val later = driving()
        later.brain.firstStartAt = later.now - 60_000
        later.send(Event.SayOverMusic("t", "T", "w"))
        assertFalse(later.brain.playingBeforeOwnSpeech)
    }

    @Test fun theForecastIsDroppedWhenTheCarIsGone() {
        val h = driving()
        h.car(false); h.clear()
        h.send(Event.SayOverMusic("t", "T", "w"))
        assertTrue(h.cmds.isEmpty())
    }
}
