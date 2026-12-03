package com.daand.drivemusic

import com.daand.drivemusic.obd.CarSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)   // org.json
class DriveCarTest {
    private val warm = CarSnapshot(at = 0, coolantC = 88, rpm = 850, speedKmh = 0, fuelPct = 43, volts = 13.9, ambientC = 2, checkEngine = false)

    @Test fun labelsSitOnTheirSpots() {
        val l = DriveCar.labels(warm, 310, resting = false, dutch = false)
        assertEquals("88 °C · 13.9 V", l[DriveCar.BONNET]!!.text)
        assertEquals(CarDash.GOOD, l[DriveCar.BONNET]!!.color)
        assertEquals(DriveCar.Label("Outside 2 °C", CarDash.COLD), l[DriveCar.ROOF])
        assertEquals("⛽ 43% · ≈ 310 km", l[DriveCar.REAR]!!.text)
        assertEquals(CarDash.HOT, DriveCar.labels(warm, 40, false, false)[DriveCar.REAR]!!.color)
        assertEquals("weak charging turns the bonnet red", CarDash.HOT, DriveCar.labels(warm.copy(volts = 12.4), null, false, false)[DriveCar.BONNET]!!.color)
        assertEquals("Stop & Go: engine resting", DriveCar.labels(warm.copy(rpm = 0), null, true, false)[DriveCar.BONNET]!!.text)
        assertTrue("no reading, no labels", DriveCar.labels(null, null, false, false).isEmpty())
        assertFalse("a value the car doesn't share is left out", DriveCar.labels(warm.copy(ambientC = null), null, false, false).containsKey(DriveCar.ROOF))
    }

    @Test fun theGlowSaysHowTheCarIs() {
        assertEquals(0, DriveCar.glow(null))
        assertEquals(CarDash.GOOD, DriveCar.glow(warm))
        assertEquals("cold engine: blue", CarDash.COLD, DriveCar.glow(warm.copy(coolantC = 15)))
        val half = DriveCar.glow(warm.copy(coolantC = 40))
        assertTrue("warming up: in between", half != CarDash.COLD && half != CarDash.GOOD)
        assertEquals(DriveCar.AMBER, DriveCar.glow(warm.copy(checkEngine = true)))
        assertEquals(CarDash.HOT, DriveCar.glow(warm.copy(coolantC = 114)))
    }

    @Test fun holdsStillWhileDriving() {
        assertTrue(DriveCar.holdStill(50, 0))
        assertTrue("a red light: still holding", DriveCar.holdStill(0, 20_000))
        assertFalse("parked a while: shows off", DriveCar.holdStill(0, 31_000))
        assertFalse("no reading: shows off", DriveCar.holdStill(null, 0))
    }

    @Test fun theShortWayRound() {
        assertEquals(6f, Car3D.shortestTurn(0f, 6, 72), 0.01f)
        assertEquals(-10f, Car3D.shortestTurn(16f, 6, 72), 0.01f)
        assertEquals("across zero", 8f, Car3D.shortestTurn(70f, 6, 72), 0.01f)
        assertEquals(-4f, Car3D.shortestTurn(10f + 72 * 3, 6, 72), 0.01f)
    }

    @Test fun theRenderedSpotsLoad() {
        val json = java.io.File("src/main/assets/car3d/anchors.json").readText()
        val a = DriveCar.parseAnchors(json)
        assertEquals(DriveCar.SPOTS.toSet() + DriveCar.HEADLIGHTS + DriveCar.TAILLIGHTS + DriveCar.HIGH_BRAKE, a.keys)
        a.values.forEach { assertEquals(72, it.size) }
        // Frame 0 is the car from the front: bonnet in view, tailgate hidden.
        assertTrue(a[DriveCar.BONNET]!![0].seen); assertFalse(a[DriveCar.REAR]!![0].seen)
        assertTrue(DriveCar.parseAnchors("broken").isEmpty())
    }

    @Test fun smoothTurningBlendsTheTwoNearestFrames() {
        assertEquals(Triple(6, 7, 0f), Car3D.blend(6f, 72))
        assertEquals(Triple(6, 7, 0.25f), Car3D.blend(6.25f, 72))
        assertEquals("past half way the next frame is the solid one", Triple(7, 6, 0.25f), Car3D.blend(6.75f, 72))
        assertEquals("round the back to frame 0", Triple(0, 71, 0.25f), Car3D.blend(71.75f, 72))
        assertEquals(Triple(71, 0, 0.25f), Car3D.blend(-0.75f, 72))
    }

    @Test fun spotsFollowTheCarBetweenFrames() {
        val spots = listOf(DriveCar.Spot(0.2f, 0.5f, true, 1f), DriveCar.Spot(0.4f, 0.5f, true, 0.5f), DriveCar.Spot(0.9f, 0.5f, false, 0f))
        val mid = DriveCar.spotAt(spots, 0.5f)!!
        assertEquals(0.3f, mid.x, 0.001f); assertEquals(0.75f, mid.facing, 0.001f)
        assertEquals("turning out of sight: the nearer frame, no sliding across the body", spots[1], DriveCar.spotAt(spots, 1.3f))
    }

    @Test fun lampsGlowWhenPoweredAndPointingAtYou() {
        val front = DriveCar.Spot(0.3f, 0.5f, true, 1f)
        assertEquals(1f, DriveCar.lampLevel(front, 1f), 0.001f)
        assertEquals("not powered: dark", 0f, DriveCar.lampLevel(front, 0f), 0.001f)
        assertEquals("hidden behind the car", 0f, DriveCar.lampLevel(front.copy(seen = false), 1f), 0.001f)
        assertEquals("side-on: dim", 0.25f, DriveCar.lampLevel(front.copy(facing = 0f), 1f), 0.001f)
        val a = DriveCar.parseAnchors(java.io.File("src/main/assets/car3d/anchors.json").readText())
        assertTrue("frame 0 is the front: headlights at you", a["head_l"]!![0].facing > 0.8f)
        assertFalse("and the taillights hidden", a["tail_l"]!![0].seen)
        assertTrue("frame 36 is the back", a["tail_l"]!![36].seen && a["brake_high"]!![36].seen)
    }

    @Test fun brakeLightsOnHardSlowingDown() {
        assertTrue(DriveCar.braking(60, 52, 1_000))
        assertFalse("easing off", DriveCar.braking(60, 57, 1_000))
        assertFalse("speeding up", DriveCar.braking(40, 50, 1_000))
        assertFalse("readings too far apart to say", DriveCar.braking(60, 20, 10_000))
        assertFalse(DriveCar.braking(null, 20, 1_000))
    }
}
