package com.daand.drivemusic.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DaylightTest {
    private fun at(utc: String) = Daylight.at(Instant.parse(utc).toEpochMilli())

    /** Against the Dutch almanac: De Bilt, sunrise and sunset (the sun's middle at -0.8 degrees). */
    @Test fun theSunRisesAndSetsWhenItDoes() {
        for (t in listOf("2026-12-22T07:45:00Z", "2026-12-22T15:30:00Z", "2026-06-21T03:18:00Z", "2026-06-21T20:03:00Z"))
            assertEquals(t, -0.8f, at(t).elevation, 1.2f)
        assertEquals("noon in winter", 90f - 52.2f - 23.4f, at("2026-12-22T11:38:00Z").elevation, 0.5f)
        assertEquals("due south at noon", 180f, at("2026-12-22T11:38:00Z").azimuth, 2f)
        assertEquals("sets in the south-west in winter", 231f, at("2026-12-22T15:30:00Z").azimuth, 3f)
    }

    @Test fun theColoursRunFromNightThroughSunsetToDay() {
        assertEquals(Tint.SKY_LOW.at[0], Daylight(-20f, 0f)[Tint.SKY_LOW])
        assertEquals(Tint.SKY_LOW.at[1], Daylight(2f, 0f)[Tint.SKY_LOW])
        assertEquals(Tint.SKY_LOW.at[2], Daylight(40f, 0f)[Tint.SKY_LOW])
        assertTrue(Daylight(-20f, 0f).day == 0f && Daylight(30f, 0f).day == 1f)
        // No jump anywhere: a tenth of a degree is at most a few steps of colour.
        var e = -15f
        while (e < 20f) {
            for (t in Tint.entries) for (s in intArrayOf(16, 8, 0)) {
                val a = Daylight(e, 0f)[t] ushr s and 0xFF; val b = Daylight(e + 0.1f, 0f)[t] ushr s and 0xFF
                assertTrue("$t at $e", Math.abs(a - b) <= 3)
            }
            e += 0.1f
        }
    }
}
