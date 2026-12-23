package com.daand.drivemusic.obd

import kotlin.math.ceil
import kotlin.math.sqrt

/** When a number that keeps creeping up reaches its limit. Says nothing unless the climb is clear. Pure, unit tested. */
object Forecast {
    private const val DAY = 86_400_000.0
    private const val MIN_DRIVES = 12
    private const val MAX_DRIVES = 60
    private const val MIN_DAYS = 14
    const val MAX_WEEKS = 26

    /** Weeks until [points] (time to value, oldest first) reach [limit], or null: no clear climb, or too far off to mean anything. */
    fun weeks(points: List<Pair<Long, Double>>, limit: Double): Int? {
        val p = points.takeLast(MAX_DRIVES)
        if (p.size < MIN_DRIVES || p.last().first - p.first().first < MIN_DAYS * DAY) return null
        // The middle one of the slopes between all pairs of drives: a few odd drives don't move it.
        val slopes = ArrayList<Double>()
        for (i in p.indices) for (j in i + 1 until p.size) {
            val days = (p[j].first - p[i].first) / DAY
            if (days > 0) slopes += (p[j].second - p[i].second) / days
        }
        if (slopes.isEmpty()) return null
        // Mann-Kendall: how much more often it rose than fell, against what chance alone does with this many drives.
        val rose = (slopes.count { it > 0 } - slopes.count { it < 0 }).toDouble() / slopes.size
        val n = p.size.toDouble()
        if (rose < 3 * sqrt(2 * (2 * n + 5) / (9 * n * (n - 1)))) return null
        fun mid(l: List<Double>) = l.sorted()[l.size / 2]
        val now = mid(p.takeLast(5).map { it.second })
        // Far below its limit a slow creep is the weather as easily as wear.
        if (now < limit * 0.4 || now >= limit) return null
        return ceil((limit - now) / mid(slopes) / 7).takeIf { it <= MAX_WEEKS }?.toInt()
    }
}
