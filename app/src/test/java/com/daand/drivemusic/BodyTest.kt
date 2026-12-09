package com.daand.drivemusic

import com.daand.drivemusic.obd.Body
import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.ObdLink
import com.daand.drivemusic.obd.ObdSession
import com.daand.drivemusic.obd.ReadOnly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The doors and lamps of the 2011 ASX, from the Teach the car reports of 3 and 4 Dec 2026. */
class BodyTest {
    // At rest, from the explorer report: every door shut (217E byte 0 = BE), lights off, nothing set.
    private val rest = mapOf(0x7E to listOf(0xBE, 0xBD, 0xFE, 0x1E, 0x04), 0x7A to listOf(0x20, 0x0A, 0x60, 0x20, 0x06),
        0x73 to listOf(0x00, 0x00, 0x01, 0x4E))

    private fun with(id: Int, byte: Int, bit: Int, on: Boolean) = rest.toMutableMap().apply {
        val b = getValue(id).toMutableList()
        b[byte] = if (on) b[byte] or (1 shl bit) else b[byte] and (1 shl bit).inv()
        put(id, b)
    }

    @Test fun atRestEverythingIsShutAndOff() {
        val b = Body.decode(rest, 1L)!!
        assertEquals(emptyList<String>(), b.openDoors())
        assertEquals(false, b.sideLights); assertEquals(false, b.brake); assertEquals(false, b.reverse)
        assertEquals(false, b.lowBeam); assertEquals(false, b.highBeam); assertEquals(false, b.frontFog); assertEquals(false, b.rearFog)
        assertEquals(false, b.wipers); assertEquals(false, b.locked)
        assertEquals(false, b.indicatorLeft); assertEquals(false, b.indicatorRight)
        assertNull("nothing answered", Body.decode(emptyMap(), 1L))
    }

    @Test fun eachDoorAsTaught() {
        assertEquals(listOf("driver's door"), Body.decode(with(0x7E, 0, 1, false), 1L)!!.openDoors())
        assertEquals(listOf("passenger door"), Body.decode(with(0x7E, 0, 2, false), 1L)!!.openDoors())
        assertEquals(listOf("rear right door"), Body.decode(with(0x7E, 0, 3, false), 1L)!!.openDoors())
        assertEquals(listOf("rear left door"), Body.decode(with(0x7E, 0, 4, false), 1L)!!.openDoors())
        assertEquals(listOf("tailgate"), Body.decode(with(0x7E, 0, 5, false), 1L)!!.openDoors())
        assertEquals(listOf("bonnet"), Body.decode(with(0x7E, 1, 3, false), 1L)!!.openDoors())
        assertEquals(listOf("achterklep"), Body.decode(with(0x7E, 0, 5, false), 1L)!!.openDoors(dutch = true))
        assertEquals(emptyList<String>(), Body.decode(with(0x7E, 0, 5, false), 1L)!!.openDoors(lids = false))
    }

    @Test fun lampsAndPedals() {
        assertEquals(true, Body.decode(with(0x73, 0, 0, true), 1L)!!.sideLights)
        assertEquals(true, Body.decode(with(0x73, 0, 1, true), 1L)!!.lowBeam)
        assertEquals(true, Body.decode(with(0x7A, 0, 0, true), 1L)!!.highBeam)
        assertEquals(true, Body.decode(with(0x7A, 0, 1, true), 1L)!!.frontFog)
        assertEquals(true, Body.decode(with(0x7A, 2, 4, true), 1L)!!.rearFog)
        assertEquals(true, Body.decode(with(0x7E, 4, 5, true), 1L)!!.wipers)
        assertEquals(true, Body.decode(with(0x7E, 4, 4, true), 1L)!!.brake)
        assertEquals(true, Body.decode(with(0x7E, 4, 3, true), 1L)!!.reverse)
        assertEquals(true, Body.decode(with(0x73, 0, 3, true), 1L)!!.indicatorLeft)
        assertEquals(true, Body.decode(with(0x73, 0, 4, true), 1L)!!.indicatorRight)
        assertEquals(true, Body.decode(with(0x7E, 2, 0, true), 1L)!!.locked)
        assertEquals("a block that didn't answer is unknown, not 'off'", null, Body.decode(rest - 0x73, 1L)!!.sideLights)
        assertEquals(null, Body.decode(rest - 0x7A, 1L)!!.highBeam)
    }

    @Test fun hazardsShowThroughTheBlinkingLampBit() {
        val bl = Body.Blinkers()
        val lit = Body.decode(with(0x7A, 1, 0, true), 1_000L)!!
        bl.update(lit, 1_000L); assertTrue(bl.left && bl.right)
        // The next reading catches the lamp off: still the hazards, for a few seconds.
        bl.update(Body.decode(rest, 3_000L), 3_000L); assertTrue(bl.left && bl.right)
        bl.update(Body.decode(rest, 6_000L), 6_000L); assertFalse(bl.left || bl.right)
        // The stalk: only that side, even with the lamp bit lit.
        val right = Body.decode(with(0x73, 0, 4, true).toMutableMap().apply { put(0x7A, with(0x7A, 1, 0, true).getValue(0x7A)) }, 7_000L)
        bl.update(right, 7_000L); assertTrue(bl.right); assertFalse(bl.left)
        bl.update(right, 7_000L + Body.STALE_MS + 1); assertFalse("an old reading shows nothing", bl.right)
    }

    @Test fun theIndicatorsLastBlinkIsNotTheHazards() {
        // Right indicator on (stalk + lamp), then the stalk back with the lamp still caught lit: no hazards.
        val bl = Body.Blinkers()
        val on = Body(indicatorRight = true, flasher = true, at = 1_000L)
        bl.update(on, 1_000L); assertTrue(bl.right); assertFalse(bl.left)
        val after = Body(indicatorRight = false, indicatorLeft = false, flasher = true, at = 1_500L)
        bl.update(after, 1_600L); assertFalse("no hazards after a turn", bl.left || bl.right)
        bl.update(Body(flasher = false, at = 2_500L), 2_600L); assertFalse(bl.left || bl.right)
    }

    @Test fun theCarShowsWhatsOpen() {
        val car = CarSnapshot(at = 1L, rpm = 0, coolantC = 80, ambientC = 7, fuelPct = 50)
        val tailgate = Body.decode(with(0x7E, 0, 5, false), 1L)
        val l = DriveCar.labels(car, 300, false, false, tailgate)
        assertEquals("Tailgate open", l[DriveCar.REAR]!!.text)
        assertEquals("Outside 7 °C", l[DriveCar.ROOF]!!.text)
        assertEquals(DriveCar.AMBER, DriveCar.glow(car, tailgate))
        val driver = Body.decode(with(0x7E, 0, 1, false), 1L)
        assertEquals("on the door itself", "Driver's door open", DriveCar.labels(car, 300, false, false, driver)[DriveCar.DOOR_DRIVER]!!.text)
        assertEquals(setOf(DriveCar.DOOR_DRIVER), DriveCar.openLabels(driver, false).keys)
        assertEquals("Bestuurdersdeur open", DriveCar.openLabels(driver, true)[DriveCar.DOOR_DRIVER]!!.text)
        assertEquals("all shut: the usual labels", "⛽ 50% · ≈ 300 km", DriveCar.labels(car, 300, false, false, Body.decode(rest, 1L))[DriveCar.REAR]!!.text)
    }

    /** The body computer and engine computer on one bus; replies only from the one the header points at. */
    private class FakeCar : ObdLink {
        val sent = mutableListOf<String>()
        var header = 0x7DF; var headers = false; var hearBody = false
        override fun send(cmd: String, timeoutMs: Long): String {
            assertTrue("only questions: '$cmd'", ReadOnly.allowed(cmd))
            sent += cmd
            when {
                cmd.startsWith("ATSH") -> header = cmd.substring(4).toInt(16)
                cmd == "ATH1" -> headers = true; cmd == "ATH0" -> headers = false
                cmd.startsWith("ATCRA") -> hearBody = true; cmd == "ATAR" -> hearBody = false
                cmd.startsWith("AT") -> {}
                header == 0x620 && hearBody && cmd == "217E" -> return "50407617EBEBDFE1E04"
                header == 0x620 && hearBody && cmd == "217A" -> return "50407617A200A602006"
                header == 0x620 && hearBody -> return "NO DATA"
                else -> return "NO DATA"
            }
            return "OK"
        }
        override fun close() {}
    }

    @Test fun readingTheBodyPutsTheNormalSetUpBack() {
        val car = FakeCar()
        val blocks = ObdSession(car).readBody()
        assertEquals(setOf(0x7E, 0x7A), blocks.keys)
        assertEquals(listOf(0xBE, 0xBD, 0xFE, 0x1E, 0x04), blocks[0x7E])
        assertEquals(listOf("ATAR", "ATSH7DF", "ATH0"), car.sent.takeLast(3))
        assertEquals(0x7DF, car.header); assertFalse(car.headers); assertFalse(car.hearBody)
        assertTrue(ReadOnly.allowed("ATCRA504"))
        assertFalse("still never a write", ReadOnly.allowed("3B01"))
    }

    // --- AUTO lights (taught: the switch position and the lamps the sensor turns on) -------------------

    @Test fun autoLampsCountAsDippedBeam() {
        assertFalse(Body().dipped)
        assertTrue(Body(lowBeam = true).dipped)
        assertTrue(Body(autoLights = true, autoLamps = true).dipped)
        assertFalse(Body(autoLights = true, autoLamps = false).dipped)
    }

    @Test fun autoStepsAreTaughtOnTheBodyComputer() {
        val auto = com.daand.drivemusic.obd.Teach.STEPS.first { it.key == "lights_auto" }
        val lamps = com.daand.drivemusic.obd.Teach.STEPS.first { it.key == "auto_lamps" }
        assertEquals(com.daand.drivemusic.obd.Teach.BODY, auto.computer)
        assertEquals(com.daand.drivemusic.obd.Teach.BODY, lamps.computer)
        // A bit learnt in a body block reads back as on/off.
        val found = listOf(com.daand.drivemusic.obd.Teach.Change(com.daand.drivemusic.obd.Teach.Bit(0x73, 1, 2), true))
        val map = mapOf("auto_lamps" to com.daand.drivemusic.obd.Teach.Result(found))
        assertEquals(true, com.daand.drivemusic.obd.Teach.isOn(map, "auto_lamps", with(0x73, 1, 2, true)))
        assertEquals(false, com.daand.drivemusic.obd.Teach.isOn(map, "auto_lamps", rest))
    }
}
