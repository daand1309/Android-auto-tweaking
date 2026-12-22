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
 * -Pshots="day 12 port 0,night 70 land 1"` (name, seconds into the demo, way up, tab).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LookPreview {
    private val out = System.getProperty("preview")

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
            RuntimeEnvironment.setQualifiers(if (way == "land") "w891dp-h411dp-land-420dpi" else "w411dp-h891dp-port-420dpi")
            val c = Robolectric.buildActivity(DriveModeActivity::class.java, Intent(ctx, DriveModeActivity::class.java).putExtra(DriveModeActivity.EXTRA_DEMO, true)).setup()
            val a = c.get()
            val root = a.window.decorView
            while (root.width == 0) ShadowLooper.idleMainLooper(33, TimeUnit.MILLISECONDS)
            val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            fun run(frames: Int) = repeat(frames) {
                ShadowLooper.idleMainLooper(33, TimeUnit.MILLISECONDS); Thread.sleep(8)
                root.draw(Canvas(b))
            }
            run(20)
            DemoDrive.jumpTo((s.toFloat() * 1000).toLong() - 5_000)
            a.pagerForTest().goTo(tab.toInt(), animate = false)
            run(150)
            File(out!!, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            println("PREVIEW $name ${b.width}x${b.height} road from the map: ${a.lastRoad?.fromMap}")
            c.pause().stop().destroy()
        }
    }
}
