package com.daand.drivemusic

import com.daand.drivemusic.obd.TripRecord
import com.daand.drivemusic.obd.TripStats
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

class TripStatsTest {
    private val zone = ZoneId.of("Europe/Amsterdam")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12) = LocalDateTime.of(y, m, d, h, 0).atZone(zone).toInstant().toEpochMilli()
    private fun trip(at: Long, km: Double = 10.0, score: Int? = null) = TripRecord(at, 15, km, 0.7, score, null)

    // Thursday 3 December 2026.
    private val now = at(2026, 12, 3, 20)

    @Test fun weekMarksTheDaysDrivenMondayFirst() {
        val trips = listOf(trip(at(2026, 11, 30)), trip(at(2026, 12, 2, 8)), trip(at(2026, 12, 2, 18)), trip(at(2026, 11, 29)))
        assertArrayEquals(booleanArrayOf(true, false, true, false, false, false, false), TripStats.week(trips, now, zone))
    }

    @Test fun streakCountsBackFromTodayOrYesterday() {
        val days = listOf(at(2026, 12, 1), at(2026, 12, 2), at(2026, 11, 29))
        assertEquals("today not driven yet: up to yesterday", 2, TripStats.streak(days.map { trip(it) }, now, zone))
        assertEquals(3, TripStats.streak((days + at(2026, 12, 3, 9)).map { trip(it) }, now, zone))
        assertEquals(0, TripStats.streak(listOf(trip(at(2026, 11, 20))), now, zone))
        assertEquals(0, TripStats.streak(emptyList(), now, zone))
    }

    @Test fun monthsAreOldestFirstWithEmptyMonthsAsZero() {
        val trips = listOf(trip(at(2026, 12, 1), 20.0), trip(at(2026, 12, 2), 5.5), trip(at(2026, 10, 9), 100.0), trip(at(2025, 12, 1), 999.0))
        assertEquals(listOf(YearMonth.of(2026, 9) to 0.0, YearMonth.of(2026, 10) to 100.0, YearMonth.of(2026, 11) to 0.0, YearMonth.of(2026, 12) to 25.5),
            TripStats.months(trips, now, 4, zone))
    }

    @Test fun recentScoreIsTheLast30Days() {
        assertEquals(80, TripStats.recentScore(listOf(trip(at(2026, 12, 1), score = 70), trip(at(2026, 12, 2), score = 90), trip(at(2026, 10, 1), score = 10)), now))
        assertNull(TripStats.recentScore(listOf(trip(at(2026, 12, 1))), now))
    }

    @Test fun scaleTopIsRound() {
        assertEquals(100, TripStats.scaleTop(0.0))
        assertEquals(500, TripStats.scaleTop(412.0))
        assertEquals(1000, TripStats.scaleTop(1000.0))
        assertEquals(15000, TripStats.scaleTop(12000.0))
    }
}
