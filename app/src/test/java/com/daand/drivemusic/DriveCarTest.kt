package com.daand.drivemusic

import com.daand.drivemusic.obd.CarSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        assertEquals(DriveCar.SPOTS.toSet() + DriveCar.HEADLIGHTS + DriveCar.TAILLIGHTS + DriveCar.HIGH_BRAKE + DriveCar.DOORS, a.keys)
        a.values.forEach { assertEquals(72, it.size) }
        // Frame 0 is the car from the front: bonnet in view, tailgate hidden.
        assertTrue(a[DriveCar.BONNET]!![0].seen); assertFalse(a[DriveCar.REAR]!![0].seen)
        assertTrue(DriveCar.parseAnchors("broken").isEmpty())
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

    @Test fun theRoadFollowsTheCameraAndMovesWithTheSpeed() {
        val road = DriveCar.Road.parse(java.io.File("src/main/assets/car3d/anchors.json").readText())!!
        assertEquals(72, road.frames.size)
        // In the front three-quarter view the road's right edge runs from near the viewer (low) to far away (high).
        val near = road.at(Car3D.START_FRAME, DriveCar.Road.EDGE_RIGHT, -1f)!!
        val far = road.at(Car3D.START_FRAME, DriveCar.Road.EDGE_RIGHT, 2.5f)!!
        assertTrue("further back along the car is higher up the picture", far.y < near.y)
        assertNull("off the sampled road", road.at(Car3D.START_FRAME, DriveCar.Road.CENTRE, 99f))
        // Between two samples: in between.
        val a = road.at(Car3D.START_FRAME, 1, 1.0f)!!; val b = road.at(Car3D.START_FRAME, 1, 1.25f)!!
        val m = road.at(Car3D.START_FRAME, 1, 1.125f)!!
        assertEquals((a.y + b.y) / 2, m.y, 1e-4f)
        // 50 km/h for one second: 13.9 m, 3.5 model units.
        assertEquals(3.52f, DriveCar.roadMove(50, 1000), 0.02f)
        assertEquals(0f, DriveCar.roadMove(0, 1000), 0f)
    }

    @Test fun dashesAreThreeMetresEveryTwelveAndMoveBackwards() {
        val d0 = DriveCar.dashes(0f, -6f, 3f)
        val len = (3.0 / DriveCar.METRES_PER_UNIT).toFloat(); val period = (12.0 / DriveCar.METRES_PER_UNIT).toFloat()
        val whole = d0.filter { it.first > -6f && it.second < 3f }
        assertTrue(whole.isNotEmpty())
        whole.forEach { assertEquals(len, it.second - it.first, 1e-4f) }
        assertEquals(period, whole[1].first - whole[0].first, 1e-4f)
        // Driving forward (towards -y) the dashes slide back (+y); a whole period later they're where they were.
        val moved = DriveCar.dashes(0.5f, -6f, 3f).filter { it.first > -6f && it.second < 3f }
        assertEquals(whole[0].first + 0.5f, moved.first { it.first > whole[0].first }.first, 1e-4f)
        val again = DriveCar.dashes(period, -6f, 3f)
        assertEquals(d0.size, again.size)
        d0.zip(again).forEach { (x, y) -> assertEquals(x.first, y.first, 1e-3f); assertEquals(x.second, y.second, 1e-3f) }
        assertTrue("cut to the stretch", DriveCar.dashes(1.3f, -6f, 3f).all { it.first >= -6f && it.second <= 3f })
    }

    @Test fun theEngineTremblesOnlyWhenRunning() {
        assertEquals(0f, DriveCar.shake(null, 123L, 3f), 0f)
        assertEquals(0f, DriveCar.shake(0, 123L, 3f), 0f)
        val idle = (0 until 1000 step 7).maxOf { Math.abs(DriveCar.shake(800, it.toLong(), 3f)) }
        val revving = (0 until 1000 step 7).maxOf { Math.abs(DriveCar.shake(4000, it.toLong(), 3f)) }
        assertTrue(idle > 0f); assertTrue("more as it revs", revving > idle); assertTrue("never more than ~4 px", revving < 4f)
    }

    @Test fun theCameraFollowsFromBehindWhileDrivingAndComesBackToTheFrontWhenParked() {
        assertFalse("no reading: the front view in the bay", DriveCar.chase(false, null, false, 0))
        assertFalse("parked, engine idling: still the front", DriveCar.chase(false, 0, true, 0))
        assertTrue("driving off: behind the car", DriveCar.chase(false, 30, true, 0))
        assertTrue("a red light: stays behind", DriveCar.chase(true, 0, true, 40_000))
        assertTrue("a long red light or a queue: still behind", DriveCar.chase(true, 0, true, 180_000))
        assertFalse("stopped and the driver's door opens: getting out", DriveCar.chase(true, 0, true, 5_000, driverDoorOpen = true))
        assertTrue("a door open while driving changes nothing", DriveCar.chase(true, 20, true, 0, driverDoorOpen = true))
        assertFalse("standing still a long while: back to the front", DriveCar.chase(true, 0, true, DriveCar.PARKED_AFTER_MS))
        assertFalse("engine off: parked", DriveCar.chase(true, 0, false, 1_000))
        assertTrue("rolling with the engine off still follows", DriveCar.chase(false, 10, false, 0))
        assertEquals(36, DriveCar.CHASE_FRAME - DriveCar.PARKED_FRAME)   // half a turn: front to back
    }
}
