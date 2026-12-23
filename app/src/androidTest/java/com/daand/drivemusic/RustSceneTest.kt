package com.daand.drivemusic

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.ObdManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What a real drive has and the demo hasn't, with Rust drawing: parked, waiting, the other tabs, and Rust failing on the way. */
@RunWith(AndroidJUnit4::class)
class RustSceneTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext

    private fun shell(cmd: String) = instr.uiAutomation.executeShellCommand(cmd).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
    private fun snap(name: String) { instr.waitForIdleSync(); shell("screencap -p /data/local/tmp/screens/$name.png") }
    private fun driveMode(): DriveModeActivity? {
        var a: DriveModeActivity? = null
        instr.runOnMainSync { a = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<DriveModeActivity>().firstOrNull() }
        return a
    }
    private fun waitFor(ms: Long, what: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) { if (what()) return true; SystemClock.sleep(100) }
        return what()
    }
    /** The adapter's answers for [ms], four a second. */
    private fun drive(ms: Long, kmh: Int) {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) {
            ObdManager.setLiveForTest(CarSnapshot(System.currentTimeMillis(), coolantC = 88, rpm = if (kmh == 0) 800 else 2000, speedKmh = kmh, fuelPct = 41, volts = 14.1))
            ObdManager.onLiveChanged?.let { f -> instr.runOnMainSync { f() } }
            SystemClock.sleep(250)
        }
    }

    @Test fun itRestsWaitsHidesAndHandsBack() {
        shell("mkdir -p /data/local/tmp/screens"); shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard"); shell("settings put secure immersive_mode_confirmations confirmed")
        val p = Prefs(ctx)
        val before = Triple(p.rustScene, p.obdEnabled, p.realRoad); val animations = p.animations
        try {
            p.rustScene = true; p.obdEnabled = true; p.realRoad = false; p.autoOpenDriveMode = false
            p.animations = true   // without them the road stands still, and another test may have left them off
            ObdManager.setLiveForTest(null)
            ctx.startActivity(Intent(ctx, DriveModeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertTrue("Drive Mode opened", waitFor(10_000) { driveMode() != null })
            val dm = driveMode()!!
            val fps = dm.rustFpsForTest()
            assertNotNull("a real drive is drawn by Rust too", fps)
            fun drawn() = fps!!.fps(SystemClock.uptimeMillis())
            assertTrue("Rust takes over from the old drawing", waitFor(15_000) { dm.rustDrawsForTest() })
            assertTrue("parked it rests (${drawn()} fps)", waitFor(25_000) { drawn() == 0f })
            snap("rust_r1_parked")
            drive(4_000, 50); assertTrue("driving it draws (${drawn()} fps)", drawn() > 3f)
            snap("rust_r2_no_map")
            drive(6_000, 0); assertTrue("waiting with the engine on it nearly rests (${drawn()} fps)", drawn() < 6f)
            drive(1_000, 50)
            instr.runOnMainSync { dm.pagerForTest().goTo(DriveModeActivity.TAB_GO, animate = false) }
            drive(2_500, 50); assertEquals("nothing to draw behind the Go tab", 0f, drawn())
            instr.runOnMainSync { dm.pagerForTest().goTo(DriveModeActivity.TAB_CAR, animate = false) }
            drive(2_500, 50); assertTrue("and on again (${drawn()} fps)", drawn() > 3f)
            snap("rust_r3_back")
            instr.runOnMainSync { dm.failRustForTest() }
            assertNull("Rust is out", dm.rustFpsForTest())
            drive(2_000, 50); assertTrue("the old drawing goes on", !dm.rustDrawsForTest() && !dm.isFinishing)
            snap("rust_r4_failed")
            instr.runOnMainSync { dm.finish() }
            SystemClock.sleep(1_000)
        } finally {
            ObdManager.setLiveForTest(null)
            p.rustScene = before.first; p.obdEnabled = before.second; p.realRoad = before.third; p.animations = animations
        }
    }
}
