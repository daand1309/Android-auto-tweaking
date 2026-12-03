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
        assertEquals(DriveCar.SPOTS.toSet(), a.keys)
        a.values.forEach { assertEquals(72, it.size) }
        // Frame 0 is the car from the front: bonnet in view, tailgate hidden.
        assertTrue(a[DriveCar.BONNET]!![0].seen); assertFalse(a[DriveCar.REAR]!![0].seen)
        assertTrue(DriveCar.parseAnchors("broken").isEmpty())
    }
}
