package com.daand.drivemusic

import com.daand.drivemusic.obd.ReadOnly
import com.daand.drivemusic.obd.Teach
import com.daand.drivemusic.obd.Teach.Bit
import com.daand.drivemusic.obd.Teach.Change
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TeachTest {
    // Two body computer blocks at rest; 21 71 byte 1 is a counter that ticks by itself.
    private val rest1 = mapOf(0x53 to listOf(0x1E), 0x71 to listOf(0x00, 0xD3))
    private val rest2 = mapOf(0x53 to listOf(0x1E), 0x71 to listOf(0x00, 0xD4))
    private val rest3 = mapOf(0x53 to listOf(0x1E), 0x71 to listOf(0x00, 0xD5))

    @Test fun findsTheBitThatFollowsTheDoor() {
        val noisy = Teach.noisy(listOf(rest1, rest2, rest3))
        assertTrue(Bit(0x71, 1, 0) in noisy)
        val doorOpen = mapOf(0x53 to listOf(0x1E or 0x80), 0x71 to listOf(0x00, 0xD6))
        assertEquals(listOf(Change(Bit(0x53, 0, 7), true)), Teach.stepChanges(rest3, doorOpen, noisy))
    }

    @Test fun aBitThatDidntGoBackIsMarked() {
        val found = listOf(Change(Bit(0x53, 0, 0), false))
        val undoneStillOff = mapOf(0x53 to listOf(0x1E), 0x71 to listOf(0x00, 0xD5))
        assertEquals(emptyList<Change>(), Teach.stuck(found, rest3, rest3))
        assertEquals(found, Teach.stuck(found, mapOf(0x53 to listOf(0x1F)), undoneStillOff))
    }

    @Test fun survivesTheRoundTripAndReadsBack() {
        val map = mapOf("door_driver" to Teach.Result(listOf(Change(Bit(0x53, 0, 7), true))),
            "brake" to Teach.Result(listOf(Change(Bit(0xB2, 2, 1), false)), listOf(Change(Bit(0xB2, 2, 1), false))))
        assertEquals(map, Teach.fromJson(Teach.toJson(map)))
        assertEquals(emptyMap<String, Teach.Result>(), Teach.fromJson("garbage"))
        assertEquals(true, Teach.isOn(map, "door_driver", mapOf(0x53 to listOf(0x9E))))
        assertEquals(false, Teach.isOn(map, "door_driver", mapOf(0x53 to listOf(0x1E))))
        assertNull("block not read", Teach.isOn(map, "door_driver", emptyMap()))
        assertNull("not taught", Teach.isOn(map, "hazards", rest1))
        assertNull("only a bit that didn't go back: not trusted", Teach.isOn(map, "brake", mapOf(0xB2 to listOf(0, 0, 0))))
    }

    @Test fun theReport() {
        val r = Teach.report(mapOf("door_driver" to Teach.Result(listOf(Change(Bit(0x53, 0, 7), true))),
            "hazards" to Teach.Result(emptyList())), 3, "3 Dec 19:00")
        assertTrue(r.startsWith("Drive Music - taught the car (body computer 620 -> 504) - 3 Dec 19:00\n3 bit(s)"))
        assertTrue(r.contains("Driver's door (bestuurdersdeur): 2153 byte 0 bit 7 0→1\n"))
        assertTrue(r.contains("Hazard lights (alarmlichten): no change seen\n"))
    }

    @Test fun onlyReadQuestionsGoToTheCar() {
        for (id in Teach.BODY_IDS) assertTrue(ReadOnly.allowed("21%02X".format(id)))
        for (cmd in listOf("ATH1", "ATSH620", "ATCF504", "ATCM7FF", "ATST32")) assertTrue(cmd, ReadOnly.allowed(cmd))
        assertFalse(ReadOnly.allowed("2701"))
        assertFalse(ReadOnly.allowed("1092"))
        assertEquals("every step has a unique key", Teach.STEPS.size, Teach.STEPS.map { it.key }.toSet().size)
        // A step that sets the car up first must put it back afterwards, or the next step starts from the wrong state.
        for (st in Teach.STEPS) assertEquals(st.key, st.prep != null, st.after != null)
    }
}
