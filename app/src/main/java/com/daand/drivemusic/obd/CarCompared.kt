package com.daand.drivemusic.obd

import com.daand.drivemusic.quietly
import java.util.concurrent.ConcurrentSkipListMap

/**
 * A drive's car reading in Rust ([RustCar]) beside Kotlin's, which is the one used (as [com.daand.drivemusic.roads.RoadsCompared]
 * does for the road). The adapter is asked once, by Kotlin: Rust gets what it said played back, and has to ask the same questions
 * in the same order and make the same of the answers. The log gets counts and the names of parts, never an answer (one of them is
 * the chassis number).
 */
class CarCompared(readySeconds: Int, told: Set<String>, stored: CodeTracker, pending: CodeTracker, gears: GearCoach) : AutoCloseable {
    private var drive = quietly("starting the car reading in Rust") { RustCar.Drive(readySeconds, told, stored, pending, gears) }
    private var car: RustCar? = null
    @Volatile private var asked = 0
    @Volatile private var readings = 0
    private val differ = ConcurrentSkipListMap<String, Int>()

    /** What the adapter says during one question to [ObdSession]; [again]: the same once more, for Rust. */
    class Tape(private val link: ObdLink, private val clock: () -> Long) : ObdLink {
        private class Sent(val cmd: String, val timeoutMs: Long, val answer: String, val thrown: Throwable?)
        private val said = ArrayDeque<Any>()
        private var on = false
        internal var parted = false; private set

        internal fun start() { said.clear(); parted = false; on = true }
        internal fun stop() { on = false }
        private fun <T : Any> note(what: T): T { if (on) said += what; return what }

        override fun send(cmd: String, timeoutMs: Long): String {
            val answer = try { link.send(cmd, timeoutMs) } catch (e: Throwable) { note(Sent(cmd, timeoutMs, "", e)); throw e }
            note(Sent(cmd, timeoutMs, answer, null))
            return answer
        }
        override fun close() = link.close()
        fun now(): Long = note(clock())
        fun more(yes: Boolean): Boolean = note(yes)
        fun got(from: Int, blocks: Map<Int, List<Int>>) { note(from to blocks.toMap()) }

        /** Rust went another way than Kotlin did. */
        private fun partedWays(): Nothing { parted = true; throw IllegalStateException("not what Kotlin asked") }
        internal fun allPlayed() = said.isEmpty()

        internal val again = object : RustCar.Line {
            private inline fun <reified T> next(): T = said.removeFirstOrNull() as? T ?: partedWays()
            override fun send(cmd: String, timeoutMs: Long): String {
                val s = next<Sent>()
                if (s.cmd != cmd || s.timeoutMs != timeoutMs) partedWays()
                s.thrown?.let { throw it }
                return s.answer
            }
            override fun now() = next<Long>()
            override fun more(ms: Long) = next<Boolean>()
            override fun got(from: Int, blocks: ByteArray) { if (next<Pair<*, *>>() != from to RustCar.blocks(blocks)) partedWays() }
            override fun heard() {}
            override fun log(line: String) {}
        }
    }

    /** A new connection: the link for [ObdSession] to use. */
    @Synchronized fun connect(link: ObdLink, clock: () -> Long, engineLitres: Double): Tape {
        car?.close()
        car = drive?.let { quietly("a connection in Rust") { RustCar(engineLitres) } }
        return Tape(link, clock)
    }

    /** [kotlin]'s answer (or what it threw), after Rust was asked the same. */
    fun <T> both(session: ObdSession, tape: Tape, rusts: (RustCar, RustCar.Line) -> T, kotlin: () -> T): T {
        tape.start()
        val answer = runCatching(kotlin)
        tape.stop()
        quietly("comparing the car reading") { compare(session, tape, answer, rusts) }
        return answer.getOrThrow()
    }

    @Synchronized private fun <T> compare(session: ObdSession, tape: Tape, answer: Result<T>, rusts: (RustCar, RustCar.Line) -> T) {
        val r = car ?: return
        asked++
        val theirs = runCatching { rusts(r, tape.again) }
        val part = when {
            tape.parted || (theirs.isSuccess && !tape.allPlayed()) -> "the questions"
            theirs.isSuccess != answer.isSuccess -> "a failure"
            // (The adapter failed, for both: nothing to compare. Anything else that failed in Rust counts.)
            theirs.isFailure -> if (tape.allPlayed() && theirs.exceptionOrNull()?.javaClass == answer.exceptionOrNull()?.javaClass) return else "a failure"
            else -> difference(answer.getOrNull(), theirs.getOrNull()) ?: difference(session, r.state) ?: return
        }
        differ.merge(part, 1, Int::plus)
        // From here on the two know different things: the next connection starts afresh.
        if (theirs.isFailure || tape.parted || !tape.allPlayed()) { r.close(); car = null }
    }

    /** A reading that [ObdPoller] gave to the trip, the gears and the alerts, and the [alerts] that came of it. */
    @Synchronized fun reading(s: CarSnapshot, alerts: List<CarAlerts.Alert>, state: CarAlerts, trip: Trip, gears: GearCoach) {
        val r = drive ?: return
        quietly("comparing the drive") {
            val theirs = r.add(s)
            readings++
            difference(theirs, alerts, state, trip, gears)?.let { differ.merge(it, 1, Int::plus) }
            true
        } ?: run { r.close(); drive = null }
    }

    /** For the drive log. */
    fun line(): String? {
        if (asked == 0) return null
        val parts = differ.toMap()
        return "ENGINE: car compared, $asked questions and $readings readings, " + (if (parts.isEmpty()) "0 differ" else
            "${parts.values.sum()} differ (${parts.entries.joinToString { "${it.key} ${it.value}x" }})") + if (drive == null || car == null) ", then Rust stopped" else ""
    }

    @Synchronized override fun close() { car?.close(); car = null; drive?.close(); drive = null }

    companion object {
        /** The first part that isn't the same in both, or null. */
        private fun first(vararg parts: Triple<String, Any?, Any?>): String? = parts.firstOrNull { it.second != it.third }?.first

        internal fun difference(a: Any?, b: Any?): String? = if (a is CarSnapshot && b is CarSnapshot) first(
            Triple("the values", a.extra, b.extra),
            Triple("the main numbers", listOf(a.at, a.coolantC, a.rpm, a.speedKmh, a.fuelPct, a.volts, a.ambientC, a.runtimeS),
                listOf(b.at, b.coolantC, b.rpm, b.speedKmh, b.fuelPct, b.volts, b.ambientC, b.runtimeS)),
            Triple("the fuel use", a.litresPerHour, b.litresPerHour),
            Triple("the fault codes", a, b),
        ) else "an answer".takeIf { a != b }

        internal fun difference(s: ObdSession, r: RustCar.State): String? = first(
            Triple("the set-up", listOf(s.supported, s.protocol, s.adapter, s.batching), listOf(r.supported, r.protocol, r.adapter, r.batching)),
            Triple("the chassis number", s.vin, r.vin),
            Triple("the fuel type", s.fuel, Elm327.fuelOf(r.fuelCode)),
            Triple("the catalyst", s.catalyst, r.catalyst),
            Triple("the freeze frame", s.freeze, r.freeze),
            Triple("the counts", listOf(s.questions, s.unanswered, s.unansweredWhileOn), listOf(r.questions, r.unanswered, r.unanswered - r.unansweredSinceAnswer)),
        )

        internal fun difference(r: RustCar.Drive.Sums, alerts: List<CarAlerts.Alert>, state: CarAlerts, t: Trip, gears: GearCoach): String? {
            // (The order codes are kept in is no difference.)
            fun codes(saved: String) = saved.substringBefore('|') to saved.substringAfter('|').split(';').toSet()
            return first(
                Triple("the alerts", listOf(alerts, state.countingDown(), state.told()), listOf(r.alerts, r.countingDown, r.told)),
                Triple("the codes seen", listOf(state.storedTracker, state.pendingTracker).map { codes(it.save()) }, listOf(r.stored, r.pending).map(::codes)),
                Triple("the trip", listOf(t.km, t.litres, t.idleSeconds, t.drivingSeconds, t.highRevSeconds, t.longIdleSeconds, t.maxSpeed.toDouble()) to
                    listOf(t.maxCoolant, t.speeds), r.numbers to listOf(r.maxCoolant, r.speeds)),
                Triple("the score", listOf(t.accelEpisodes, t.briskAccelerations, t.hardAccelerations, t.brakeEpisodes, t.firmBrakes, t.hardBrakes) to t.score(),
                    r.episodes to r.score),
                Triple("the car's health", t.health.sample() ?: HealthSample(), r.health),
                Triple("the gears", gears.save() to gears.gears(), r.gearsSaved to r.gears),
            )
        }
    }
}
