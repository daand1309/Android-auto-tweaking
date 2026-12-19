package com.daand.drivemusic.roads

import kotlin.math.cos
import kotlin.math.hypot

/**
 * A recorded drive, for replaying the road pipeline on what a real phone and car really did (owner, 19 Dec 2026:
 * "record real GPS traces for replay"). Positions: kept only on the phone, only while the owner has the setting on,
 * never logged, shared only when the owner taps Share - and then without the first and last [TRIM_M] (home, work).
 *
 * Text, one line each, fields by spaces:
 *  `F tMs lat lon accM speedMs rawBearing matchHeading hint turning` - a GPS fix with what the matcher was given
 *  (the bearing and the heading are `-` when unknown; hint -1/0/1 = indicator; turning -1/0/1 = gyro turn);
 *  `M tMs headingDeg kmh` - the heading and the car's speed the picture was drawn with, a few times a second.
 */
class Trace(val fixes: List<Fix>, val motion: List<Motion>) {
    class Fix(val tMs: Long, val lat: Double, val lon: Double, val accM: Float, val speedMs: Float,
              val bearing: Float?, val heading: Double?, val hint: Int, val turning: Int)
    class Motion(val tMs: Long, val headingDeg: Double, val kmh: Int)

    fun toText(): String = buildString {
        appendLine(HEADER)
        // The two kinds interleaved by time, so a half-written file is still a drive up to some moment.
        var m = 0
        for (f in fixes) {
            while (m < motion.size && motion[m].tMs <= f.tMs) appendMotion(motion[m++])
            append("F ").append(f.tMs).append(' ').append("%.6f".format(java.util.Locale.ROOT, f.lat)).append(' ')
                .append("%.6f".format(java.util.Locale.ROOT, f.lon)).append(' ').append("%.0f".format(java.util.Locale.ROOT, f.accM)).append(' ')
                .append("%.1f".format(java.util.Locale.ROOT, f.speedMs)).append(' ').append(f.bearing?.let { "%.0f".format(java.util.Locale.ROOT, it) } ?: "-").append(' ')
                .append(f.heading?.let { "%.1f".format(java.util.Locale.ROOT, it) } ?: "-").append(' ').append(f.hint).append(' ').append(f.turning).append('\n')
        }
        while (m < motion.size) appendMotion(motion[m++])
    }
    private fun StringBuilder.appendMotion(x: Motion) {
        append("M ").append(x.tMs).append(' ').append("%.1f".format(java.util.Locale.ROOT, x.headingDeg)).append(' ').append(x.kmh).append('\n')
    }

    /** Without the stretch within [m] metres (as the crow flies) of where it began and where it ended; null if nothing is left. */
    fun trimmed(m: Double = TRIM_M): Trace? {
        if (fixes.size < 2) return null
        val a = fixes.first(); val b = fixes.last()
        fun far(f: Fix, o: Fix) = hypot((f.lat - o.lat) * M_PER_DEG, (f.lon - o.lon) * M_PER_DEG * cos(Math.toRadians(o.lat))) > m
        // The first fix far from the start, the last far from the end: everything between (a loop back home is cut at both ends).
        val from = fixes.indexOfFirst { far(it, a) }
        val to = fixes.indexOfLast { far(it, b) }
        if (from < 0 || to < from) return null
        val t0 = fixes[from].tMs; val t1 = fixes[to].tMs
        return Trace(fixes.subList(from, to + 1), motion.filter { it.tMs in t0..t1 })
    }

    companion object {
        const val HEADER = "BIJTRACE 1"
        const val TRIM_M = 200.0
        private const val M_PER_DEG = 111_195.0

        fun parse(text: String): Trace? {
            val lines = text.lineSequence().iterator()
            if (!lines.hasNext() || lines.next().trim() != HEADER) return null
            val fixes = ArrayList<Fix>(); val motion = ArrayList<Motion>()
            for (l in lines) {
                val p = l.trim().split(' ')
                // A line cut short (the app was killed mid-write) is the end of the drive, not an error.
                runCatching {
                    when (p[0]) {
                        "F" -> fixes += Fix(p[1].toLong(), p[2].toDouble(), p[3].toDouble(), p[4].toFloat(), p[5].toFloat(),
                            p[6].takeIf { it != "-" }?.toFloat(), p[7].takeIf { it != "-" }?.toDouble(), p[8].toInt(), p[9].toInt())
                        "M" -> motion += Motion(p[1].toLong(), p[2].toDouble(), p[3].toInt())
                    }
                }
            }
            return Trace(fixes, motion)
        }
    }
}
