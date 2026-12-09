package com.daand.drivemusic

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.daand.drivemusic.drive.DemoDrive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The demo drive (Drive Mode opened with [DriveModeActivity.EXTRA_DEMO]): it starts, the car drives off, the demo
 * stops with the screen. Photographs it parked and on the move (demo_*.png in the screenshots artifact; the emulator
 * has no road map, so the road is the drawn one, not Noordwijk's).
 */
@RunWith(AndroidJUnit4::class)
class DemoDriveTour {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext

    private fun shell(cmd: String) = instr.uiAutomation.executeShellCommand(cmd).use { pfd ->
        android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).readBytes()
    }
    private fun snap(name: String) { instr.waitForIdleSync(); shell("screencap -p /data/local/tmp/screens/$name.png") }
    private fun driveMode(): DriveModeActivity? {
        var a: DriveModeActivity? = null
        instr.runOnMainSync { a = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<DriveModeActivity>().firstOrNull() }
        return a
    }

    @Test fun theDemoDrivesAndStopsWithTheScreen() {
        shell("mkdir -p /data/local/tmp/screens"); shell("settings put secure immersive_mode_confirmations confirmed")
        Prefs(ctx).apply { autoOpenDriveMode = false; showSplash = false }
        ctx.startActivity(Intent(ctx, DriveModeActivity::class.java).putExtra(DriveModeActivity.EXTRA_DEMO, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var tries = 0
        while (driveMode() == null && tries++ < 50) SystemClock.sleep(200)
        val dm = driveMode()
        assertNotNull("Drive Mode opened", dm)
        assertTrue("the demo runs", DemoDrive.active)
        // Set moments of the demo rather than wall-clock waits: a slow emulator can take seconds to open the screen.
        DemoDrive.jumpTo(1_000); SystemClock.sleep(2_000)
        snap("demo_1parked")
        assertTrue("parked at first", (com.daand.drivemusic.obd.ObdManager.live()?.speedKmh ?: -1) == 0)
        DemoDrive.jumpTo(18_000); SystemClock.sleep(3_000)
        snap("demo_2driving")
        assertTrue("driving by now", (com.daand.drivemusic.obd.ObdManager.live()?.speedKmh ?: 0) > 5)
        DemoDrive.jumpTo(40_000); SystemClock.sleep(3_000)
        snap("demo_3driving")
        instr.runOnMainSync { dm!!.finish() }
        SystemClock.sleep(1_500)
        assertFalse("the demo stops with the screen", DemoDrive.active)
    }
}
