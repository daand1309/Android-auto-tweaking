package com.daand.drivemusic.brain

import com.daand.drivemusic.DriveHold
import com.daand.drivemusic.RustEngine
import com.daand.drivemusic.brain.DriveBrain.Command
import com.daand.drivemusic.brain.DriveBrain.Event
import com.daand.drivemusic.brain.DriveBrain.Tm
import com.daand.drivemusic.obd.RustCar.In
import com.daand.drivemusic.obd.RustCar.Out

/**
 * The drive's brain in Rust (rust/engine/src/brain), [DriveBrain]'s twin. Rust decides; what it wants to know it asks [w].
 * The things it can't look into (an alert, an update, a song) cross as their place in a list that lasts one [on].
 * (rust/engine/src/brain/wire.rs is the other end of the bytes.)
 */
class RustBrain(private val w: DriveBrain.World) {
    /** Where Rust left off; empty = a new brain. */
    var state = ByteArray(0)
    private val things = ArrayList<Any>()

    @Synchronized
    fun on(event: Event, nowMs: Long): List<Command> {
        things.clear()
        val question = Out().apply { long(nowMs); long(DriveHold.holdWithoutObdMs); event(event) }.bytes()
        val answer = In(RustEngine.brainOn(this, state, question))
        val commands = answer.all { command() }
        state = answer.rest()
        return commands
    }

    /** Rust's questions, by the numbers in `World` (rust/engine/src/brain/mod.rs). */
    fun ask(what: Int, arg: Int): ByteArray = Out().apply {
        when (what) {
            0 -> yes(w.autoOpenDriveMode)
            1 -> yes(w.autoStart)
            2 -> yes(w.greetingEnabled)
            3 -> int(w.startDelaySec)
            4 -> yes(w.radioWasOn)
            5 -> yes(w.radioResume)
            6 -> yes(w.announceSong)
            7 -> yes(w.pauseOnDisconnect)
            8 -> long(w.lastGreetingAt)
            9 -> long(w.updateMidDriveAt)
            10 -> long(w.wallMs())
            11 -> maybe(w.ytmState(), ::int)
            12 -> maybe(w.freshYtmState(), ::int)
            13 -> yes(w.ytmFound())
            14 -> maybe(w.otherAppPlaying(), ::text)
            15 -> maybe(w.currentSong()) { text(it.label); thing(it) }
            16 -> yes(w.driveModeOnScreen())
            17 -> yes(w.obdConnected())
            18 -> long(w.obdEcuSilentMs())
            19 -> yes(w.obdAdapterSeen())
            20 -> long(w.obdCarOffForMs())
            21 -> yes(w.autoResume)
            22 -> int(w.resumeDelaySec)
            23 -> long(w.startBounceMs)
            24 -> long(w.playBounceMs)
            25 -> yes(w.radioOn())
            26 -> yes(w.askBeforeUpdates)
            27 -> when (val gate = w.alertGate(things[arg])) {
                DriveBrain.AlertGate.Go -> int(0)
                DriveBrain.AlertGate.Skip -> int(1)
                is DriveBrain.AlertGate.SkipWithLog -> { int(2); text(gate.text) }
            }
            28 -> text(w.alertKind(things[arg]))
            29 -> yes(w.alertTimely(things[arg]))
            30 -> yes(w.alertUrgent(things[arg]))
            31 -> text(w.alertText(things[arg]))
            32 -> int(w.obdSpeedKmh())
            33 -> yes(w.otherSpeaking())
            34 -> maybe(w.resumeBlocker(), ::text)
            35 -> all(w.diagnose(arg != 0), ::text)
            36 -> yes(w.voiceSpeaking())
            37 -> yes(w.silenceUnexplained())
            else -> error("no question $what")
        }
    }.bytes()

    private fun <T : Any> Out.maybe(v: T?, each: (T) -> Unit) { yes(v != null); v?.let(each) }
    private fun Out.thing(it: Any) { int(things.size); things.add(it) }

    private fun Out.tm(t: Tm) {
        when (t) {
            Tm.MusicMinute -> int(0)
            Tm.MusicWatch -> int(1)
            Tm.DriveUpdate -> int(2)
            Tm.IgnitionCheck -> int(3)
            Tm.HoldCheck -> int(4)
            Tm.CarCheck -> int(5)
            Tm.HeldPlay -> int(6)
            Tm.HeldRadio -> int(7)
            Tm.HeldStart -> int(8)
            is Tm.Greet -> { int(9); int(t.gen); maybe(t.other, ::text) }
            is Tm.StartAction -> { int(10); int(t.gen); maybe(t.other, ::text) }
            is Tm.DriveModeCheck -> { int(11); int(t.gen); yes(t.opened) }
            Tm.PendingPause -> int(12)
            Tm.Resume -> int(13)
            is Tm.BounceReplay -> { int(14); int(t.gen); int(t.waits) }
            Tm.OwnSpeechCheck -> int(15)
            is Tm.AlertRetry -> { int(16); thing(t.alert); int(t.gen); int(t.attempt) }
            is Tm.DeliverUpdate -> { int(17); thing(t.found); int(t.gen); int(t.attempt) }
            is Tm.SayOverMusic -> { int(18); text(t.text); text(t.title); text(t.what); int(t.waited) }
            is Tm.SongAnnounce -> { int(19); int(t.gen); int(t.waits) }
        }
    }

    private fun Out.event(e: Event) {
        when (e) {
            is Event.CarState -> { int(0); yes(e.connected); text(e.name); maybe(e.firstOverride, ::yes) }
            is Event.Timer -> { int(1); tm(e.timer) }
            is Event.IgnitionOff -> { int(2); long(e.silentMs) }
            is Event.EndDrive -> { int(3); text(e.reason) }
            Event.DriveModeOnScreen -> int(4)
            Event.ScreenOff -> int(5)
            Event.AdapterLinked -> int(6)
            is Event.CarCheckAnswer -> { int(7); yes(e.connected); text(e.name) }
            is Event.WelcomeDone -> { int(8); int(e.gen); yes(e.pausedForWelcome); maybe(e.other, ::text) }
            is Event.YtmState -> { int(9); int(e.prev); int(e.s); maybe(e.errorMessage, ::text) }
            Event.StartLoopSucceeded -> int(10)
            Event.StartLoopEnded -> int(11)
            Event.UserPause -> int(12)
            Event.UserPlay -> int(13)
            is Event.Alert -> { int(14); thing(e.alert); int(e.gen) }
            is Event.UpdateFound -> { int(15); thing(e.found); int(e.gen) }
            is Event.UpdateAnswered -> { int(16); thing(e.found); int(e.gen); yes(e.yes) }
            is Event.SayOverMusic -> { int(17); text(e.text); text(e.title); text(e.what) }
            is Event.OwnSpeechDone -> { int(18); text(e.what); maybe(e.gen, ::int) }
            is Event.StartMusic -> { int(19); text(e.reason); long(e.delayMs); yes(e.requireCar) }
        }
    }

    // (Kotlin works out arguments in the order they are written.)
    private fun In.tm(): Tm = when (val n = int()) {
        0 -> Tm.MusicMinute
        1 -> Tm.MusicWatch
        2 -> Tm.DriveUpdate
        3 -> Tm.IgnitionCheck
        4 -> Tm.HoldCheck
        5 -> Tm.CarCheck
        6 -> Tm.HeldPlay
        7 -> Tm.HeldRadio
        8 -> Tm.HeldStart
        9 -> Tm.Greet(int(), maybe { text() })
        10 -> Tm.StartAction(int(), maybe { text() })
        11 -> Tm.DriveModeCheck(int(), yes())
        12 -> Tm.PendingPause
        13 -> Tm.Resume
        14 -> Tm.BounceReplay(int(), int())
        15 -> Tm.OwnSpeechCheck
        16 -> Tm.AlertRetry(things[int()], int(), int())
        17 -> Tm.DeliverUpdate(things[int()], int(), int())
        18 -> Tm.SayOverMusic(text(), text(), text(), int())
        19 -> Tm.SongAnnounce(int(), int())
        else -> error("no timer $n")
    }

    private fun <T> In.maybe(each: In.() -> T): T? = if (yes()) each() else null
    private fun In.song() = things[int()] as DriveBrain.SongRef

    private fun In.command(): Command = when (val n = int()) {
        0 -> Command.Log(text())
        1 -> Command.After(tm(), long(), yes())
        2 -> Command.Cancel(tm())
        3 -> Command.SetLastCarState(text())
        4 -> Command.ObdCarScreen(yes())
        5 -> Command.ClearUpdateMidDrive
        6 -> Command.RadioWasOnOff
        7 -> Command.RadioWasOnFromPlayer
        8 -> Command.RadioWasOnIfPlaying
        9 -> Command.RadioStop(text())
        10 -> Command.RadioPlayLast
        11 -> Command.ResetDiagnostics
        12 -> Command.LogEnvironment
        13 -> Command.ParkingClear
        14 -> Command.ParkingRememberDropSpot
        15 -> Command.ParkingForgetDropSpot
        16 -> Command.NewDriveUpdates
        17 -> Command.MarkDataStart
        18 -> Command.ClearAdapterReminder
        19 -> Command.StartObd
        20 -> Command.ApplyConnectVolume
        21 -> Command.AskCarState
        22 -> Command.OpenDriveMode(yes(), int())
        23 -> Command.PostDriveModeNotification
        24 -> Command.CancelDriveModeNotification
        25 -> Command.CloseDriveMode
        26 -> Command.BriefingEnd
        27 -> Command.UpdatePromptCancel
        28 -> Command.DisconnectMusicBrowser
        29 -> Command.WrapUp(long(), int(), int(), text())
        30 -> Command.VoiceStop(text())
        31 -> Command.WelcomeCancel(text())
        32 -> Command.Welcome(maybe { song() }, int(), yes(), maybe { text() })
        33 -> Command.PauseMusic
        34 -> Command.PauseMusicFresh
        35 -> Command.PlayMusicController
        36 -> Command.BeginStart(text(), long(), yes())
        37 -> Command.CancelStart
        38 -> Command.LogOtherSound
        39 -> Command.PlayFreshAfterBounce
        40 -> Command.AnnounceSong(song().handle, int())
        41 -> Command.CheckDriveUpdates
        42 -> Command.LogMusicStatus
        43 -> Command.SpeakAlert(text(), yes())
        44 -> Command.SpeakUpdate(things[int()], yes())
        45 -> Command.AskUpdate(things[int()], int())
        46 -> Command.DeclineUpdate
        47 -> Command.SpeakOverMusic(text(), text(), text())
        else -> error("no command $n")
    }
}
