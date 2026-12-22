package com.daand.drivemusic

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Canvas
import com.daand.drivemusic.obd.CarSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * The owner's phone has "Remove animations" on (demo logs of 19 and 22 Dec 2026: 59 fps with a finger on the car, 11-13 let
 * go): the road under the car is information, not decoration, so it moves on every frame all the same.
 */
@RunWith(RobolectricTestRunner::class)
class RoadFlowsTest {
    private fun animatorScale(s: Float) =
        ReflectionHelpers.callStaticMethod<Unit>(ValueAnimator::class.java, "setDurationScale", ClassParameter.from(Float::class.javaPrimitiveType, s))

    @Before fun removeAnimations() { animatorScale(0f); Motion.enabled = true }
    @After fun back() { animatorScale(1f); Motion.enabled = true }

    private fun drivingAt50() = shown(CarSnapshot(at = System.currentTimeMillis(), rpm = 2000, speedKmh = 50, coolantC = 85))

    private fun shown(s: CarSnapshot): DriveCar3DView {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val v = DriveCar3DView(a).apply { showRoad = true }
        a.setContentView(v)
        ShadowLooper.idleMainLooper()
        v.update(s, null, false, false)
        return v
    }

    private fun DriveCar3DView.frames(n: Int) = repeat(n) { ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS); draw(Canvas()) }

    @Test fun theRoadMovesBetweenReadingsWithThePhonesAnimationsOff() {
        assertEquals("the phone's setting is on in this test", false, ValueAnimator.areAnimatorsEnabled())
        val v = drivingAt50()
        v.frames(60)
        val before = v.travelled
        v.frames(10)
        assertTrue("moved ${v.travelled - before}", v.travelled > before)
    }

    /** The fault itself: nobody asked for the next frame, so the road waited for the next reading (4 a second in the demo). */
    @Test fun everyFrameAsksForTheNextOne() {
        val v = drivingAt50()
        v.frames(60)   // the fades are over
        shadowOf(v).clearWasInvalidated()
        v.frames(1)
        ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(shadowOf(v).wasInvalidated())
    }

    /** Draws only when the view asks for it, as a phone does. */
    private fun DriveCar3DView.onlyWhenAsked(n: Int) = repeat(n) {
        ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (shadowOf(this).wasInvalidated()) { shadowOf(this).clearWasInvalidated(); draw(Canvas()) }
    }

    @Test fun standingStillTheRoadStillFadesInAllTheWay() {
        val v = shown(CarSnapshot(at = System.currentTimeMillis(), rpm = 800, speedKmh = 0, coolantC = 85))
        v.onlyWhenAsked(200)
        assertEquals(1f, v.roadShown, 0f)
        ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("and then it rests", false, shadowOf(v).wasInvalidated())
    }

    @Test fun onTheHomeScreenTheRoadIsThereFromTheFirstFrame() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val v = DriveCar3DView(a).apply { atHome = true }
        a.setContentView(v)
        v.onlyWhenAsked(3)
        assertEquals(1f, v.roadShown, 0f)
    }

    @Test fun theAppsOwnSwitchStillStopsIt() {
        Motion.enabled = false
        val v = drivingAt50()
        v.frames(20)
        assertEquals(0f, v.travelled, 0f)
    }

    @Test fun theCameraSwingsBehindTheCarInsteadOfJumping() {
        val v = drivingAt50()
        // The app's animations run on real time (System.nanoTime), so a real moment of it, not the test's clock.
        val main = shadowOf(android.os.Looper.getMainLooper())
        val until = System.nanoTime() + DriveCar.SWING_MS * 1_000_000 / 2
        while (System.nanoTime() < until) main.runOneTask()
        val part = Car3D.frameAt(v.position, Car3D.FRAMES)
        assertTrue("on its way: $part", part != DriveCar.PARKED_FRAME && part != DriveCar.CHASE_FRAME)
        ShadowLooper.idleMainLooper()
        assertEquals(DriveCar.CHASE_FRAME, Car3D.frameAt(v.position, Car3D.FRAMES))
    }
}
