package com.daand.drivemusic

import androidx.test.core.app.ApplicationProvider
import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.LastReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LastReadingTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

    private val snap = CarSnapshot(
        at = 1_700_000_000_000L, coolantC = 84, rpm = 0, speedKmh = 0, fuelPct = 43, volts = 12.46, ambientC = 4,
        checkEngine = false, codes = emptyList(), pendingCodes = listOf("P0420"), readiness = 5 to 6,
        extra = mapOf(0x05 to 84.0, 0x0C to 0.0, 0x42 to 12.46, 0x2F to 43.1),
    )

    @Test fun survivesTheRoundTrip() {
        LastReading.save(ctx, LastReading.Saved(snap, rangeKm = 310))
        val back = LastReading.load(ctx)!!
        assertEquals(snap, back.snapshot)
        assertEquals(310, back.rangeKm)
    }

    @Test fun nothingSavedOrGarbled() {
        java.io.File(ctx.filesDir, "last_reading.json").delete()
        assertNull(LastReading.load(ctx))
        assertNull(LastReading.fromJson("not json"))
    }

    @Test fun onlyAnsweredReadingsAreKept() {
        assertTrue(LastReading.worthKeeping(snap))
        assertFalse("a quiet round after the ignition went off", LastReading.worthKeeping(CarSnapshot(at = 1L, volts = 12.4)))
    }

    @Test fun theGlanceSaysWhatTheBatteryReadingMeans() {
        val g = LastReading.glance(LastReading.Saved(snap, 310)).toMap()
        assertEquals("12.46 V (engine off)", g["Battery"])
        assertEquals("43% · ≈ 310 km", g["Fuel"])
        assertEquals("84 °C", g["Engine temperature"])
        assertEquals("off ✓", g["Check-engine light"])
        assertEquals("P0420", g["Fault codes"])
        assertEquals("13.60 V (engine running: charging)",
            LastReading.glance(LastReading.Saved(snap.copy(rpm = 850, volts = 13.6))).toMap()["Battery"])
        assertEquals("none ✓", LastReading.glance(LastReading.Saved(snap.copy(pendingCodes = emptyList()))).toMap()["Fault codes"])
    }

    @Test fun howLongAgo() {
        assertEquals("just now", LastReading.ago(30_000))
        assertEquals("12 min ago", LastReading.ago(12 * 60_000L))
        assertEquals("5 h ago", LastReading.ago(5 * 3_600_000L))
        assertEquals("3 days ago", LastReading.ago(3 * 86_400_000L))
    }
}
