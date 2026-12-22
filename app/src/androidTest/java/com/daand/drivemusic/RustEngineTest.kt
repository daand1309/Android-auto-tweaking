package com.daand.drivemusic

import com.daand.drivemusic.obd.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class RustEngineTest {
    @Test fun theEngineLoadsOnADevice() = assertNotNull(RustEngine.state, RustEngine.version)

    /** The calls back and forth under Android's own runtime, what the adapter throws included (RustCarTest has the rest). */
    @Test fun rustReadsTheCarTheSameOnADevice() {
        var gone = false
        val adapter = object : ObdLink {
            override fun send(cmd: String, timeoutMs: Long): String = if (gone) throw IOException("dropped") else when (cmd) {
                "0100" -> "SEARCHING...\r4100BE3FA813\r\r"
                "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)\r\r"
                "ATRV" -> "14.1V\r\r"
                "0101" -> "41018107E500\r\r"
                "010C" -> "410C1AF8\r\r"
                "03" -> "43010420\r\r"
                "217E" -> "50404617E3E08\r\r"
                else -> if (cmd.startsWith("AT")) "OK\r\r" else "NO DATA\r\r"
            }
            override fun close() {}
        }
        val gears = GearCoach(); val stored = CodeTracker(); val pending = CodeTracker()
        CarCompared(30, emptySet(), stored, pending, gears).use { compared ->
            val session = ObdSession(adapter, rust = compared)
            assertNull(session.start())
            val trip = Trip(); val alerts = CarAlerts(30, emptySet(), stored, pending)
            for (i in 0 until 40) {
                val s = session.read(null, full = true, readCodes = true)
                assertEquals(listOf("P0420"), s.codes)
                trip.add(s); gears.add(s, true)
                compared.reading(s, alerts.check(s), alerts, trip, gears)
                session.readQuick(); session.readBody(); session.readFreezeIfDue()
            }
            gone = true
            runCatching { session.read(null, full = true, readCodes = true) }
            assertEquals("ENGINE: car compared, 163 questions and 40 readings, 0 differ", compared.line())
        }
    }
}
