package com.daand.drivemusic

import com.daand.drivemusic.obd.Body
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)   // org.json, PointF
class CarDoorsTest {
    private val box = "[0.1,0.2,0.3,0.4]"
    private val json = """{"w":600,"h":282,"parts":{"fl":{"show":6,
        "open":[${(0 until 72).joinToString(",") { if (it in 30..40) "null" else box }}],
        "steps":[[0.3,0,0,0.1,0.1],[0.15,0,0,0.1,0.1],[0.6,0,0,0.2,0.2]]}}}"""
    private val doors = CarDoors.parse(json)!!

    @Test fun parsesAndSortsTheSteps() {
        val fl = doors.parts.getValue("fl")
        assertEquals(6, fl.show)
        assertEquals(listOf(0.15f, 0.3f, 0.6f), fl.steps.map { it.at })
        assertEquals(0.3f, fl.open[0]!![2], 1e-6f)
        assertEquals(null, fl.open[35])
    }

    @Test fun shutDrawsNothing() {
        assertTrue(doors.pick("fl", 6, 0f).isEmpty())
        assertTrue(doors.pick("fl", 20, 0f).isEmpty())
        assertTrue(doors.pick("rr", 6, 1f).isEmpty())     // no pictures for that part
    }

    @Test fun atTheShowAngleItStepsOpen() {
        // Before the first step: that step fading in.
        assertEquals(listOf(CarDoors.Draw("fl_s015", doors.parts.getValue("fl").steps[0].box, 0.5f)).map { it.file to it.alpha },
            doors.pick("fl", 6, 0.075f).map { it.file to it.alpha })
        // Between two steps: the lower one, the upper fading in over it.
        val mid = doors.pick("fl", 6, 0.45f)
        assertEquals(listOf("fl_s030", "fl_s060"), mid.map { it.file })
        assertEquals(1f, mid[0].alpha, 1e-6f); assertEquals(0.5f, mid[1].alpha, 1e-4f)
        // Fully open: the open picture of that angle.
        assertEquals(listOf("fl_06" to 1f), doors.pick("fl", 6, 1f).map { it.file to it.alpha })
    }

    @Test fun elsewhereTheOpenPartFadesIn() {
        assertEquals(listOf("fl_20" to 0.4f), doors.pick("fl", 20, 0.4f).map { it.file to it.alpha })
        assertTrue(doors.pick("fl", 35, 1f).isEmpty())     // out of sight there
    }

    @Test fun bodyToParts() {
        assertEquals(emptySet<String>(), CarDoors.openParts(null))
        assertEquals(setOf("fl", "rr", "tailgate"),
            CarDoors.openParts(Body(driverOpen = true, rearRightOpen = true, tailgateOpen = true, passengerOpen = false)))
        assertEquals(DriveCar.DOOR_DRIVER, CarDoors.spotOf("fl"))
        assertEquals(null, CarDoors.spotOf("bonnet"))
    }

    @Test fun swingIsEased() {
        assertEquals(0f, CarDoors.ease(0f), 0f); assertEquals(1f, CarDoors.ease(1f), 0f)
        assertEquals(0.5f, CarDoors.ease(0.5f), 1e-6f)
        assertTrue(CarDoors.ease(0.1f) < 0.1f)
    }

    /** The pictures shipped: every part, every overlay named in doors.json is there. */
    @Test fun shippedPicturesMatchTheIndex() {
        val f = File("src/main/assets/car3d/doors.json")
        if (!f.exists()) return
        val d = CarDoors.parse(f.readText())!!
        assertEquals(CarDoors.ORDER.toSet(), d.parts.keys)
        for ((name, p) in d.parts) {
            assertEquals(72, p.open.size)
            assertTrue("$name has steps", p.steps.isNotEmpty())
            assertNotNull("$name shows fully open at its show angle", p.open[p.show])
            for ((i, b) in p.open.withIndex()) if (b != null) assertTrue(File("src/main/assets/car3d/doors/${CarDoors.openFile(name, i)}.webp").exists())
            for (s in p.steps) assertTrue(File("src/main/assets/car3d/doors/${CarDoors.stepFile(name, s.at)}.webp").exists())
        }
    }

    // The ground under the car and the parking bay.
    private val ground by lazy { DriveCar.Ground.parse(File("src/main/assets/car3d/anchors.json").readText())!! }

    @Test fun groundMatchesTheRoadSamples() {
        val road = DriveCar.Road.parse(File("src/main/assets/car3d/anchors.json").readText())!!
        assertEquals(72, ground.frames)
        val p = android.graphics.PointF()
        for (frame in listOf(0, 6, 18, 36, 54)) {
            val r = road.at(frame, DriveCar.Road.EDGE_RIGHT, 0f) ?: continue
            assertTrue(ground.project(frame, -0.46f, 0f, p))
            assertEquals(r.x, p.x, 0.002f); assertEquals(r.y, p.y, 0.002f)
        }
    }

    @Test fun groundCutsWhatIsBehindTheCamera() {
        // Seen from behind (frame 36), far behind the car is behind the camera.
        val p = android.graphics.PointF()
        assertFalse(ground.project(36, 0f, 3f, p))
        val c = ground.clip(36, floatArrayOf(-0.2f, 0f, 0.2f, 0f, 0.2f, 3f, -0.2f, 3f))
        assertTrue(c.size >= 8)
        for (i in 0 until c.size / 2) assertTrue(ground.w(36, c[2 * i], c[2 * i + 1]) >= DriveCar.Ground.MIN_W - 1e-4f)
        assertEquals(0, ground.clip(36, floatArrayOf(-0.2f, 3f, 0.2f, 3f, 0f, 4f)).size)
    }

    @Test fun groundShiftMovesEveryPointBackTheSame() {
        // The road moves on between its 30 Hz updates: a shift is the same as every point given that much further back.
        val g = DriveCar.Ground.parse(File("src/main/assets/car3d/anchors.json").readText())!!
        val a = android.graphics.PointF(); val b = android.graphics.PointF()
        assertTrue(g.project(36, 0.1f, -2f, a))
        g.shiftY = 0.25f
        assertTrue(g.project(36, 0.1f, -2.25f, b))
        assertEquals(a.x, b.x, 1e-5f); assertEquals(a.y, b.y, 1e-5f)
        assertEquals(g.w(36, 0.1f, -2.25f), DriveCar.Ground.parse(File("src/main/assets/car3d/anchors.json").readText())!!.w(36, 0.1f, -2f), 1e-5f)
    }

    @Test fun baySlidesAwayBehind() {
        val parked = DriveCar.bayLines(0f)
        assertEquals(7, parked.size)
        // Round the car: the car's own bay lines either side of it, 2.5 m apart.
        assertTrue(parked.any { it[0] < -0.23f && it[0] > -0.4f } && parked.any { it[0] > 0.23f && it[0] < 0.4f })
        val gone = DriveCar.bayLines(1f)
        assertEquals(parked[0][1] + 1f, gone[0][1], 1e-6f)
        assertEquals(1f, DriveCar.bayAlpha(0f), 0f)
        assertEquals(0f, DriveCar.bayAlpha(DriveCar.BAY_FADE), 0f)
        assertTrue(DriveCar.bayAlpha(1f) in 0.1f..0.9f)
    }

    @Test fun theBaysTarmacEndsSoftlyOnceItSlides() {
        assertEquals(0f, DriveCar.baySoftEnd(0f) { _, _, _ -> throw AssertionError("parked: a real edge") }, 0f)
        var end = 0f; var share = 0f
        val soft = DriveCar.baySoftEnd(2f) { a, b, k -> assertEquals(end, a, 1e-6f); assertTrue(k > share && k - share < 0.11f); end = b; share = k }
        assertEquals(DriveCar.BAY_SOFT, soft, 0f)
        assertEquals(soft, end, 1e-6f)
        assertTrue(1f - share < 0.11f)
    }

    @Test fun chimeStartsAndEndsQuietly() {
        val s = DoorChime.samples()
        assertTrue(s.size in 10_000..20_000)
        assertTrue(Math.abs(s.first().toInt()) < 200)
        assertTrue(Math.abs(s.last().toInt()) < 200)
        val peak = s.maxOf { Math.abs(it.toInt()) }
        assertTrue("audible but soft: $peak", peak in 4_000..16_000)
    }
}
