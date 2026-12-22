package com.daand.drivemusic.brain

import com.daand.drivemusic.CarCheck
import com.daand.drivemusic.DriveHold
import com.daand.drivemusic.DriveUpdates
import com.daand.drivemusic.MusicStatus
import com.daand.drivemusic.ResumeToggle
import com.daand.drivemusic.StartRules

/**
 * What the drive does, decided in plain Kotlin: events in, commands out, time passed in (never read).
 * The service ([com.daand.drivemusic.DriveMonitorService]) is the adapter: Android callbacks become [Event]s,
 * the [Command]s that come back are done with the real functions (log, speak, press play, post a timer).
 *
 * Rules for this file: no Android imports; every DriveLog line is a [Command.Log] with the old text, byte
 * for byte (the owner reads those logs, the emulator tests match them); every delay is the old delay.
 * Questions about the world (what is YouTube Music doing, is a call going) go through [World]; the answer
 * is read at the moment the old code read it. [on] is not re-entrant on purpose: the service runs the
 * returned commands in order, and a command may send the next event (e.g. a stopped voice finishing).
 */
class DriveBrain(private val w: World) {

    // ---------------------------------------------------------------------------------------- timers

    /** Delayed work. The service posts it on its handler and sends [Event.Timer] when it fires. */
    sealed class Tm {
        object MusicMinute : Tm()
        object MusicWatch : Tm()
        object DriveUpdate : Tm()
        object IgnitionCheck : Tm()
        object HoldCheck : Tm()
        object CarCheck : Tm()
        /** Android Auto came back after we paused at the drop: put the music back (5 s). */
        object HeldPlay : Tm()
        /** ...the radio was on (3 s). */
        object HeldRadio : Tm()
        /** ...the music had not started yet (3 s). */
        object HeldStart : Tm()
        /** The greeting, [gen] = the connection it was set up for, [other] = who was playing then. */
        data class Greet(val gen: Int, val other: String?) : Tm()
        data class StartAction(val gen: Int, val other: String?) : Tm()
        /** One look, a moment after asking for Drive Mode: did it come up? */
        data class DriveModeCheck(val gen: Int, val opened: Boolean) : Tm()
        /** A stop is waiting out its grace (3 s, 12 s for an ERROR) before it counts as a pause. */
        object PendingPause : Tm()
        /** Auto-resume: waiting for its delay, then for calls/Assistant/other apps to be over. */
        object Resume : Tm()
        /** Play again 1.5 s after YouTube Music undid a play. */
        data class BounceReplay(val gen: Int, val waits: Int = 0) : Tm()
        /** One look, after our own voice finished, at whether the music is still on. */
        object OwnSpeechCheck : Tm()
        /** A car alert that has waited ([attempt] times) for its moment. */
        data class AlertRetry(val alert: Any, val gen: Int, val attempt: Int) : Tm()
        /** A drive update (weather / news) waiting for the voice to be free. */
        data class DeliverUpdate(val found: Any, val gen: Int, val attempt: Int) : Tm()
        /** The forecast you asked for, waiting for the voice ([waited] half-seconds so far). */
        data class SayOverMusic(val text: String, val title: String, val what: String, val waited: Int) : Tm()
        /** "Now playing ..." after the start; [waits] = how often it waited for the voice. */
        data class SongAnnounce(val gen: Int, val waits: Int) : Tm()
    }

    // --------------------------------------------------------------------------------------- events

    sealed class Event {
        /** Android Auto / Automotive said [connected]; [name] is the log text. [firstOverride]: test hook for "first event". */
        data class CarState(val connected: Boolean, val name: String, val firstOverride: Boolean? = null) : Event()
        data class Timer(val timer: Tm) : Event()
        /** The ignition check (or a test) decided the car has been off for [silentMs]. */
        data class IgnitionOff(val silentMs: Long) : Event()
        /** Wrap the drive up now (the monitor is being stopped while a drive is on hold). */
        data class EndDrive(val reason: String) : Event()
        object DriveModeOnScreen : Event()
        object ScreenOff : Event()
        /** The OBD adapter connected (it powers on with the ignition, before Android Auto says anything). */
        object AdapterLinked : Event()
        /** Android Auto answered the direct question: [connected] and what to call it. */
        data class CarCheckAnswer(val connected: Boolean, val name: String) : Event()
        /** The welcome has been said (or dropped). */
        data class WelcomeDone(val gen: Int, val pausedForWelcome: Boolean, val other: String?) : Event()
        /** YouTube Music's playback state changed from [prev] to [s] (already filtered: they differ). */
        data class YtmState(val prev: Int, val s: Int, val errorMessage: String?) : Event()
        /** The start loop (the service's) found the music playing. */
        object StartLoopSucceeded : Event()
        /** The start loop stopped without success (gave up, or the car went away). */
        object StartLoopEnded : Event()
        /** You pressed pause / play / next / previous on a car screen. */
        object UserPause : Event()
        object UserPlay : Event()
        /** The OBD health check has something to say, for connection [gen]. */
        data class Alert(val alert: Any, val gen: Int) : Event()
        /** The update check found something (weather / news) for connection [gen]. */
        data class UpdateFound(val found: Any, val gen: Int) : Event()
        /** You answered the "may I read the update?" question. */
        data class UpdateAnswered(val found: Any, val gen: Int, val yes: Boolean) : Event()
        /** Say [text] over the music (the forecast you asked for). */
        data class SayOverMusic(val text: String, val title: String, val what: String) : Event()
        /** Our own voice finished ([what] goes in the log); [gen] != null: only if that connection is still the one. */
        data class OwnSpeechDone(val what: String, val gen: Int? = null) : Event()
        /** Start the music (the service's own start loop runs it): from the car screen, the greeting, a watchdog... */
        data class StartMusic(val reason: String, val delayMs: Long = 0L, val requireCar: Boolean = true) : Event()
    }

    // ------------------------------------------------------------------------------------- commands

    sealed class Command {
        data class Log(val text: String) : Command()
        data class After(val timer: Tm, val ms: Long, val replace: Boolean = true) : Command()
        data class Cancel(val timer: Tm) : Command()

        // settings and bookkeeping the app keeps
        data class SetLastCarState(val value: String) : Command()
        data class ObdCarScreen(val connected: Boolean) : Command()
        object ClearUpdateMidDrive : Command()
        object RadioWasOnOff : Command()
        /** `prefs.radioWasOn = RadioPlayer.onOrJustLost()` */
        object RadioWasOnFromPlayer : Command()
        /** `if (RadioPlayer.onOrJustLost()) prefs.radioWasOn = true` */
        object RadioWasOnIfPlaying : Command()
        data class RadioStop(val why: String) : Command()
        object RadioPlayLast : Command()

        // the car and the drive
        object ResetDiagnostics : Command()
        object LogEnvironment : Command()
        object ParkingClear : Command()
        object ParkingRememberDropSpot : Command()
        object ParkingForgetDropSpot : Command()
        object NewDriveUpdates : Command()
        object MarkDataStart : Command()
        object ClearAdapterReminder : Command()
        object StartObd : Command()
        object ApplyConnectVolume : Command()
        object AskCarState : Command()
        data class OpenDriveMode(val afterScreenOff: Boolean, val gen: Int) : Command()
        object PostDriveModeNotification : Command()
        object CancelDriveModeNotification : Command()
        object CloseDriveMode : Command()
        object BriefingEnd : Command()
        object UpdatePromptCancel : Command()
        object DisconnectMusicBrowser : Command()
        /** Everything `endDrive` does after the log line: RDW, last-drive text, parking, data, OBD stop. */
        data class WrapUp(val mins: Long, val pauses: Int, val resumes: Int, val lastPauseClue: String) : Command()

        // voice and music
        data class VoiceStop(val why: String) : Command()
        data class WelcomeCancel(val why: String) : Command()
        data class Welcome(val song: SongRef?, val gen: Int, val pausedForWelcome: Boolean, val other: String?) : Command()
        /** Press pause on the controller the app holds. */
        object PauseMusic : Command()
        /** Press pause on a fresh look at the sessions. */
        object PauseMusicFresh : Command()
        object PlayMusicController : Command()
        data class BeginStart(val reason: String, val delayMs: Long, val requireCar: Boolean) : Command()
        object CancelStart : Command()
        object LogOtherSound : Command()
        /** Press play on a fresh look at the sessions, if there is one (quietly). */
        object PlayFreshAfterBounce : Command()
        data class AnnounceSong(val song: Any, val gen: Int) : Command()
        object CheckDriveUpdates : Command()
        /** The once-a-minute "is there music?" line. */
        object LogMusicStatus : Command()
        /** Say a car alert ([urgent]: with the briefing card). Ends with [Event.OwnSpeechDone]("car alert"). */
        data class SpeakAlert(val text: String, val urgent: Boolean) : Command()
        data class SpeakUpdate(val found: Any, val withIntro: Boolean) : Command()
        data class AskUpdate(val found: Any, val gen: Int) : Command()
        object DeclineUpdate : Command()
        data class SpeakOverMusic(val text: String, val title: String, val what: String) : Command()
    }

    sealed class AlertGate {
        object Go : AlertGate()
        object Skip : AlertGate()
        data class SkipWithLog(val text: String) : AlertGate()
    }

    /** A song, as the brain sees it: the text for the log and the real thing for the speaker. */
    class SongRef(val label: String, val handle: Any)

    /** What the brain asks of the world. Implemented by the service; a fake in the tests. */
    interface World {
        val autoOpenDriveMode: Boolean
        val autoStart: Boolean
        val greetingEnabled: Boolean
        val startDelaySec: Int
        val radioWasOn: Boolean
        val radioResume: Boolean
        val announceSong: Boolean
        val pauseOnDisconnect: Boolean
        val lastGreetingAt: Long
        val updateMidDriveAt: Long
        fun wallMs(): Long
        /** YouTube Music's state as the app's own controller reports it (or a fresh look), null = no player. */
        fun ytmState(): Int?
        /** A fresh look at the sessions only (what `findYtm()` does). */
        fun freshYtmState(): Int?
        fun ytmFound(): Boolean
        fun otherAppPlaying(): String?
        fun currentSong(): SongRef?
        fun driveModeOnScreen(): Boolean
        fun obdConnected(): Boolean
        fun obdEcuSilentMs(): Long
        fun obdAdapterSeen(): Boolean
        fun obdCarOffForMs(): Long
        val autoResume: Boolean
        val resumeDelaySec: Int
        /** The tests set these to 0 (see DriveMonitorService). */
        val startBounceMs: Long
        val playBounceMs: Long
        fun radioOn(): Boolean
        val askBeforeUpdates: Boolean
        /** What a car alert needs before it may be said: nothing, a quiet skip, or a skip with a log line. */
        fun alertGate(alert: Any): AlertGate
        fun alertKind(alert: Any): String
        fun alertTimely(alert: Any): Boolean
        fun alertUrgent(alert: Any): Boolean
        fun alertText(alert: Any): String
        fun obdSpeedKmh(): Int
        /** The welcome or an update question is on (so a new thing waits). */
        fun otherSpeaking(): Boolean
        /** A reason not to resume right now (call, Assistant, another app), or null. */
        fun resumeBlocker(): String?
        /** Clues about why the music just paused ([suppressed]: our own speech is on). */
        fun diagnose(suppressed: Boolean): List<String>
        fun voiceSpeaking(): Boolean
        /** Music is silent and nothing explains it ([MusicStatus.unexplainedSilence] on the service's facts). */
        fun silenceUnexplained(): Boolean
    }

    // ------------------------------------------------------------------------------------- the state
    // (see the table in docs/FOUNDATIONS_PLAN.md; public while the legacy parts of the service still read it)

    var carConnected = false
    var connectGen = 0
    var firstCarEvent = true
    var carConnectedAt = 0L
    var holdingSince = 0L
    var driveEnded = false
    var reconnectedAt = 0L
    var pausedAtDrop = false
    /** A stop this close before Android Auto drops counts as the drop's. */
    private val DROP_STOP_MS = 2_000L
    var musicStartedThisDrive = false
    var carOffLogged = false
    var carCheckSince = 0L
    var driveModeOffered = false
    var lastDriveModePostAt = 0L
    var driveModeRetries = 0
    var driveModeOfferedAt = 0L
    var driveModeShown = false
    var announceSongAfterStart = false
    var suppressPauseUntil = 0L

    var lastStartedAt = 0L
    var bounceRetried = false
    var firstStartAt = 0L
    var quickRestarts = 0
    var bounceRetryPending = false
    var pausesThisDrive = 0
    var resumesThisDrive = 0
    var briefInterruptions = 0
    var lastPauseClue = ""
    var unexplainedPauseAt = 0L
    var lastAutoResumeAt = 0L
    var userPausedViaUi = false
    var resumeThisDrive: Boolean? = null
    val resumeTimes = ArrayDeque<Long>()
    var selfRecoveredAt = 0L
    var premiumHintGiven = false
    var premiumResetTried = false
    var lastPlayingAt = 0L
    var lastStopAt = 0L
    var lastStopState = STATE_NONE
    val bounceTimes = ArrayDeque<Long>()
    var watchSilentLooks = 0
    val watchPlays = ArrayDeque<Long>()
    var watchGaveUpTold = false
    var startActive = false
    var pendingPause = false
    var resumePending = false
    var resumeWaits = 0
    var bounceReplayPending = false
    var playingBeforeOwnSpeech = false
    var ownSpeechEndedAt = 0L
    var ownSpeechWhat = ""
    var ownSpeechGen = 0

    val inDrive get() = carConnected || holdingSince > 0

    // ------------------------------------------------------------------------------ the one entry

    private var now = 0L
    private var out = ArrayList<Command>()

    @Synchronized
    fun on(event: Event, nowMs: Long): List<Command> {
        now = nowMs
        out = ArrayList()
        when (event) {
            is Event.CarState -> {
                if (event.firstOverride != null) firstCarEvent = event.firstOverride
                onCarState(event.connected, event.name)
            }
            is Event.Timer -> onTimer(event.timer)
            is Event.IgnitionOff -> ignitionOff(event.silentMs)
            is Event.EndDrive -> endDrive(event.reason)
            Event.DriveModeOnScreen -> driveModeShown = true
            Event.ScreenOff -> onScreenOff()
            Event.AdapterLinked -> if (!driveEnded) offerDriveMode("adapter connected")
            is Event.CarCheckAnswer -> {
                if (!carConnected && carCheckSince > 0) {
                    log("CAR: Android Auto is connected (asked it directly) - its announcement never came; carrying on")
                    onCarState(event.connected, event.name)
                }
            }
            is Event.WelcomeDone -> onWelcomeDone(event)
            is Event.StartMusic -> startMusic(event.reason, event.delayMs, event.requireCar)
            is Event.YtmState -> onYtmState(event.prev, event.s, event.errorMessage)
            Event.StartLoopSucceeded -> { startActive = false; onMusicStarted() }
            Event.StartLoopEnded -> startActive = false
            Event.UserPause -> userPausedViaUi = true
            Event.UserPlay -> userPausedViaUi = false
            is Event.Alert -> onAlert(event.alert, event.gen, 0)
            is Event.UpdateFound -> deliverUpdate(event.found, event.gen, 0)
            is Event.UpdateAnswered -> {
                if (!carConnected || event.gen != connectGen) return out
                emit(if (event.yes) Command.SpeakUpdate(event.found, withIntro = false) else Command.DeclineUpdate)
            }
            is Event.SayOverMusic -> sayOverMusic(event.text, event.title, event.what, 0)
            is Event.OwnSpeechDone -> if (event.gen == null || event.gen == connectGen) ownSpeechDone(event.what)
        }
        return out
    }

    private fun log(text: String) { out.add(Command.Log(text)) }
    private fun emit(c: Command) { out.add(c) }
    private fun after(t: Tm, ms: Long, replace: Boolean = true) { out.add(Command.After(t, ms, replace)) }
    private fun cancel(t: Tm) { out.add(Command.Cancel(t)) }

    private fun onTimer(t: Tm) {
        when (t) {
            Tm.MusicMinute -> {
                if (!inDrive || driveEnded) return
                emit(Command.LogMusicStatus)
                after(Tm.MusicMinute, MusicStatus.EVERY_MS)
            }
            Tm.MusicWatch -> musicWatch()
            Tm.DriveUpdate -> {
                if (!carConnected) return
                emit(Command.CheckDriveUpdates)
                after(Tm.DriveUpdate, DriveUpdates.INTERVAL_MS)
            }
            Tm.IgnitionCheck -> ignitionCheck()
            Tm.HoldCheck -> holdCheck()
            Tm.CarCheck -> carCheck()
            Tm.HeldPlay -> if (carConnected) { emit(Command.PlayMusicController); log("Music resumed after Android Auto came back") }
            Tm.HeldRadio -> if (carConnected && !w.radioOn()) {
                emit(Command.RadioWasOnOff)
                log("START: the radio was on before Android Auto dropped - back on")
                emit(Command.RadioPlayLast)
            }
            Tm.HeldStart -> if (carConnected) startMusic("Android Auto came back")
            is Tm.Greet -> greet(t.gen, t.other)
            is Tm.StartAction -> startAction(t.gen, t.other)
            Tm.PendingPause -> {
                pendingPause = false
                if (w.ytmState() != STATE_PLAYING) onConfirmedPause()
            }
            Tm.Resume -> resumeTimer()
            is Tm.BounceReplay -> {
                bounceReplayPending = false
                if (!carConnected || t.gen != connectGen || userPausedViaUi || w.radioOn()) return
                if (!w.ytmFound()) return
                if (w.freshYtmState() == STATE_PLAYING) return
                // Never over a call, Assistant or the navigation voice, like the normal resume. After ~15 min: leave it.
                val blocker = w.resumeBlocker()
                if (blocker != null) {
                    if (t.waits == 0) log("Pressing play again waits - $blocker")
                    if (t.waits < 300) { bounceReplayPending = true; after(t.copy(waits = t.waits + 1), 3_000L, replace = false) }
                    return
                }
                emit(Command.PlayFreshAfterBounce)
            }
            Tm.OwnSpeechCheck -> checkAfterOwnSpeech(ownSpeechWhat, ownSpeechGen)
            is Tm.SongAnnounce -> songAnnounce(t.gen, t.waits)
            is Tm.AlertRetry -> onAlert(t.alert, t.gen, t.attempt)
            is Tm.DeliverUpdate -> deliverUpdate(t.found, t.gen, t.attempt)
            is Tm.SayOverMusic -> sayOverMusic(t.text, t.title, t.what, t.waited)
            is Tm.DriveModeCheck -> {
                if (t.gen != connectGen || driveEnded) return
                if (t.opened && (w.driveModeOnScreen() || driveModeShown)) log("Drive Mode: opened directly")
                else emit(Command.PostDriveModeNotification)
            }
        }
    }

    // ------------------------------------------------------------------ Android Auto comes and goes

    private fun onCarState(nowConnected: Boolean, name: String) {
        // A fresh instance that hears "connected" as its very first event didn't see the car
        // connect: Android just re-delivered the current state on rebind (mid-drive).
        emit(Command.SetLastCarState(name))
        val wasFirstEvent = firstCarEvent
        firstCarEvent = false
        val startedMidDrive = wasFirstEvent && nowConnected
        if (nowConnected == carConnected) return
        carConnected = nowConnected
        emit(Command.ObdCarScreen(nowConnected))
        val gen = ++connectGen
        if (nowConnected) stopCarCheck() else startCarCheck()

        if (nowConnected && holdingSince > 0) {
            resumeHeldDrive(name)
            return
        }
        if (nowConnected) connected(name, gen, wasFirstEvent, startedMidDrive) else dropped()
    }

    private fun connected(name: String, gen: Int, wasFirstEvent: Boolean, startedMidDrive: Boolean) {
        cancel(Tm.MusicMinute)
        after(Tm.MusicMinute, MusicStatus.EVERY_MS)
        cancel(Tm.MusicWatch)
        watchSilentLooks = 0; watchPlays.clear(); watchGaveUpTold = false
        after(Tm.MusicWatch, MusicStatus.WATCH_EVERY_MS)
        carConnectedAt = now
        driveEnded = false
        driveModeShown = false
        driveModeRetries = 0
        carOffLogged = false
        pausesThisDrive = 0
        resumesThisDrive = 0
        briefInterruptions = 0
        premiumHintGiven = false; premiumResetTried = false; selfRecoveredAt = 0L
        bounceTimes.clear(); lastPlayingAt = 0L; lastStopAt = 0L
        emit(Command.ResetDiagnostics)
        cancelPendingPause()
        resumeTimes.clear()
        resumeThisDrive = null
        firstStartAt = 0L; quickRestarts = 0
        lastAutoResumeAt = 0L
        lastPauseClue = ""
        unexplainedPauseAt = 0L
        userPausedViaUi = false
        announceSongAfterStart = false
        musicStartedThisDrive = false
        log("=== CAR: $name ===")
        emit(Command.LogEnvironment)
        emit(Command.ParkingClear)  // you're driving: the old parked spot is no longer where the car is
        emit(Command.NewDriveUpdates)
        emit(Command.MarkDataStart)
        emit(Command.ClearAdapterReminder)   // driving again: last time's reminder is out of date
        emit(Command.StartObd)
        cancel(Tm.DriveUpdate)
        after(Tm.DriveUpdate, DriveUpdates.FIRST_CHECK_MS)
        cancel(Tm.IgnitionCheck)
        after(Tm.IgnitionCheck, IGNITION_CHECK_MS)
        if (w.autoOpenDriveMode) {
            if (startedMidDrive) {
                // Mid-drive service restart: the connection never ended, so Drive Mode was
                // already offered when it did. Don't pop it over the user again.
                log("Drive Mode: monitor started mid-drive - not opening it again")
                driveModeOffered = true
            } else offerDriveMode("Android Auto connected")
        }
        if (wasFirstEvent && w.ytmFound()) {
            // Restarted by our own update, installed mid-drive: the restart stopped the music - put it back on.
            val updatedAt = w.updateMidDriveAt
            if (updatedAt > 0L) {
                emit(Command.ClearUpdateMidDrive)
                if (w.wallMs() - updatedAt in 0L..UPDATE_RESTART_MS) {
                    log("Monitor started mid-drive after an update - putting the music back on")
                    musicStartedThisDrive = true
                    startMusic("after the update", delayMs = 1500L)
                    return
                }
            }
            // The monitor was (re)started by Android in the middle of a drive. Don't touch playback.
            log("Monitor started mid-drive - not changing what's playing")
            return
        }
        emit(Command.ApplyConnectVolume)
        val other = w.otherAppPlaying()
        val recentlyGreeted = w.wallMs() - w.lastGreetingAt < 10 * 60 * 1000L
        when {
            !w.greetingEnabled -> after(Tm.StartAction(gen, other), w.startDelaySec * 1000L, replace = false)
            recentlyGreeted -> {
                log("GREETING: skipped (already greeted in the last 10 min)")
                after(Tm.StartAction(gen, other), w.startDelaySec * 1000L, replace = false)
            }
            else -> after(Tm.Greet(gen, other), w.startDelaySec * 1000L, replace = false)
        }
    }

    /** The delayed start: the greeting is over (or was skipped), now the music. */
    private fun startAction(gen: Int, other: String?) {
        if (gen != connectGen) return  // stale: the car disconnected/reconnected since
        // A greeting cut short at the end of the drive still continues (it has to release what
        // it holds): this is the line that stops it starting the music.
        if (driveEnded) {
            log("START: not starting - the drive is over")
            return
        }
        when {
            !w.autoStart -> log("Auto-start is turned off in settings")
            other != null -> log("START: skipped - $other is already playing, not taking over")
            w.radioWasOn && w.radioResume -> {
                // The radio was on when you parked: that again, not YouTube Music.
                emit(Command.RadioWasOnOff)
                log("START: the radio was on when you parked - starting it again")
                emit(Command.RadioPlayLast)
            }
            else -> startMusic("Android Auto connected")
        }
    }

    private fun greet(gen: Int, other: String?) {
        // Greeting first, then the music (startMusic checks we're still in the car).
        if (!(carConnected && gen == connectGen)) return
        // Radio coming back: no "up first: <YouTube Music song>".
        val song = if (w.radioWasOn && w.radioResume) null else w.currentSong()
        announceSongAfterStart = song == null && w.announceSong && w.autoStart && other == null
        if (song != null) log("Queued song: ${song.label}")
        // If Android Auto auto-started music, pause it so the welcome is heard clearly,
        // and don't count that stop as a pause.
        suppressPauseUntil = now + 90_000L
        val pausedForWelcome = w.ytmState() == STATE_PLAYING
        if (pausedForWelcome) {
            log("GREETING: music already playing (Android Auto auto-start?) - pausing it for the welcome")
            emit(Command.PauseMusic)
        }
        emit(Command.Welcome(song, gen, pausedForWelcome, other))
    }

    private fun onWelcomeDone(e: Event.WelcomeDone) {
        suppressPauseUntil = 0L
        if (!carConnected || e.gen != connectGen) return
        if (e.pausedForWelcome && (!w.autoStart || e.other != null)) {
            // Auto-start won't run, so put back the music we paused for the welcome.
            emit(Command.PlayMusicController)
            log("GREETING: done - resumed the music we paused")
        } else startAction(e.gen, e.other)
    }

    private fun dropped() {
        // Android Auto dropped. Stop what needs the car right now, but don't end the drive yet:
        // a stall + restart reboots the head unit (voltage dip) and Android Auto comes back.
        emit(Command.BriefingEnd)
        emit(Command.UpdatePromptCancel)
        cancel(Tm.DriveUpdate)
        cancel(Tm.IgnitionCheck)
        cancelStart()
        cancelResume()
        cancelPendingPause()
        announceSongAfterStart = false
        suppressPauseUntil = 0L
        emit(Command.CancelDriveModeNotification)
        pausedAtDrop = false
        // The radio is a car thing: off when you leave, whatever the YouTube Music setting says.
        // Android Auto dropping takes the sound a moment before we hear about the drop: count that as on.
        emit(Command.RadioWasOnFromPlayer)
        emit(Command.RadioStop("you left the car (or Android Auto dropped)"))
        // The greeting talks to whoever is in the car, and nobody is. Its continuation still runs -
        // that is where WelcomeAnnouncer releases its busy flag - but it cannot start music:
        // carConnected is false and connectGen moved on.
        emit(Command.VoiceStop("the car disconnected"))
        // ...and if it had not started yet, it never will: the welcome prepares its text first.
        emit(Command.WelcomeCancel("the car disconnected"))
        if (w.pauseOnDisconnect) {
            if (w.freshYtmState() == STATE_PLAYING) {
                emit(Command.PauseMusicFresh)
                pausedAtDrop = true
                log("Paused music because you left the car (or Android Auto dropped)")
            } else if (!userPausedViaUi && lastStopAt >= lastPlayingAt && lastPlayingAt > 0 && now - lastStopAt < DROP_STOP_MS) {
                // YouTube Music often stops itself a moment before we hear of the drop (15 Dec: 0.24 s): same thing.
                pausedAtDrop = true
                log("Music stopped with Android Auto dropping - it comes back with it")
            }
        }
        if (driveEnded) {
            // Already wrapped up (the car was switched off while Android Auto stayed up): there is
            // no drive left to hold, so don't start a reconnect watch that would only end it again.
            holdingSince = 0L
            emit(Command.SetLastCarState("not connected"))
            cancel(Tm.HoldCheck)
            log("CAR: Android Auto dropped after the drive had already ended")
            return
        }
        holdingSince = now
        emit(Command.ParkingRememberDropSpot)  // where the car is NOW (by the time the hold ends you may have walked off)
        emit(Command.SetLastCarState(DriveHold.STATE))
        log("CAR: Android Auto dropped - holding the drive in case it's a stall/restart " +
            if (w.obdConnected()) "(OBD will tell if the ignition is off)" else "(no OBD: waiting ${DriveHold.holdWithoutObdMs / 1000}s)")
        cancel(Tm.HoldCheck)
        after(Tm.HoldCheck, 0L)
    }

    // ------------------------------------------------------------------ backup: ask Android Auto

    private fun startCarCheck() {
        carCheckSince = now
        cancel(Tm.CarCheck)
        after(Tm.CarCheck, CarCheck.EVERY_MS)
    }

    private fun stopCarCheck() { carCheckSince = 0L; cancel(Tm.CarCheck) }

    private fun carCheck() {
        if (carConnected || !CarCheck.keepAsking(now - carCheckSince)) { carCheckSince = 0L; return }
        emit(Command.AskCarState)
        after(Tm.CarCheck, CarCheck.EVERY_MS)
    }

    // ------------------------------------------------------------ stall / head-unit reboot safeguard

    private fun ignitionCheck() {
        if (!carConnected || holdingSince > 0 || driveEnded) return
        val off = w.obdCarOffForMs()
        if (off == 0L) {
            // Back on (or never off): the drive simply continues.
            if (carOffLogged) {
                // A spot remembered while it stood still is not where the car is now: otherwise a
                // short stop would be saved as the parking place at the end of the drive.
                carOffLogged = false
                emit(Command.ParkingForgetDropSpot)
            }
        } else {
            if (!carOffLogged) {
                carOffLogged = true
                log("=== CAR: switched off (the car's computer has been quiet for ${off / 1000}s) ===")
                // Save where the car is standing now: by the time the drive is wrapped up you may
                // have walked off, and a fresh fix then would be the wrong spot.
                emit(Command.ParkingRememberDropSpot)
            }
            if (off >= IGNITION_END_DRIVE_MS) { ignitionOff(off); return }
        }
        after(Tm.IgnitionCheck, IGNITION_CHECK_MS)
    }

    /** Switched off long enough that the drive is over, even though Android Auto never dropped. */
    private fun ignitionOff(silentMs: Long) {
        log("=== CAR: quiet for ${silentMs / 60_000} min - wrapping up the drive (Android Auto stayed connected) ===")
        if (w.pauseOnDisconnect) {
            if (w.freshYtmState() == STATE_PLAYING) {
                emit(Command.PauseMusicFresh)
                log("Paused music because the car was switched off")
            }
        }
        emit(Command.BriefingEnd)
        emit(Command.UpdatePromptCancel)
        cancel(Tm.DriveUpdate)
        cancelStart()
        cancelResume()
        cancelPendingPause()
        announceSongAfterStart = false
        suppressPauseUntil = 0L
        emit(Command.CancelDriveModeNotification)
        carConnected = false   // out of the car: a new drive starts when Android Auto says so again
        connectGen++
        endDrive("ignition is off")
    }

    private fun holdCheck() {
        if (holdingSince == 0L) return
        val since = now - holdingSince
        when (val d = DriveHold.decide(since, w.obdConnected(), w.obdEcuSilentMs(), w.obdAdapterSeen())) {
            is DriveHold.Decision.End -> endDrive(d.reason)
            DriveHold.Decision.Hold -> after(Tm.HoldCheck, 3_000)
        }
    }

    /** Android Auto is back within the hold: same drive, nothing restarts. */
    private fun resumeHeldDrive(name: String) {
        val secs = (now - holdingSince) / 1000
        holdingSince = 0L
        cancel(Tm.HoldCheck)
        emit(Command.SetLastCarState(name))
        log("=== CAR: Android Auto is back after ${secs}s - same drive continues (no new greeting) ===")
        reconnectedAt = now
        after(Tm.DriveUpdate, DriveUpdates.INTERVAL_MS, replace = false)
        // The ignition watcher stopped while the drive was on hold: it has to watch again now.
        cancel(Tm.IgnitionCheck)
        after(Tm.IgnitionCheck, IGNITION_CHECK_MS)
        when {
            pausedAtDrop -> {
                pausedAtDrop = false
                // Give Android Auto a moment to settle, then put the music back.
                after(Tm.HeldPlay, 5_000, replace = false)
            }
            // The radio was on when Android Auto dropped: the radio again, not YouTube Music.
            w.radioWasOn && w.radioResume -> after(Tm.HeldRadio, 3_000, replace = false)
            // Stalled before the music had even started (e.g. during the greeting): start it now.
            !musicStartedThisDrive && w.autoStart && !userPausedViaUi && w.otherAppPlaying() == null ->
                after(Tm.HeldStart, 3_000, replace = false)
        }
    }

    /** You really left (ignition off, or Android Auto stayed away): wrap up the drive. */
    private fun endDrive(reason: String) {
        val alreadyEnded = driveEnded
        driveEnded = true
        // First, before anything below logs "(the drive ended)": whoever reads the state then sees it ended.
        emit(Command.SetLastCarState("not connected"))
        // Whatever is being said belongs to this drive. Stopping also runs the continuation (the
        // WelcomeAnnouncer/media-menu release); startAction refuses the music because driveEnded is
        // set. Idempotent, so the disconnect path and the skip button are not disturbed.
        emit(Command.VoiceStop("the drive ended"))
        emit(Command.WelcomeCancel("the drive ended"))
        // The radio is a car thing too, and it is not only sound: its MediaPlayer holds a partial wake
        // lock, so a radio left running after the ignition goes off keeps playing into an empty car and
        // keeps the phone awake. Remember it was on, so the next drive can bring it back.
        emit(Command.RadioWasOnIfPlaying)
        emit(Command.RadioStop("the drive ended"))
        emit(Command.CloseDriveMode)   // even when it's in the background (it used to wait until you unlocked)
        resumeThisDrive = null   // this drive's auto-resume choice ends with it
        emit(Command.DisconnectMusicBrowser)
        cancel(Tm.OwnSpeechCheck)   // nothing from this drive may fire into the next one
        driveModeOffered = false      // a new drive gets its own pop-up
        // The gap guard is about one drive's burst of requests, not about the clock: drive and park
        // again within three seconds and the next car would have been told "already on its way".
        lastDriveModePostAt = 0L
        driveModeRetries = 0
        driveModeShown = false
        reconnectedAt = 0L
        holdingSince = 0L
        pausedAtDrop = false
        cancel(Tm.HoldCheck)
        cancel(Tm.IgnitionCheck)
        cancel(Tm.MusicMinute)
        cancel(Tm.MusicWatch)
        emit(Command.SetLastCarState("not connected"))
        if (alreadyEnded) return   // wrapped up already: only the state above still needs fixing
        val mins = (now - carConnectedAt) / 60000
        val brief = if (briefInterruptions > 0) ", $briefInterruptions brief blip(s) ignored" else ""
        log("=== CAR: drive ended ($reason) after ${mins} min. Pauses: $pausesThisDrive, auto-resumes: $resumesThisDrive$brief ===")
        emit(Command.WrapUp(mins, pausesThisDrive, resumesThisDrive, lastPauseClue))
    }

    // ------------------------------------------------------------------------------- Drive Mode

    /**
     * Brings Drive Mode up once per drive. Both the adapter and Android Auto announce the car; whichever
     * comes first opens it and the second one is ignored, so it never pops twice.
     */
    private fun offerDriveMode(reason: String) {
        if (!w.autoOpenDriveMode) return
        if (driveModeOffered) {
            log("Drive Mode: already opened for this drive ($reason)")
            return
        }
        driveModeOffered = true
        driveModeOfferedAt = now
        log("Drive Mode: opening ($reason)")
        openDriveMode(false)
    }

    private fun openDriveMode(afterScreenOff: Boolean) {
        // The screen going off right after a connect used to fire a second full-screen request while the
        // first was still being delivered, so Drive Mode started twice (two activities, two ticks).
        if (now - lastDriveModePostAt < DRIVE_MODE_MIN_GAP_MS) {
            log("Drive Mode: request already on its way - not asking again")
            return
        }
        lastDriveModePostAt = now
        emit(Command.OpenDriveMode(afterScreenOff, connectGen))
    }

    private fun onScreenOff() {
        if (!w.autoOpenDriveMode || !driveModeOffered || driveEnded) return
        if (driveModeShown || w.driveModeOnScreen()) return
        if (now - driveModeOfferedAt > DRIVE_MODE_RETRY_WINDOW_MS) return
        if (driveModeRetries >= DRIVE_MODE_RETRIES) return
        driveModeRetries++
        log("Drive Mode: screen went off with Drive Mode not on screen - opening it now")
        openDriveMode(afterScreenOff = true)
    }

    // ----------------------------------------------------------------------------------- the music

    /**
     * The safety net under every other rule (see [MusicStatus.watchdogShouldPlay]): music meant to be on,
     * silent for ~20 s with nothing explaining it -> press play. Not while we speak or before the music has
     * started this drive (the greeting decides when it starts).
     */
    private fun musicWatch() {
        if (!inDrive || driveEnded) return
        runCatching {
            val quietNow = carConnected && musicStartedThisDrive && !w.voiceSpeaking() && now >= suppressPauseUntil &&
                w.silenceUnexplained()
            watchSilentLooks = if (quietNow) watchSilentLooks + 1 else 0
            while (watchPlays.isNotEmpty() && now - watchPlays.first() > MusicStatus.WATCH_WINDOW_MS) watchPlays.removeFirst()
            if (MusicStatus.watchdogShouldPlay(watchSilentLooks, watchPlays.size)) {
                watchPlays.addLast(now); watchSilentLooks = 0; watchGaveUpTold = false
                log("MUSIC: silent ~${MusicStatus.WATCH_SILENT_LOOKS * MusicStatus.WATCH_EVERY_MS / 1000}s with nothing " +
                    "bringing it back - pressing play (watchdog, ${watchPlays.size} of ${MusicStatus.WATCH_MAX} in 10 min)")
                startMusic("watchdog")
            } else if (quietNow && watchPlays.size >= MusicStatus.WATCH_MAX && !watchGaveUpTold) {
                watchGaveUpTold = true
                log("MUSIC: watchdog pressed play ${MusicStatus.WATCH_MAX} times in 10 min - YouTube Music keeps stopping; leaving it for now")
            }
        }
        after(Tm.MusicWatch, MusicStatus.WATCH_EVERY_MS)
    }

    /** Opens YouTube Music and presses play, retrying until it is really playing (the service runs the loop). */
    private fun startMusic(reason: String, delayMs: Long = 0L, requireCar: Boolean = true) {
        cancelStart()
        // The radio is playing: only you (a play button) may switch back to YouTube Music.
        if (w.radioOn() && listOf("play", "voice", "manual").none { it in reason }) { log("START: skipped ($reason) - the radio is on"); return }
        log("START: trying to start YouTube Music ($reason)" + if (delayMs > 0) " in ${delayMs / 1000}s" else "")
        startActive = true
        emit(Command.BeginStart(reason, delayMs, requireCar))
    }

    /** Called once when a start attempt succeeds: announces the song if the greeting couldn't. */
    private fun onMusicStarted() {
        if (!announceSongAfterStart) return
        announceSongAfterStart = false
        // Give the player a moment to publish the track info, then announce it.
        after(Tm.SongAnnounce(connectGen, 0), 2_500, replace = false)
    }

    private fun songAnnounce(gen: Int, waits: Int) {
        // The forecast you just said yes to may be talking: announce the song after it.
        if (w.voiceSpeaking() && waits < 40) { after(Tm.SongAnnounce(gen, waits + 1), 500, replace = false); return }
        val song = w.currentSong()
        if (song != null && carConnected && gen == connectGen) {
            suppressPauseUntil = now + 15_000
            playingBeforeOwnSpeech = true   // the music has just started: this is what we announce
            postOwnSpeechCheck("song announcement", 16_000L)   // fallback, if "done" never comes
            emit(Command.AnnounceSong(song.handle, gen))
        }
    }

    private fun cancelStart() {
        startActive = false
        emit(Command.CancelStart)
    }

    private fun cancelResume() {
        cancel(Tm.Resume)
        resumePending = false
    }

    private fun cancelPendingPause() {
        cancel(Tm.PendingPause)
        pendingPause = false
    }

    // -------------------------------------------------------------- YouTube Music's own state

    private fun onYtmState(prev: Int, s: Int, errorMessage: String?) {
        if (s == STATE_PLAYING && startActive) {
            // Finish the start routine the moment music plays, so it can never
            // "fight" a pause that happens right after (pause handling deals with that).
            log("START: success - YouTube Music is playing")
            // A fresh start gets one quick retry; the retry itself must not hand out another one,
            // or something that keeps stopping the music (or you) would be fought forever.
            lastStartedAt = now
            if (firstStartAt == 0L) firstStartAt = lastStartedAt
            if (bounceRetryPending) bounceRetryPending = false else bounceRetried = false
            cancelStart()
            onMusicStarted()
        }
        if (!carConnected) return
        if (s == STATE_PLAYING) musicStartedThisDrive = true

        val extra = if (s == STATE_ERROR) " error='$errorMessage'" else ""
        log("YouTube Music: ${stateName(prev)} -> ${stateName(s)}$extra")
        if (s == STATE_ERROR && !premiumHintGiven && StartRules.needsPremium(errorMessage)) {
            premiumHintGiven = true
            log("HINT: YouTube Music says this needs Premium - YouTube checking the patched app. It goes with " +
                "the short stops while you drive; Bijrijder puts the music back on. If a newer Morphe patch " +
                "comes out, updating may stop them.")
        }

        when (s) {
            STATE_PLAYING -> {
                lastPlayingAt = now
                val leftPaused = userPausedViaUi   // taken for your pause, or really yours
                userPausedViaUi = false
                if (pendingPause) {
                    // It stopped and came right back (the Morphe "Premium" blip, a buffer hiccup):
                    // never counted as a pause.
                    cancelPendingPause()
                    briefInterruptions++
                    log("Brief interruption - playback recovered on its own (not counted)")
                }
                val since = now - unexplainedPauseAt
                if ((resumePending || leftPaused) && unexplainedPauseAt > 0 && StartRules.selfRecovered(since)) {
                    // Nobody pressed anything and it played on within seconds: the music app's own
                    // hiccup (buffering, the Morphe "Premium" check), not you - uncount it.
                    pausesThisDrive = maxOf(0, pausesThisDrive - 1)
                    briefInterruptions++
                    log("Music came back by itself after ${since / 1000}s - a music app hiccup, not counted as a pause after all")
                    selfRecoveredAt = now
                } else if (resumePending) log("Music came back by itself - auto-resume not needed")
                unexplainedPauseAt = 0L
                cancelResume()
            }
            STATE_PAUSED, STATE_STOPPED, STATE_ERROR, STATE_NONE -> {
                if (userPausedViaUi) {
                    // You paused it from the car screen / Drive Mode: not an interruption at all.
                } else if (pendingPause) {
                    // Already waiting to see whether this stop recovers. An ERROR is the slower
                    // "Premium" blip, so it gets the full longer grace from here instead of the
                    // short one that is still running.
                    if (s == STATE_ERROR) schedulePendingPause(s)
                } else if ((prev == STATE_PLAYING || prev == STATE_BUFFERING) &&
                    !resumePending &&
                    now >= suppressPauseUntil
                ) {
                    // Wait out a possible self-recovering blip before treating it as a real pause.
                    schedulePendingPause(s)
                }
            }
        }
    }

    /** Waits out the grace for a stop before calling it a real pause (ERROR stops get longer). */
    private fun schedulePendingPause(stopState: Int) {
        cancelPendingPause()
        lastStopAt = now
        lastStopState = stopState
        // What else is sounding at the moment of the stop (a Waze prompt? an assistant?): the clue for stops
        // that come back by themselves or stay unexplained.
        if (carConnected && now >= suppressPauseUntil) emit(Command.LogOtherSound)
        pendingPause = true
        after(Tm.PendingPause, when {
            stopState == STATE_ERROR -> ERROR_PAUSE_GRACE_MS
            // The first stop right after the start is YouTube Music settling. Later ones keep the full wait: it can stop
            // for up to half a minute, and three quick tries would all be used up by then.
            quickRestarts == 0 && lastStartedAt > 0 &&
                StartRules.quickRestart(now - firstStartAt, now - lastStartedAt, 0, w.startBounceMs) -> START_BOUNCE_GRACE_MS
            else -> PAUSE_GRACE_MS
        })
    }

    /** A stop that lasted past the grace period: a genuine pause. */
    private fun onConfirmedPause() {
        if (userPausedViaUi) {   // stays set until it plays again: it also keeps the watchdog quiet
            log("Paused from the car screen - leaving it paused")
            return
        }
        // Seen twice on the ASX: the music stops ~1 s after the app started it (YouTube Music / Android
        // Auto settling). Press play again quickly, once per start - not a real pause.
        val nowMs = now
        if (lastStartedAt > 0 && StartRules.quickRestart(nowMs - firstStartAt, nowMs - lastStartedAt, quickRestarts, w.startBounceMs)) {
            quickRestarts++; bounceRetried = true; bounceRetryPending = true
            log("Music stopped right after starting - pressing play again in 1.5s (not counted, $quickRestarts of ${StartRules.MAX_QUICK_RESTARTS})")
            scheduleResume(1_500L)
            return
        }
        // YouTube Music stops ~1.1 s after almost every play - ours, auto-resume's and yours (26 Nov 18:19:08
        // car-screen play -> paused 18:19:09.97). That is it undoing the play, not you: press play again in
        // 1.5 s, not counted, never "deliberate", even with auto-resume off (the music was meant to be on).
        // At most [StartRules.MAX_BOUNCES] per [StartRules.BOUNCE_WINDOW_MS], so it can't fight forever.
        while (bounceTimes.isNotEmpty() && nowMs - bounceTimes.first() > StartRules.BOUNCE_WINDOW_MS) bounceTimes.removeFirst()
        if (StartRules.isBounce(lastStopAt - lastPlayingAt, lastPlayingAt > 0, w.playBounceMs) && bounceTimes.size < StartRules.MAX_BOUNCES) {
            bounceTimes.addLast(nowMs)
            log("Music stopped ${(lastStopAt - lastPlayingAt) / 100 / 10.0}s after it started - pressing play again in 1.5s " +
                "(not counted, ${bounceTimes.size} of ${StartRules.MAX_BOUNCES})")
            replayAfterBounce()
            return
        }
        // YouTube Music (Morphe) often stops once more ~1 s after it came back by itself (24 Nov 18:19, 18:38,
        // 18:41, 18:45): that used to wait the full 8 s. Same settling stop - back on in 1.5 s, not counted.
        if (StartRules.afterSelfRecovery(nowMs - selfRecoveredAt, selfRecoveredAt > 0)) {
            selfRecoveredAt = 0L
            log("Music stopped again right after coming back by itself - pressing play in 1.5s (not counted)")
            scheduleResume(1_500L)
            return
        }
        // The same ~1 s stop after YouTube Music comes back by itself when our voice is done (24 Nov 12:16:
        // back at :18.0, stopped at :19.1, counted as "PAUSE #1, no clues" and 11 s of silence).
        if (StartRules.afterOwnVoice(nowMs - ownSpeechEndedAt, ownSpeechEndedAt > 0)) {
            ownSpeechEndedAt = 0L   // once per speech: a second stop is a normal pause
            log("Music stopped right after our voice finished - pressing play again in 1.5s (not counted)")
            scheduleResume(1_500L)
            return
        }
        // Android Auto pauses the music once more while it settles after coming back (seen on the ASX
        // after a restart): not a real pause - put it back quickly and don't count it.
        if (reconnectedAt > 0 && now - reconnectedAt < SETTLE_MS) {
            reconnectedAt = 0L   // once per reconnect: a second stop is a normal pause
            log("Pause while Android Auto settles after reconnecting - resuming in 2s (not counted)")
            scheduleResume(2_000L)
            return
        }
        pausesThisDrive++
        val clues = w.diagnose(now < suppressPauseUntil)
        lastPauseClue = clues.joinToString("; ").ifEmpty { "no clues (pause button / steering wheel / Hey Google?)" }
        log("!!! PAUSE #$pausesThisDrive while driving. Clues: $lastPauseClue")
        // A voice heard at the stop (Waze) still lets a self-recovery uncount it - it's not you pausing.
        unexplainedPauseAt = if (clues.isEmpty() || clues.all { it.endsWith(VOICE_CLUE) }) now else 0L
        // The steering wheel or the music app's own button: nothing tells us, but by itself YouTube Music only ever STOPS or
        // is back within about a second (76 stops in the drives of 8-22 Dec 2026), except right after a play (a bounce).
        if (lastStopState == STATE_PAUSED && clues.isEmpty() && autoResumeNow() && !w.radioOn() &&
            !StartRules.isBounce(lastStopAt - lastPlayingAt, lastPlayingAt > 0, w.playBounceMs)) {
            userPausedViaUi = true
            log("You paused the music - leaving it paused until you press play")
            return
        }
        scheduleResume()
    }

    /** Play again after YouTube Music undid a play - not an auto-resume (no resume settings, not counted). */
    private fun replayAfterBounce() {
        cancelResume()
        bounceReplayPending = true
        after(Tm.BounceReplay(connectGen), 1_500L, replace = false)
    }

    private fun autoResumeNow() = ResumeToggle.isOn(w.autoResume, resumeThisDrive)

    private fun scheduleResume(delayOverrideMs: Long? = null) {
        if (w.radioOn()) { log("The radio is on - leaving YouTube Music paused"); return }
        if (!autoResumeNow()) {
            log(if (resumeThisDrive == false) "Auto-resume paused for this drive - leaving it paused"
                else "Auto-resume is off - leaving it paused")
            return
        }
        cancelResume()
        val delay = delayOverrideMs ?: (w.resumeDelaySec.coerceIn(2, 120) * 1000L)
        resumeWaits = 0
        resumePending = true
        log("RESUME: will try to resume in ${if (delay % 1000 == 0L) "${delay / 1000}" else "%.1f".format(java.util.Locale.ROOT, delay / 1000.0)}s if still paused")
        after(Tm.Resume, delay)
    }

    private fun resumeTimer() {
        if (!carConnected || !autoResumeNow()) { resumePending = false; return }
        if (w.freshYtmState() == STATE_PLAYING) { resumePending = false; return }

        val blocker = w.resumeBlocker()
        if (blocker != null) {
            // Never resume over a call / Assistant / another app. Wait up to ~15 min, then give up.
            resumeWaits++
            if (resumeWaits > 300) {
                log("RESUME: gave up - $blocker for too long")
                resumePending = false
                return
            }
            if (resumeWaits == 1 || resumeWaits % 20 == 0) log("RESUME: waiting - $blocker")
            after(Tm.Resume, 3000)
            return
        }
        while (resumeTimes.isNotEmpty() && now - resumeTimes.first() > RESUME_WINDOW_MS) resumeTimes.removeFirst()
        if (resumeTimes.size >= RESUME_MAX_IN_WINDOW) {
            log("RESUME: skipped - already auto-resumed $RESUME_MAX_IN_WINDOW times in 10 min (maybe you paused on purpose?)")
            resumePending = false
            return
        }
        resumeTimes.addLast(now)
        lastAutoResumeAt = now
        resumesThisDrive++
        resumePending = false
        log("RESUME: auto-resuming YouTube Music")
        startMusic("auto-resume after pause")
    }

    // -------------------------------------------------------------------------- car health (OBD)

    /**
     * Something about the car worth saying. Never over a call or the Assistant; urgent ones
     * (overheating, check-engine light) retry every 15 s, others every 2 min, for a while.
     */
    private fun onAlert(alert: Any, gen: Int, attempt: Int) {
        if (gen != connectGen) return
        if (!carConnected) {
            // Android Auto dropped out for a moment (restart / radio reboot): keep it until it's back.
            if (holdingSince > 0 && attempt < 40) after(Tm.AlertRetry(alert, gen, attempt + 1), 3_000L, replace = false)
            else log("OBD: '${w.alertKind(alert)}' not said - the drive ended")
            return
        }
        when (val gate = w.alertGate(alert)) {
            AlertGate.Go -> {}
            AlertGate.Skip -> return
            is AlertGate.SkipWithLog -> { log(gate.text); return }
        }
        val blocker = w.resumeBlocker() ?: if (w.otherSpeaking()) "something else is speaking" else null
        // "Ready to drive" waits for the greeting to finish (a few seconds), then says it - or, if the
        // moment has passed (~45 s of waiting), not at all.
        if (blocker != null) {
            // "Ready to drive" stays useful until you drive off - even after a long greeting (the butler's
            // can take ~50 s): say it right after, unless the car is already moving.
            val moving = w.obdSpeedKmh() > 5
            val timely = w.alertTimely(alert)
            when {
                timely && moving -> log("OBD: '${w.alertKind(alert)}' skipped - you're already driving")
                timely && attempt < 60 -> after(Tm.AlertRetry(alert, gen, attempt + 1), 3_000L, replace = false)
                timely -> log("OBD: '${w.alertKind(alert)}' no longer useful - skipped")
                attempt < 20 -> after(Tm.AlertRetry(alert, gen, attempt + 1), if (w.alertUrgent(alert)) 15_000L else 120_000L, replace = false)
            }
            return
        }
        val text = w.alertText(alert)
        log("OBD: \"$text\"")
        ownSpeechStarts()
        suppressPauseUntil = now + 60_000L
        emit(Command.SpeakAlert(text, w.alertUrgent(alert)))
    }

    // ---------------------------------------------------------------- updates during the drive

    /**
     * Delivers an update over the (ducked) music - never over a call, the Assistant or the greeting.
     * Butler-polite: asks first ("I do apologise, sir, but there is an update"), with green / red
     * buttons; red = skip it, green or no answer = read it.
     */
    private fun deliverUpdate(found: Any, gen: Int, attempt: Int) {
        if (!carConnected || gen != connectGen) return
        val blocker = w.resumeBlocker() ?: if (w.otherSpeaking()) "something else is speaking" else null
        if (blocker != null) {
            if (attempt < 5) {
                log("UPDATE: waiting - $blocker")
                after(Tm.DeliverUpdate(found, gen, attempt + 1), 2 * 60 * 1000L, replace = false)
            } else log("UPDATE: dropped - $blocker for too long")
            return
        }
        ownSpeechStarts()
        suppressPauseUntil = now + 90_000L  // a brief duck/pause isn't "a pause"
        emit(if (!w.askBeforeUpdates) Command.SpeakUpdate(found, withIntro = true) else Command.AskUpdate(found, gen))
    }

    /**
     * Something you asked for after the music started (the weather forecast): said over the music,
     * which dips while it talks - not counted as a pause, and put back if the music app stopped for it.
     * Waits its turn if the voice is busy (e.g. "Now playing").
     */
    private fun sayOverMusic(text: String, title: String, what: String, waited: Int) {
        if (!carConnected) return
        if (w.voiceSpeaking() && waited < 40) { after(Tm.SayOverMusic(text, title, what, waited + 1), 500, replace = false); return }
        ownSpeechStarts()
        // Just after the start YouTube Music may be in one of its own brief stops: it was meant to be
        // playing, so put it back after the forecast all the same.
        if (firstStartAt > 0 && now - firstStartAt < StartRules.SETTLE_WINDOW_MS) playingBeforeOwnSpeech = true
        suppressPauseUntil = now + 90_000L
        emit(Command.SpeakOverMusic(text, title, what))
    }

    // -------------------------------------------------------------------------- our own speech

    /** The music was playing when we started talking - only then may [checkAfterOwnSpeech] put it back. */
    private fun ownSpeechStarts() { playingBeforeOwnSpeech = w.ytmState() == STATE_PLAYING }

    /**
     * Our own speech is over. While it ran, stops were ignored (a duck or a short pause is ours, not an
     * interruption) - but the music app sometimes stays stopped afterwards (seen on real drives right
     * after "Now playing" and "Ready to drive"). So look once more: if the music the app started is
     * still not playing, treat that like any other stop (grace, then auto-resume).
     */
    private fun ownSpeechDone(what: String) {
        suppressPauseUntil = 0L
        ownSpeechEndedAt = if (playingBeforeOwnSpeech) now else 0L
        postOwnSpeechCheck(what, 1_500L)
    }

    /**
     * One pending check at a time, and it can be cancelled: three speeches in a drive used to leave
     * three timers behind, and nothing could take them away when the drive ended.
     */
    private fun postOwnSpeechCheck(what: String, delayMs: Long) {
        ownSpeechWhat = what
        ownSpeechGen = connectGen
        cancel(Tm.OwnSpeechCheck)
        after(Tm.OwnSpeechCheck, delayMs)
    }

    private fun checkAfterOwnSpeech(what: String, gen: Int) {
        if (!carConnected || gen != connectGen || !musicStartedThisDrive || userPausedViaUi) return
        // Paused (by you, or never playing) before we started talking: not ours to restart.
        if (!playingBeforeOwnSpeech) return
        if (now < suppressPauseUntil) return   // something else is speaking now
        if (pendingPause || resumePending || startActive) return
        val state = w.ytmState() ?: return
        if (state == STATE_PAUSED || state == STATE_STOPPED || state == STATE_ERROR) {
            // It stopped while the app itself was talking - almost always the stop YouTube Music makes
            // ~1 s after every start (normally caught by the start bounce, but stops are ignored while
            // we speak). That is never you pausing: back on in 1.5 s, not counted. Real drive (11:17):
            // counted as "PAUSE #1, no clues" and 28 s of silence before it came back.
            log("Music stopped while we were speaking ($what) - putting it back on (not counted)")
            scheduleResume(1_500L)
        }
    }

    companion object {
        const val STATE_NONE = 0
        const val STATE_STOPPED = 1
        const val STATE_PAUSED = 2
        const val STATE_BUFFERING = 6
        const val STATE_ERROR = 7
        const val STATE_CONNECTING = 8
        const val STATE_SKIPPING_TO_PREVIOUS = 9
        const val STATE_SKIPPING_TO_NEXT = 10
        const val STATE_SKIPPING_TO_QUEUE_ITEM = 11
        /** After Android Auto comes back, a pause this soon is it settling, not a real pause. */
        const val SETTLE_MS = 15_000L
        /** Wait this long before calling a stop a "pause": patched builds briefly flip to ERROR
         *  (e.g. a "Premium" blip) and recover on their own within about a second. */
        const val PAUSE_GRACE_MS = 3000L
        /** The same for the first stop right after the app started the music: press play again sooner. */
        const val START_BOUNCE_GRACE_MS = 500L
        /** A stop into ERROR can be the same "Premium" blip recovering slower than a buffer hiccup
         *  (a few seconds, not one): wait longer before calling an ERROR stop a real pause. A user
         *  pause shows up as PAUSED, which still uses the short grace. */
        const val ERROR_PAUSE_GRACE_MS = 12_000L
        const val RESUME_WINDOW_MS = 10 * 60 * 1000L
        const val RESUME_MAX_IN_WINDOW = 4
        const val VOICE_CLUE = " was speaking when it stopped"

        /** The name the log uses for a playback state (PlaybackState's own numbers). */
        fun stateName(s: Int?) = when (s) {
            STATE_PLAYING -> "PLAYING"
            STATE_PAUSED -> "PAUSED"
            STATE_STOPPED -> "STOPPED"
            STATE_BUFFERING -> "BUFFERING"
            STATE_CONNECTING -> "CONNECTING"
            STATE_ERROR -> "ERROR"
            STATE_NONE -> "NONE"
            STATE_SKIPPING_TO_NEXT, STATE_SKIPPING_TO_PREVIOUS, STATE_SKIPPING_TO_QUEUE_ITEM -> "SKIPPING"
            null, -1 -> "no session"
            else -> "state$s"
        }

        const val STATE_PLAYING = 3   // PlaybackState.STATE_PLAYING
        /** An update installed mid-drive: the monitor coming back within this puts the music back on. */
        const val UPDATE_RESTART_MS = 180_000L
        /** How often the ignition is checked while driving (the car's computer going quiet = switched off). */
        const val IGNITION_CHECK_MS = 15_000L
        /** Switched off this long with Android Auto still up: the drive is over. Short stops (a queue,
         *  a level crossing, waiting to pick someone up) stay one drive. */
        const val IGNITION_END_DRIVE_MS = 10 * 60_000L
        /**
         * When the car connects while the phone is in use, Android shows a banner instead of letting the
         * app take the screen. The screen going off lifts that, so Drive Mode gets one more try - but only
         * shortly after the car connected, so it doesn't leap up mid-drive.
         */
        const val DRIVE_MODE_RETRIES = 3
        /** Two full-screen requests closer together than this are one intent, not two. */
        const val DRIVE_MODE_MIN_GAP_MS = 3_000L
        const val DRIVE_MODE_RETRY_WINDOW_MS = 5 * 60_000L
    }
}
