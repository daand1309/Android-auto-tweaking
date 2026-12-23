package com.daand.drivemusic

import android.content.Intent
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.ObdManager
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Not a pass/fail test (foundations plan, Phase 0.2): measures Drive Mode's Car tab - parked, engine idling, driving -
 * and writes the numbers to /data/local/tmp/screens/perf.txt, which CI collects with the screenshots. Later phases
 * compare their run with an earlier one ("before → after"). The CI emulator runs with the phone's animations off and
 * a software GPU, so the numbers are for comparing runs with each other, not how the A57 feels. Never fails: any
 * problem is written into the file instead.
 */
@RunWith(AndroidJUnit4::class)
class PerfBaseline {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext

    private class Phase(val name: String) {
        var draws = 0
        var rust = 0f
        var gfx = ""
        var heapKb = 0L; var nativeKb = 0L
    }

    @Volatile private var current: Phase? = null
    /** Every draw pass of the window (FrameMetrics stays silent on the CI emulator; this always counts). */
    private val onDraw = android.view.ViewTreeObserver.OnDrawListener { current?.let { it.draws++ } }

    private fun shell(cmd: String): String = instr.uiAutomation.executeShellCommand(cmd).use { pfd ->
        String(android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).readBytes())
    }

    /** The interesting lines of Android's own frame statistics since the last reset (`dumpsys gfxinfo`). */
    private fun gfxinfo(): String = shell("dumpsys gfxinfo ${ctx.packageName}").lines().map { it.trim() }.filter {
        it.startsWith("Total frames rendered") || it.startsWith("Janky frames") || it.startsWith("50th percentile") ||
            it.startsWith("90th percentile") || it.startsWith("95th percentile") || it.startsWith("99th percentile") ||
            it.startsWith("Slow UI thread") || it.startsWith("Frame deadline missed")
    }.distinct().joinToString("; ")

    private fun driveMode(): DriveModeActivity? {
        var a: DriveModeActivity? = null
        instr.runOnMainSync {
            a = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<DriveModeActivity>().firstOrNull()
        }
        return a
    }

    /** [seconds] of [name], the car reading renewed every 250 ms by [reading] (time in ms since the phase began). */
    private fun measure(name: String, seconds: Int, reading: (Long) -> CarSnapshot?): Phase {
        val p = Phase(name)
        shell("dumpsys gfxinfo ${ctx.packageName} reset")
        val start = SystemClock.uptimeMillis()
        current = p
        while (SystemClock.uptimeMillis() - start < seconds * 1000L) {
            ObdManager.setLiveForTest(reading(SystemClock.uptimeMillis() - start))
            // The screen redraws the moment a reading arrives (as with the real adapter), not at its next tick.
            ObdManager.onLiveChanged?.let { f -> instr.runOnMainSync { f() } }
            SystemClock.sleep(250)
        }
        current = null
        p.rust = driveMode()?.rustFpsForTest()?.fps(SystemClock.uptimeMillis()) ?: 0f
        p.gfx = runCatching { gfxinfo() }.getOrDefault("")
        val rt = Runtime.getRuntime()
        p.heapKb = (rt.totalMemory() - rt.freeMemory()) / 1024
        p.nativeKb = Debug.getNativeHeapAllocatedSize() / 1024
        return p
    }

    private fun summary(p: Phase, seconds: Int): String =
        "%-8s draws %5d (%5.1f/s)  Rust %2.0f fps at its end  heap %6d KB  native %6d KB\n         gfxinfo: %s".format(java.util.Locale.ROOT,
            p.name, p.draws, p.draws / seconds.toDouble(), p.rust, p.heapKb, p.nativeKb, p.gfx.ifEmpty { "-" })

    private fun write(text: String) {
        println("----- perf -----\n$text")
        // The app can't write to /data/local/tmp (where CI collects the screenshots); the shell can copy it there.
        runCatching {
            val f = java.io.File(ctx.getExternalFilesDir(null), "perf.txt")
            f.writeText(text)
            shell("mkdir -p /data/local/tmp/screens")
            shell("cp ${f.absolutePath} /data/local/tmp/screens/perf.txt")
        }
    }

    @Test
    fun measureDriveModeCarTab() {
        val lines = StringBuilder()
        lines.appendLine("Bijrijder perf baseline - Drive Mode, Car tab (${android.os.Build.MODEL}, API ${android.os.Build.VERSION.SDK_INT}, " +
            "animator scale forced to 1 for the run)")
        val prefs = Prefs(ctx)
        val animationsBefore = prefs.animations
        val obdBefore = prefs.obdEnabled
        // The first run measured 0 draws: with "OBD off" Drive Mode never shows a reading, and with the emulator's
        // animator scale at 0 the car's continuous motion (road, shake) is switched off. Both are put back after.
        val scaleBefore = shell("settings get global animator_duration_scale").trim().ifEmpty { "1" }
        try {
            // Earlier tests may have left the emulator's screen asleep: then nothing draws (the first runs measured 0 frames).
            shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard"); shell("svc power stayon true")
            shell("settings put secure immersive_mode_confirmations confirmed")
            prefs.animations = true
            prefs.obdEnabled = true
            shell("settings put global animator_duration_scale 1")
            ObdManager.setLiveForTest(null)
            ctx.startActivity(Intent(ctx, DriveModeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            var tries = 0
            while (driveMode() == null && tries++ < 50) SystemClock.sleep(200)
            val dm = driveMode() ?: error("Drive Mode didn't open")
            instr.runOnMainSync {
                dm.pagerForTest().goTo(DriveModeActivity.TAB_CAR, animate = false)
                dm.window.decorView.viewTreeObserver.addOnDrawListener(onDraw)
            }
            SystemClock.sleep(2_000)   // the opening animation out of the way
            val s = 15
            val parked = measure("parked", s) { null }
            val idle = measure("idling", s) { CarSnapshot(System.currentTimeMillis(), coolantC = 88, rpm = 800, speedKmh = 0, fuelPct = 41, volts = 14.1) }
            val driving = measure("driving", s) { t ->
                val kmh = (50 + 10 * kotlin.math.sin(t / 3000.0)).toInt()
                CarSnapshot(System.currentTimeMillis(), coolantC = 89, rpm = kmh * 1000 / 28, speedKmh = kmh, fuelPct = 41, volts = 14.2,
                    extra = mapOf(0x04 to 35.0))
            }
            // Proof of what was measured: the screen at the end of the driving part.
            shell("mkdir -p /data/local/tmp/screens"); shell("screencap -p /data/local/tmp/screens/p_perf_driving.png")
            lines.appendLine(summary(parked, s)); lines.appendLine(summary(idle, s)); lines.appendLine(summary(driving, s))
            instr.runOnMainSync { runCatching { dm.window.decorView.viewTreeObserver.removeOnDrawListener(onDraw) }; dm.finish() }
            SystemClock.sleep(800)
        } catch (e: Throwable) {
            lines.appendLine("could not measure: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            prefs.animations = animationsBefore
            prefs.obdEnabled = obdBefore
            runCatching { shell("settings put global animator_duration_scale ${scaleBefore.takeIf { it != "null" } ?: "1"}") }
            shell("svc power stayon false")
            ObdManager.setLiveForTest(null)
            write(lines.toString())
        }
    }
}
