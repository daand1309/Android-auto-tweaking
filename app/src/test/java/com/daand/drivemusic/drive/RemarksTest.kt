package com.daand.drivemusic.drive

import com.daand.drivemusic.obd.Body
import com.daand.drivemusic.traffic.Jam
import com.daand.drivemusic.traffic.JamAhead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemarksTest {
    private val r = Remarks()
    private var now = 1_000_000_000L
    private val shut = Body(driverOpen = false, tailgateOpen = false, lowBeam = true, sideLights = true)

    /** [secs] seconds, a reading every 2 s (the body fresh each time); what was said meanwhile, butler, in English. */
    private fun drive(secs: Int, kmh: Int? = 50, body: Body? = shut, dark: Boolean = false, jam: JamAhead? = null): List<String> {
        val said = ArrayList<String>()
        repeat(secs / 2) { now += 2_000; said += r.look(now, kmh, body?.copy(at = now), dark, jam).map { it.text(dutch = false, butler = true) } }
        return said
    }

    @Test fun anOrdinaryDriveIsQuiet() { assertEquals(emptyList<String>(), drive(3600) + drive(120, 0) + drive(3000, dark = true)) }

    @Test fun aJamOnceThenAgainOnlyAfterItIsGone() {
        val jam = JamAhead(2100f, 900, 660, Jam.QUEUING, Float.NaN, Float.NaN)
        assertEquals(listOf("Traffic jam in 2 kilometres, sir. About 11 minutes."), drive(60, jam = jam))
        drive(30); assertEquals("a gap in the route", emptyList<String>(), drive(60, jam = jam))
        drive(400); assertEquals(1, drive(60, jam = jam).size)
    }
    @Test fun notEveryJamIsNews() {
        assertEquals(emptyList<String>(), drive(60, jam = JamAhead(2000f, 900, 60, Jam.QUEUING, 0f, 0f)))
        assertEquals(emptyList<String>(), drive(60, jam = JamAhead(2000f, 900, 0, Jam.SLOW, 0f, 0f)))
        assertEquals("already in it", emptyList<String>(), drive(60, jam = JamAhead(0f, 900, 900, Jam.STOPPED, 0f, 0f)))
        drive(4)
        assertEquals("a swing of the route", emptyList<String>(), drive(4, jam = JamAhead(2000f, 900, 900, Jam.STOPPED, 0f, 0f)))
    }

    @Test fun somethingOpenAsYouDriveOff() {
        val boot = shut.copy(tailgateOpen = true)
        assertEquals("loading", emptyList<String>(), drive(60, 0, boot))
        assertEquals(listOf("The boot is still open, sir."), drive(60, 20, boot))
        drive(10); assertEquals(listOf("The driver's door and the boot are still open, sir."), drive(10, 20, boot.copy(driverOpen = true)))
        drive(10); assertEquals("shut as you pull away", emptyList<String>(), drive(2, 20, boot) + drive(10))
    }

    @Test fun darkWithoutLights() {
        val off = shut.copy(lowBeam = false, sideLights = false, autoLamps = false)
        assertEquals(listOf("It is dark, sir. Your lights are off."), drive(120, body = off, dark = true))
        assertEquals("once a drive", emptyList<String>(), drive(300, body = off, dark = true))
    }
    @Test fun lampsNotKnownIsNotOff() {
        val untaught = shut.copy(lowBeam = false, autoLamps = null)
        assertEquals(emptyList<String>(), drive(300, body = untaught, dark = true) + drive(300, body = null, dark = true) +
            drive(300, body = untaught.copy(autoLamps = true), dark = true) + drive(300, body = untaught.copy(autoLamps = false), dark = false))
    }

    @Test fun aBreakEveryTwoHours() {
        assertEquals(emptyList<String>(), drive(7_000))
        drive(300, 0)                                            // petrol: no break
        assertEquals(listOf("2 hours at the wheel, sir. A short break, perhaps?"), drive(400))
        assertEquals(listOf("4 hours at the wheel, sir. A short break, perhaps?"), drive(7_200))
        drive(700, 0)
        assertEquals("rested", emptyList<String>(), drive(7_000))
    }

    @Test fun howItIsSaid() {
        fun say(x: Remark) = x.text(true, false) + " | " + x.text(true, true) + " | " + x.text(false, false)
        assertEquals("Er staat een file over 800 meter. Ongeveer 1 minuut vertraging. | Er staat een file over 800 meter, meneer. Ongeveer 1 minuut vertraging. | Traffic jam in 800 metres. About 1 minute.",
            say(Remark.JamOnRoad(0, 812f, 70)))
        assertEquals("Er staat een file over 1 kilometer. | Er staat een file over 1 kilometer, meneer. | Traffic jam in 1 kilometre.", say(Remark.JamOnRoad(0, 960f, 0)))
        assertEquals("De achterklep staat nog open. | De achterklep staat nog open, meneer. | The boot is still open.", say(Remark.Open(0, shut.copy(tailgateOpen = true))))
        assertEquals("De bestuurdersdeur, de passagiersdeur en de achterklep staan nog open.",
            Remark.Open(0, shut.copy(driverOpen = true, passengerOpen = true, tailgateOpen = true)).text(true, false))
        assertEquals("Aangekomen. 18 kilometer, 2 euro en 40 cent aan brandstof. | Aangekomen. 18 kilometer, 2 euro en 40 cent aan brandstof. | Arrived. 18 kilometres, 2 euros and 40 cents in fuel.",
            say(Remark.Arrived(0, 18.2, 2.398)))
        assertEquals("Arrived. 1 kilometre.", Remark.Arrived(0, 1.2, 0.0).text(false, true))
        assertEquals("Arrived. 1 kilometre, 9 cents in fuel.", Remark.Arrived(0, 1.2, 0.09).text(false, true))
        assertTrue(Remark.NoLights(0).stale(60_001) && !Remark.NoLights(0).stale(60_000))
    }

    @Test
    fun theDriveIsOnlyRoundedOffWhenTheCarHasJustBeenSwitchedOff() {
        fun said(km: Double = 18.0, quiet: Long = 15_000, moving: Boolean = false, lights: Boolean = false) =
            Remark.goodbye(0, km, 2.4, quiet, moving, lights).joinToString(" ") { it.text(false, true) }
        assertEquals("Arrived. 18 kilometres, 2 euros and 40 cents in fuel.", said())
        assertEquals("You have left the lights on, sir. Arrived. 18 kilometres, 2 euros and 40 cents in fuel.", said(lights = true))
        assertEquals("Android Auto dropped, the car is on", "", said(quiet = 0))
        assertEquals("ten minutes later, nobody is there", "", said(quiet = 600_000))
        assertEquals("the car was never read", "", said(quiet = Long.MAX_VALUE))
        assertEquals("across the car park", "", said(km = 0.4))
        assertEquals("the adapter gave out on the road", "", said(moving = true))
    }
}
