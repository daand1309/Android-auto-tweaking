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
        for (ok in listOf("2101", "21FF", "22F187", "1A87", "0904", "090A", "ATH1", "ATSH7E0", "ATCF700", "ATCM700", "ATST32", "ATAR"))
            assertTrue(ok, ReadOnly.allowed(ok))
        // Writes, controls, sessions, resets, security access, routines, downloads - never.
        for (no in listOf("04", "1003", "1001", "1101", "14FFFFFF", "2701", "2EF19041", "3B01", "2F000000", "3101FF00",
                "3400", "3E00", "85", "28", "22F1", "22F18700", "21", "2101FF", "ATSH7E", "ATSH7E00", "ATCRA7E8", "ATMA"))
            assertFalse("'$no'", ReadOnly.allowed(no))
    }

    /** A small CAN car: engine 7E0 -> 7E8 (UDS), body computer 750 -> 758 (KWP, speaks 21/1A only). */
    private class FakeCar : ObdLink {
        val sent = mutableListOf<String>()
        private var header = 0x7DF
        override fun send(cmd: String, timeoutMs: Long): String {
            assertTrue("only questions: '$cmd'", ReadOnly.allowed(cmd))
            sent += cmd
            if (cmd.startsWith("ATSH")) { header = cmd.substring(4).toInt(16); return "OK" }
            if (cmd == "ATZ") { header = 0x7DF; return "ELM327 v2.3" }
            if (cmd.startsWith("AT")) return "OK"
            if (cmd == "0100") return "4100BE3FA813"
            return when (header to cmd) {
                0x7E0 to "22F187" -> "7E8100B62F187313836\r7E82130423132330000"
                0x7E0 to "22F197" -> "7E80662F197454355"
                0x7E0 to "22F18A" -> "7E8 14 62 F1 8A 4A 4D 42"   // unreadable length: ignored, not a crash
                0x7E0 to "2101" -> "7E8056101112233"
                0x750 to "22F187" -> "758037F2211"
                0x750 to "1A87" -> "758055A87414243"
                0x750 to "2110" -> "75804611 0AABB".replace(" ", "")
                else -> "NO DATA"
            }
        }
        override fun close() {}
    }

    @Test fun exploringFindsTheComputersAndWhatTheyShare() {
        val car = FakeCar()
        val session = ObdSession(car)
        val r = session.explore(progress = {}, cancelled = { false })
        assertEquals(listOf(0x7E0, 0x750).sorted(), r.ecus.map { it.requestId }.sorted())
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
        val text = Explorer.text(r, "2 Dec")
        assertTrue(text, text.contains("Computer 7E0 -> 7E8 (engine?) - UDS") && text.contains("2101: 11 22 33"))
    }

    @Test fun stoppingStopsAndStillResets() {
        val car = FakeCar()
        var asked = 0
        val r = ObdSession(car).explore(progress = {}, cancelled = { ++asked > 20 })
        assertEquals("stopped", r.stoppedEarly)
        assertTrue(car.sent.last().startsWith("01") || car.sent.contains("ATZ"))
    }
}
