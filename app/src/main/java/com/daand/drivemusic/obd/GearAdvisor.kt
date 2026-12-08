package com.daand.drivemusic.obd

import com.daand.drivemusic.roads.RoadEvents

/**
 * The driving modes (owner's wish, 8 Dec 2026): Eco, Normal and Performance. Not engine settings (the app never
 * writes to the car): how the gear advice coaches. Each has its own rev band for the 1.6 MIVEC (peak torque at
 * ~4000 rpm, red line 6500).
 *
 * [upAt]: shift up from here while speeding up. [cruiseUp]: at a steady speed, shift up from here.
 * [floor]: the fewest revs for light / medium / heavy load - below them the engine labours ("lugging": full
 * throttle at low revs burns more fuel and strains the engine, the very thing the car's own shift lamp gets
 * wrong), so the advice is to go down, and it never sends you up into them.
 * [coast]: how hard the car slows with the foot off in gear (m/s²), for "lift off now"; null = no such hints.
 */
enum class DriveStyle(val key: String, val upAt: Int, val cruiseUp: Int, val floor: IntArray, val coast: Double?, val lights: Boolean) {
    ECO("eco", 2_500, 2_300, intArrayOf(1_500, 1_800, 2_100), 0.55, true),
    NORMAL("normal", 3_000, 2_800, intArrayOf(1_600, 1_900, 2_300), 0.8, false),
    PERFORMANCE("performance", 6_000, 4_200, intArrayOf(2_200, 2_900, 3_400), null, false);

    fun label(dutch: Boolean) = when (this) { ECO -> "Eco"; NORMAL -> "Normal"; PERFORMANCE -> if (dutch) "Sport" else "Performance" }

    companion object {
        fun of(key: String) = values().firstOrNull { it.key == key } ?: NORMAL
    }
}

/**
 * Which gear, and when to lift off: from the revs, the speed, the engine's load and the road ahead (the map:
 * a slower limit, a bend, a roundabout, lights coming - see [RoadEvents]). Steady advice only: a change must hold
 * a moment before it shows, and stays up long enough to be read. Pure (no Android), unit tested.
 */
class GearAdvisor {
    enum class Kind { NONE, UP, DOWN, LIFT_OFF, HOLD, SHIFT_NOW }

    /** [gear]: the gear the car is in (null: not sure - clutch down, coasting in neutral); [to]: the gear advised. */
    class Advice(val kind: Kind, val gear: Int?, val to: Int?, val text: String, val sub: String = "") {
        override fun equals(other: Any?) = other is Advice && other.kind == kind && other.gear == gear && other.to == to && other.text == text && other.sub == sub
        override fun hashCode() = kind.hashCode() * 31 + text.hashCode()
    }

    /** One reading. [loadPct]: the engine's calculated load (PID 04). */
    class Reading(val atMs: Long, val kmh: Int, val rpm: Int, val loadPct: Double? = null,
                  val warm: Boolean = true, val brake: Boolean = false,
                  /** What is coming on the road (already moved on to now), and the limit here (0: not known). */
                  val coming: RoadEvents.Coming = RoadEvents.Coming.NONE, val limitKmh: Int = 0)

    companion object {
        /**
         * km/h per 1000 rpm of the ASX 1.6's five gears (manual: 3.583 / 1.947 / 1.379 / 1.030 / 0.820, final drive
         * 4.411, 215/60 R17), until the car's own are learned ([GearCoach]).
         */
        val ASX_GEARS = listOf(8.0, 14.9, 21.0, 28.1, 35.3)
        /** A gear matches the revs and speed within this (clutch slip, rounding). */
        private const val MATCH = 0.08
        /** A new advice shows after holding this long; once shown it stays at least [SHOW_MIN_MS]. */
        const val SETTLE_MS = 1_200L
        const val SHOW_MIN_MS = 2_500L
        /** Seconds of thinking time before lifting off (the advice must come before the moment). */
        private const val REACT_S = 2.0
        /** Fuel is cut with the foot off in gear above about this: coasting in gear is free, in neutral it isn't. */
        const val FUEL_CUT_RPM = 1_300
    }

    private var gears: List<Double> = ASX_GEARS
    /** The car's own gears as learned ([GearCoach.gears]): used when all five are clear. */
    fun learned(g: List<Double>) { gears = if (g.size == 5) g else ASX_GEARS }

    private val speeds = ArrayDeque<Pair<Long, Int>>()
    private var candidate: Advice? = null
    private var candidateSince = 0L
    private var shown: Advice? = null
    private var shownSince = 0L

    /** The gear for these revs and speed (1-based), or null when none fits. */
    fun gearOf(kmh: Int, rpm: Int): Int? {
        if (rpm < 600 || kmh < 3) return null
        val ratio = kmh / (rpm / 1000.0)
        val i = gears.indices.minByOrNull { kotlin.math.abs(ratio / gears[it] - 1) } ?: return null
        return if (kotlin.math.abs(ratio / gears[i] - 1) <= MATCH) i + 1 else null
    }

    /** The revs in [gear] at [kmh]. */
    fun rpmIn(gear: Int, kmh: Int): Int = (kmh / gears[gear - 1] * 1000).toInt()

    /** Speeding up (m/s²) over the last ~1.5 s. */
    private fun accel(): Double {
        if (speeds.size < 2) return 0.0
        val (t0, v0) = speeds.first(); val (t1, v1) = speeds.last()
        val dt = (t1 - t0) / 1000.0
        return if (dt < 0.5) 0.0 else (v1 - v0) / 3.6 / dt
    }

    /** What to show now (NONE: nothing). Feed every reading, in order. */
    fun advise(r: Reading, style: DriveStyle, dutch: Boolean): Advice {
        speeds.addLast(r.atMs to r.kmh)
        while (speeds.size > 2 && r.atMs - speeds.first().first > 1_500) speeds.removeFirst()
        val now = raw(r, style, dutch)
        // Settle: a new advice must hold a moment (a change of gear passes through "no gear" and odd revs). The same
        // advice with fresh numbers ("in 210 m" after "in 220 m") is the same advice: shown at once, nothing restarts.
        if (!same(now, candidate)) { candidate = now; candidateSince = r.atMs } else candidate = now
        val cur = shown
        when {
            cur != null && same(now, cur) -> shown = now
            // Now in another gear (shifted as advised): the old advice is done with, now. ("No gear" for a reading -
            // the clutch, or a reading with only the revs or the speed fresh - settles like any other change.)
            cur != null && cur.kind != Kind.NONE && now.gear != null && now.gear != cur.gear -> { shown = now; shownSince = r.atMs }
            r.atMs - candidateSince >= SETTLE_MS || now.kind == Kind.SHIFT_NOW ->
                if (cur == null || cur.kind == Kind.NONE || r.atMs - shownSince >= SHOW_MIN_MS || now.kind == Kind.SHIFT_NOW) {
                    shown = now; shownSince = r.atMs
                }
        }
        return shown ?: none(null)
    }

    private fun none(gear: Int?) = Advice(Kind.NONE, gear, null, "")

    /** The same advice, whatever its numbers say now. */
    private fun same(a: Advice?, b: Advice?) = a != null && b != null && a.kind == b.kind && a.gear == b.gear && a.to == b.to

    /** The advice for this reading alone, before settling. */
    internal fun raw(r: Reading, style: DriveStyle, dutch: Boolean): Advice {
        val gear = gearOf(r.kmh, r.rpm)
        if (r.kmh < 8 || gear == null) return none(gear)
        val v = r.kmh / 3.6
        val a = accel()
        val load = r.loadPct ?: 30.0
        // The engine's load, not the throttle sensor (which reads ~15% with the foot off on many cars).
        val footOff = load < 22
        val heavy = load >= 80
        val level = when { heavy -> 2; load >= 55 -> 1; else -> 0 }
        val floor = style.floor[level]

        // 1. Labouring: too few revs for the load. Down to the gear that pulls (never higher than the shift point).
        if (gear > 1 && !footOff && r.rpm < floor) {
            val to = (gear - 1 downTo 1).firstOrNull { g -> rpmIn(g, r.kmh) >= floor || g == 1 } ?: (gear - 1)
            if (rpmIn(to, r.kmh) < style.upAt + 300)
                return Advice(Kind.DOWN, gear, to, if (dutch) "Terug naar $to" else "Down to $to",
                    if (dutch) "de motor zwoegt" else "engine labouring")
        }

        // 2. Something slower coming: lift off now (in gear: no fuel at all), not brake later.
        val coast = style.coast
        val coming = r.coming.slow.filter { it.aheadM > 0f && it.kmh < r.kmh - 8 && (style.lights || it.kind != RoadEvents.LIGHTS) }
        var soon = false
        if (coast != null) {
            var best: RoadEvents.Slow? = null; var bestSlack = Double.MAX_VALUE
            for (s in coming) {
                val vt = s.kmh / 3.6
                val need = (v * v - vt * vt) / (2 * coast) + v * REACT_S
                if (s.aheadM <= need * 1.6) soon = true
                // From a little before the point it takes to roll down to it, until it's braking distance only.
                val slack = s.aheadM - need
                if (s.aheadM <= need * 1.15 && s.aheadM >= need * 0.45 && slack < bestSlack) { best = s; bestSlack = slack }
            }
            if (best != null && !footOff && !r.brake && a > -0.6) {
                val what = when (best.kind) {
                    RoadEvents.LIMIT -> if (dutch) "${best.kmh} over ${dist(best.aheadM)}" else "${best.kmh} zone in ${dist(best.aheadM)}"
                    RoadEvents.ROUNDABOUT -> if (dutch) "rotonde over ${dist(best.aheadM)}" else "roundabout in ${dist(best.aheadM)}"
                    RoadEvents.TURN -> if (dutch) "afslag over ${dist(best.aheadM)}" else "turn in ${dist(best.aheadM)}"
                    RoadEvents.LIGHTS -> if (dutch) "stoplicht over ${dist(best.aheadM)}" else "lights in ${dist(best.aheadM)}"
                    else -> if (dutch) "bocht over ${dist(best.aheadM)}" else "bend in ${dist(best.aheadM)}"
                }
                val inGear = r.rpm > FUEL_CUT_RPM + 200
                return Advice(Kind.LIFT_OFF, gear, null, if (dutch) "Gas los" else "Lift off",
                    what + if (inGear) (if (dutch) " · in de versnelling" else " · stay in gear") else "")
            }
        } else coming.firstOrNull { it.aheadM < v * 6 }?.let { soon = true }

        // 3. Performance: the shift light near the top.
        if (style == DriveStyle.PERFORMANCE && gear < gears.size && r.rpm >= style.upAt && !footOff)
            return Advice(Kind.SHIFT_NOW, gear, gear + 1, if (dutch) "Schakel" else "Shift", "${gear + 1}")

        // 4. Up: speeding up past the shift point, or cruising high - when the next gear still pulls, and not
        // just before slowing down anyway, or just before the road opens up (you'd want this gear to pull).
        if (gear < gears.size && r.warm && !footOff) {
            val up = (a > 0.25 && r.rpm >= style.upAt) || (kotlin.math.abs(a) <= 0.25 && r.rpm >= style.cruiseUp)
            if (up) {
                val afterLevel = if (level >= 1 || a > 0.25) maxOf(level, 1) else 0
                // Eco: skip a gear when the one after still pulls (2 -> 4 at a gentle pace).
                val to = (gear + 1..minOf(gears.size, gear + if (style == DriveStyle.ECO && a in 0.0..0.8) 2 else 1))
                    .lastOrNull { rpmIn(it, r.kmh) >= style.floor[afterLevel] + 100 }
                val faster = r.coming.faster
                val opensUp = faster != null && faster.aheadM in 0f..(v * 6).toFloat() && r.kmh < faster.kmh - 10
                if (to != null && (soon || opensUp) && style != DriveStyle.PERFORMANCE)
                    return Advice(Kind.HOLD, gear, gear, if (dutch) "Blijf in $gear" else "Stay in $gear",
                        if (soon) (if (dutch) "straks langzamer" else "slowing soon") else (if (dutch) "${faster!!.kmh} verderop" else "${faster!!.kmh} ahead"))
                if (to != null) return Advice(Kind.UP, gear, to, if (dutch) "Naar $to" else "Up to $to",
                    if (to - gear > 1) (if (dutch) "sla er een over" else "skip one") else "")
            }
        }
        return none(gear)
    }

    private fun dist(m: Float): String = if (m >= 1000f) "%.1f km".format(java.util.Locale.ROOT, m / 1000f) else "${(m / 10).toInt() * 10} m"
}
