package com.daand.drivemusic.obd

import java.util.Locale

/**
 * Auto Stop & Go on the owner's ClearTec ASX: why the engine kept running at a stop, and when it did stop.
 *
 * The rules are the car's own, from the ASX workshop manual (2013, groups 13D and 17; docs/ASX_CAR_RESEARCH.md):
 * no auto stop below ~0 degC outside, with the coolant under ~60 degC, in the first 3 minutes after starting,
 * or before the car has driven 5 km/h. The app can read those four. What it can't see - neutral with the clutch
 * released, seat belt, bonnet, lights and accessories, demisting, the battery's state - is named as the rest.
 *
 * Pure (fed snapshots, returns log lines), unit tested. Only log lines: nothing is said out loud.
 */
object StopGo {
    const val MIN_OUTSIDE_C = 0
    const val MIN_COOLANT_C = 60
    const val MIN_RUN_S = 180
    const val MIN_SPEED_KMH = 5
    /** A stop this long with the engine running is a stop where Stop & Go didn't happen. */
    const val STANDSTILL_MS = 8_000L

    enum class Block(val text: String) {
        COLD_OUTSIDE("below 0 °C outside"), COLD_ENGINE("engine below 60 °C"),
        JUST_STARTED("started under 3 min ago"), NOT_DRIVEN("hasn't driven 5 km/h yet"),
        /** The workshop manual asks for the lights off. Not in [blockers]: a stop with them on isn't a stall. */
        LIGHTS("lights on")
    }

    /** What blocks Stop & Go right now, of what the app can read, with the reading. */
    fun blockers(outsideC: Int?, coolantC: Int?, runS: Int?, reachedSpeed: Boolean): List<Pair<Block, String>> = listOfNotNull(
        outsideC?.takeIf { it <= MIN_OUTSIDE_C }?.let { Block.COLD_OUTSIDE to "outside $it °C (needs above 0 °C)" },
        coolantC?.takeIf { it < MIN_COOLANT_C }?.let { Block.COLD_ENGINE to "engine $it °C (needs about 60 °C)" },
        runS?.takeIf { it < MIN_RUN_S }?.let { Block.JUST_STARTED to "engine started ${it}s ago (needs 3 min)" },
        if (!reachedSpeed) Block.NOT_DRIVEN to "hasn't driven 5 km/h since starting" else null,
    )

    const val THE_REST = "the app's checks don't block it - the rest is out of the app's view: neutral with the clutch " +
        "released, seat belt, bonnet, lights or accessories on, demisting/heater, or the car judging the battery tired"

    /** Follows one drive. */
    class Watch {
        private var runningSince: Long? = null
        private var reachedSpeed = false
        private var stoppedSince = 0L
        private var toldThisStop = false
        private var wasRunning = false
        private var autoStopAt = 0L
        private var autoStopped = false
        var autoStops = 0; private set
        /** The engine is auto-stopped right now (Stop & Go), until it restarts. */
        val resting get() = autoStopped
        var keptRunning = 0; private set
        /** The engine stopped at a standstill while Stop & Go was blocked: a stall, not an auto stop. */
        var stalls = 0; private set
        private val why = LinkedHashMap<Block, Int>()
        private var unexplained = 0
        private var sawRunning = false
        /** The longest standstill with the engine running, after the car first drove 5 km/h. */
        private var longestStopMs = 0L

        /** A reading from the car; a log line when something happened. [lightsOn]: the body computer said so just now. */
        fun feed(s: CarSnapshot, outsideC: Int? = s.ambientC, lightsOn: Boolean = false): String? {
            val rpm = s.rpm ?: return null           // no answer: ignition off or the adapter quiet
            val speed = s.speedKmh
            val running = rpm > 400
            if (running && runningSince == null) runningSince = s.at - (s.runtimeS ?: 0) * 1000L
            val runS = runningSince?.let { ((s.at - it) / 1000).toInt() }
            var line: String? = null
            if (running) {
                if (autoStopped) {
                    autoStopped = false
                    line = "STOPGO: engine restarted after ${(s.at - autoStopAt + 500) / 1000} s"
                }
                if ((speed ?: 0) >= MIN_SPEED_KMH) { reachedSpeed = true; stoppedSince = 0L; toldThisStop = false }
                else if (speed == 0) {
                    if (stoppedSince == 0L) stoppedSince = s.at
                    if (reachedSpeed) longestStopMs = maxOf(longestStopMs, s.at - stoppedSince)
                    if (!toldThisStop && reachedSpeed && s.at - stoppedSince >= STANDSTILL_MS) {
                        toldThisStop = true
                        keptRunning++
                        val b = blockers(outsideC, s.coolantC, runS, reachedSpeed) +
                            listOfNotNull((Block.LIGHTS to "the lights being on (the manual wants them off)").takeIf { lightsOn })
                        if (b.isEmpty()) unexplained++ else b.forEach { (k, _) -> why[k] = (why[k] ?: 0) + 1 }
                        line = "STOPGO: stopped ${(s.at - stoppedSince) / 1000} s, engine kept running - " +
                            if (b.isEmpty()) THE_REST else "blocked by " + b.joinToString(", ") { it.second }
                    }
                }
            } else if (wasRunning && rpm == 0 && (speed ?: 0) == 0) {
                // The engine stopped but the car still answers: the ignition is on. An auto stop - or a stall.
                autoStopped = true; autoStopAt = s.at
                toldThisStop = true   // this stop's outcome: it stopped
                val clear = blockers(outsideC, s.coolantC, runS, reachedSpeed).isEmpty()
                line = if (clear) { autoStops++; "STOPGO: engine auto-stopped (stop $autoStops this drive${if (lightsOn) ", with the lights on" else ""})" }
                    else { stalls++; "STOPGO: the engine stopped with the ignition on - a stall? (Stop & Go was blocked)" }
            }
            wasRunning = running
            if (running) sawRunning = true
            return line
        }

        /**
         * One line for the end of the drive; null only when the engine was never seen running. A drive without
         * a qualifying stop says so (with the longest standstill), so a missing line can't mean "not watching".
         */
        fun summary(): String? {
            if (!sawRunning) return null
            if (autoStops == 0 && keptRunning == 0 && stalls == 0) return "STOPGO: no stop of ${STANDSTILL_MS / 1000} s or longer " +
                "this drive" + if (longestStopMs >= 1000) " (longest standstill ${longestStopMs / 1000} s)" else " (no standstill over 1 s)"
            val parts = why.entries.sortedByDescending { it.value }.map { "${it.key.text} ${it.value}x" } +
                listOfNotNull(unexplained.takeIf { it > 0 }?.let { "not explained by the app's checks ${it}x" })
            return String.format(Locale.ROOT, "STOPGO: this drive %d auto stop%s, engine kept running at %d stop%s%s%s",
                autoStops, if (autoStops == 1) "" else "s", keptRunning, if (keptRunning == 1) "" else "s",
                if (parts.isEmpty()) "" else " (" + parts.joinToString(", ") + ")",
                if (stalls == 0) "" else ", engine stopped $stalls time${if (stalls == 1) "" else "s"} while Stop & Go was blocked (a stall?)")
        }
    }
}
