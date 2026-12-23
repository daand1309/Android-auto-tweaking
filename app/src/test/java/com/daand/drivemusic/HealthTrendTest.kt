package com.daand.drivemusic

import com.daand.drivemusic.obd.CarAlerts
import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.CarTrends
import com.daand.drivemusic.obd.CarTrends.Kind
import com.daand.drivemusic.obd.HealthSample
import com.daand.drivemusic.obd.HealthStats
import com.daand.drivemusic.obd.TripHistory
import com.daand.drivemusic.obd.TripRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)  // org.json
class HealthTrendTest {
    /** A cold start, 10 min warming up, idling at lights, then cruising. */
    private fun drive(ltft: Double = 2.0, chargeV: Double = 14.2, idleJitter: Int = 10, warmupSteps: Int = 120, roadC: Int = 90): HealthSample {
        val h = HealthStats()
        var at = 0L
        fun add(s: CarSnapshot) { h.add(s, 5.0); at += 5_000 }
        for (i in 0 until warmupSteps) add(CarSnapshot(at, coolantC = 20 + 59 * i / warmupSteps, rpm = 1800, speedKmh = 40, volts = chargeV, ambientC = 8))
        for (i in 0 until 20) add(CarSnapshot(at, coolantC = 88, rpm = 750 + if (i % 2 == 0) idleJitter else -idleJitter, speedKmh = 0, volts = 14.0,
            extra = mapOf(0x07 to ltft)))
        for (i in 0 until 60) add(CarSnapshot(at, coolantC = roadC, rpm = 2400, speedKmh = 100, volts = chargeV, extra = mapOf(0x07 to ltft)))
        return h.sample()
    }

    @Test fun collectsComparableNumbersDuringADrive() {
        val s = drive(ltft = 3.1, chargeV = 14.15, idleJitter = 12, roadC = 91)
        assertEquals(3.1, s.ltft!!, 0.01)
        assertEquals(14.15, s.chargeV!!, 0.01)
        assertEquals(750.0, s.idleRpm!!, 1.0)
        assertEquals("change between neighbouring readings (±12 alternating)", 24.0, s.idleSpread!!, 0.5)
        assertEquals(10.0, s.warmupMin!!, 0.2)     // 120 readings x 5 s
        assertEquals(91.0, s.cruiseCoolant!!, 0.01)
        assertEquals(8, s.ambient)
        // Engine already warm at the start: no warm-up time (it would be meaningless).
        val warm = HealthStats().apply { add(CarSnapshot(0, coolantC = 85, rpm = 800, speedKmh = 0), 0.0) }.sample()
        assertNull(warm.warmupMin)
    }

    @Test fun stableCarHasNoFindings() {
        val history = List(20) { drive() }
        assertTrue(CarTrends.findings(history).isEmpty())
        assertTrue(CarTrends.findings(List(2) { drive(ltft = 20.0) }).isEmpty())   // too few drives to judge
    }

    @Test fun spotsEachSlowChangeBeforeACodeWould() {
        fun kinds(h: List<HealthSample>) = CarTrends.findings(h).map { it.kind }
        val normal = List(10) { drive() }
        assertEquals(listOf(Kind.LEAN), kinds(normal + List(4) { drive(ltft = 11.0) }))
        assertEquals("a big shift from YOUR normal counts too", listOf(Kind.LEAN), kinds(normal + List(4) { drive(ltft = 9.5) }))
        assertEquals(listOf(Kind.RICH), kinds(normal + List(4) { drive(ltft = -12.0) }))
        assertEquals(listOf(Kind.CHARGING), kinds(normal + List(4) { drive(chargeV = 13.6) }))
        assertEquals(listOf(Kind.ROUGH_IDLE), kinds(normal + List(4) { drive(idleJitter = 45) }))
        assertEquals(listOf(Kind.SLOW_WARMUP), kinds(normal + List(4) { drive(warmupSteps = 200) }))
        assertEquals(listOf(Kind.RUNNING_HOTTER), kinds(normal + List(4) { drive(roadC = 99) }))
        // One odd drive isn't a trend.
        assertTrue(kinds(normal + drive(ltft = 15.0) + List(3) { drive() }).isEmpty())
    }

    /**
     * Every "health this drive" line of the car's drive log, 8-22 December 2026 (null: not measured that drive).
     * Idle isn't here: the log only has the old way of measuring it, not the readings themselves.
     */
    @Test fun theRealCarsDrivesGiveNoWarning() {
        fun drive(trim: Double?, volts: Double?, warm: Double?, road: Double?) =
            HealthSample(ltft = trim, chargeV = volts, warmupMin = warm, cruiseCoolant = road)
        val all = listOf(
            drive(-1.6, 13.62, 7.8, 92.0),      // 08 Dec 18:46
            drive(0.8, 13.62, null, 92.0),      // 08 Dec 21:17
            drive(null, 13.84, null, null),     // 09 Dec 09:57
            drive(null, 13.62, 8.6, null),      // 09 Dec 18:22
            drive(5.9, 13.7, null, 89.0),       // 09 Dec 18:34
            drive(null, 13.7, null, null),      // 11 Dec 09:51
            drive(null, 13.62, null, null),     // 11 Dec 18:14
            drive(0.8, 13.62, 6.8, 92.0),       // 15 Dec 18:45
            drive(0.8, 13.84, 12.4, null),      // 17 Dec 18:23
            drive(0.0, 13.7, null, 91.0),       // 17 Dec 18:37
            drive(null, 13.62, null, null),     // 18 Dec 09:56
            drive(null, 13.7, null, null),      // 18 Dec 18:08
            drive(7.0, 13.7, null, 82.0),       // 18 Dec 18:28
            drive(6.3, 13.62, 5.6, 91.0),       // 19 Dec 09:47
            drive(2.3, 13.62, 8.4, 91.0),       // 19 Dec 20:27
            drive(0.8, 13.7, 4.5, 91.0),        // 20 Dec 12:53
            drive(0.8, 13.62, 7.1, 91.0),       // 20 Dec 19:32
            drive(3.1, 13.62, 6.5, 92.0),       // 22 Dec 18:47
        )
        for (n in 1..all.size) assertTrue("after drive $n", CarTrends.findings(all.take(n)).isEmpty())
        val trips = all.mapIndexed { i, h -> TripRecord(i * 86_400_000L, 20, 15.0, 1.0, 80, 90, health = h) }
        assertNull(CarTrends.trimWeeks(trips))
    }

    @Test fun aSlowDriftIsSeenThoughTheUsualDriftsAlong() {
        // 0.1% a drive: the drives just before the last five are never more than 1% better.
        val drift = List(70) { HealthSample(ltft = 0.5 + it * 0.1) }
        val found = CarTrends.findings(drift).single()
        assertEquals(Kind.LEAN, found.kind)
        assertTrue("compared with how it began: ${found.usual}", found.usual!! < 2)
        fun charging(perDrive: Double) = CarTrends.findings(List(150) { HealthSample(chargeV = 14.2 - it * perDrive) }).map { it.kind }
        assertEquals("sinking to a clearly low value", listOf(Kind.CHARGING), charging(0.01))
        assertTrue("from winter to summer is not wear", charging(0.0035).isEmpty())
        val trips = List(40) { TripRecord(it * 86_400_000L, 20, 15.0, 1.0, 80, 90, health = HealthSample(ltft = 1.0 + it * 0.12)) }
        val (kind, weeks) = CarTrends.trimWeeks(trips)!!
        assertEquals(Kind.LEAN, kind)
        assertTrue("$weeks weeks", weeks in 7..10)
    }

    /** The likely cause of 18 December 2026's "early warning ROUGH_IDLE (now 55, usually 21)"; these revs are made up. */
    @Test fun rollingToAStopAndPullingAwayAreNotAShakyIdle() {
        val h = HealthStats(); var at = 0L
        fun add(speed: Int, rpm: Int) { h.add(CarSnapshot(at, coolantC = 88, rpm = rpm, speedKmh = speed), 2.0); at += 2_000 }
        repeat(25) {
            add(12, 1250)
            for (r in listOf(1150, 960, 840)) add(0, r)                 // the revs still coming down
            for (r in listOf(752, 748, 750, 755)) add(0, r)             // the idle itself
            add(0, 990); add(0, 1200)                                   // the foot on it again
        }
        val s = h.sample()
        assertTrue("wobble ${s.idleSpread}", s.idleSpread!! <= 8)
        assertEquals(750.0, s.idleRpm!!, 6.0)
    }

    @Test fun slowerWarmUpInMuchColderWeatherIsNotAFault() {
        val summer = List(10) { drive().copy(ambient = 18) }
        val winter = List(4) { drive(warmupSteps = 200).copy(ambient = 2) }
        assertTrue(CarTrends.findings(summer + winter).isEmpty())
    }

    @Test fun messagesAndOverview() {
        val normal = List(10) { drive() }
        for (k in Kind.entries) for (dutch in listOf(false, true)) for (butler in listOf(false, true)) {
            val msg = CarTrends.message(CarTrends.Finding(k, 12.0, 3.0), dutch, butler)
            assertTrue("$k $dutch", msg.length > 40 && !msg.contains("null"))
        }
        val rows = CarTrends.overview(normal, dutch = false).toMap()
        assertEquals("+2% · usually +2%", rows["Fuel trim (long-term)"])
        assertEquals("14.2 V · usually 14.2 V", rows["Charging voltage"])
        assertTrue(CarTrends.overview(emptyList(), false).isEmpty())
    }

    @Test fun healthIsStoredWithTheTripAndOldFilesStillLoad() {
        val rec = TripRecord(1L, 20, 15.0, 1.0, 80, 90, health = drive())
        val back = TripHistory.fromJson(TripHistory.toJson(listOf(rec))).single()
        assertEquals(rec.health, back.health)
        val old = TripHistory.fromJson("""[{"at":1,"min":20,"km":15,"l":1,"score":80,"maxC":90,"codes":""}]""").single()
        assertNull(old.health)
        val garbage = TripHistory.fromJson("""[{"at":1,"km":15,"h":{"ltft":"x","v":99}}]""").single()
        assertNotNull(garbage.health); assertNull(garbage.health!!.ltft); assertNull(garbage.health!!.chargeV)
    }

    @Test fun pendingCodeIsAnEarlyWarningToldOnce() {
        fun early(l: List<CarAlerts.Alert>) = l.filter { it.kind == CarAlerts.Kind.EARLY_CODE }
        fun snap(at: Long, read: Long, vararg codes: String) = CarSnapshot(at, rpm = 800, pendingCodes = codes.toList(), codesReadAt = read)
        val a = CarAlerts(readySeconds = 0)
        // A pending code has nothing else backing it: it must keep showing up (3 reads, at least half).
        assertTrue(early(a.check(snap(0, 0, "P0301"))).isEmpty())
        assertTrue("same read kept in between: not a new read", early(a.check(snap(5_000, 0, "P0301"))).isEmpty())
        assertTrue(early(a.check(snap(600_000, 600_000, "P0301"))).isEmpty())
        assertEquals(2, a.pendingTracker.hits("P0301"))
        val told = early(a.check(snap(1_200_000, 1_200_000, "P0301")))
        assertEquals(listOf("P0301"), told.single().codes)
        assertTrue(CarAlerts.message(told.single(), false, true).contains("P"))
        assertTrue("once", early(a.check(snap(1_800_000, 1_800_000, "P0301"))).isEmpty())
        // Missing from one read (bad connection) doesn't start over: 3 of 4 reads is still real.
        val b = CarAlerts(0)
        b.check(snap(0, 0, "P0171")); b.check(snap(600_000, 600_000)); b.check(snap(1_200_000, 1_200_000, "P0171"))
        assertEquals(listOf("P0171"), early(b.check(snap(1_800_000, 1_800_000, "P0171"))).single().codes)
        // Remembered across drives: two earlier sightings + this drive's first read.
        val memory = com.daand.drivemusic.obd.CodeTracker().apply { update(1, listOf("P0442")); update(2, listOf("P0442")) }.save()
        val next = CarAlerts(0, pendingTracker = com.daand.drivemusic.obd.CodeTracker(memory))
        assertEquals(listOf("P0442"), early(next.check(snap(0, 3, "P0442"))).single().codes)
        // Already told on an earlier drive: not again.
        val later = CarAlerts(0, setOf(CarAlerts.pendingKey("P0442")), pendingTracker = com.daand.drivemusic.obd.CodeTracker(memory))
        assertTrue(early(later.check(snap(0, 3, "P0442"))).isEmpty())
        // A corrupt saved memory starts fresh instead of crashing.
        assertEquals(0, com.daand.drivemusic.obd.CodeTracker("x|P0442:a:b:c;;").hits("P0442"))
        // Once confirmed it's a real check-engine alert (a different, urgent message).
        assertTrue(a.check(CarSnapshot(2_000_000, rpm = 800, checkEngine = true, codes = listOf("P0301"), codeCount = 1))
            .any { it.kind == CarAlerts.Kind.CHECK_ENGINE })
    }

    @Test fun aLoadedIdleAndTheFirstMinutesNeverBecomeTheChargingNumber() {
        // The real ASX: 12.3 V while standing with the lights, fan and A/C on (8 min here), and 12.3 V
        // for the first minutes after a cold start; 13.3 V once driving. Before this was excluded, the
        // 96 idle readings against 36 driving ones put the drive's median at 12.3 V and the CHARGING
        // trend fired on a healthy alternator.
        fun measure(readings: List<CarSnapshot>): HealthSample {
            val hs = HealthStats(); var t = 0L
            for (s in readings) { hs.add(s.copy(at = t), 5.0); t += 5_000 }
            return hs.sample()
        }
        val loadedIdle = List(96) { CarSnapshot(0, coolantC = 88, rpm = 1300, speedKmh = 0, volts = 12.3) } +
            List(36) { CarSnapshot(0, coolantC = 90, rpm = 2000, speedKmh = 80, volts = 13.3) }
        assertEquals("only the driving readings count", 13.3, measure(loadedIdle).chargeV!!, 0.01)
        // Ten normal drives plus this one: no CHARGING finding.
        assertTrue(CarTrends.findings(List(10) { drive() } + measure(loadedIdle)).none { it.kind == CarTrends.Kind.CHARGING })
        // A cold start that idles high at 12.3 V for four minutes, then drives at 13.3 V: same answer.
        val coldHighIdle = List(48) { CarSnapshot(0, coolantC = 20, rpm = 1400, speedKmh = 0, volts = 12.3) } +
            List(72) { CarSnapshot(0, coolantC = 88, rpm = 2400, speedKmh = 100, volts = 13.3) }
        assertEquals(13.3, measure(coldHighIdle).chargeV!!, 0.01)
        // But a car that is low WHILE DRIVING is still caught: 12.6 V on the road is a real finding.
        val weakOnTheRoad = measure(List(120) { CarSnapshot(0, coolantC = 88, rpm = 2400, speedKmh = 100, volts = 12.6) })
        assertEquals(12.6, weakOnTheRoad.chargeV!!, 0.01)
        // Three of the last five drives, like every other trend: one low drive isn't a trend.
        assertEquals(listOf(CarTrends.Kind.CHARGING),
            CarTrends.findings(List(10) { drive() } + List(4) { weakOnTheRoad }).map { it.kind })
    }

    @Test fun badReadingsDontCreateFakeTrends() {
        // A corrupt low coolant byte on a warm engine must not look like a 0-minute "cold start".
        val h = HealthStats()
        h.add(CarSnapshot(0, coolantC = -40, rpm = 800, speedKmh = 0), 0.0)
        for (i in 1..40) h.add(CarSnapshot(i * 5_000L, coolantC = 88, rpm = 800, speedKmh = 0), 5.0)
        assertNull(h.sample().warmupMin)
        // One wild idle reading and an A/C step barely move the idle wobble.
        val idle = HealthStats()
        var at = 0L
        for (i in 0 until 30) {
            val rpm = when { i == 10 -> 1290; i >= 20 -> 850; else -> 750 + (i % 2) * 10 }
            idle.add(CarSnapshot(at, coolantC = 88, rpm = rpm, speedKmh = 0), 5.0); at += 5_000
        }
        assertTrue("wobble ${idle.sample().idleSpread}", idle.sample().idleSpread!! <= 10.0)
        // Garbage fuel trim (0xFF = +99%) is ignored; one stale value held between reads counts once.
        val trim = HealthStats(); at = 0L
        for (i in 0 until 12) { trim.add(CarSnapshot(at, coolantC = 88, rpm = 2000, speedKmh = 80, extra = mapOf(0x07 to if (i < 6) 99.2 else 3.0)), 5.0); at += 5_000 }
        assertNull("too few distinct reads", trim.sample().ltft)
        // A car that simply charges low (its normal) isn't flagged; a drop from its normal is.
        fun v(x: Double) = HealthSample(chargeV = x)
        assertTrue(CarTrends.findings(List(10) { v(13.3) } + List(4) { v(13.3) }).isEmpty())
        assertEquals(listOf(CarTrends.Kind.CHARGING), CarTrends.findings(List(10) { v(14.2) } + List(4) { v(13.6) }).map { it.kind })
    }
}
