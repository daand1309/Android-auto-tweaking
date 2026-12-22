package com.daand.drivemusic.brain

import com.daand.drivemusic.brain.DriveBrain.Command
import com.daand.drivemusic.brain.DriveBrain.Event
import com.daand.drivemusic.obd.RustCar.Out
import com.daand.drivemusic.quietly
import java.util.TreeMap
import kotlin.reflect.KProperty1

/**
 * The brain in Rust ([RustBrain]) beside Kotlin's, which is the one used. The world is asked once, by Kotlin: Rust gets the
 * answers played back and has to ask the same questions in the same order, give the same commands and end in the same state.
 * It starts every event from Kotlin's state (the service writes some of it from outside), so one difference is counted once.
 * The log gets counts and the names of parts, never a text.
 */
class BrainCompared(world: DriveBrain.World) {
    private val tape = Tape(world)
    /** The brain that is used. */
    val brain = DriveBrain(tape)
    private var rust: RustBrain? = RustBrain(tape)
    private var events = 0
    private val differ = TreeMap<String, Int>()

    @Synchronized
    fun on(event: Event, nowMs: Long): List<Command> {
        val before = rust?.let { quietly("comparing the brain") { Out().apply { STATE.forEach { put(it, brain) } }.bytes() } }
        if (before != null) tape.record()
        val answer = try { brain.on(event, nowMs) } finally { tape.stop() }
        if (before != null) quietly("comparing the brain") { compare(before, event, nowMs, answer) } ?: run { rust = null }
        return answer
    }

    private fun compare(before: ByteArray, event: Event, nowMs: Long, answer: List<Command>) {
        val r = rust ?: return
        r.state = before
        tape.replay()
        val theirs = quietly("the brain in Rust") { r.on(event, nowMs) }
        tape.stop()
        events++
        val part = when {
            tape.parted || (theirs != null && !tape.allPlayed()) -> "the questions"
            theirs == null -> "a failure"
            theirs != answer -> "the commands"
            else -> difference(r.state)
        }
        part?.let { differ.merge(it, 1, Int::plus) }
        if (theirs == null || tape.parted) rust = null
    }

    /** The first field that Rust's [state] has otherwise than Kotlin's brain, or null. */
    private fun difference(state: ByteArray): String? {
        var at = 0
        for (field in STATE) {
            val ours = Out().apply { put(field, brain) }.bytes()
            if (at + ours.size > state.size || ours.indices.any { ours[it] != state[at + it] }) return field.name
            at += ours.size
        }
        return "the state".takeIf { at != state.size }
    }

    /** For the drive log, and counting starts again; null when nothing was compared. */
    @Synchronized
    fun line(): String? {
        if (events == 0) return null
        val line = "ENGINE: brain compared, $events events, " + (if (differ.isEmpty()) "0 differ" else
            "${differ.values.sum()} differ (${differ.entries.joinToString { "${it.key} ${it.value}x" }})") +
            if (rust == null) ", then Rust stopped" else ""
        events = 0
        differ.clear()
        // Stopped is for the rest of this drive only.
        if (rust == null) rust = RustBrain(tape)
        return line
    }

    /** The world as Kotlin's brain heard it, once more for Rust's. */
    private class Tape(private val w: DriveBrain.World) : DriveBrain.World {
        private class Asked(val what: String, val arg: Any?, val answer: Any?, val thrown: Throwable?)
        private val said = ArrayDeque<Asked>()
        private var recording = false
        private var replaying = false
        /** Rust asked something else than Kotlin did. */
        var parted = false; private set

        fun record() { said.clear(); parted = false; recording = true }
        fun replay() { replaying = true }
        fun stop() { recording = false; replaying = false }
        fun allPlayed() = said.isEmpty()

        @Suppress("UNCHECKED_CAST")
        private fun <T> q(what: String, arg: Any? = null, real: () -> T): T {
            if (replaying) {
                val a = said.removeFirstOrNull()
                if (a == null || a.what != what || a.arg !== arg) { parted = true; error("not what Kotlin asked") }
                a.thrown?.let { throw it }
                return a.answer as T
            }
            val answer = try { real() } catch (e: Throwable) { if (recording) said.add(Asked(what, arg, null, e)); throw e }
            if (recording) said.add(Asked(what, arg, answer, null))
            return answer
        }

        override val autoOpenDriveMode get() = q("autoOpenDriveMode") { w.autoOpenDriveMode }
        override val autoStart get() = q("autoStart") { w.autoStart }
        override val greetingEnabled get() = q("greetingEnabled") { w.greetingEnabled }
        override val startDelaySec get() = q("startDelaySec") { w.startDelaySec }
        override val radioWasOn get() = q("radioWasOn") { w.radioWasOn }
        override val radioResume get() = q("radioResume") { w.radioResume }
        override val announceSong get() = q("announceSong") { w.announceSong }
        override val pauseOnDisconnect get() = q("pauseOnDisconnect") { w.pauseOnDisconnect }
        override val lastGreetingAt get() = q("lastGreetingAt") { w.lastGreetingAt }
        override val updateMidDriveAt get() = q("updateMidDriveAt") { w.updateMidDriveAt }
        override fun wallMs() = q("wallMs") { w.wallMs() }
        override fun ytmState() = q("ytmState") { w.ytmState() }
        override fun freshYtmState() = q("freshYtmState") { w.freshYtmState() }
        override fun ytmFound() = q("ytmFound") { w.ytmFound() }
        override fun otherAppPlaying() = q("otherAppPlaying") { w.otherAppPlaying() }
        override fun currentSong() = q("currentSong") { w.currentSong() }
        override fun driveModeOnScreen() = q("driveModeOnScreen") { w.driveModeOnScreen() }
        override fun obdConnected() = q("obdConnected") { w.obdConnected() }
        override fun obdEcuSilentMs() = q("obdEcuSilentMs") { w.obdEcuSilentMs() }
        override fun obdAdapterSeen() = q("obdAdapterSeen") { w.obdAdapterSeen() }
        override fun obdCarOffForMs() = q("obdCarOffForMs") { w.obdCarOffForMs() }
        override val autoResume get() = q("autoResume") { w.autoResume }
        override val resumeDelaySec get() = q("resumeDelaySec") { w.resumeDelaySec }
        override val startBounceMs get() = q("startBounceMs") { w.startBounceMs }
        override val playBounceMs get() = q("playBounceMs") { w.playBounceMs }
        override fun radioOn() = q("radioOn") { w.radioOn() }
        override val askBeforeUpdates get() = q("askBeforeUpdates") { w.askBeforeUpdates }
        override fun alertGate(alert: Any) = q("alertGate", alert) { w.alertGate(alert) }
        override fun alertKind(alert: Any) = q("alertKind", alert) { w.alertKind(alert) }
        override fun alertTimely(alert: Any) = q("alertTimely", alert) { w.alertTimely(alert) }
        override fun alertUrgent(alert: Any) = q("alertUrgent", alert) { w.alertUrgent(alert) }
        override fun alertText(alert: Any) = q("alertText", alert) { w.alertText(alert) }
        override fun obdSpeedKmh() = q("obdSpeedKmh") { w.obdSpeedKmh() }
        override fun otherSpeaking() = q("otherSpeaking") { w.otherSpeaking() }
        override fun resumeBlocker() = q("resumeBlocker") { w.resumeBlocker() }
        override fun diagnose(suppressed: Boolean) = q("diagnose", suppressed) { w.diagnose(suppressed) }
        override fun voiceSpeaking() = q("voiceSpeaking") { w.voiceSpeaking() }
        override fun silenceUnexplained() = q("silenceUnexplained") { w.silenceUnexplained() }
    }

    companion object {
        /** Everything [DriveBrain] remembers, in the order it crosses to Rust (`read_state`). */
        internal val STATE: List<KProperty1<DriveBrain, Any?>> = listOf(
            DriveBrain::carConnected, DriveBrain::connectGen, DriveBrain::firstCarEvent, DriveBrain::carConnectedAt,
            DriveBrain::holdingSince, DriveBrain::driveEnded, DriveBrain::reconnectedAt, DriveBrain::pausedAtDrop,
            DriveBrain::musicStartedThisDrive, DriveBrain::carOffLogged, DriveBrain::carCheckSince, DriveBrain::driveModeOffered,
            DriveBrain::lastDriveModePostAt, DriveBrain::driveModeRetries, DriveBrain::driveModeOfferedAt, DriveBrain::driveModeShown,
            DriveBrain::announceSongAfterStart, DriveBrain::suppressPauseUntil, DriveBrain::lastStartedAt, DriveBrain::bounceRetried,
            DriveBrain::firstStartAt, DriveBrain::quickRestarts, DriveBrain::bounceRetryPending, DriveBrain::pausesThisDrive,
            DriveBrain::resumesThisDrive, DriveBrain::briefInterruptions, DriveBrain::lastPauseClue, DriveBrain::unexplainedPauseAt,
            DriveBrain::lastAutoResumeAt, DriveBrain::userPausedViaUi, DriveBrain::resumeThisDrive, DriveBrain::resumeTimes,
            DriveBrain::selfRecoveredAt, DriveBrain::premiumHintGiven, DriveBrain::premiumResetTried, DriveBrain::lastPlayingAt,
            DriveBrain::lastStopAt, DriveBrain::lastStopState, DriveBrain::bounceTimes, DriveBrain::watchSilentLooks,
            DriveBrain::watchPlays, DriveBrain::watchGaveUpTold, DriveBrain::startActive, DriveBrain::pendingPause,
            DriveBrain::resumePending, DriveBrain::resumeWaits, DriveBrain::bounceReplayPending, DriveBrain::playingBeforeOwnSpeech,
            DriveBrain::ownSpeechEndedAt, DriveBrain::ownSpeechWhat, DriveBrain::ownSpeechGen,
        )

        private fun Out.put(field: KProperty1<DriveBrain, Any?>, brain: DriveBrain) {
            val v = field.get(brain)
            // The one that may be not set.
            if (field.name == "resumeThisDrive") { yes(v != null); if (v != null) yes(v as Boolean); return }
            when (v) {
                is Boolean -> yes(v)
                is Int -> int(v)
                is Long -> long(v)
                is String -> text(v)
                else -> all(v as ArrayDeque<*>) { long(it as Long) }
            }
        }
    }
}
