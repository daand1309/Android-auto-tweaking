package com.daand.drivemusic.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
class CarMotionTest {
    private val dtNs = 20_000_000L
    private fun ns(i: Int) = 1_000_000_000L + i * dtNs
    private fun ms(i: Int) = ns(i) / 1_000_000L

    /** Gravity as TYPE_GRAVITY reports it: points UP in the device frame. Gyro = yaw * up (+ bias). */
    private fun feedYaw(
        f: YawFilter, up: FloatArray, yaw: Float, steps: Int, start: Int = 0,
        bias: FloatArray = floatArrayOf(0f, 0f, 0f),
    ) {
        val n = sqrt(up[0] * up[0] + up[1] * up[1] + up[2] * up[2])
        val g = floatArrayOf(up[0] / n * 9.81f, up[1] / n * 9.81f, up[2] / n * 9.81f)
        for (i in start until start + steps) {
            f.update(
                ns(i),
                yaw * up[0] / n + bias[0], yaw * up[1] / n + bias[1], yaw * up[2] / n + bias[2],
                g[0], g[1], g[2],
            )
        }
    }

    private val orientations = mapOf(
        "flat" to floatArrayOf(0f, 0f, 1f),
        "upright portrait" to floatArrayOf(0f, 1f, 0f),
        "landscape" to floatArrayOf(1f, 0f, 0f),
        "tilted 30" to floatArrayOf(0f, 0.5f, 0.866f),
        "upside down" to floatArrayOf(0f, 0f, -1f),
    )

    @Test fun leftTurnIsPositiveInEveryOrientation() {
        for ((name, up) in orientations) {
            val f = YawFilter()
            feedYaw(f, up, 0.3f, 300)
            assertEquals(name, 0.3f, f.yawRate, 0.01f)
            val r = YawFilter()
            feedYaw(r, up, -0.3f, 300)
            assertEquals(name, -0.3f, r.yawRate, 0.01f)
        }
    }

    @Test fun flatPhoneCounterClockwiseGyroIsLeft() {
        // Phone flat, face up: gravity reads +z, gyro +z = counter-clockwise from above = left.
        val f = YawFilter()
        for (i in 0 until 200) f.update(ns(i), 0f, 0f, 0.2f, 0f, 0f, 9.81f)
        assertTrue(f.yawRate > 0.19f)
    }

    @Test fun otherAxesDoNotLeakIn() {
        val f = YawFilter()
        for (i in 0 until 300) f.update(ns(i), 0.5f, -0.4f, 0f, 0f, 0f, 9.81f) // pitch/roll only
        assertEquals(0f, f.yawRate, 0.001f)
    }

    @Test fun biasRemovedAtStandstill() {
        val core = MotionCore()
        val bias = floatArrayOf(0.01f, -0.02f, 0.015f)
        val up = floatArrayOf(0f, 0f, 1f)
        for (i in 0 until 500) {
            core.setSpeedKmh(0, ms(i))
            core.onSensors(ns(i), bias[0], bias[1], bias[2], 0f, 0f, 9.81f)
        }
        assertEquals(0f, core.yaw.yawRate, 0.0005f)
        // Now driving a left turn: bias must stay subtracted.
        for (i in 500 until 800) {
            core.setSpeedKmh(36, ms(i))
            core.onSensors(ns(i), bias[0] + 0f, bias[1], bias[2] + 0.2f, 0f, 0f, 9.81f)
        }
        assertEquals(0.2f, core.yaw.yawRate, 0.005f)
        assertNotNull(up)
    }

    @Test fun biasNotLearnedWhileTurning() {
        val core = MotionCore()
        for (i in 0 until 300) {
            core.setSpeedKmh(0, ms(i))
            core.onSensors(ns(i), 0f, 0f, 0.3f, 0f, 0f, 9.81f) // standing but rotating (not quiet)
        }
        assertEquals(0.3f, core.yaw.yawRate, 0.02f)
    }

    @Test fun biasNotLearnedWithoutKnownStandstill() {
        val core = MotionCore()
        for (i in 0 until 300) core.onSensors(ns(i), 0f, 0f, 0.01f, 0f, 0f, 9.81f)
        assertEquals(0.01f, core.yaw.yawRate, 0.002f)
    }

    @Test fun curvatureNullBelowThreshold() {
        val core = MotionCore()
        for (i in 0 until 300) {
            core.setSpeedKmh(7, ms(i)) // 1.94 m/s
            core.onSensors(ns(i), 0f, 0f, 0.2f, 0f, 0f, 9.81f)
        }
        assertNull(core.curvature())
    }

    @Test fun curvatureIsYawOverSpeed() {
        val core = MotionCore()
        for (i in 0 until 300) {
            core.setSpeedKmh(36, ms(i)) // 10 m/s
            core.onSensors(ns(i), 0f, 0f, 0.2f, 0f, 0f, 9.81f)
        }
        assertEquals(0.02f, core.curvature()!!, 0.001f)
    }

    @Test fun curvatureClamped() {
        val core = MotionCore()
        for (i in 0 until 300) {
            core.setSpeedKmh(12, ms(i)) // 3.33 m/s
            core.onSensors(ns(i), 0f, 0f, 2f, 0f, 0f, 9.81f)
        }
        assertEquals(0.125f, core.curvature()!!, 1e-6f)
    }

    @Test fun staleSpeedGivesNoCurvature() {
        val core = MotionCore()
        core.setSpeedKmh(36, 1000)
        for (i in 0 until 300) core.onSensors(ns(i), 0f, 0f, 0.2f, 0f, 0f, 9.81f) // 6 s later than the speed
        assertNull(core.curvature())
    }

    @Test fun headingConvergesToGps() {
        val core = MotionCore()
        core.onGps(350f, 10f, 5f, 1000)
        for (i in 1..30) core.onGps(10f, 10f, 5f, 1000L + i * 1000L)
        val want = Math.toRadians(10.0)
        assertEquals(want, core.heading().toDouble(), 0.01) // converged the short way across north
    }

    @Test fun gpsBelowSpeedIgnoredForHeading() {
        val core = MotionCore()
        core.onGps(90f, 10f, null, 1000)
        core.onGps(180f, 2f, null, 2000)
        assertEquals(PI / 2, core.heading().toDouble(), 1e-3)
    }

    @Test fun gyroIntegratesHeadingLeftTurnDecreasesCompass() {
        val core = MotionCore()
        core.onGps(90f, 10f, null, 1000) // east
        val t0 = 1
        for (i in 0 until 100) { // 2 s at 0.2 rad/s left
            core.setSpeedKmh(36, ms(i + t0))
            core.onSensors(ns(i + t0), 0f, 0f, 0.2f, 0f, 0f, 9.81f)
        }
        // 0.4 rad less, minus the first sample (dt 0)
        assertEquals(PI / 2 - 0.2 * 0.02 * 99, core.heading().toDouble(), 0.005)
    }

    @Test fun trailOfConstantLeftTurnIsCircleArc() {
        val core = MotionCore()
        val radius = 50.0 // 10 m/s at 0.2 rad/s
        for (i in 0 until 1000) { // 20 s -> 200 m driven, 150 m kept
            core.setSpeedKmh(36, ms(i))
            core.onSensors(ns(i), 0f, 0f, 0.2f, 0f, 0f, 9.81f)
        }
        val t = core.trailInCarFrame()
        assertTrue("trail has ${t.size} points", t.size in 120..160)
        assertEquals(0f, t.last().x, 1e-6f)
        assertEquals(0f, t.last().y, 1e-6f)
        // Centre of the circle is 50 m to the car's left.
        for (p in t) assertEquals(radius, hypot(p.x - radius, p.y.toDouble()), 0.6)
        // Behind the car: y positive; and on the left side of the car's line.
        assertTrue(t[t.size - 2].y > 0f)
        assertTrue(t.first().x > 0f)
        // Spans about 150 m of arc.
        var len = 0.0
        for (i in 1 until t.size) len += hypot(t[i].x - t[i - 1].x, t[i].y - t[i - 1].y)
        assertEquals(150.0, len, 3.0)
    }

    @Test fun trailOfStraightDriveIsStraightBehind() {
        val core = MotionCore()
        core.onGps(0f, 10f, null, 1000)
        for (i in 0 until 500) {
            core.setSpeedKmh(36, ms(i + 1))
            core.onSensors(ns(i + 1), 0f, 0f, 0f, 0f, 0f, 9.81f)
        }
        val t = core.trailInCarFrame()
        for (p in t) assertEquals(0f, p.x, 0.01f)
        assertTrue(t.first().y > 90f)
        assertTrue(abs(t.first().y) <= 151f)
    }

    @Test fun trailRightTurnLeansRight() {
        val core = MotionCore()
        for (i in 0 until 400) {
            core.setSpeedKmh(36, ms(i))
            core.onSensors(ns(i), 0f, 0f, -0.2f, 0f, 0f, 9.81f)
        }
        assertTrue(core.trailInCarFrame().first().x < 0f)
    }
}
