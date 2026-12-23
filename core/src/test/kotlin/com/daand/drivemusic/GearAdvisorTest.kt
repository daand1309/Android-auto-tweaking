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
        assertNull(g.gearOf(31, 867))            // idling with the clutch down, though it happens to fit 5th (first drive)
        assertNull(g.gearOf(0, 800))
    }

    @Test fun labouringMeansGoingDownNotUp() {
        // 5th at 50 km/h, pulling hard: ~1400 rpm - the car's own lamp would be happy, the engine isn't.
        val a = held(5, 50, DriveStyle.NORMAL, load = 85.0)
        assertEquals(Kind.DOWN, a.kind)
        assertEquals(3, a.to)                     // 4th (~1780) is under 1800 + 200 at 50; 3rd pulls
        // Eco too: low revs under load cost more fuel, not less.
        assertEquals(Kind.DOWN, held(5, 45, DriveStyle.ECO, load = 70.0).kind)
    }

    @Test fun neverSentUpIntoLugging() {
        // 3rd at 50 steady, Eco: ~2380 rpm. Light load: 4th (~1780) is fine.
        assertEquals(4, held(3, 50, DriveStyle.ECO, load = 30.0).to)
        // The same with the engine working hard: 4th would labour - stay in 3rd.
        assertEquals(Kind.NONE, held(3, 50, DriveStyle.ECO, load = 85.0).kind)
    }

    @Test fun whatTheFirstDriveNaggedAboutIsFine() {
        // Cruising 60 in 5th at ~1700 rpm, half load: the thriftiest way to drive, not labouring.
        assertEquals(Kind.NONE, held(5, 60, DriveStyle.NORMAL, load = 57.0).kind)
        // Rolling at 22 km/h in 2nd, light load: fine. Never "Down to 1" on the move.
        assertEquals(Kind.NONE, held(2, 22, DriveStyle.NORMAL, load = 27.0).kind)
        assertEquals(Kind.NONE, held(2, 22, DriveStyle.NORMAL, load = 95.0).kind)
        // Flooring it in 4th to 92 km/h (~3270 rpm): you want the revs - no "Up to 5" yet in Normal.
        assertEquals(Kind.NONE, held(4, 92, DriveStyle.NORMAL, load = 100.0, accelKmhS = 2.0).kind)
        // But 4th at 43 km/h pressing hard (~1530 rpm) is labouring: down to 3rd.
        val a = held(4, 43, DriveStyle.NORMAL, load = 85.0)
        assertEquals(Kind.DOWN, a.kind); assertEquals(3, a.to)
    }

    /** The drive of 23 Dec 2026: "Down to 2" at 38 km/h, and "stay in gear" coming and going at 1500 rpm. */
    @Test fun oneGearDownWhenThatPullsAndNoFlickering() {
        assertEquals(3, held(4, 38, DriveStyle.ECO, load = 85.0).to)
        val a = GearAdvisor()
        val ring = RoadEvents.Coming(listOf(RoadEvents.Slow(80f, 25, RoadEvents.ROUNDABOUT)), null)
        val said = listOf(1519, 1519, 1519, 1519, 1519, 1519, 1500, 1503, 1476, 1510).mapIndexed { i, rpm ->
            a.advise(GearAdvisor.Reading(i * 250L, 43, rpm, 43.0, coming = ring), DriveStyle.ECO, false).sub }.filter { it.isNotEmpty() }
        assertEquals(setOf("roundabout in 80 m · stay in gear"), said.toSet())
    }

    @Test fun aShiftClearsTheAdviceAndTheNextOneSettles() {
        val a = GearAdvisor()
        var t = 0L
        fun feed(gear: Int, kmh: Int, load: Double) = a.advise(GearAdvisor.Reading(t, kmh, rpm(gear, kmh), load), DriveStyle.NORMAL, false).also { t += 250 }
        repeat(10) { feed(5, 45, 90.0) }
        assertEquals(Kind.DOWN, feed(5, 45, 90.0).kind)
        // Shifting down through 4th (the load still reads high): nothing at once, not "Down to 3" flashing up.
        assertEquals(Kind.NONE, feed(4, 45, 90.0).kind)
        assertEquals(Kind.NONE, feed(3, 45, 60.0).kind)
    }

    @Test fun eachModeShiftsUpAtItsOwnRevs() {
        // 2nd, speeding up gently through 35 km/h: ~2350 rpm.
        assertEquals(Kind.NONE, held(2, 35, DriveStyle.NORMAL, load = 50.0, accelKmhS = 2.0).kind)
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

    /** 19 Dec 2026, 09:20: "Lift off, bend in 200 m" while pulling from 89 to 106 km/h up a slip road. */
    @Test fun noLiftOffForABendWhilePressingOn() {
        val bend = RoadEvents.Coming(listOf(RoadEvents.Slow(220f, 60, RoadEvents.BEND)), null)
        assertEquals("cruising: yes", Kind.LIFT_OFF, held(4, 85, DriveStyle.ECO, load = 45.0, coming = bend).kind)
        val pressing = held(4, 85, DriveStyle.ECO, load = 100.0, accelKmhS = 5.0, coming = bend).kind
        assertEquals("foot down and gathering speed: no", false, pressing == Kind.LIFT_OFF)
        val limit = RoadEvents.Coming(listOf(RoadEvents.Slow(250f, 50, RoadEvents.LIMIT)), null)
        assertEquals("a lower limit still counts", Kind.LIFT_OFF, held(4, 85, DriveStyle.ECO, load = 100.0, accelKmhS = 2.0, coming = limit).kind)
    }
}
