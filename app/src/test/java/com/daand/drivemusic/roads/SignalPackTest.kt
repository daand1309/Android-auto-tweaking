package com.daand.drivemusic.roads

import com.daand.drivemusic.drive.MapRoad
import com.daand.drivemusic.roads.TestScene.fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The traffic-lights pack (DMTL v1, tools/roads/build_signals.py on tools/roads/test/signals-test.osm) read back,
 * and the lights picked out on the road ahead of a car on the test scene's road.
 */
class SignalPackTest {
    private val pack: SignalPack by lazy {
        SignalPack.fromBytes(SignalPackTest::class.java.getResourceAsStream("/signals-test.bin")!!.use { it.readBytes() })!!
    }

    private fun near(x: Double, y: Double, r: Double) = pack.signalsNear(TestScene.lat(y), TestScene.lon(x), r)
    private fun f(s: TrafficSignal) = LocalFrame(TestScene.LAT0, TestScene.LON0).let { it.eastE6(s.lonE6) to it.northE6(s.latE6) }

    @Test fun thePackHoldsTheLightsOnCarRoadsOnly() {
        assertEquals(20261208, pack.buildDate)
        // On the main road: three road lights and a pedestrian crossing; the footway's and the lone node are left out.
        assertEquals(4, pack.count)
        val all = (0 until pack.count).map { pack.at(it) }
        val xs = all.map { Math.round(f(it).first).toInt() }
        assertEquals(listOf(-100, 0, 100, 200), xs)
        all.forEach { assertEquals(0.0, f(it).second, 0.2) }
        assertEquals(listOf(0, 0, 0, 1), all.map { it.kind })
        assertEquals(90f, all[0].facingDeg, 0.01f)       // forward on a road drawn west -> east: for eastbound cars
        assertTrue(all[1].facingDeg.isNaN())             // no direction: for everyone
        assertEquals(270f, all[2].facingDeg, 0.01f)      // backward: for westbound cars
        assertTrue(all[3].facingDeg.isNaN())
    }

    @Test fun nearFindsOnlyWhatIsWithinTheRadius() {
        assertEquals(1, near(-100.0, 0.0, 30.0).size)
        assertEquals(2, near(-50.0, 0.0, 60.0).size)
        assertEquals(4, near(50.0, 0.0, 200.0).size)
        assertTrue(near(0.0, 500.0, 100.0).isEmpty())
        assertTrue(near(5000.0, 5000.0, 100.0).isEmpty())
    }

    @Test fun damagedPacksAreRefused() {
        val good = SignalPackTest::class.java.getResourceAsStream("/signals-test.bin")!!.use { it.readBytes() }
        assertNull(SignalPack.fromBytes(good.copyOf(good.size - 3)))                       // cut short
        assertNull(SignalPack.fromBytes(good.copyOf().also { it[0] = 'X'.code.toByte() }))   // not DMTL
        assertNull(SignalPack.fromBytes(good.copyOf().also { it[4] = 2 }))                    // a later version
        assertNull(SignalPack.fromBytes(ByteArray(5)))
        // Out of order (the lookup relies on the latitude order): the first record moved 100e-6 deg north of the rest.
        val swapped = good.copyOf()
        swapped[SignalPack.HEADER_SIZE] = (swapped[SignalPack.HEADER_SIZE] + 100).toByte()
        assertNull(SignalPack.fromBytes(swapped))
    }

    // ---- On the road ahead (roads-test.bin: the CURVE road runs east along y = 0 from x = -400 to 0) ----

    private fun ahead(x: Double, y: Double, bearing: Double, source: SignalSource = pack): RoadAhead.Result {
        val m = MapMatcher(TestScene.pack).update(fix(x, y, bearing))!!
        return RoadAhead.compute(TestScene.pack, m, bearing, signals = source)
    }

    @Test fun lightsAheadComeNearestFirstWithTheirDistance() {
        val r = ahead(-120.0, 0.0, 90.0)
        assertEquals(2, r.signals.size)
        assertEquals(20f, r.signals[0].aheadM, 0.5f)
        assertEquals(120f, r.signals[1].aheadM, 0.5f)
        // In the car frame: straight ahead (y negative), on the road's centreline (1.5 m to the car's left).
        assertEquals(-20f, r.signals[0].y, 0.5f)
        assertEquals(1.5f, r.signals[0].x, 0.2f)
        // The road's direction there: straight ahead.
        assertEquals(0f, r.signals[0].dx, 0.02f); assertEquals(-1f, r.signals[0].dy, 0.02f)
        assertEquals(TrafficSignal.JUNCTION, r.signals[0].kind)
    }

    @Test fun lightsFarAheadOrBehindAreLeftOut() {
        assertEquals(listOf(100f), ahead(-200.0, 0.0, 90.0).signals.map { Math.round(it.aheadM).toFloat() })
        assertTrue(ahead(-390.0, 0.0, 90.0).signals.isEmpty())     // the first is 290 m on
        // Just past the one at x = -100 it still shows (under the car), further on it is gone.
        assertEquals(-3f, ahead(-97.0, 0.0, 90.0).signals.first().aheadM, 0.5f)
        assertEquals(90f, ahead(-90.0, 0.0, 90.0).signals.first().aheadM, 0.6f)   // the next one, at x = 0
    }

    @Test fun lightsForTheOtherDirectionAreLeftOut() {
        // Westbound from x = -20: the light at x = -100 faces eastbound traffic only.
        val r = ahead(-20.0, 0.0, 270.0)
        assertTrue(r.signals.none { Math.abs(it.aheadM - 80f) < 2f })
        // A light for both directions at that spot would show.
        val both = SignalSource { _, _, _ -> listOf(TrafficSignal(Math.round(TestScene.lat(0.0) * 1e6).toInt(),
            Math.round(TestScene.lon(-100.0) * 1e6).toInt(), TrafficSignal.JUNCTION, Float.NaN)) }
        assertEquals(80f, ahead(-20.0, 0.0, 270.0, both).signals.single().aheadM, 0.5f)
    }

    @Test fun lightsBesideTheRoadAreLeftOut() {
        // 4 m off the centreline of a 6 m road: on the verge, still this road's (a pole by the kerb).
        // 12 m off: a side road's approach or a cycle path's light, not this road's.
        fun at(x: Double, y: Double) = SignalSource { _, _, _ -> listOf(TrafficSignal(Math.round(TestScene.lat(y) * 1e6).toInt(),
            Math.round(TestScene.lon(x) * 1e6).toInt(), TrafficSignal.JUNCTION, Float.NaN)) }
        assertEquals(1, ahead(-300.0, 0.0, 90.0, at(-250.0, -4.0)).signals.size)
        assertTrue(ahead(-300.0, 0.0, 90.0, at(-250.0, 12.0)).signals.isEmpty())
    }

    @Test fun lightsOfOneJunctionShowOnce() {
        fun ll(x: Double) = TrafficSignal(Math.round(TestScene.lat(0.0) * 1e6).toInt(), Math.round(TestScene.lon(x) * 1e6).toInt(), 0, Float.NaN)
        val cluster = SignalSource { _, _, _ -> listOf(ll(-250.0), ll(-240.0), ll(-230.0), ll(-180.0)) }
        assertEquals(listOf(50, 120), ahead(-300.0, 0.0, 90.0, cluster).signals.map { Math.round(it.aheadM) })
    }

    @Test fun aLightMappedOnTheJunctionPointStopsBeforeTheJunction() {
        // The side road joins at x = -200. Widest road there: the 6 m curve road, so 3 m + 2 m clear: 5 m before it.
        fun ll(x: Double) = TrafficSignal(Math.round(TestScene.lat(0.0) * 1e6).toInt(), Math.round(TestScene.lon(x) * 1e6).toInt(), 0, Float.NaN)
        val onJunction = ahead(-300.0, 0.0, 90.0, SignalSource { _, _, _ -> listOf(ll(-200.0)) }).signals.single()
        assertEquals(95f, onJunction.aheadM, 0.5f)
        assertEquals(-95f, onJunction.y, 0.5f)
        // Mapped on the approach already (not on a junction): left where it is.
        assertEquals(80f, ahead(-300.0, 0.0, 90.0, SignalSource { _, _, _ -> listOf(ll(-220.0)) }).signals.single().aheadM, 0.5f)
    }

    @Test fun noMapNoLights() {
        val m = MapMatcher(TestScene.pack).update(fix(-120.0, 0.0, 90.0))!!
        assertTrue(RoadAhead.compute(TestScene.pack, m, 90.0).signals.isEmpty())
        assertTrue(ahead(-120.0, 0.0, 90.0, SignalSource { _, _, _ -> throw IllegalStateException() }).signals.isEmpty())
    }

    @Test fun theStopLineCrossesTheCarsHalfOfTheRoadAndThePoleStandsOnTheRight() {
        val r = ahead(-120.0, 0.0, 90.0)
        val s = MapRoad.signals(r, MapRoad.Pose.NONE, 0f)
        assertEquals(2, s.size)
        val line = s[0].stopLine
        val xs = (0 until 4).map { line[2 * it] }; val ys = (0 until 4).map { line[2 * it + 1] }
        // 3 m lanes, one each way: from the right edge (1.5 m right of the car) to the centreline (1.5 m left).
        assertEquals(-1.5f, xs.minOrNull()!!, 0.15f); assertEquals(1.5f, xs.maxOrNull()!!, 0.15f)
        assertEquals(-20f, ys.average().toFloat(), 0.5f)
        assertEquals(MapRoad.STOP_LINE_M, ys.maxOrNull()!! - ys.minOrNull()!!, 0.05f)
        assertEquals(-1.5f - MapRoad.POLE_OUT_M, s[0].poleX, 0.15f)
        assertEquals(-20f - MapRoad.POLE_PAST_M, s[0].poleY, 0.5f)
        // Driven 10 m since the fix: 10 m nearer; the one just passed long ago drops out.
        assertEquals(10f, MapRoad.signals(r, MapRoad.Pose.NONE, 10f)[0].aheadM, 0.5f)
        assertEquals(1, MapRoad.signals(r, MapRoad.Pose.NONE, 30f).size)
    }

    @Test fun theChipsDistanceStepsCalmly() {
        val d = com.daand.drivemusic.DriveCar::signalDistance
        assertEquals(5, d(0f)); assertEquals(5, d(3f)); assertEquals(15, d(14f))
        assertEquals(40, d(43f)); assertEquals(100, d(98f))
        assertEquals(100, d(120f)); assertEquals(150, d(130f)); assertEquals(150, d(149f))
    }
}
