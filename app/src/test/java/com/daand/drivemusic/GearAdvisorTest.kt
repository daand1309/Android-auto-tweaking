package com.daand.drivemusic

import com.daand.drivemusic.obd.DriveStyle
import com.daand.drivemusic.obd.GearAdvisor
import com.daand.drivemusic.obd.GearAdvisor.Kind
import com.daand.drivemusic.roads.RoadEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The drive modes' gear advice: rev bands per mode, no lugging, and lifting off for what's coming on the road. */
class GearAdvisorTest {
    private val g = GearAdvisor()
    private fun rpm(gear: Int, kmh: Int) = g.rpmIn(gear, kmh)

    /** The advice once settled: the same reading held for 2 s at speed [kmh] (rising by [accelKmhS] per second). */
    private fun held(gear: Int, kmh: Int, style: DriveStyle, load: Double = 35.0, accelKmhS: Double = 0.0,
                     coming: RoadEvents.Coming = RoadEvents.Coming.NONE): GearAdvisor.Advice {
        val a = GearAdvisor()
        var out = a.advise(GearAdvisor.Reading(0, kmh, rpm(gear, kmh), load), style, false)
        for (t in 1..10) {
            val v = (kmh + accelKmhS * t * 0.25).toInt()
            out = a.advise(GearAdvisor.Reading(t * 250L, v, rpm(gear, v), load, coming = coming), style, false)
        }
        return out
    }

    @Test fun knowsTheGearFromRevsAndSpeed() {
        assertEquals(3, g.gearOf(50, rpm(3, 50)))
        assertEquals(5, g.gearOf(100, rpm(5, 100)))
        assertNull(g.gearOf(50, 900))            // clutch down / neutral: no gear fits
        assertNull(g.gearOf(0, 800))
    }

    @Test fun labouringMeansGoingDownNotUp() {
        // 5th at 50 km/h, pulling hard: ~1400 rpm - the car's own lamp would be happy, the engine isn't.
        val a = held(5, 50, DriveStyle.NORMAL, load = 85.0)
        assertEquals(Kind.DOWN, a.kind)
        assertEquals(3, a.to)                     // 4th is still under 2300 rpm at 50; 3rd pulls
        // Eco too: low revs under load cost more fuel, not less.
        assertEquals(Kind.DOWN, held(5, 45, DriveStyle.ECO, load = 70.0).kind)
    }

    @Test fun neverSentUpIntoLugging() {
        // 4th at 80 on the flat: ~2850 rpm, 5th (~2270) is fine.
        assertEquals(5, held(4, 80, DriveStyle.NORMAL, load = 60.0).to)
        // The same uphill, the engine working hard: 5th would labour - stay in 4th.
        assertEquals(Kind.NONE, held(4, 80, DriveStyle.NORMAL, load = 85.0).kind)
    }

    @Test fun eachModeShiftsUpAtItsOwnRevs() {
        // 2nd, speeding up gently through 35 km/h: ~2350 rpm.
        assertEquals(Kind.NONE, held(2, 35, DriveStyle.NORMAL, load = 50.0, accelKmhS = 4.0).kind)
        // 2nd at 39 km/h, speeding up: ~2600 rpm - Eco says up (to 3rd: ~1850 rpm still pulls).
        val eco = held(2, 39, DriveStyle.ECO, load = 50.0, accelKmhS = 4.0)
        assertEquals(Kind.UP, eco.kind); assertEquals(3, eco.to)
        // Performance only near the top.
        assertEquals(Kind.NONE, held(2, 60, DriveStyle.PERFORMANCE, load = 70.0, accelKmhS = 8.0).kind)
        assertEquals(Kind.SHIFT_NOW, held(2, 92, DriveStyle.PERFORMANCE, load = 90.0, accelKmhS = 8.0).kind)
    }

    @Test fun cruisingHighInEcoSkipsAGearWhenItPulls() {
        // 3rd at 70 steady: ~3300 rpm. 4th ~2500, 5th ~1980: Eco goes straight to 5th.
        val a = held(3, 70, DriveStyle.ECO, load = 30.0)
        assertEquals(Kind.UP, a.kind); assertEquals(5, a.to)
        // Normal just one up.
        assertEquals(4, held(3, 70, DriveStyle.NORMAL, load = 30.0).to)
    }

    @Test fun liftsOffForASlowerRoadAhead() {
        // 80 km/h in 5th, a 50 zone 220 m ahead: rolling down to 50 in gear takes about that.
        val coming = RoadEvents.Coming(listOf(RoadEvents.Slow(220f, 50, RoadEvents.LIMIT)), null)
        val a = held(5, 80, DriveStyle.ECO, load = 40.0, coming = coming)
        assertEquals(Kind.LIFT_OFF, a.kind)
        assertEquals("50 zone in 220 m · stay in gear", a.sub)
        // Far off yet: nothing. Performance: never.
        assertEquals(Kind.NONE, held(5, 80, DriveStyle.ECO, load = 40.0,
            coming = RoadEvents.Coming(listOf(RoadEvents.Slow(900f, 50, RoadEvents.LIMIT)), null)).kind)
        assertEquals(Kind.NONE, held(5, 80, DriveStyle.PERFORMANCE, load = 40.0, coming = coming).kind)
    }

    @Test fun noShiftingUpJustBeforeSlowingDown() {
        // 3rd at 60, cruising at ~2860 rpm (Normal would say up), a roundabout 240 m on: stay in 3rd (nearer, it
        // would be "lift off").
        val coming = RoadEvents.Coming(listOf(RoadEvents.Slow(240f, 30, RoadEvents.ROUNDABOUT)), null)
        val a = held(3, 60, DriveStyle.NORMAL, load = 30.0, coming = coming)
        assertEquals(Kind.HOLD, a.kind); assertEquals(3, a.to)
    }

    @Test fun lightsOnlyInEco() {
        val coming = RoadEvents.Coming(listOf(RoadEvents.Slow(120f, 30, RoadEvents.LIGHTS)), null)
        assertEquals(Kind.LIFT_OFF, held(4, 60, DriveStyle.ECO, load = 40.0, coming = coming).kind)
        assertEquals(Kind.NONE, held(4, 60, DriveStyle.NORMAL, load = 40.0, coming = coming).kind)
    }

    @Test fun theLiftOffHintShowsWhileTheDistanceCountsDown() {
        // Driving at 80 towards a 50 zone, one reading every 250 ms: the distance in the text changes all the time.
        val a = GearAdvisor()
        var out: GearAdvisor.Advice? = null
        for (t in 0..12) {
            val m = 300f - t * 5.5f
            val coming = RoadEvents.Coming(listOf(RoadEvents.Slow(m, 50, RoadEvents.LIMIT)), null)
            out = a.advise(GearAdvisor.Reading(t * 250L, 80, rpm(5, 80), 40.0, coming = coming), DriveStyle.ECO, false)
        }
        assertEquals(Kind.LIFT_OFF, out!!.kind)
        assertEquals("50 zone in 230 m · stay in gear", out.sub)     // the latest distance, not the first
    }

    @Test fun shiftingAsAdvisedClearsTheAdviceAtOnce() {
        val a = GearAdvisor()
        var t = 0L
        fun feed(gear: Int, kmh: Int) = a.advise(GearAdvisor.Reading(t, kmh, rpm(gear, kmh), 30.0), DriveStyle.NORMAL, false).also { t += 250 }
        repeat(8) { feed(3, 70) }
        assertEquals(Kind.UP, feed(3, 70).kind)
        // Shifted into 4th: no "Up to 4" any more, straight away.
        val after = feed(4, 70)
        assertEquals(Kind.NONE, after.kind); assertEquals(4, after.gear)
    }
}
