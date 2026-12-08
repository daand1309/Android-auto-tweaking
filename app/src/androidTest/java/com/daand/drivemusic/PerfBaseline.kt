package com.daand.drivemusic

import android.content.Intent
import android.os.Debug
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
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
        val totalsMs = ArrayList<Double>()
        var heapKb = 0L; var nativeKb = 0L
    }

    @Volatile private var current: Phase? = null
    private val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
        val p = current ?: return@OnFrameMetricsAvailableListener
        val ms = m.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000.0
        synchronized(p) { p.totalsMs += ms }
    }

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
        val start = SystemClock.uptimeMillis()
        current = p
        while (SystemClock.uptimeMillis() - start < seconds * 1000L) {
            ObdManager.setLiveForTest(reading(SystemClock.uptimeMillis() - start))
            SystemClock.sleep(250)
        }
        current = null
        val rt = Runtime.getRuntime()
        p.heapKb = (rt.totalMemory() - rt.freeMemory()) / 1024
        p.nativeKb = Debug.getNativeHeapAllocatedSize() / 1024
        return p
    }

    private fun summary(p: Phase, seconds: Int): String {
        val f = synchronized(p) { p.totalsMs.sorted() }
        fun pct(q: Double) = if (f.isEmpty()) 0.0 else f[((f.size - 1) * q).toInt()]
        val janky = f.count { it > 16.7 }
        return "%-10s frames %5d (%5.1f/s)  p50 %6.2f ms  p95 %6.2f ms  max %7.2f ms  janky(>16.7ms) %4d  heap %6d KB  native %6d KB".format(
            java.util.Locale.ROOT, p.name, f.size, f.size / seconds.toDouble(), pct(0.5), pct(0.95), f.lastOrNull() ?: 0.0,
            janky, p.heapKb, p.nativeKb)
    }

    private fun write(text: String) {
        println("----- perf -----\n$text")
        runCatching {
            instr.uiAutomation.executeShellCommand("mkdir -p /data/local/tmp/screens").close()
            val (out, input) = instr.uiAutomation.executeShellCommandRw("sh -c 'cat > /data/local/tmp/screens/perf.txt'")
            android.os.ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write(text.toByteArray()) }
            android.os.ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes() }
        }
    }

    @Test
    fun measureDriveModeCarTab() {
        val lines = StringBuilder()
        lines.appendLine("Bijrijder perf baseline - Drive Mode, Car tab (${android.os.Build.MODEL}, API ${android.os.Build.VERSION.SDK_INT}, " +
            "system animators ${if (android.animation.ValueAnimator.areAnimatorsEnabled()) "on" else "off"})")
        val prefs = Prefs(ctx)
        val animationsBefore = prefs.animations
        try {
            prefs.animations = true
            prefs.showSplash = false
            ObdManager.setLiveForTest(null)
            ctx.startActivity(Intent(ctx, DriveModeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            var tries = 0
            while (driveMode() == null && tries++ < 50) SystemClock.sleep(200)
            val dm = driveMode() ?: error("Drive Mode didn't open")
            instr.runOnMainSync {
                dm.pagerForTest().goTo(DriveModeActivity.TAB_CAR, animate = false)
                dm.window.addOnFrameMetricsAvailableListener(listener, android.os.Handler(android.os.Looper.getMainLooper()))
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
            lines.appendLine(summary(parked, s)); lines.appendLine(summary(idle, s)); lines.appendLine(summary(driving, s))
            instr.runOnMainSync { runCatching { dm.window.removeOnFrameMetricsAvailableListener(listener) }; dm.finish() }
            SystemClock.sleep(800)
        } catch (e: Throwable) {
            lines.appendLine("could not measure: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            prefs.animations = animationsBefore
            ObdManager.setLiveForTest(null)
            write(lines.toString())
        }
    }
}
