package com.daand.drivemusic

import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.StopGo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StopGoTest {
    private fun s(t: Int, rpm: Int?, kmh: Int?, coolant: Int = 85, amb: Int? = 8) =
        CarSnapshot(at = t * 1000L, rpm = rpm, speedKmh = kmh, coolantC = coolant, ambientC = amb)

    @Test fun theCarsOwnRules() {
        assertTrue(StopGo.blockers(5, 85, 600, true).isEmpty())
        val winter = StopGo.blockers(-2, 48, 120, true).map { it.first }
        assertEquals(listOf(StopGo.Block.COLD_OUTSIDE, StopGo.Block.COLD_ENGINE, StopGo.Block.JUST_STARTED), winter)
        assertEquals(StopGo.Block.NOT_DRIVEN, StopGo.blockers(null, null, null, false).single().first)
    }

    @Test fun aColdMorningStopSaysWhy() {
        val w = StopGo.Watch()
        assertNull(w.feed(s(0, 900, 0, coolant = 20, amb = -3)))
        assertNull(w.feed(s(60, 2000, 40, coolant = 40, amb = -3)))
        assertNull(w.feed(s(100, 850, 0, coolant = 45, amb = -3)))
        val line = w.feed(s(109, 850, 0, coolant = 45, amb = -3))!!
        assertTrue(line, line.contains("kept running") && line.contains("outside -3 °C") && line.contains("engine 45 °C"))
        assertNull("once per stop", w.feed(s(115, 850, 0, coolant = 45, amb = -3)))
        assertEquals("STOPGO: this drive 0 auto stops, engine kept running at 1 stop (below 0 °C outside 1x, " +
            "engine below 60 °C 1x, started under 3 min ago 1x)", w.summary())
    }

    @Test fun aWarmStopWhereItStillDidntStopNamesTheRest() {
        val w = StopGo.Watch()
        w.feed(s(0, 900, 0)); w.feed(s(300, 2000, 50)); w.feed(s(400, 850, 0))
        val line = w.feed(s(410, 850, 0))!!
        assertTrue(line, line.contains(StopGo.THE_REST))
        assertFalse("not a problem in the log viewer", LogFilter.isProblem(line))
    }

    @Test fun lightsOnExplainAStopButNeverMakeItAStall() {
        val w = StopGo.Watch()
        w.feed(s(0, 900, 0)); w.feed(s(300, 2000, 50)); w.feed(s(400, 850, 0), lightsOn = true)
        val line = w.feed(s(410, 850, 0), lightsOn = true)!!
        assertTrue(line, line.contains("blocked by the lights being on"))
        assertEquals("STOPGO: engine auto-stopped (stop 1 this drive, with the lights on)", w.feed(s(412, 0, 0), lightsOn = true))
        assertEquals("STOPGO: this drive 1 auto stop, engine kept running at 1 stop (lights on 1x)", w.summary())
    }

    @Test fun anAutoStopIsCountedAndTheRestartTimed() {
        val w = StopGo.Watch()
        w.feed(s(0, 900, 0)); w.feed(s(300, 2000, 50)); w.feed(s(400, 850, 0))
        assertEquals("STOPGO: engine auto-stopped (stop 1 this drive)", w.feed(s(402, 0, 0)))
        assertNull(w.feed(s(410, 0, 0)))
        assertEquals("STOPGO: engine restarted after 20 s", w.feed(s(422, 1100, 0)))
        assertEquals(1, w.autoStops)
        assertEquals("STOPGO: this drive 1 auto stop, engine kept running at 0 stops", w.summary())
    }

    @Test fun aStallIsNotCountedAsStopAndGo() {
        val w = StopGo.Watch()
        w.feed(s(0, 900, 0, coolant = 30)); w.feed(s(20, 1500, 10, coolant = 30))
        val line = w.feed(s(25, 0, 0, coolant = 30))!!
        assertTrue(line, line.contains("a stall?"))
        assertEquals(0, w.autoStops)
        w.feed(s(30, 900, 0, coolant = 30))
        assertEquals("STOPGO: this drive 0 auto stops, engine kept running at 0 stops, engine stopped 1 time while " +
            "Stop & Go was blocked (a stall?)", w.summary())
    }

    @Test fun keyOffIsNotAnAutoStop() {
        val w = StopGo.Watch()
        w.feed(s(0, 900, 0)); w.feed(s(300, 2000, 50)); w.feed(s(400, 850, 0))
        assertNull("no answer = ignition off", w.feed(s(402, null, null)))
        assertEquals("STOPGO: no stop of 8 s or longer this drive (no standstill over 1 s)", w.summary())
    }

    @Test fun aDriveWithoutStopsSaysSo() {
        assertNull("never saw the engine", StopGo.Watch().summary())
        val w = StopGo.Watch()
        w.feed(s(0, 900, 0)); w.feed(s(60, 2000, 50))
        assertEquals("STOPGO: no stop of 8 s or longer this drive (no standstill over 1 s)", w.summary())
        w.feed(s(70, 850, 0)); w.feed(s(75, 850, 0)); w.feed(s(76, 2000, 30))
        assertEquals("STOPGO: no stop of 8 s or longer this drive (longest standstill 5 s)", w.summary())
    }
}
