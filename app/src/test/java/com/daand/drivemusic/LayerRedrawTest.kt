package com.daand.drivemusic

import android.app.Activity
import android.graphics.Canvas
import android.view.View
import com.daand.drivemusic.obd.CarSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/** What lies over the Rust scene is drawn only when somebody asks for it: a change nobody asks for stays unseen (found 23 Dec 2026). */
@RunWith(RobolectricTestRunner::class)
class LayerRedrawTest {
    @Before fun on() { Motion.enabled = true }

    private fun <T : View> T.onScreen(): T { Robolectric.buildActivity(Activity::class.java).setup().get().setContentView(this); ShadowLooper.idleMainLooper(); return this }
    /** One frame of a phone: 16 ms on, drawn only if asked. Was it? */
    private fun View.frame(): Boolean {
        ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS)
        val asked = shadowOf(this).wasInvalidated()
        if (asked) { shadowOf(this).clearWasInvalidated(); draw(Canvas()) }
        return asked
    }

    private fun overRust() = DriveCar3DView(Robolectric.buildActivity(Activity::class.java).setup().get()).apply { showRoad = true }.onScreen().apply {
        update(CarSnapshot(at = System.currentTimeMillis(), rpm = 2000, speedKmh = 50, coolantC = 85), null, false, false)
        rustScene = true
    }

    /** Long enough for everything to have come to rest, also the car's pictures: each asks for a redraw when the loader has it ready, however late that is. */
    private fun DriveCar3DView.settle(picture: Any) {
        repeat(200) { sceneStep(picture); frame() }
        Car3DView.LOADER.submit {}.get(); frame()
    }

    /** The speed limit, the street and the jam come with the map's picture; the body computer may be silent. */
    @Test fun aNewMapPictureIsShownWithoutAWordFromTheCar() {
        val v = overRust(); val first = Any()
        v.settle(first)
        v.sceneStep(first)
        assertEquals("nothing new, so it rests", false, v.frame())
        v.sceneStep(Any())
        assertTrue("a new picture", v.frame())
        repeat(20) { v.sceneStep(null); v.frame() }
        v.sceneStep(null)
        assertEquals("and rests again without a map", false, v.frame())
    }

    /** (On its side the car stays where it is, so nothing else asks for the redraw.) */
    @org.robolectric.annotation.Config(qualifiers = "w800dp-h360dp-land")
    @Test fun theDarkBehindTheMusicComesWithTheTab() {
        val v = overRust(); val map = Any()
        v.settle(map)
        v.behindMusic = 1f
        assertTrue(v.frame())
    }

    @Test fun theSongsLineKeepsToTenTimesASecond() {
        val v = SongProgressView(Robolectric.buildActivity(Activity::class.java).setup().get()).onScreen()
        val song = SongProgress(0L, android.os.SystemClock.elapsedRealtime(), 1f, 200_000L, true)
        // Drive Mode says once a second which song it is.
        repeat(20) { v.song = song; repeat(60) { v.frame() } }
        val drawn = (0 until 60).count { v.frame() }
        assertTrue("drawn $drawn times in a second", drawn in 5..12)
    }
}
