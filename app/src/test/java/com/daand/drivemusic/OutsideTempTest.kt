package com.daand.drivemusic

import com.daand.drivemusic.obd.OutsideTemp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The car's own sensor said 26-31 °C in December (18 and 19 Dec 2026 logs), the forecast 7-10 °C. */
class OutsideTempTest {
    @Test fun theWeatherServiceComesFirst() {
        val o = OutsideTemp()
        assertEquals(8, o.value(carC = 26, weatherC = 8.2))
    }

    @Test fun withoutWeatherTheLowestTheCarSaidThisDrive() {
        val o = OutsideTemp()
        o.value(9, null); assertEquals(9, o.value(9, null))
        assertEquals("engine heat only ever makes it read too warm", 9, o.value(29, null))
        assertEquals("getting colder on the way counts", 4, o.run { value(4, null); value(4, null) })
    }

    @Test fun oneStrangeLowAnswerIsNotBelieved() {
        val o = OutsideTemp()
        o.value(12, null); o.value(12, null); o.value(-40, null)
        assertEquals(12, o.value(13, null))
        val first = OutsideTemp()
        first.value(-40, null)
        assertEquals("not as the very first answer either", 12, first.value(12, null))
    }

    @Test fun nothingKnownIsNothingShown() = assertNull(OutsideTemp().value(null, null))
}
