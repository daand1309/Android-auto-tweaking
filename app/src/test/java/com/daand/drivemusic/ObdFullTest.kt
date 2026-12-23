package com.daand.drivemusic

import com.daand.drivemusic.obd.CarAlerts
import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.CarStatusText
import com.daand.drivemusic.obd.Elm327
import com.daand.drivemusic.obd.FuelMath
import com.daand.drivemusic.obd.ObdSession
import com.daand.drivemusic.obd.Pids
import com.daand.drivemusic.obd.TroubleCodes
import com.daand.drivemusic.obd.Trip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdFullTest {
    private fun d(pid: Int, vararg bytes: Int) = Pids.info(pid)!!.decode(bytes.toList())!!

    @Test fun everyStandardValueDecodes() {
        assertEquals(50.2, d(0x04, 128), 0.1)          // load %
        assertEquals(-3.1, d(0x06, 124), 0.1)          // fuel trim %
        assertEquals(15.0, d(0x0E, 158), 0.1)          // timing ° (158/2 - 64)
        assertEquals(12.34, d(0x10, 0x04, 0xD2), 0.01) // MAF g/s
        assertEquals(0.45, d(0x14, 90), 0.001)         // O2 volts
        assertEquals(584.0, d(0x3C, 0x18, 0x60), 0.1)  // catalyst °C (6240/10 - 40)
        assertEquals(1.0, d(0x44, 0x80, 0x00), 0.001)  // lambda
        assertEquals(101.0, d(0x33, 101), 0.1)         // air pressure
        assertEquals(1234.0, d(0x31, 0x04, 0xD2), 0.1) // km since codes cleared
        assertEquals(123456.7, d(0xA6, 0x00, 0x12, 0xD6, 0x87), 0.01)  // odometer
        assertEquals("92 °C", Pids.format(0x05, 92.4))
        assertEquals("-3.1 %", Pids.format(0x06, -3.12))
        // Every entry decodes a sane input without throwing.
        Pids.ALL.forEach { it.decode(listOf(0x40, 0x40, 0x40, 0x40)) }
    }

    @Test fun fuelConsumptionFromAirFlowOrIntakePressure() {
        val fromMaf = FuelMath.litresPerHour(mapOf(0x10 to 10.0), 1.6)!!
        assertEquals(3.40, fromMaf, 0.01)                                // E10 petrol (Dutch Euro95)
        assertEquals(6.81, FuelMath.per100km(fromMaf, 50.0)!!, 0.01)
        assertNull(FuelMath.per100km(fromMaf, 0.0))                       // standing still: L/h, not L/100km
        assertEquals(2.5, FuelMath.litresPerHour(mapOf(0x5E to 2.5, 0x10 to 10.0), 1.6)!!, 0.001)  // car's own fuel rate wins
        val est = FuelMath.litresPerHour(mapOf(0x0B to 50.0, 0x0F to 25.0, 0x0C to 2000.0), 1.6)!!  // speed-density estimate
        assertTrue("estimate $est L/h", est in 2.0..6.0)
        assertNull(FuelMath.litresPerHour(mapOf(0x0C to 2000.0), 1.6))
    }

    @Test fun tripAddsUpDistanceFuelAndIdle() {
        val t = Trip()
        var at = 0L
        repeat(13) { t.add(CarSnapshot(at, rpm = 800, speedKmh = 0, litresPerHour = 0.8)); at += 5_000 }        // 1 min idle
        repeat(121) { t.add(CarSnapshot(at, rpm = 2200, speedKmh = 60, litresPerHour = 3.6)); at += 5_000 }     // 10 min at 60
        assertEquals(10.0, t.km, 0.6)
        assertEquals(0.61, t.litres, 0.05)
        assertEquals(6.0, t.avgPer100()!!, 0.6)
        assertTrue(t.idleSeconds >= 60)
        assertTrue(t.summary(false).contains("L/100km"))
        val gap = Trip(); gap.add(CarSnapshot(0, speedKmh = 100)); gap.add(CarSnapshot(60_000, speedKmh = 100))
        assertEquals("a reconnect gap isn't driving", 0.0, gap.km, 0.001)
    }

    @Test fun readinessAndVin() {
        // 3 continuous tests (misfire, fuel, components) done + 5 others available (0xE5), one not done (0x04).
        assertEquals(7 to 8, Elm327.readiness(listOf(0x00, 0x07, 0xE5, 0x04)))
        assertEquals("JMBXTGA2WBE123456", Elm327.vin(listOf("014", "0:4902014A4D42", "1:58544741325742", "2:45313233343536")))
        assertNull(Elm327.vin(listOf("NO DATA")))
    }

    @Test fun faultCodesExplainedWithSeverityAndAdvice() {
        val cat = TroubleCodes.explanation("P0420", false)
        assertEquals("the catalytic converter is underperforming", cat.what)
        assertEquals(TroubleCodes.Severity.CHECK_SOON, cat.severity)
        assertEquals("misfire in cylinder 2", TroubleCodes.explain("P0302", false))
        assertEquals(TroubleCodes.Severity.CAREFUL, TroubleCodes.explanation("P0302", false).severity)
        assertEquals("ignition coil 3 fault", TroubleCodes.explain("P0353", false))
        assertEquals("fuel injector fault, cylinder 4", TroubleCodes.explain("P0204", false))
        // Oxygen sensors by the official numbering: 0136 is the REAR sensor, 0135 the front heater.
        assertEquals("rear oxygen sensor: circuit fault", TroubleCodes.explain("P0136", false))
        assertEquals("front oxygen sensor: heater fault", TroubleCodes.explain("P0135", false))
        assertEquals("rear oxygen sensor (bank 2): slow to respond", TroubleCodes.explain("P0159", false))
        assertEquals("achterste lambdasonde: storing in de verwarming", TroubleCodes.explain("P0141", true))
        // Unknown codes still get their area explained.
        assertTrue(TroubleCodes.explain("P1650", false).startsWith("a Mitsubishi-specific code: a fault in"))
        assertTrue(TroubleCodes.explain("C0035", false).contains("chassis"))
        assertTrue(TroubleCodes.explain("P0899", false).contains("gearbox"))
        assertTrue(TroubleCodes.explain("U1234", false).contains("communication"))
        assertTrue(TroubleCodes.explanation("P0457", false).what.contains("fuel cap"))
        assertEquals("the code this car stores for a worn catalyst", cat.what, TroubleCodes.explain("P0421", false))
    }

    @Test fun theVoiceGivesTheAdviceForTheWorstCode() {
        val a = CarAlerts.Alert(CarAlerts.Kind.CHECK_ENGINE, true, codes = listOf("P0420", "P0302"))
        val msg = CarAlerts.message(a, dutch = false, butler = true)
        assertTrue(msg, msg.contains("P 0 3 0 2: misfire in cylinder 2"))
        assertTrue(msg, msg.endsWith("Drive gently, avoid hard acceleration, and get it checked soon."))
    }

    @Test fun icyRoadFromTheOutsideSensorOrTheColdIntakeAir() {
        fun icy(l: List<CarAlerts.Alert>) = l.any { it.kind == CarAlerts.Kind.ICY_ROAD }
        val real = CarAlerts()
        assertFalse("one reading isn't enough (could be a garbled byte)", icy(real.check(CarSnapshot(0, ambientC = 2, rpm = 900, coolantC = 70))))
        for (t in 5_000L..35_000L step 5_000L) assertFalse(icy(real.check(CarSnapshot(t, ambientC = 2, rpm = 900, coolantC = 70))))
        assertTrue("still cold 40 s later: real", icy(real.check(CarSnapshot(40_000, ambientC = 2, rpm = 900, coolantC = 70))))
        assertFalse("once", icy(real.check(CarSnapshot(80_000, ambientC = 1, rpm = 900, coolantC = 70))))
        // A garbled 0 °C held until the next read (30 s), then normal again: nothing.
        val glitch = CarAlerts()
        assertFalse(icy(glitch.check(CarSnapshot(0, ambientC = 0, rpm = 900, coolantC = 70))))
        assertFalse(icy(glitch.check(CarSnapshot(25_000, ambientC = 0, rpm = 900, coolantC = 70))))
        assertFalse(icy(glitch.check(CarSnapshot(30_000, ambientC = 12, rpm = 900, coolantC = 70))))
        assertFalse(icy(glitch.check(CarSnapshot(75_000, ambientC = 12, rpm = 900, coolantC = 70))))
        val proxy = CarAlerts()  // no outside sensor: cold engine, intake air in the first 90 s
        proxy.check(CarSnapshot(0, coolantC = 5, rpm = 1000, runtimeS = 20, extra = mapOf(0x0F to 0.0)))
        for (t in 5_000L..35_000L step 5_000L) proxy.check(CarSnapshot(t, coolantC = 6, rpm = 1000, runtimeS = 20 + (t / 1000).toInt(), extra = mapOf(0x0F to 0.0)))
        assertTrue(icy(proxy.check(CarSnapshot(40_000, coolantC = 6, rpm = 1000, runtimeS = 60, extra = mapOf(0x0F to 0.0)))))
        val warmEngine = CarAlerts()  // intake air of a warm engine says nothing about outside
        assertTrue(warmEngine.check(CarSnapshot(0, coolantC = 80, rpm = 1000, runtimeS = 20, extra = mapOf(0x0F to 2.0))).none { it.kind == CarAlerts.Kind.ICY_ROAD })
        assertTrue(CarAlerts.message(CarAlerts.Alert(CarAlerts.Kind.ICY_ROAD, false, 1.0), false, true).contains("black ice"))
    }

    @Test fun fullReadOfARicherAsxWithPendingPermanentAndVin() {
        val fake = FakeElm(FakeElm.ASX + mapOf(
            "0902" to "014\r0:4902014A4D42\r1:58544741325742\r2:45313233343536\r\r",
            "07" to "47010141\r\r",          // pending: rear O2 heater
            "0A" to "4A010420\r\r",          // permanent: catalyst
            "0110" to "41100190\r\r",        // MAF 4.0 g/s
            "0104" to "410440\r\r",
            "0133" to "413365\r\r",
        ))
        val session = ObdSession(fake, 1.6)
        assertNull(session.start())
        assertEquals("JMBXTGA2WBE123456", session.vin)
        val snap = session.read(null, full = true, readCodes = true)
        assertEquals(listOf("P0141"), snap.pendingCodes)
        assertEquals(listOf("P0420"), snap.permanentCodes)
        assertEquals(4.0, snap.extra[0x10]!!, 0.01)
        assertEquals(101.0, snap.extra[0x33]!!, 0.1)
        assertTrue(snap.litresPerHour!! > 1.0)
        val report = CarStatusText.report(snap, dutch = false)
        assertTrue(report, report.contains("Engine\n") && report.contains("Coolant temperature: 83 °C"))
        assertTrue(report, report.contains("P0420: the catalytic converter is underperforming"))
        assertTrue(report, report.contains("Pending codes - noticed, not confirmed yet"))
        assertTrue(report, report.contains("P0141: rear oxygen sensor: heater fault"))
        assertTrue(report, report.contains("→ Safe to keep driving; have it checked soon."))
    }

    // ------------------------------------------------------------------ red team

    @Test fun garbledValuesAreThrownAway() {
        assertNull(Pids.info(0x10)!!.read(listOf(0xFF, 0xFF)))   // 655 g/s air flow: impossible
        assertNull(Pids.info(0x05)!!.read(listOf(0xFF)))         // 215 °C coolant
        assertEquals(60.0, Pids.info(0x0D)!!.read(listOf(60))!!, 0.0)
    }

    @Test fun aValueThatStopsAnsweringIsDroppedAndFuelStopsWithTheEngine() {
        // Driving: everything answers.
        val driving = FakeElm(FakeElm.ASX + mapOf("0110" to "41100190\r\r"))
        val s1 = ObdSession(driving, 1.6)
        assertNull(s1.start())
        val first = s1.read(null, full = false, readCodes = false)
        assertTrue(first.litresPerHour!! > 0)
        // Stalled, ignition on: RPM 0, air flow no longer answers -> no stale air flow, no fuel used.
        val stalled = FakeElm(FakeElm.ASX + mapOf("010C" to "410C0000\r\r", "0110" to "NO DATA\r\r"))
        val s2 = ObdSession(stalled, 1.6)
        assertNull(s2.start())
        val after = s2.read(first, full = false, readCodes = false)
        assertNull("stale air flow must not be kept", after.extra[0x10])
        assertEquals(0.0, after.litresPerHour!!, 0.0)
        // A garbled speed this round is not kept either.
        val garbled = FakeElm(FakeElm.ASX + mapOf("010D" to "410DFF\r\r"))
        val s3 = ObdSession(garbled, 1.6)
        assertNull(s3.start())
        assertNull("0xFF = 255 km/h is the typical garbage byte", s3.read(null, false, false).speedKmh)
    }

    @Test fun asxMivecCodesAreKnown() {
        // Every code researched for the ASX 1.6 MIVEC (4A92) has a real description, in both languages.
        val asx = listOf("P0010", "P0011", "P0012", "P0016", "P0031", "P0037", "P0068", "P0105", "P0222", "P0327", "P0336",
            "P0341", "P0403", "P0451", "P0461", "P0513", "P0603", "P0627", "P0638", "P0657", "P0620", "P1608", "P0221",
            "P2252", "P2101", "P2122", "P2135", "P2195", "P2228", "P1021", "P1400", "P1500", "P1530", "P1603", "P1610",
            "U1004", "U0073", "U0100", "U0141", "U0155")
        for (c in asx) for (nl in listOf(false, true)) {
            val e = TroubleCodes.explain(c, nl)
            assertTrue("$c ($nl) only has a generic description: $e", !e.startsWith("a fault in") && !e.startsWith("een storing in") &&
                !e.contains("Mitsubishi-specific code") && !e.contains("Mitsubishi-specifieke code"))
        }
        assertTrue(TroubleCodes.explain("P1021", false).contains("oil level"))
        assertEquals(TroubleCodes.Severity.INFO, TroubleCodes.explanation("P0603", false).severity)  // common after a battery change
    }
}
