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
        storedReadAt = 1_699_999_990_000L, codesReadAt = 1_699_999_990_000L, codeCount = 0,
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
        assertEquals("13.60 V (charging)",
            LastReading.glance(LastReading.Saved(snap.copy(rpm = 850, volts = 13.6))).toMap()["Battery"])
        assertEquals("none ✓", LastReading.glance(LastReading.Saved(snap.copy(pendingCodes = emptyList()))).toMap()["Fault codes"])
    }

    @Test fun howLongAgo() {
        assertEquals("just now", LastReading.ago(30_000))
        assertEquals("12 min ago", LastReading.ago(12 * 60_000L))
        assertEquals("5 h ago", LastReading.ago(5 * 3_600_000L))
        assertEquals("3 days ago", LastReading.ago(3 * 86_400_000L))
    }

    @Test fun changesSinceTheDriveBefore() {
        val later = snap.copy(at = snap.at + 14 * 3_600_000L, volts = 12.31, fuelPct = 95, pendingCodes = emptyList(),
            codes = listOf("P0171"), checkEngine = true, readiness = 6 to 6, ambientC = -1)
        assertEquals(listOf("battery 12.46 → 12.31 V (engine off)", "fuel 43 → 95% (filled up)", "check-engine light came ON",
            "new fault code P0171", "pending code gone P0420", "emissions self-tests 5 → 6 of 6 complete", "outside 4 → -1 °C"),
            LastReading.changes(snap, later))
        assertEquals("tiny wobbles aren't changes", emptyList<String>(), LastReading.changes(snap, snap.copy(volts = 12.48, ambientC = 5)))
        assertEquals(listOf("battery 12.46 V (engine off) → 13.60 V (charging)"),
            LastReading.changes(snap, snap.copy(rpm = 900, volts = 13.6)))
        assertEquals("12.3 V at a standstill with everything on is not charging (19 Dec log)",
            listOf("battery 13.70 V (charging) → 12.30 V (engine running)"),
            LastReading.changes(snap.copy(rpm = 900, volts = 13.7), snap.copy(rpm = 800, volts = 12.3)))
    }

    @Test fun codesThatWerentReadArentChanges() {
        val unread = snap.copy(at = snap.at + 3_600_000L, pendingCodes = emptyList(), codesReadAt = null)
        assertEquals("a timed-out read is not 'gone'", emptyList<String>(), LastReading.changes(snap, unread))
    }

    @Test fun theSameDriveCarryingOnKeepsItsBaseline() {
        java.io.File(ctx.filesDir, "last_reading.json").delete(); java.io.File(ctx.filesDir, "last_reading_before.json").delete()
        assertNull("first drive ever", LastReading.baselineFor(ctx, snap.at))
        LastReading.save(ctx, LastReading.Saved(snap))                       // end of drive 1
        val drive2 = snap.at + 10 * 3_600_000L
        assertEquals(snap.at, LastReading.baselineFor(ctx, drive2)!!.snapshot.at)
        LastReading.save(ctx, LastReading.Saved(snap.copy(at = drive2 + 600_000L, fuelPct = 40)))  // 10 min into drive 2
        // The monitor restarts mid-drive: still compared with drive 1, not with its own first 10 minutes.
        assertEquals(snap.at, LastReading.baselineFor(ctx, drive2 + 630_000L)!!.snapshot.at)
    }

    @Test fun theLogLine() {
        val now = snap.at + 14 * 3_600_000L
        assertEquals("STATS: since the drive before (14 h earlier): fuel 43 → 40%",
            LastReading.logLine(LastReading.Saved(snap.copy(at = now), changes = listOf("fuel 43 → 40%"), changesSince = snap.at)))
        assertEquals("STATS: since the drive before (14 h earlier): no changes",
            LastReading.logLine(LastReading.Saved(snap.copy(at = now), changesSince = snap.at)))
        assertNull("first drive: nothing to compare", LastReading.logLine(LastReading.Saved(snap)))
        assertEquals("STATS: since the drive before (under a minute earlier): no changes",
            LastReading.logLine(LastReading.Saved(snap.copy(at = snap.at + 30_000), changesSince = snap.at)))
    }

    @Test fun changesSurviveTheRoundTrip() {
        val saved = LastReading.Saved(snap, 300, listOf("fuel 43 → 40%"), snap.at - 1000)
        assertEquals(saved, LastReading.fromJson(LastReading.toJson(saved)))
    }

    /** "Last reading this drive 13.62 V (engine off)" (19 Dec 2026): that voltage is the alternator's. */
    @Test fun theBatteryLineOnlySaysWhatIsKnown() {
        assertEquals("charging", LastReading.engineText(850, 13.7, false))
        assertEquals("engine running", LastReading.engineText(850, 12.3, false))
        assertEquals("engine off", LastReading.engineText(0, 12.4, false))
        assertEquals("engine just switched off", LastReading.engineText(0, 13.62, false))
        assertEquals("engine not known", LastReading.engineText(null, 13.62, false))
    }
}
