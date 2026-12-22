package com.daand.drivemusic.brain

import com.daand.drivemusic.brain.DriveBrain.Command
import com.daand.drivemusic.brain.DriveBrain.Event
import com.daand.drivemusic.brain.DriveBrain.Tm
import org.junit.Assert.assertEquals

/** What the fake car, phone and music app look like. Tests change these between events. */
class FakeWorld : DriveBrain.World {
    override var autoOpenDriveMode = true
    override var autoStart = true
    override var greetingEnabled = true
    override var startDelaySec = 3
    override var radioWasOn = false
    override var radioResume = true
    override var announceSong = true
    override var pauseOnDisconnect = true
    override var lastGreetingAt = 0L
    override var updateMidDriveAt = 0L
    var wall = 1_000_000_000L
    override fun wallMs() = wall
    var ytm: Int? = null
    var ytmExists = false
    override fun ytmState() = ytm
    override fun freshYtmState() = ytm
    override fun ytmFound() = ytmExists
    var other: String? = null
    override fun otherAppPlaying() = other
    var song: DriveBrain.SongRef? = null
    override fun currentSong() = song
    var driveModeUp = false
    override fun driveModeOnScreen() = driveModeUp
    var obdUp = false
    var ecuSilent = 0L
    var adapterSeen = false
    var carOffFor = 0L
    override fun obdConnected() = obdUp
    override fun obdEcuSilentMs() = ecuSilent
    override fun obdAdapterSeen() = adapterSeen
    override fun obdCarOffForMs() = carOffFor
    override var autoResume = true
    override var resumeDelaySec = 8
    override var startBounceMs = 6_000L
    override var playBounceMs = 2_500L
    var blocker: String? = null
    override fun resumeBlocker() = blocker
    var clues: List<String> = emptyList()
    var cluesAskedSuppressed: Boolean? = null
    override fun diagnose(suppressed: Boolean): List<String> { cluesAskedSuppressed = suppressed; return clues }
    override var askBeforeUpdates = false
    var gate: DriveBrain.AlertGate = DriveBrain.AlertGate.Go
    override fun alertGate(alert: Any) = gate
    override fun alertKind(alert: Any) = alert.toString()
    var timely = false
    var urgent = false
    override fun alertTimely(alert: Any) = timely
    override fun alertUrgent(alert: Any) = urgent
    override fun alertText(alert: Any) = "text of $alert"
    var speed = 0
    override fun obdSpeedKmh() = speed
    var busy = false
    override fun otherSpeaking() = busy
    var radio = false
    override fun radioOn() = radio
    var speaking = false
    override fun voiceSpeaking() = speaking
    var silent = false
    override fun silenceUnexplained() = silent
}

/**
 * The brain plus a virtual clock and a timer queue: what the service's handler does, without Android.
 * [log] is every DriveLog line in order; [cmds] every other command, in order.
 */
class Harness(val w: FakeWorld = FakeWorld()) {
    companion object {
        init { System.load(System.getProperty("bijrijder.library")!!) }
    }

    /** Every test here also holds the brain in Rust against Kotlin's. */
    private val compared = BrainCompared(w)
    val brain = compared.brain
    var now = 100_000L
    val log = ArrayList<String>()
    val cmds = ArrayList<Command>()
    private class Pending(val at: Long, val seq: Int, val timer: Tm)
    private val pending = ArrayList<Pending>()
    private var seq = 0

    fun send(e: Event) {
        val commands = compared.on(e, now)
        assertEquals("ENGINE: brain compared, 1 events, 0 differ", compared.line())
        for (c in commands) run(c)
    }

    private fun run(c: Command) {
        when (c) {
            is Command.Log -> log.add(c.text)
            is Command.After -> {
                if (c.replace) pending.removeAll { it.timer == c.timer }
                pending.add(Pending(now + c.ms, seq++, c.timer))
            }
            is Command.Cancel -> pending.removeAll { it.timer == c.timer }
            else -> cmds.add(c)
        }
    }

    /** Moves the clock, firing every timer that comes due, in order (timers set while running count too). */
    fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val next = pending.filter { it.at <= end }.minWithOrNull(compareBy({ it.at }, { it.seq })) ?: break
            pending.remove(next)
            now = maxOf(now, next.at)
            send(Event.Timer(next.timer))
        }
        now = end
    }

    fun car(connected: Boolean, first: Boolean? = false) =
        send(Event.CarState(connected, if (connected) "Android Auto connected" else "not connected", first))

    /** YouTube Music's state changes to [s] (what the service's callback sends). */
    fun ytm(s: Int, error: String? = null) {
        val prev = w.ytm ?: -1
        w.ytm = s
        send(Event.YtmState(prev, s, error))
    }

    fun pendingTimers(): List<Tm> = pending.map { it.timer }
    inline fun <reified T : Command> all(): List<T> = cmds.filterIsInstance<T>()
    fun logged(text: String) = log.any { it == text }
    fun clear() { log.clear(); cmds.clear() }
}
