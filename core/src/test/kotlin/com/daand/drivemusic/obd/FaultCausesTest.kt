package com.daand.drivemusic.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class FaultCausesTest {
    /** Every code the workshop manual lists for this engine (2012, group 13A). */
    private val manual = ("P0010 P0011 P0031 P0032 P0037 P0038 P0068 P0107 P0108 P0112 P0113 P0117 P0118 P0121 P0122 P0123 P0125 P0131 P0132 P0133 " +
        "P0134 P0137 P0138 P0140 P0171 P0172 P0201 P0202 P0203 P0204 P0221 P0222 P0223 P0300 P0301 P0302 P0303 P0304 P0327 P0328 P0335 P0340 " +
        "P0421 P0443 P0500 P0513 P0515 P0602 P0604 P0606 P060B P060D P061A P061C P061F P0620 P0622 P062F P0630 P0638 P0642 P0657 P1231 P1238 " +
        "P1240 P1242 P1243 P1603 P1608 P1609 P2100 P2101 P2122 P2123 P2127 P2128 P2135 P2138 P2252 P2253 P2530 U0001 U0121 U0131 U0141 U0167 " +
        "U0415 U1004").split(" ")

    @Test fun everyCodeOfThisEngineHasCausesInBothLanguages() {
        for (c in manual) {
            val (en, nl) = listOf(false, true).map { FaultCauses.of(c, it)!! }
            assertTrue(c, en.first.isNotBlank() && en.causes.size >= 2 && en.causes.size == nl.causes.size)
            assertTrue("$c is translated", en.first != nl.first && en.causes.zip(nl.causes).none { (a, b) -> a == b })
        }
        assertNull("this engine has no air flow sensor", FaultCauses.of("P0101", false))
        for (t in listOf(FaultCauses.THERMOSTAT, FaultCauses.HOT, FaultCauses.BATTERY)) assertNotNull(t, FaultCauses.of(t, true))
    }

    @Test fun togetherSaysWhatNoneOfThemSaysAlone() {
        fun notes(vararg c: String) = FaultCauses.together(c.toList(), false)
        assertTrue(notes("P0171").isEmpty())
        assertTrue(notes("P0300", "P0171").single().contains("air leak"))
        assertTrue(notes("P0302", "P0421").single().contains("misfires fixed first"))
        assertTrue(notes("P0421", "P0133").single().contains("oxygen sensors"))
        assertTrue("two sensors may be two sensors", notes("P0117", "P0107").isEmpty())
        assertTrue(notes("P0117", "P0107", "U0141").single().contains("bad earth"))
        assertTrue(notes("P0620", FaultCauses.BATTERY).single().contains("alternator"))
    }

    private val day = 86_400_000L

    @Test fun aClearClimbGetsADateAndNoiseDoesNot() {
        val rnd = Random(3)
        // 6.5% now and half a percent more every week: 12.5% is 12 weeks on.
        val climb = List(40) { i -> i * day to 6.5 - (39 - i) * 0.5 / 7 + rnd.nextGaussian() * 0.6 }
        val weeks = Forecast.weeks(climb, 12.5)!!
        assertTrue("in $weeks weeks", weeks in 9..16)
        assertNull("already there", Forecast.weeks(climb.map { (t, v) -> t to v + 9 }, 12.5))
        assertNull("falling", Forecast.weeks(climb.map { (t, v) -> t to 10 - v }, 12.5))
        assertNull("too few drives", Forecast.weeks(climb.takeLast(8), 12.5))
        assertNull("too few days", Forecast.weeks(climb.map { (t, v) -> t / 10 to v }, 12.5))
        // A healthy engine near 6%, going up and down 2% from drive to drive: a date by chance in fewer than 1 of 100 looks.
        val wrong = (1..1000).count { Forecast.weeks(List(12 + it % 48) { i -> i * 2 * day to 6 + rnd.nextGaussian() * 2 }, 12.5) != null }
        assertTrue("$wrong of 1000", wrong < 10)
    }

    @Test fun oddDrivesDontMoveIt() {
        val climb = List(40) { i -> i * day to 6.5 - (39 - i) * 0.5 / 7 }
        val odd = climb.mapIndexed { i, p -> if (i % 9 == 4) p.first to 20.0 else p }
        assertEquals(Forecast.weeks(climb, 12.5)!!.toDouble(), Forecast.weeks(odd, 12.5)!!.toDouble(), 3.0)
    }
}
