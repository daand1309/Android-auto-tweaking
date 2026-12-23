package com.daand.drivemusic

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import com.daand.drivemusic.drive.DemoDrive
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Not a test: draws the app's real screens to pictures on this computer, without an emulator. Skipped unless asked for:
 * `./gradlew testDebugUnitTest --tests '*LookPreview*' -Ppreview=<folder for the pictures> -Pmaps=<folder with the *-nl.bin packs>
 * -Pshots="day 12 port 0,night 70 land 1"` (name, seconds into the demo, way up, tab). With -Pmoment also saved for Rust to draw.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LookPreview {
    private val out = System.getProperty("preview")

    /** The owner's phone, or ("small...") the CI emulator's little screen. */
    private fun size(name: String, way: String) = when {
        name.startsWith("small") -> if (way == "land") "w640dp-h320dp-land-xhdpi" else "w320dp-h640dp-port-xhdpi"
        name.startsWith("tall") -> "w411dp-h1900dp-port-420dpi"
        way == "land" -> "w891dp-h411dp-land-420dpi"
        else -> "w411dp-h891dp-port-420dpi"
    }

    /** What a picture's name starts with: "big" text, "nl" = Dutch, "black" theme. */
    private fun dress(name: String, p: Prefs) {
        RuntimeEnvironment.setFontScale(if (name.startsWith("big")) 1.5f else 1f)
        p.greetingDutch = name.startsWith("nl")
        p.theme = if (name.startsWith("black")) "midnight" else Style.THEME_RED
        Style.apply(p.theme)
    }

    @Test fun driveMode() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        File(System.getProperty("maps")!!).listFiles()!!.filter { it.name.endsWith("-nl.bin") }.forEach {
            val to = File(ctx.filesDir, it.name).toPath()
            if (!java.nio.file.Files.exists(to)) java.nio.file.Files.createSymbolicLink(to, it.toPath())
        }
        // The road asks for a frame after every frame: they come from [run] below, or the first idle would never end.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        val p = Prefs(ctx)
        p.realRoad = true; p.animations = true
        for (shot in System.getProperty("shots")!!.split(",")) {
            val (name, s, way, tab) = shot.trim().split(" ")
            p.realRoad = !name.startsWith("nomap")
            RuntimeEnvironment.setQualifiers(size(name, way))
            dress(name, p)
            // "off": really parked, no demo, the car switched off.
            p.obdEnabled = true
            // "route": the drive in -Proute (made by tools/demo/plan_route.py).
            DemoDrive.useRoute(if (name.startsWith("route")) com.daand.drivemusic.drive.DemoRoute.parse(File(System.getProperty("route")!!).readText()) else null)
            val c = Robolectric.buildActivity(DriveModeActivity::class.java, Intent(ctx, DriveModeActivity::class.java).putExtra(DriveModeActivity.EXTRA_DEMO, !name.startsWith("off"))
                .putExtra(DriveModeActivity.EXTRA_DEMO_LEIDEN, name.startsWith("leiden"))).setup()
            val a = c.get()
            val root = a.window.decorView
            while (root.width == 0) ShadowLooper.idleMainLooper(33, TimeUnit.MILLISECONDS)
            val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            fun run(frames: Int) = repeat(frames) {
                ShadowLooper.idleMainLooper(33, TimeUnit.MILLISECONDS); Thread.sleep(8)
                root.draw(Canvas(b))
            }
            run(20)
            if (!name.startsWith("off")) DemoDrive.jumpTo((s.toFloat() * 1000).toLong() - 5_000)
            a.pagerForTest().goTo(tab.take(1).toInt(), animate = false)
            run(if (tab.length > 1) 40 else 150)
            // "1more9": the panel, 9 frames after it was opened; "0go4": the Go tab, 4 frames after its tab was tapped.
            Regex("(more|go|radio)(\\d+)").find(tab)?.let { m ->
                if (m.groupValues[1] == "more") a.showMoreForTest() else a.tabForTest(if (m.groupValues[1] == "go") DriveModeActivity.TAB_GO else DriveModeActivity.TAB_RADIO).performClick()
                run(m.groupValues[2].toInt())
            }
            // "rain": the wipers have been going for a while.
            if (name.startsWith("rain")) { org.robolectric.util.ReflectionHelpers.getField<com.daand.drivemusic.drive.tabs.CarTab>(a, "carTab").car3d!!.wet = 1f; root.draw(Canvas(b)) }
            File(out!!, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            println("PREVIEW $name ${b.width}x${b.height} road from the map: ${a.lastRoad?.fromMap}")
            if (System.getProperty("moment") != null) moment(org.robolectric.util.ReflectionHelpers.getField(a, "carTab"), name)
            c.pause().stop().destroy()
        }
    }

    /** The same moment for Rust to draw (rust/render/examples/shot.rs reads it in this order), with the car's picture in it. */
    private fun moment(tab: com.daand.drivemusic.drive.tabs.CarTab, name: String) {
        val car = tab.car3d!!; val p = tab.placedNow()!!; val l = com.daand.drivemusic.drive.Outside.light()
        val data = com.daand.drivemusic.drive.ScenePicture.of(p.picture, p.jam)
        val boards = com.daand.drivemusic.drive.scene.SceneBoards(car.resources.displayMetrics.density)
        val boardData = boards.of(p.picture)
        val spots = car.sceneSpots(); val marks = com.daand.drivemusic.drive.CarMarks(car)
        val b = java.nio.ByteBuffer.allocate(4 * (data.size + boardData.size + spots.size + marks.data.size + 200 + boards.changes.sumOf { 3 + it.bitmap!!.width * it.bitmap.height })).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fun f(vararg x: Float) = x.forEach { b.putFloat(it) }
        val ink = com.daand.drivemusic.drive.Ink.colours(l)
        b.putInt(ink.size); ink.forEach { b.putInt(it) }; f(*com.daand.drivemusic.drive.Ink.REACH); b.putInt(Style.BG)
        f(Math.toRadians(l.azimuth.toDouble()).toFloat(), Math.toRadians(l.elevation.toDouble()).toFloat()); f(*car.camera!!.of(0)!!)
        val r = android.graphics.RectF().also(car::scenePlace)
        f(car.width.toFloat(), car.height.toFloat(), car.position, r.left, r.top, r.width(), r.height(), car.worldShown)
        f(*spots); f(*car.lamps.numbers(map = true))
        b.putInt(marks.colours.size); marks.colours.forEach { b.putInt(it) }; b.putInt(marks.data.size); f(*marks.data)
        b.putInt(boards.changes.size)
        for (c in boards.changes) {
            val m = c.bitmap!!; val px = IntArray(m.width * m.height).also { m.getPixels(it, 0, m.width, 0, 0, m.width, m.height) }
            b.putInt(c.key); b.putInt(m.width); b.putInt(m.height); px.forEach { b.putInt(it) }
        }
        f(p.pose.ox, p.pose.oy, p.pose.turn, Math.toRadians(p.picture.headingDeg).toFloat())
        b.putInt(Math.round(p.picture.originLat * 1e7).toInt()); b.putInt(Math.round(p.picture.originLon * 1e7).toInt()); f(p.picture.carOffsetM); f(*data); f(*boardData)
        File(out!!, "$name.moment").writeBytes(b.array().copyOf(b.position()))
        File(out, "$name.car.png").outputStream().use { car.decode(Car3D.frameAt(car.position, Car3D.FRAMES))!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** One of everything on "Possible issues". */
    private fun faults(ctx: android.content.Context, p: Prefs, open: Boolean) {
        val now = System.currentTimeMillis()
        fun seen(vararg c: String) = com.daand.drivemusic.obd.CodeTracker().apply { repeat(4) { update(now - (4 - it) * 600_000L, c.toList()) } }.save()
        p.storedCodeLog = seen("P0171"); p.pendingCodeLog = seen("P0302")
        p.freezeFrame = com.daand.drivemusic.obd.FreezeFrame("P0171", mapOf(0x0D to 52.0, 0x0C to 2150.0, 0x05 to 88.0, 0x06 to 5.5, 0x07 to 12.5, 0x03 to 2.0)).encode()
        p.catalystLog = (0..14).joinToString(";") { "${now - (14 - it) * 2 * 86_400_000L}:${0.6 + it * 0.02}" }
        if (!open) p.batteryLog = (0 until 20).map { now - (20 - it) * 86_400_000L to 12.6 - it * 0.07 }
    }

    /** Diagnostics and the log: shots "name hour port|land start|quick|full|teach|result|sheet|log". */
    @Test fun checks() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        val p = Prefs(ctx); p.animations = true; Motion.enabled = true; DriveLog.init(ctx)
        repeat(120) { DriveLog.log(listOf("MUSIC: playing - a song", "START: success - YouTube Music is playing", "OBD: no answer", "PERF: Drive Mode 2525 frames in the last minute at 60 Hz")[it % 4]) }
        fun check(v: com.daand.drivemusic.obd.Diagnostics.Verdict, t: String, d: String) = com.daand.drivemusic.obd.Diagnostics.Check(t, t, v, d)
        val result = com.daand.drivemusic.obd.Diagnostics.Result(System.currentTimeMillis(), true, com.daand.drivemusic.obd.Diagnostics.Verdict.values().map { check(it, "Charging", "14.1 V with the engine running") })
        p.diagResults = com.daand.drivemusic.obd.Diagnostics.encode(listOf(result))
        for (shot in System.getProperty("shots")!!.split(",")) {
            val (name, _, way, what) = shot.trim().split(" ")
            RuntimeEnvironment.setQualifiers(size(name, way)); dress(name, p)
            val c = (if (what == "log") Robolectric.buildActivity(LogActivity::class.java) else Robolectric.buildActivity(DiagnosticsActivity::class.java)).setup(); val a = c.get() as android.app.Activity
            fun call(m: String, vararg x: Any?) = a.javaClass.declaredMethods.first { it.name == m && it.parameterCount == x.size }.apply { isAccessible = true }.invoke(a, *x)
            fun run(n: Int) = repeat(n) { ShadowLooper.idleMainLooper(33, TimeUnit.MILLISECONDS) }
            run(40); Thread.sleep(300)
            when (what) {
                "result" -> call("showResult", result)
                "teach" -> call("teachScreen", "Step 2 of 14 · Driver's door", "Open the driver's door.", { }, arrayOf(("Skip this one" to { })))
                "full" -> { org.robolectric.util.ReflectionHelpers.setField(a, "running", true); call("runStep", com.daand.drivemusic.obd.Diagnostics.FullTest(), 1, { }) }
                "sheet" -> call("pickTeachSteps")
            }
            run(60)
            val root = a.window.decorView
            val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
            org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(Canvas(b))
            File(out!!, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            c.pause().stop().destroy()
        }
    }

    /** The phone app's own pages: shots "name hour port|land PAGE", with a made-up month of drives. Run with `--tests '*LookPreview.pages'`. */
    @Test fun pages() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        System.getProperty("maps")?.let { File(it) }?.listFiles()?.filter { it.name.endsWith("-nl.bin") && "trees" !in it.name }?.forEach {
            val to = File(ctx.filesDir, it.name).toPath()
            if (!java.nio.file.Files.exists(to)) java.nio.file.Files.createSymbolicLink(to, it.toPath())
        }
        val p = Prefs(ctx)
        p.animations = true; p.showTurntable = true; p.carName = "ASX"; p.obdEnabled = true; p.lastFuelPct = 41
        for (shot in System.getProperty("shots")!!.split(",")) {
            val (name, hour, way, page) = shot.trim().split(" ")
            RuntimeEnvironment.setQualifiers(size(name, way))
            dress(name, p)
            p.showTurntable = !name.startsWith("flat")   // no 3D car
            // "photo": your own car picture (-Pphoto=<any picture>) instead of the 3D car.
            IntroImage.clear(ctx, IntroImage.HERO); p.preferOwnPhoto = name.startsWith("photo")
            System.getProperty("photo")?.takeIf { name.startsWith("photo") }?.let { File(it).copyTo(IntroImage.file(ctx, IntroImage.HERO), overwrite = true) }
            val noon = java.time.LocalDate.of(2026, 12, 22).atTime(hour.toInt(), 30).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            com.daand.drivemusic.drive.Outside.preview = noon
            p.lastWeatherSummary = "6°, light rain later"; p.lastWeatherAt = System.currentTimeMillis()
            com.daand.drivemusic.obd.TripHistory.clear(ctx)
            for (i in 20 downTo 0) com.daand.drivemusic.obd.TripHistory.add(ctx, com.daand.drivemusic.obd.TripRecord(System.currentTimeMillis() - i * 86_400_000L, 35, 31.6 - i % 3, 2.4, 98 - i % 5, 95, price = 2.1,
                speeds = (0..300).map { t -> val a = Math.abs(Math.sin(t / 9.0)); if (t in 130..190) (90 + 27 * a).toInt() else (50 * Math.sqrt(a)).toInt() }))
            if (page == "ISSUES") faults(ctx, p, open = name.contains("open"))
            val c = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java)).setup()
            val root = c.get().window.decorView
            while (root.width == 0) ShadowLooper.idleMainLooper(33, TimeUnit.MILLISECONDS)
            val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            /** The page and, over it, the sheet that's open. */
            fun paint() {
                root.draw(Canvas(b))
                org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(Canvas(b))
            }
            fun run(frames: Int) = repeat(frames) { ShadowLooper.idleMainLooper(33, TimeUnit.MILLISECONDS); if (page == "HOME") Thread.sleep(8); paint() }
            fun tap(v: android.view.View, s: String): Boolean = if (v.isShown && (v is android.widget.TextView && v.text.contains(s) || v.contentDescription?.contains(s) == true)) {
                var t: android.view.View? = v; while (t != null && !t.hasOnClickListeners()) t = t.parent as? android.view.View
                t?.performClick() ?: false
            } else (v as? android.view.ViewGroup)?.let { g -> (g.childCount - 1 downTo 0).any { tap(g.getChildAt(it), s) } } ?: false
            // "PAGE/tap:Some_words/y600/f8": what to do there, and how many frames of 33 ms after it.
            val steps = page.split("/")
            run(30); c.get().openPageForTest(steps[0]); run(3)
            var settle = true
            for (step in steps.drop(1)) when {
                step.startsWith("tap:") -> { check(tap(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView ?: root, step.drop(4).replace('_', ' '))) { step } }
                step.startsWith("y") -> { c.get().view.scroll.scrollTo(0, step.drop(1).toInt()); run(2) }
                step == "back" -> @Suppress("DEPRECATION") c.get().onBackPressed()
                step.startsWith("f") -> { run(step.drop(1).toInt()); settle = false }
                step == "wait" -> run(60)
                step.startsWith("type:") -> { fun field(v: android.view.View): android.widget.EditText? = v as? android.widget.EditText ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { field(g.getChildAt(it)) } }
                    field(root)!!.setText(step.drop(5)); run(20) }
                step == "voices" -> {
                    for (v in listOf("en-gb-x-rjs-network", "en-gb-x-gba-local", "en-gb-x-gbd-local", "en-us-x-iol-local", "en-au-x-aub-local"))
                        org.robolectric.shadows.ShadowTextToSpeech.addVoice(android.speech.tts.Voice(v, java.util.Locale.forLanguageTag(v.take(5)), 400, 200, v.endsWith("network"), emptySet()))
                    org.robolectric.Shadows.shadowOf(org.robolectric.shadows.ShadowTextToSpeech.getLastTextToSpeechInstance()).onInitListener.onInit(0); run(30)
                }
            }
            if (settle) run(60)
            if (page == "ISSUES" && name.contains("open")) {
                tap(root, "P0171:"); run(20)
                if (name.contains("web")) { tap(root, "Search the web"); repeat(20) { Thread.sleep(500); run(2) } }
            }
            File(out!!, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            println("PREVIEW $name ${b.width}x${b.height}")
            c.pause().stop().destroy()
        }
    }
}
