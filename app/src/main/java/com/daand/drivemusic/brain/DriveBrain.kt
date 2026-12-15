package com.daand.drivemusic.brain

import com.daand.drivemusic.CarCheck
import com.daand.drivemusic.DriveHold
import com.daand.drivemusic.DriveUpdates
import com.daand.drivemusic.MusicStatus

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
        object CancelResume : Command()
        object CancelPendingPause : Command()
        object CheckDriveUpdates : Command()
        object CancelOwnSpeechCheck : Command()
        /** The once-a-minute "is there music?" line. */
        object LogMusicStatus : Command()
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
        fun radioOn(): Boolean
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
    val bounceTimes = ArrayDeque<Long>()
    var watchSilentLooks = 0
    val watchPlays = ArrayDeque<Long>()
    var watchGaveUpTold = false

    val inDrive get() = carConnected || holdingSince > 0

    // ------------------------------------------------------------------------------ the one entry

    private var now = 0L
    private var out = ArrayList<Command>()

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
        emit(Command.CancelPendingPause)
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
        emit(Command.CancelStart)
        emit(Command.CancelResume)
        emit(Command.CancelPendingPause)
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
        emit(Command.CancelStart)
        emit(Command.CancelResume)
        emit(Command.CancelPendingPause)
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
        emit(Command.CancelOwnSpeechCheck)   // nothing from this drive may fire into the next one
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
        emit(Command.CancelStart)
        // The radio is playing: only you (a play button) may switch back to YouTube Music.
        if (w.radioOn() && listOf("play", "voice", "manual").none { it in reason }) { log("START: skipped ($reason) - the radio is on"); return }
        log("START: trying to start YouTube Music ($reason)" + if (delayMs > 0) " in ${delayMs / 1000}s" else "")
        emit(Command.BeginStart(reason, delayMs, requireCar))
    }

    companion object {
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
