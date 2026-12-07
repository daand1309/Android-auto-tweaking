package com.daand.drivemusic

import com.daand.drivemusic.obd.Elm327
import com.daand.drivemusic.obd.ObdSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The faster connection and the quick speed/rpm questions while Drive Mode shows the car. */
class ObdQuickTest {
    @Test fun theEssentialsFirstTheExtrasAfterTheFirstReading() {
        val link = FakeElm(FakeElm.ASX + mapOf("0151" to "415101\r\r"))
        val s = ObdSession(link)
        assertNull(s.startCore())
        // Nothing slow before the first numbers: no catalyst test, no fuel type.
        assertFalse(link.sent.contains("0621")); assertFalse(link.sent.contains("0151"))
        s.startExtras()
        assertTrue(link.sent.contains("0621"))
    }

    @Test fun quickReadingIsOneCombinedQuestionForRpmAndSpeed() {
        val link = FakeElm(FakeElm.ASX + mapOf("010C0D" to "410C1AF80D32\r\r"))
        val s = ObdSession(link)
        assertNull(s.startCore())
        link.sent.clear()
        val got = s.readQuick()
        assertEquals(listOf("010C0D"), link.sent)
        assertEquals(1726, Elm327.rpm(got[0x0C]!!)); assertEquals(50, Elm327.speedKmh(got[0x0D]!!))
    }

    @Test fun quickReadingFallsBackToSingleQuestions() {
        // The combined question goes unanswered: each value is asked on its own (like every other reading).
        val link = FakeElm(FakeElm.ASX)
        val s = ObdSession(link)
        assertNull(s.startCore())
        link.sent.clear()
        val got = s.readQuick()
        assertEquals(listOf("010C0D", "010C", "010D"), link.sent)
        assertEquals(50, Elm327.speedKmh(got[0x0D]!!))
    }
}
