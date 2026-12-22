package com.daand.drivemusic.drive

import com.daand.drivemusic.obd.DriveStyle
import com.daand.drivemusic.obd.GearAdvisor
import com.daand.drivemusic.roads.MapMatcher
import com.daand.drivemusic.roads.RoadPack
import com.daand.drivemusic.roads.RoadTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

/** The demo drive through Noordwijk (assets/demo/noordwijk.txt): believable as a drive, as a car and on the map. */
@RunWith(RobolectricTestRunner::class)
class DemoDriveTest {
    private val route = DemoRoute.parse(File("src/main/assets/${DemoDrive.ASSET}").readText())!!

    private val leiden = DemoRoute.parse(File("src/main/assets/${DemoDrive.LEIDEN}").readText())!!

    private fun states(everyMs: Long = 100L, route: DemoRoute = this.route) = (0..route.totalMs step everyMs).map { route.state(it) }

    @Test fun aLoopOfAboutFiveKilometresInAboutEightMinutes() {
        assertEquals(4730f, route.lengthM, 50f)
        assertTrue("${route.driveMs} ms", route.driveMs in 6 * 60_000L..10 * 60_000L)
        val s = states()
        assertEquals(0f, s.first().speedMs, 0f); assertEquals(0f, s.last().speedMs, 0f)
        assertTrue("never above 50 km/h", s.all { it.speedMs * 3.6f <= 50.5f })
        // Back where it started (parked in the same street).
        val (e, n) = route.posAt(route.lengthM.toDouble())
        assertTrue("ends ${hypot(e, n)} m from the start", hypot(e, n) < 30.0)
        val end = route.state(route.totalMs)
        assertTrue(end.finished); assertFalse(end.engineOn); assertTrue(s.first().engineOn)
    }

    @Test fun noJumpsInPositionSpeedOrHeading() { noJumps(route); noJumps(leiden) }

    @Test fun leidenHasAStretchOfMotorway() {
        assertEquals(12_310f, leiden.lengthM, 50f)
        assertEquals(100f, states(1_000L, leiden).maxOf { it.speedMs } * 3.6f, 1f)
    }

    private fun noJumps(route: DemoRoute) {
        val s = states(route = route)
        for (k in 1 until s.size) {
            val a = s[k - 1]; val b = s[k]
            val (ea, na) = route.posAt(a.distanceM.toDouble()); val (eb, nb) = route.posAt(b.distanceM.toDouble())
            assertTrue("moved ${hypot(eb - ea, nb - na)} m in 0.1 s at ${b.tMs}", hypot(eb - ea, nb - na) <= if (route === leiden) 2.9 else 1.6)
            assertTrue("speed jumped at ${b.tMs}", abs(b.speedMs - a.speedMs) <= 0.25f)
            assertTrue("heading jumped at ${b.tMs}", abs(DemoRoute.wrap180(b.headingDeg - a.headingDeg)) <= 12.0)
            assertTrue("acceleration ${b.accel} at ${b.tMs}", b.accel in -2f..1.61f)
        }
    }

    @Test fun signalsAtEveryRoundaboutExitAndTurn() {
        val s = states()
        var rights = 0; var lefts = 0; var was = 0
        for (x in s) { if (x.indicator != was && x.indicator > 0) rights++; if (x.indicator != was && x.indicator < 0) lefts++; was = x.indicator }
        assertTrue("right indicator $rights times", rights >= 6)   // six roundabout exits
        assertTrue("left indicator $lefts times", lefts >= 2)      // out of the street and back into it
    }

    @Test fun theMockCarDrivesLikeACalmManual() {
        val car = DemoCar()
        val advisor = GearAdvisor()
        var downs = 0; var last: GearAdvisor.Kind? = null
        for (x in states(250L)) {
            val c = car.snapshot(x, 0L)
            val kmh = c.speedKmh ?: 0; val rpm = c.rpm ?: 0
            if (!x.engineOn) { assertEquals(0, rpm); continue }
            assertTrue("rpm $rpm at $kmh km/h", rpm in 800..3200)
            if (kmh >= 12) assertEquals("the gear the revs say, at $kmh km/h $rpm rpm", car.gear, advisor.gearOf(kmh, rpm))
            val a = advisor.advise(GearAdvisor.Reading(x.tMs, kmh, rpm, c.extra[0x04]), DriveStyle.NORMAL, false)
            if (a.kind == GearAdvisor.Kind.DOWN && last != GearAdvisor.Kind.DOWN) downs++
            last = a.kind
            val b = car.body(x, 0L)
            assertEquals(x.indicator < 0, b.indicatorLeft); assertEquals(x.indicator > 0, b.indicatorRight)
        }
        assertTrue("the coach said 'Down' $downs times on a calm drive", downs <= 3)
    }

    /** On the real road map (if one is at hand): every fix of the drive lands on a road. Skipped without it. */
    @Test fun everyFixIsOnTheRealMap() {
        val f = File(System.getProperty("demo.roads") ?: "/tmp/claude-0/s/644402674415/scratchpad/roads-nl.bin")
        assumeTrue("no road map at ${f.path}", f.exists())
        val pack = RoadPack.open(f)
        assertNotNull(pack)
        val t = RoadTracker(pack!!)
        var fixes = 0; var on = 0
        for (x in states(1000L)) {
            if (x.speedMs < 0.5f) continue
            fixes++
            if (t.onFix(MapMatcher.Fix(x.lat, x.lon, x.headingDeg, x.speedMs.toDouble(), 4.0), x.headingDeg) != null) on++
        }
        assertTrue("$on of $fixes fixes on the map", on >= fixes * 0.98)
    }
}
