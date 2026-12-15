package com.daand.drivemusic

import com.daand.drivemusic.obd.DriveStyle
import com.daand.drivemusic.obd.ModeFuel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModeFuelTest {
    @Test fun litresPer100PerModeAndKeptBetweenDrives() {
        val f = ModeFuel()
        // 10 minutes at 60 km/h using 3.6 l/h, read every second: 10 km, 0.6 l = 6.0 l/100 km.
        repeat(600) { f.add(DriveStyle.ECO, 60, 3.6, 1_000) }
        assertEquals(6.0, f.per100(DriveStyle.ECO)!!, 0.01)
        assertNull(f.per100(DriveStyle.PERFORMANCE))
        val again = ModeFuel(f.save())
        assertEquals(10.0, again.km(DriveStyle.ECO), 0.01)
        assertEquals(6.0, again.per100(DriveStyle.ECO)!!, 0.01)
    }

    @Test fun gapsAndNonsenseDontCount() {
        val f = ModeFuel("eco:x:1;bogus:1:2;normal:0.5:10")
        f.add(DriveStyle.NORMAL, 60, 3.6, 60_000)        // a minute without readings
        f.add(DriveStyle.NORMAL, 60, 400.0, 1_000)
        assertEquals(5.0, f.per100(DriveStyle.NORMAL)!!, 0.01)
        assertNull(f.per100(DriveStyle.ECO))
    }
}
