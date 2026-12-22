package com.daand.drivemusic

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.daand.drivemusic.drive.DemoDrive
import com.daand.drivemusic.obd.CarState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** The demo's made-up car must never be the car of a real drive. */
@RunWith(RobolectricTestRunner::class)
class DemoEndsTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun demo() = Robolectric.buildActivity(DriveModeActivity::class.java, Intent(ctx, DriveModeActivity::class.java).putExtra(DriveModeActivity.EXTRA_DEMO, true)).setup()
        .also { assertTrue("the demo runs", DemoDrive.active); assertNotNull(CarState.live()) }

    @Test fun leavingTheScreenEndsIt() {
        val screen = demo()
        screen.pause().stop()
        assertFalse("Home stops the demo", DemoDrive.active)
        assertTrue("and its screen", screen.get().isFinishing)
        assertNull("no made-up readings are left", CarState.live())
    }

    @Test fun aRealDriveEndsIt() {
        val screen = demo()
        DriveModeActivity.endDemo()
        assertFalse(DemoDrive.active)
        assertTrue(screen.get().isFinishing)
        assertNull(CarState.live())
        screen.pause().stop().destroy()
    }
}
