package com.daand.drivemusic.obd

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * The numbers behind the Trips page's stats header (the look of a car maker's stats screen): the score
 * ring, the week's drive days with the streak, and the km per month bars. Pure, unit tested.
 */
object TripStats {
    private fun day(at: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

    /** Monday to Sunday of this week: was there a drive that day. */
    fun week(trips: List<TripRecord>, now: Long, zone: ZoneId = ZoneId.systemDefault()): BooleanArray {
        val monday = day(now, zone).with(DayOfWeek.MONDAY)
        val out = BooleanArray(7)
        for (t in trips) {
            val i = day(t.at, zone).toEpochDay() - monday.toEpochDay()
            if (i in 0..6) out[i.toInt()] = true
        }
        return out
    }

    /** Days in a row with at least one drive, up to today - or up to yesterday, while today has none yet. */
    fun streak(trips: List<TripRecord>, now: Long, zone: ZoneId = ZoneId.systemDefault()): Int {
        val days = trips.map { day(it.at, zone).toEpochDay() }.toHashSet()
        var d = day(now, zone).toEpochDay()
        if (d !in days) d--
        var n = 0
        while (d in days) { n++; d-- }
        return n
    }

    /** The last [count] months, oldest first (this month last), with the km driven in each. */
    fun months(trips: List<TripRecord>, now: Long, count: Int = 4, zone: ZoneId = ZoneId.systemDefault()): List<Pair<YearMonth, Double>> {
        val thisMonth = YearMonth.from(day(now, zone))
        val km = HashMap<YearMonth, Double>()
        for (t in trips) YearMonth.from(day(t.at, zone)).let { km[it] = (km[it] ?: 0.0) + t.km }
        return (count - 1 downTo 0).map { thisMonth.minusMonths(it.toLong()) }.map { it to (km[it] ?: 0.0) }
    }

    /** How a drive with [score] felt, in two words. */
    fun style(score: Int?, dutch: Boolean): String = when {
        score == null -> if (dutch) "Laatste rit" else "Last drive"
        score >= 95 -> if (dutch) "Rustig gereden" else "Calm drive"
        score >= 85 -> if (dutch) "Soepel gereden" else "Smooth drive"
        score >= 70 -> if (dutch) "Vlot gereden" else "Brisk drive"
        else -> if (dutch) "Onrustig gereden" else "Restless drive"
    }

    /** The average driving score of the last 30 days (today's rules only), or null with no scored drive then. */
    fun recentScore(trips: List<TripRecord>, now: Long): Int? =
        TripHistory.averageScore(trips.filter { it.at >= now - 30L * 24 * 60 * 60 * 1000 })

    /** A round top for the bar chart's scale: 0-[step] with 4 lines, e.g. 412 km -> 500. */
    fun scaleTop(max: Double): Int {
        if (max <= 0) return 100
        val steps = listOf(20, 40, 60, 80, 100, 200, 400, 500, 800, 1000, 1500, 2000, 3000, 4000, 5000, 8000, 10000)
        return steps.firstOrNull { it >= max } ?: (Math.ceil(max / 5000).toInt() * 5000)
    }
}
