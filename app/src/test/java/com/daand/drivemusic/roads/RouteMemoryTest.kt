package com.daand.drivemusic.roads

import com.daand.drivemusic.roads.TestScene.fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

/** Learning the owner's usual way at junctions ([RouteMemory], [RoadTracker.learn]) and the road ahead following it. */
@RunWith(RobolectricTestRunner::class)   // AtomicFile is an Android class
class RouteMemoryTest {
    @Test fun saysNothingUntilDrivenTwice() {
        val m = RouteMemory(null)
        m.record(1, 2, 90.0, 0.0)
        assertNull(m.share(1, 2, 90.0, 0.0))
        m.record(1, 2, 90.0, 0.0)
        assertEquals(1f, m.share(1, 2, 90.0, 0.0)!!, 1e-4f)
        assertEquals(0f, m.share(1, 2, 90.0, 90.0)!!, 1e-4f)
        // Within about 10 degrees counts as the same way out; another junction or another way in knows nothing.
        assertEquals(1f, m.share(1, 2, 90.0, 8.0)!!, 1e-4f)
        assertNull(m.share(1, 3, 90.0, 0.0))
        assertNull(m.share(1, 2, 270.0, 0.0))
    }

    @Test fun aNewHabitTakesOverWithinAFewDrives() {
        val m = RouteMemory(null)
        repeat(10) { m.record(1, 2, 90.0, 0.0) }
        repeat(3) { m.record(1, 2, 90.0, 90.0) }
        assertTrue(m.share(1, 2, 90.0, 90.0)!! > 0.5f)
    }

    @Test fun anArrivalNearAStepBoundaryStillFindsIt() {
        val m = RouteMemory(null)
        repeat(2) { m.record(1, 2, 59.0, 0.0) }      // the 30..60 step
        assertEquals(1f, m.share(1, 2, 61.0, 0.0)!!, 1e-4f)   // looked up from the 60..90 step, near its edge
    }

    @Test fun keptAcrossRestartsAndForgottenOnRequest() {
        val dir = Files.createTempDirectory("rm").toFile()
        val f = File(dir, RouteMemory.FILE_NAME)
        RouteMemory(f).apply { repeat(2) { record(52_000_000, 5_000_000, 90.0, 180.0) }; save() }
        val back = RouteMemory(f)
        assertEquals(1, back.size)
        assertEquals(1f, back.share(52_000_000, 5_000_000, 90.0, 180.0)!!, 0.01f)
        back.clear()
        assertEquals(0, RouteMemory(f).size)
        f.writeText("something else\n1 2 3")
        assertEquals(0, RouteMemory(f).size)       // not ours: ignored, not a crash
        dir.deleteRecursively()
    }

    // ---- Learned while driving, on the test scene ----

    /** Fixes every [step] m along [pts] (scene metres), each with the direction to the next point. */
    private fun drive(t: RoadTracker, pts: List<Pair<Double, Double>>, step: Double = 7.0) {
        for (i in 1 until pts.size) {
            val (ax, ay) = pts[i - 1]; val (bx, by) = pts[i]
            val len = Math.hypot(bx - ax, by - ay)
            val brg = MapMatcher.bearing(bx - ax, by - ay)
            var s = 0.0
            while (s < len) { t.onFix(fix(ax + (bx - ax) * s / len, ay + (by - ay) * s / len, brg, acc = 3.0)); s += step }
        }
    }

    private fun endEastNorth(r: RoadAhead.Result, carX: Double, carY: Double): Pair<Double, Double> {
        val p = r.centre.last()
        val th = Math.toRadians(r.headingDeg); val sn = Math.sin(th); val cs = Math.cos(th)
        val px = (p.x - r.carOffsetM).toDouble(); val py = p.y.toDouble()
        return (carX + (-cs * px - sn * py)) to (carY + (sn * px - cs * py))
    }

    @Test fun aTurnDrivenTwiceIsPredictedTheThirdTime() {
        val mem = RouteMemory(null)
        val route = listOf(-320.0 to 0.0, -200.0 to 0.0, -200.0 to 120.0)
        repeat(2) { drive(RoadTracker(TestScene.pack, memory = mem), route) }
        // Now from 60 m before the junction, no indicator: up the side road, not straight on.
        val r = RoadTracker(TestScene.pack, memory = mem).onFix(fix(-260.0, 0.0, 90.0, acc = 3.0))!!
        val (x, y) = endEastNorth(r, -260.0, 0.0)
        assertTrue("ended at ($x, $y)", Math.abs(x + 200.0) < 3.0 && y > 60.0)
        // Without the memory: straight on as before.
        val plain = RoadTracker(TestScene.pack).onFix(fix(-260.0, 0.0, 90.0, acc = 3.0))!!
        assertTrue(Math.abs(endEastNorth(plain, -260.0, 0.0).second) < 2.0)
    }

    @Test fun straightOnDrivenIsRememberedToo() {
        val mem = RouteMemory(null)
        repeat(2) { drive(RoadTracker(TestScene.pack, memory = mem), listOf(-320.0 to 0.0, -120.0 to 0.0)) }
        val j = RoadAhead.branchesAt(TestScene.pack, Math.round(TestScene.lat(0.0) * 1e6).toInt(), Math.round(TestScene.lon(-200.0) * 1e6).toInt())
        assertTrue(j.size >= 3)
        assertTrue(mem.size >= 1)
    }

    @Test fun theRoundaboutExitDrivenIsTakenNextTime() {
        // West arm in, round the south and east side, out on the north arm (not the east one straight across).
        val mem = RouteMemory(null)
        val ring = (176..448 step 8).map { a -> (-1000.0 + 20 * Math.cos(Math.toRadians(a.toDouble()))) to (20 * Math.sin(Math.toRadians(a.toDouble()))) }
        val route = listOf(-1120.0 to 1.4) + ring + listOf(-999.3 to 30.0, -999.3 to 100.0)
        repeat(2) { drive(RoadTracker(TestScene.pack, memory = mem), route, step = 5.0) }
        // 30 m of arm, three quarters round (95 m), 25 m up the north arm.
        val r = RoadTracker(TestScene.pack, memory = mem).onFix(fix(-1050.0, 1.4, 90.0, acc = 3.0))!!
        val (x, y) = endEastNorth(r, -1050.0, 1.4)
        assertTrue("ended at ($x, $y)", Math.abs(x + 999.3) < 4.0 && y > 25.0)
    }

    @Test fun theIndicatorStillComesFirst() {
        val mem = RouteMemory(null)
        repeat(3) { drive(RoadTracker(TestScene.pack, memory = mem), listOf(-320.0 to 0.0, -200.0 to 0.0, -200.0 to 120.0)) }
        // Learned: left up the side road. Indicating right at -260: nothing goes off right there, so the learned way
        // stays; but a turn starting (gyro) to the right can't turn left: also stays. The indicator wins elsewhere (RoutePredictTest).
        val r = RoadTracker(TestScene.pack, memory = mem).onFix(fix(-215.0, 0.0, 90.0, acc = 3.0), turning = 1)!!
        val (_, y) = endEastNorth(r, -215.0, 0.0)
        assertTrue(y > 60.0)
    }

    @Test fun slowingDownTipsACloseCallTowardsTheTurn() {
        val mem = RouteMemory(null)
        val at = RoadTracker(TestScene.pack).onFix(fix(-240.0, 0.0, 90.0, acc = 3.0))!!.nextJunction!!
        // Up the side road two times in three, the last time straight on: about 2 : 1.
        for (out in listOf(0.0, 90.0, 0.0)) mem.record(at.latE6, at.lonE6, at.inDeg, out)
        fun endY(slowing: Boolean): Double {
            val m = MapMatcher(TestScene.pack).update(fix(-240.0, 0.0, 90.0, acc = 3.0))!!
            val r = RoadAhead.compute(TestScene.pack, m, 90.0, memory = mem, slowing = slowing)
            return endEastNorth(r, -240.0, 0.0).second
        }
        assertTrue(Math.abs(endY(false)) < 2.0)      // at a steady speed the bigger road straight on still wins
        assertTrue(endY(true) > 60.0)                // slowing down for it: up the side road
    }

    @Test fun turningRightOnTheRingTakesTheNextExit() {
        val m = MapMatcher(TestScene.pack).update(fix(-1000.0, -20.0, 90.0, acc = 3.0))!!
        // Came in heading west (from the east arm): straight on would be the west exit, three quarters round.
        val straight = RoadAhead.compute(TestScene.pack, m, 90.0, entryHeadingDeg = 270.0)
        assertTrue(endEastNorth(straight, -1000.0, -20.0).first < -1020.0)
        // Already turning right, out of the ring (heading off the ring's own way, right): the next exit, east.
        val out = RoadAhead.compute(TestScene.pack, m, 105.0, entryHeadingDeg = 270.0, turning = 1)
        assertTrue(endEastNorth(out, -1000.0, -20.0).first > -960.0)
        // Turning as tightly but along the ring itself (a car going round): no exit taken for it.
        val round = RoadAhead.compute(TestScene.pack, m, 90.0, entryHeadingDeg = 270.0, turning = 1)
        assertTrue(endEastNorth(round, -1000.0, -20.0).first < -1020.0)
    }
}
