package com.daand.drivemusic.roads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceTest {
    /** A drive north from (52.0, 5.0): a fix a second, 10 m/s, a motion line every 250 ms. */
    private fun drive(seconds: Int): Trace {
        val fixes = (0..seconds).map { Trace.Fix(it * 1000L, 52.0 + it * 10 / 111_195.0, 5.0, 5f, 10f, if (it == 0) null else 0f, 0.0, 0, 0) }
        val motion = (0..seconds * 4).map { Trace.Motion(it * 250L, 0.0, 36) }
        return Trace(fixes, motion)
    }

    @Test fun whatIsWrittenReadsBack() {
        val t = Trace.parse(drive(20).toText())!!
        assertEquals(21, t.fixes.size); assertEquals(81, t.motion.size)
        assertEquals(52.00009, t.fixes[1].lat, 1e-6); assertNull(t.fixes[0].bearing); assertEquals(0f, t.fixes[1].bearing!!, 0f)
        assertEquals(36, t.motion[3].kmh)
    }

    @Test fun aHalfWrittenLastLineIsTheEndOfTheDrive() {
        val text = drive(5).toText().trimEnd() + "\nF 6000 52.00"   // killed mid-line
        assertEquals(6, Trace.parse(text)!!.fixes.size)
    }

    @Test fun otherTextIsNotATrace() { assertNull(Trace.parse("hello")) }

    @Test fun sharingLeavesOutTheFirstAndLastTwoHundredMetres() {
        val t = drive(100).trimmed()!!   // 1000 m: 200 m cut at each end
        assertTrue(t.fixes.first().tMs / 1000 in 20..21)   // the 200 m mark, to the rounding
        assertTrue(t.fixes.last().tMs / 1000 in 79..80)
        assertNotNull(t.motion.firstOrNull()); assert(t.motion.all { it.tMs in t.fixes.first().tMs..t.fixes.last().tMs })
    }

    @Test fun aDriveShorterThanThatSharesNothing() { assertNull(drive(30).trimmed()) }   // 300 m: nothing is further than 200 m from both ends
}
