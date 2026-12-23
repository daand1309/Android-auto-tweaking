package com.daand.drivemusic

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.daand.drivemusic.drive.DemoDrive
import com.daand.drivemusic.roads.BuildingPackStore
import com.daand.drivemusic.roads.CyclePackStore
import com.daand.drivemusic.roads.SidewalkPackStore
import com.daand.drivemusic.roads.SignPackStore
import com.daand.drivemusic.roads.MapPackStore
import com.daand.drivemusic.roads.MarkingPackStore
import com.daand.drivemusic.roads.PlacePackStore
import com.daand.drivemusic.roads.TreePackStore
import com.daand.drivemusic.roads.LandPackStore
import com.daand.drivemusic.roads.ParkingPackStore
import com.daand.drivemusic.roads.RoadPackStore
import com.daand.drivemusic.roads.SignalPackStore
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The road test bench: downloads the published maps (roads, traffic lights, buildings, car parks), runs the demo
 * drive through Noordwijk and jumps it to set moments - pulling off, turns, junctions, two roundabouts, the end - to
 * photograph the road there (bench_*.png in the screenshots artifact) and write what was drawn to bench.txt: from the
 * map or guessed, how far the road's middle is from the car, side roads, roads around, buildings, lights, car parks.
 * The same moments every build, so a road that starts glitching shows up before it reaches the phone.
 *
 * Fails only when the road map can't be had or the demo's road never comes from it; the numbers are for reading.
 */
@RunWith(AndroidJUnit4::class)
class RoadBench {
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

    /** Downloads [store]'s pack (any network); its outcome as text. */
    private fun fetch(store: MapPackStore<*>, timeoutMs: Long = 6 * 60_000L): String {
        val t0 = SystemClock.elapsedRealtime()
        store.download(ctx, allowMetered = true)
        SystemClock.sleep(500)
        while (SystemClock.elapsedRealtime() - t0 < timeoutMs) {
            when (val s = store.status(ctx)) {
                is MapPackStore.Status.Ready -> return "ready (${s.sizeBytes / 1024} KB, built ${s.buildDate}, ${(SystemClock.elapsedRealtime() - t0) / 1000} s)"
                is MapPackStore.Status.Failed -> return "failed: ${s.why}"
                else -> SystemClock.sleep(500)
            }
        }
        return "timed out"
    }

    /** Every map: a picture or a timing without one of them says nothing (Rust's of 1.530 had no houses: their map was still coming in). */
    private fun fetchAll(out: StringBuilder) {
        for ((what, store) in listOf("road map" to RoadPackStore, "traffic lights" to SignalPackStore, "buildings" to BuildingPackStore, "car parks" to ParkingPackStore,
                "road markings" to MarkingPackStore, "cycle paths" to CyclePackStore, "traffic signs" to SignPackStore, "water and green" to LandPackStore,
                "trees" to TreePackStore, "places" to PlacePackStore, "sidewalks" to SidewalkPackStore,
                "road surfaces" to com.daand.drivemusic.roads.SurfacePackStore))
            out.appendLine("$what: ${fetch(store)}")
        assertTrue("the road map downloaded ($out)", RoadPackStore.installed(ctx) != null)
    }

    /** A moment of the demo (ms after it starts) worth a picture. */
    private class Station(val name: String, val atMs: Long)

    private val stations = listOf(
        Station("01_parked", 3_000),
        Station("02_pulling_off", 10_000),
        Station("03_left_turn", 40_000),
        Station("04_junction", 69_000),
        Station("04b_shops", 94_000),   // the one stretch with shops within the 90 m the labels are drawn to
        Station("05_straight", 110_000),
        Station("06_right_turn", 153_000),
        Station("07_roundabout_ahead", 246_000),
        Station("08_on_roundabout", 260_000),
        Station("09_roundabout_exit", 272_000),
        Station("10_second_roundabout", 365_000),
        Station("11_last_turn", 433_000),
        Station("12_parked_end", 462_000),
    )

    @Test fun theRoadAlongTheDemoDrive() {
        shell("mkdir -p /data/local/tmp/screens"); shell("settings put secure immersive_mode_confirmations confirmed")
        val out = StringBuilder()
        out.appendLine("Bijrijder road bench - demo drive through Noordwijk (${android.os.Build.MODEL}, API ${android.os.Build.VERSION.SDK_INT})")
        val p = Prefs(ctx)
        val before = listOf(p.realRoad, p.buildings3d, p.trafficLights, p.parking, p.roadMarkings, p.cyclePaths, p.roadSigns, p.landAreas, p.trees, p.sidewalks, p.places)
        val scene = p.rustScene
        try {
            p.autoOpenDriveMode = false; p.rustScene = false   // the way back, if Rust fails, has to keep working too
            p.realRoad = true; p.buildings3d = true; p.trafficLights = true; p.parking = true; p.roadMarkings = true
            p.cyclePaths = true; p.roadSigns = true; p.landAreas = true; p.trees = true; p.sidewalks = true; p.places = true
            fetchAll(out)

            ctx.startActivity(Intent(ctx, DriveModeActivity::class.java).putExtra(DriveModeActivity.EXTRA_DEMO, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            var tries = 0
            while (driveMode() == null && tries++ < 50) SystemClock.sleep(200)
            val dm = driveMode()
            assertNotNull("Drive Mode opened", dm)
            assertTrue("the demo runs", DemoDrive.active)

            out.appendLine()
            out.appendLine("station               km/h  rpm  map  mid(m) sides around blds lights parks marks signs land trees places walk limit  frames(4s) p50 p90")
            var onMap = 0
            for (st in stations) {
                // Arrive with 8 s of driving behind it: the map, the glide and the gyro trail have settled by then.
                val lead = minOf(8_000L, st.atMs)
                if (st.atMs > 3_000) DemoDrive.jumpTo(st.atMs - lead)
                // The last 4 s timed (Android's own frame statistics): compare between runs after road work - the
                // emulator draws in software, so only the change says anything, not the number itself.
                SystemClock.sleep((lead - 4_000L).coerceAtLeast(0L))
                shell("dumpsys gfxinfo ${ctx.packageName} reset")
                SystemClock.sleep(minOf(lead, 4_000L))
                val gfx = String(shell("dumpsys gfxinfo ${ctx.packageName}")).lines().map { it.trim() }
                fun stat(name: String) = gfx.firstOrNull { it.startsWith(name) }?.substringAfter(":")?.trim()?.substringBefore(" ") ?: "-"
                val timing = "%6s %4s %4s".format(java.util.Locale.ROOT, stat("Total frames rendered"), stat("50th percentile"), stat("90th percentile"))
                snap("bench_${st.name}")
                val r = dm!!.lastRoad
                val live = com.daand.drivemusic.obd.ObdManager.live()
                if (r?.fromMap == true) onMap++
                out.appendLine(String.format(java.util.Locale.ROOT, "%-21s %4d %4d %4s %7s %5d %6d %4d %6d %5d %5d %5d %4d %5d %6d %4d %5s",
                    st.name, live?.speedKmh ?: -1, live?.rpm ?: -1, if (r?.fromMap == true) "yes" else "no",
                    r?.let { "%.1f".format(java.util.Locale.ROOT, middleFromCar(it.centre)) } ?: "-",
                    r?.sideRoads?.size ?: 0, r?.network?.size ?: 0, r?.buildings?.size ?: 0, r?.signals?.size ?: 0,
                    r?.parking?.size ?: 0, r?.marks?.count ?: 0, r?.signs?.size ?: 0, r?.land?.count ?: 0, (r?.trees?.size ?: 0) / 2, r?.places?.size ?: 0, r?.marks?.sidewalk?.size ?: 0, r?.speedLimitKmh?.takeIf { it > 0 }?.toString() ?: "-") + "  " + timing)
            }
            out.appendLine()
            out.appendLine("on the map at $onMap of ${stations.size} moments")
            instr.runOnMainSync { dm!!.finish() }
            SystemClock.sleep(1_500)
            assertTrue("the demo's road comes from the map (at $onMap of ${stations.size})", onMap >= stations.size / 2)
        } finally {
            p.realRoad = before[0]; p.buildings3d = before[1]; p.trafficLights = before[2]; p.parking = before[3]; p.roadMarkings = before[4]; p.cyclePaths = before[5]; p.roadSigns = before[6]; p.landAreas = before[7]; p.trees = before[8]; p.sidewalks = before[9]; p.places = before[10]; p.rustScene = scene
            val text = out.toString()
            println("----- road bench -----\n$text")
            runCatching {
                val f = java.io.File(ctx.getExternalFilesDir(null), "bench.txt")
                f.writeText(text)
                shell("cp ${f.absolutePath} /data/local/tmp/screens/bench.txt")
            }
        }
    }

    /** Frames, p50 and p90 of the last [ms] (Android's own frame statistics). */
    private fun timed(ms: Long): String {
        shell("dumpsys gfxinfo ${ctx.packageName} reset")
        SystemClock.sleep(ms)
        val gfx = String(shell("dumpsys gfxinfo ${ctx.packageName}")).lines().map { it.trim() }
        fun stat(n: String) = gfx.firstOrNull { it.startsWith(n) }?.substringAfter(":")?.trim()?.substringBefore(" ") ?: "-"
        return "%6s %4s %4s".format(java.util.Locale.ROOT, stat("Total frames rendered"), stat("50th percentile"), stat("90th percentile"))
    }

    /**
     * The second area (owner, 9 Dec 2026: "run a new test in a new area"): a loop through Leiden's ring and centre
     * (androidTest assets demo/leiden.txt, tools/demo/plan_route.py ... leiden) - far busier than Noordwijk: more
     * roads, lights, signs and buildings. Photographs and times a moment every 100 s (leiden_*.png, leiden.txt).
     * Fails only if the map can't be had or the road isn't from it at half of them.
     */
    @Test fun theRoadThroughLeiden() {
        shell("mkdir -p /data/local/tmp/screens"); shell("settings put secure immersive_mode_confirmations confirmed")
        val out = StringBuilder()
        out.appendLine("Bijrijder road bench - Leiden (${android.os.Build.MODEL}, API ${android.os.Build.VERSION.SDK_INT})")
        val route = instr.context.assets.open("demo/leiden.txt").bufferedReader().use { com.daand.drivemusic.drive.DemoRoute.parse(it.readText()) }
        assertNotNull("the Leiden route reads", route)
        val p = Prefs(ctx)
        val before = listOf(p.realRoad, p.buildings3d, p.trafficLights, p.parking, p.roadMarkings, p.cyclePaths, p.roadSigns, p.landAreas, p.trees, p.sidewalks, p.places)
        val scene = p.rustScene
        try {
            p.autoOpenDriveMode = false; p.rustScene = false   // the way back, if Rust fails, has to keep working too
            p.realRoad = true; p.buildings3d = true; p.trafficLights = true; p.parking = true; p.roadMarkings = true
            p.cyclePaths = true; p.roadSigns = true; p.landAreas = true; p.trees = true; p.sidewalks = true; p.places = true
            fetchAll(out)
            DemoDrive.useRoute(route)
            ctx.startActivity(Intent(ctx, DriveModeActivity::class.java).putExtra(DriveModeActivity.EXTRA_DEMO, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            var tries = 0
            while (driveMode() == null && tries++ < 50) SystemClock.sleep(200)
            val dm = driveMode()
            assertNotNull("Drive Mode opened", dm)
            out.appendLine()
            out.appendLine("moment   km/h  map  mid(m) sides around blds lights parks marks signs limit  frames(4s) p50 p90")
            var onMap = 0; var n = 0
            var at = 30_000L
            while (at < route!!.totalMs - 10_000L) {
                DemoDrive.jumpTo(at - 8_000L)
                SystemClock.sleep(4_000)
                val timing = timed(4_000)
                val name = "leiden_%04d".format(java.util.Locale.ROOT, at / 1000)
                snap(name)
                val r = dm!!.lastRoad
                val live = com.daand.drivemusic.obd.ObdManager.live()
                n++; if (r?.fromMap == true) onMap++
                out.appendLine(String.format(java.util.Locale.ROOT, "%-8s %4d %4s %7s %5d %6d %4d %6d %5d %5d %5d %5s",
                    "${at / 1000} s", live?.speedKmh ?: -1, if (r?.fromMap == true) "yes" else "no",
                    r?.let { "%.1f".format(java.util.Locale.ROOT, middleFromCar(it.centre)) } ?: "-",
                    r?.sideRoads?.size ?: 0, r?.network?.size ?: 0, r?.buildings?.size ?: 0, r?.signals?.size ?: 0,
                    r?.parking?.size ?: 0, r?.marks?.count ?: 0, r?.signs?.size ?: 0, r?.speedLimitKmh?.takeIf { it > 0 }?.toString() ?: "-") + "  " + timing)
                at += 100_000L
            }
            out.appendLine()
            out.appendLine("on the map at $onMap of $n moments")
            instr.runOnMainSync { dm!!.finish() }
            SystemClock.sleep(1_500)
            assertTrue("Leiden's road comes from the map (at $onMap of $n)", onMap >= n / 2)
        } finally {
            DemoDrive.useRoute(null)
            p.realRoad = before[0]; p.buildings3d = before[1]; p.trafficLights = before[2]; p.parking = before[3]; p.roadMarkings = before[4]; p.cyclePaths = before[5]; p.roadSigns = before[6]; p.landAreas = before[7]; p.trees = before[8]; p.sidewalks = before[9]; p.places = before[10]; p.rustScene = scene
            val text = out.toString()
            println("----- Leiden bench -----\n$text")
            runCatching {
                val f = java.io.File(ctx.getExternalFilesDir(null), "leiden.txt")
                f.writeText(text)
                shell("cp ${f.absolutePath} /data/local/tmp/screens/leiden.txt")
            }
        }
    }

    /** The demo drawn by Rust. It keeps drawing, and doesn't fall back to the old scene. */
    @Test fun theDemoDrawnByRust() = drawnByRust(false, stations.filter { it.name.take(2) in setOf("01", "04", "08") })

    /** The extra route (owner, 22 Dec 2026) round Leiden: many lanes, 100 km/h on the A44, a five-lane junction. */
    @Test fun leidenDrawnByRust() = drawnByRust(true, listOf(Station("leiden_1_many_lanes", 89_000), Station("leiden_2_a44", 494_000), Station("leiden_3_five_lanes", 689_000)))

    private fun drawnByRust(leiden: Boolean, moments: List<Station>) {
        shell("mkdir -p /data/local/tmp/screens"); shell("settings put secure immersive_mode_confirmations confirmed")
        val p = Prefs(ctx)
        val before = p.realRoad; val scene = p.rustScene
        try {
            p.autoOpenDriveMode = false; p.realRoad = true; p.rustScene = true
            fetchAll(StringBuilder())
            ctx.startActivity(Intent(ctx, DriveModeActivity::class.java).putExtra(DriveModeActivity.EXTRA_DEMO, true)
                .putExtra(DriveModeActivity.EXTRA_DEMO_LEIDEN, leiden).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            var tries = 0
            while (driveMode() == null && tries++ < 50) SystemClock.sleep(200)
            val dm = driveMode()
            assertNotNull("Drive Mode opened", dm)
            for (st in moments) {
                if (st.atMs > 8_000L) DemoDrive.jumpTo(st.atMs - 8_000L)
                SystemClock.sleep(8_000)
                snap("rust_${st.name}")
                val fps = dm!!.rustFpsForTest()?.fps(SystemClock.uptimeMillis())
                println("----- rust scene at ${st.name}: $fps fps")
                assertTrue("Rust draws at ${st.name} ($fps fps)", (fps ?: 0f) > 0f)
            }
            instr.runOnMainSync { dm!!.finish() }
            // The road came from Rust all the way, the same as Kotlin's, on this Android with the maps of the whole country.
            var roads = ""; tries = 0
            while (roads.isEmpty() && tries++ < 50) { SystemClock.sleep(200)
                roads = DriveLog.readAll().substringAfterLast("DEMO: a drive through").lines().firstOrNull { "ENGINE: roads" in it }.orEmpty() }
            assertTrue(roads, Regex("roads by Rust, [1-9]\\d* fixes, 0 differ from Kotlin's;").containsMatchIn(roads))
        } finally { p.realRoad = before; p.rustScene = scene }
    }

    /** How far (m) the drawn road's middle line passes from the car: near 0 when the road is under it. */
    private fun middleFromCar(c: FloatArray): Float {
        var best = Float.MAX_VALUE
        var i = 0
        while (i + 1 < c.size) { best = minOf(best, kotlin.math.hypot(c[i], c[i + 1])); i += 2 }
        return if (best == Float.MAX_VALUE) -1f else best
    }
}
