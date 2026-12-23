package com.daand.drivemusic

import com.daand.drivemusic.obd.Explorer
import com.daand.drivemusic.obd.ObdLink
import com.daand.drivemusic.obd.ObdSession
import com.daand.drivemusic.obd.ReadOnly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplorerTest {
    @Test fun singleAndMultiFrameAnswersWithHeaders() {
        // Spaces off (ATS0), as the app sets the adapter up.
        val m = Explorer.parse(listOf("7E80662F197454355", "758037F2211"))
        assertEquals(listOf(0x62, 0xF1, 0x97, 0x45, 0x43, 0x55), m[0x7E8])
        assertEquals(listOf(0x7F, 0x22, 0x11), m[0x758])
        // First frame 10 0B (11 bytes) + one consecutive frame; padding after the length is dropped.
        val multi = Explorer.parse(listOf("7E8 10 0B 62 F1 87 31 38 36", "7E8 21 30 42 31 32 33 00 00"))
        assertEquals("1860B123", Explorer.text(multi[0x7E8]!!.drop(3)))
        assertTrue("junk lines ignored", Explorer.parse(listOf("NO DATA", "SEARCHING...", "OK", "")).isEmpty())
    }

    @Test fun answersAreJudged() {
        assertTrue(Explorer.judge(listOf(0x62, 0xF1, 0x87, 0x41), 0x22) is Explorer.Answer.Positive)
        assertEquals(Explorer.Answer.Negative(0x11), Explorer.judge(listOf(0x7F, 0x22, 0x11), 0x22))
        assertEquals(Explorer.Answer.None, Explorer.judge(null, 0x22))
        assertEquals("another service's answer", Explorer.Answer.None, Explorer.judge(listOf(0x61, 0x01), 0x22))
    }

    @Test fun aVinNeverReachesTheReport() {
        assertEquals("id <VIN hidden> x", Explorer.text("id JMBXJGA3WDZ012345 x".map { it.code }))
    }

    @Test fun onlyReadQuestionsAreAllowed() {
        for (ok in listOf("2101", "21FF", "22F187", "1A87", "0904", "090A", "ATH1", "ATSH7E0", "ATCF700", "ATCM700", "ATCRA504", "ATST32", "ATAR", "1902FF", "1802FF00"))
            assertTrue(ok, ReadOnly.allowed(ok))
        // Writes, controls, sessions, resets, security access, routines, downloads - never.
        for (no in listOf("04", "1003", "1001", "1101", "14FFFFFF", "2701", "2EF19041", "3B01", "2F000000", "3101FF00",
                "3400", "3E00", "85", "28", "22F1", "22F18700", "21", "2101FF", "ATSH7E", "ATSH7E00", "ATCRA7E", "ATCRA", "ATMA",
                "14FF00", "1904", "18", "1801FF00", "1902"))
            assertFalse("'$no'", ReadOnly.allowed(no))
    }

    /** A small CAN car: engine 7E0 -> 7E8 (UDS), body computer 750 -> 758 (KWP, speaks 21/1A only). */
    private class FakeCar(val kmh: () -> Int = { 0 }, val volts: () -> String = { "12.4V" }) : ObdLink {
        val sent = mutableListOf<String>()
        private var header = 0x7DF
        override fun send(cmd: String, timeoutMs: Long): String {
            assertTrue("only questions: '$cmd'", ReadOnly.allowed(cmd))
            sent += cmd
            if (cmd.startsWith("ATSH")) { header = cmd.substring(4).toInt(16); return "OK" }
            if (cmd == "ATZ") { header = 0x7DF; return "ELM327 v2.3" }
            if (cmd == "ATRV") return volts()
            if (cmd.startsWith("AT")) return "OK"
            if (cmd == "0100") return "4100BE3FA813"
            return when (header to cmd) {
                0x7E0 to "010D" -> "7E803410D%02X".format(kmh())
                0x7E0 to "22F187" -> "7E8100B62F187313836\r7E82130423132330000"
                0x7E0 to "22F197" -> "7E80662F197454355"
                0x7E0 to "22F18A" -> "7E8 14 62 F1 8A 4A 4D 42"   // unreadable length: ignored, not a crash
                0x7E0 to "2101" -> "7E8056101112233"
                0x750 to "22F187" -> "758037F2211"
                0x750 to "1A87" -> "758055A87414243"
                0x750 to "2110" -> "75804611 0AABB".replace(" ", "")
                0x750 to "2111" -> "758037F2131"
                0x750 to "2112" -> "758037F2131"
                0x750 to "1802FF00" -> "75805580193010A"         // KWP 58: 1 code, B1301, status 0A
                0x7E0 to "1902FF" -> "7E8035902FF"               // UDS 59 02 FF: no codes
                // A body computer the Mitsubishi way: asked on 620, answering on 504.
                0x620 to "22F187" -> "504037F2211"
                0x620 to "2101" -> "504066101DEADBE"
                else -> "NO DATA"
            }
        }
        override fun close() {}
    }

    @Test fun exploringFindsTheComputersAndWhatTheyShare() {
        val car = FakeCar()
        val session = ObdSession(car)
        val r = session.explore(progress = {}, cancelled = { false })
        assertEquals(listOf(0x620, 0x750, 0x7E0), r.ecus.map { it.requestId }.sorted())
        val etacs = r.ecus.first { it.requestId == 0x620 }
        assertEquals("answers below 7xx are heard", 0x504, etacs.responseId)
        assertEquals(listOf(0xDE, 0xAD, 0xBE), etacs.localIds[0x01])
        val engine = r.ecus.first { it.requestId == 0x7E0 }
        assertEquals(0x7E8, engine.responseId)
        assertTrue(engine.speaksUds)
        assertTrue(engine.ident.contains("part number" to "1860B123"))
        assertTrue(engine.ident.contains("system name" to "ECU"))
        assertEquals(listOf(0x11, 0x22, 0x33), engine.localIds[0x01])
        val body = r.ecus.first { it.requestId == 0x750 }
        assertFalse(body.speaksUds)
        assertEquals(listOf(0xAA, 0xBB), body.localIds[0x10])
        // Never asked for the VIN or serial numbers; the adapter is set up again at the end.
        assertTrue(car.sent.none { it == "0902" || it == "22F190" || it == "22F18C" })
        assertEquals("ATZ", car.sent.first { it == "ATZ" })
        assertTrue("reset after exploring", car.sent.lastIndexOf("ATZ") > car.sent.indexOf("2101"))
        assertEquals("KWP fault codes", listOf("B1301"), body.codes)
        assertEquals(mapOf(0x31 to 2), body.refusals)
        assertEquals(emptyList<String>(), engine.codes)
        val text = Explorer.text(r, "2 Dec")
        assertTrue(text, text.contains("fault codes: B1301") && text.contains("21xx refused: 2x out of range"))
        assertTrue(text, text.contains("Computer 7E0 -> 7E8 = engine computer - UDS") && text.contains("2101: 11 22 33"))
    }

    @Test fun stoppingStopsAndStillResets() {
        val car = FakeCar()
        var asked = 0
        val r = ObdSession(car).explore(progress = {}, cancelled = { ++asked > 20 })
        assertEquals("stopped", r.stoppedEarly)
        assertTrue(car.sent.last().startsWith("01") || car.sent.contains("ATZ"))
    }

    @Test fun theBatteryGuardStopsTheScan() {
        // Falls 0.1 V per reading: 12.0, 11.9, ... - stops once under 11.5 V.
        var v = 12.1
        val car = FakeCar { v -= 0.1; "%.1fV".format(java.util.Locale.US, v) }
        val r = ObdSession(car).explore(progress = {}, cancelled = { false })
        assertTrue(r.stoppedEarly, r.stoppedEarly!!.startsWith("battery at 11.4 V"))
        assertEquals(12.0, r.voltsStart!!, 0.01)
        assertTrue(r.voltsMin!! < 11.5)
        assertTrue("adapter set up again", car.sent.contains("ATZ"))
        assertTrue(Explorer.text(r, "x").contains("Battery: 12.0 V at the start"))
    }

    @Test fun drivingOffStopsTheScanAndTheTeaching() {
        var asked = 0
        val car = FakeCar(kmh = { if (++asked > 5) 4 else 3 })
        val r = ObdSession(car).explore(progress = {}, cancelled = { false })
        assertEquals("the car is moving", r.stoppedEarly)
        assertTrue("adapter set up again", car.sent.lastIndexOf("ATZ") > car.sent.lastIndexOf("010D"))

        val teach = FakeCar(kmh = { asked })
        val s = ObdSession(teach)
        s.teachBegin()
        asked = 3; assertFalse(s.drivingOff(com.daand.drivemusic.obd.Teach.BODY))
        assertEquals("back to the body computer", listOf(0xDE, 0xAD, 0xBE), s.teachSweep(listOf(0x01), { false })[0x01])
        asked = 40; assertTrue(s.drivingOff(com.daand.drivemusic.obd.Teach.BODY))
        assertFalse("no answer is standing still", ObdSession(object : ObdLink {
            override fun send(cmd: String, timeoutMs: Long) = "NO DATA"
            override fun close() {}
        }).drivingOff(com.daand.drivemusic.obd.Teach.BODY))
    }

    /** Owner: the immobiliser (600) is left alone for good. */
    @Test fun theImmobiliserIsNeverAsked() {
        val car = FakeCar()
        ObdSession(car).explore(progress = {}, cancelled = { false })
        assertTrue("ATSH601" in car.sent && "ATSH5FF" in car.sent)
        assertFalse("ATSH600" in car.sent)
    }

    @Test fun aLowBatteryDoesNotStartTheScan() {
        val car = FakeCar { "11.3V" }
        val r = ObdSession(car).explore(progress = {}, cancelled = { false })
        assertTrue(r.stoppedEarly!!.contains("not started"))
        assertTrue("no computer was asked anything", car.sent.none { it == Explorer.PROBE })
    }

    @Test fun aHealthyBatteryIsReportedToo() {
        val r = ObdSession(FakeCar { "14.1V" }).explore(progress = {}, cancelled = { false })
        assertEquals(null, r.stoppedEarly)
        assertEquals(14.1, r.voltsEnd!!, 0.01)
    }

    @Test fun faultCodesAreDecoded() {
        assertEquals("P0420", Explorer.dtc(0x04, 0x20))
        assertEquals("B1301", Explorer.dtc(0x93, 0x01))
        assertEquals("U1004", Explorer.dtc(0xD0, 0x04))
        assertEquals("C0047", Explorer.dtc(0x40, 0x47))
        // UDS, after the 59: 02 (echo), availability mask, then code hi, lo, failure type, status (0 = nothing).
        assertEquals(listOf("U1004"), Explorer.codes(listOf(0x02, 0xFF, 0xD0, 0x04, 0x00, 0x09, 0x93, 0x01, 0x00, 0x00), uds = true))
        assertEquals(listOf("B1301", "P0830"), Explorer.codes(listOf(0x02, 0x93, 0x01, 0x0A, 0x08, 0x30, 0x20), uds = false))
    }

    @Test fun aPartNumberNamesTheComputer() {
        assertEquals("climate control", Explorer.nameFromParts(listOf("7820A403")))   // the owner's ASX climate unit
        assertEquals("body computer (ETACS)", Explorer.nameFromParts(listOf("x", "8637A826 v2")))
        assertEquals("engine computer", Explorer.nameFromParts(listOf("1860B123")))
        assertEquals(null, Explorer.nameFromParts(listOf("ECU", "12345678")))
        assertEquals("the owner's find: a 2015 ASX's 8638A053", "DC/DC converter (Stop & Go)", Explorer.nameFromParts(listOf("8638A053")))
        assertEquals("USB/audio box (likely)", Explorer.nameFromParts(listOf("8750A203")))
        assertEquals("Auto Stop & Go computer", Explorer.nameFromParts(listOf("1640A020")))
        val r = Explorer.Report(0, emptyList(), listOf(Explorer.Ecu(0x688, 0x511, true, listOf("part number" to "7820A403"))), 1)
        assertTrue(Explorer.text(r, "x").contains("Computer 688 -> 511 = climate control"))
    }

    @Test fun aVinInsideADataBlockIsHiddenInTheHexToo() {
        val vin = "ZZZ0TESTXYZ000001".map { it.code }   // made up, VIN-shaped
        assertEquals("21 05 <VIN hidden> 00 FF", Explorer.hex(listOf(0x21, 0x05) + vin + listOf(0x00, 0xFF)))
        assertEquals("ordinary data stays", "41 42 43 00 01", Explorer.hex(listOf(0x41, 0x42, 0x43, 0x00, 0x01)))
    }
}
