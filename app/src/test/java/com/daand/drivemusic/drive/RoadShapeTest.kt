package com.daand.drivemusic.drive

import android.graphics.PointF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
class RoadShapeTest {
    private fun x(c: FloatArray, i: Int) = c[i * 2]
    private fun y(c: FloatArray, i: Int) = c[i * 2 + 1]
    private val n = RoadShape.POINTS
    private val car = RoadShape.CAR_INDEX

    @Test fun layout() {
        val c = RoadShape.build(null)
        assertEquals(n * 2, c.size)
        assertEquals(40f, y(c, 0), 1e-3f)
        assertEquals(-120f, y(c, n - 1), 1e-3f)
        assertEquals(0f, x(c, car), 0f)
        assertEquals(0f, y(c, car), 0f)
    }

    @Test fun straightWhenCurvatureZero() {
        for (k in listOf(0f, null)) {
            val c = RoadShape.build(k)
            for (i in 0 until n) {
                assertEquals(0f, x(c, i), 1e-4f)
                assertEquals(-(i - car) * 2f, y(c, i), 1e-3f)
            }
        }
    }

    @Test fun leftCurvatureBendsLeftAhead() {
        val c = RoadShape.build(0.02f)
        for (i in car + 1 until n) assertTrue(x(c, i) >= x(c, i - 1) - 1e-4f)
        assertTrue(x(c, car + 10) > 0.5f)
        assertTrue(x(c, n - 1) > 10f)
        val r = RoadShape.build(-0.02f)
        assertEquals(-x(c, n - 1), x(r, n - 1), 1e-3f)
    }

    @Test fun startsAsCircleAndStraightensOut() {
        val k = 0.02f
        val c = RoadShape.build(k)
        // 10 m ahead: still close to a circle of radius 50 (decay is gentle there).
        val i = car + 5
        val s = 10.0
        val circX = (1 - cos(k * s)) / k
        assertEquals(circX, x(c, i).toDouble(), 0.1)
        // Beyond 80 m the road is straight (constant angle, constant step).
        val dx1 = x(c, n - 1) - x(c, n - 2)
        val dx2 = x(c, n - 2) - x(c, n - 3)
        assertEquals(dx1, dx2, 0.02f)
    }

    @Test fun curvatureClampedToMinimumRadius() {
        val a = RoadShape.build(1f)
        val b = RoadShape.build(0.125f)
        for (i in a.indices) assertEquals(b[i], a[i], 1e-5f)
    }

    @Test fun noKinks() {
        for (k in listOf(0.125f, 0.03f, -0.07f)) {
            val c = RoadShape.build(k)
            var prev = Double.NaN
            for (i in 1 until n) {
                val ang = Math.atan2((x(c, i) - x(c, i - 1)).toDouble(), -(y(c, i) - y(c, i - 1)).toDouble())
                if (!prev.isNaN()) {
                    val dA = MotionCore.wrapPi(ang - prev)
                    assertTrue("turn $dA at $i", abs(dA) < 0.35)
                }
                prev = ang
            }
        }
    }

    @Test fun behindFollowsTrailArc() {
        // Trail of a car that drove a left circle of radius 50: points behind and to the left.
        val r = 50.0
        val trail = ArrayList<PointF>()
        var a = 0.8 // radians of arc behind
        while (a >= 0.0) {
            trail.add(PointF((r * (1 - cos(a))).toFloat(), (r * sin(a)).toFloat()))
            a -= 0.01
        }
        trail.add(PointF(0f, 0f))
        val c = RoadShape.build(0.02f, trail)
        for (i in 0 until car) {
            assertEquals(r, hypot(x(c, i) - r, y(c, i).toDouble()), 0.3)
            assertTrue(x(c, i) > 0f)
        }
        // Continuous through the car.
        assertTrue(hypot(x(c, car) - x(c, car - 1), y(c, car) - y(c, car - 1)) in 1.8f..2.2f)
        assertTrue(hypot(x(c, car + 1) - x(c, car), y(c, car + 1) - y(c, car)) in 1.8f..2.2f)
    }

    @Test fun shortTrailExtendsStraight() {
        val trail = listOf(PointF(0f, 6f), PointF(0f, 3f), PointF(0f, 0f))
        val c = RoadShape.build(0f, trail)
        assertEquals(40f, y(c, 0), 1e-3f)
        assertEquals(0f, x(c, 0), 1e-4f)
    }

    private fun mapLine(slope: Float): List<PointF> =
        (0..150).map { PointF(slope * it, -it.toFloat()) }

    @Test fun mapBlendContinuousAndTakesOver() {
        val c = RoadShape.build(0f, null, mapLine(0.05f))
        // At the car the road runs through the car; the map takes over within ~10 m (it used to wait until 25-45 m,
        // so up close the road ignored roundabouts and junctions the map knew about).
        assertEquals(0f, x(c, car), 0.05f)
        for (i in car + 6 until n) assertEquals(0.05f * (i - car) * 2f, x(c, i), 0.08f)
        // No jump anywhere.
        for (i in 1 until n) {
            val step = hypot(x(c, i) - x(c, i - 1), y(c, i) - y(c, i - 1))
            assertTrue("step $step at $i", step in 1.9f..2.4f)
        }
    }

    @Test fun mapBlendWithCurvedNearField() {
        val c = RoadShape.build(0.01f, null, mapLine(-0.05f))
        for (i in 1 until n) {
            val step = hypot(x(c, i) - x(c, i - 1), y(c, i) - y(c, i - 1))
            assertTrue("step $step at $i", step in 1.5f..3.0f)
        }
        // Far field follows the map (bending right).
        assertTrue(x(c, n - 1) < -5f)
    }

    @Test fun shortMapExtendsStraight() {
        val short = (0..40).map { PointF(0f, -it.toFloat()) }
        val c = RoadShape.build(0f, null, short)
        for (i in 0 until n) assertEquals(0f, x(c, i), 1e-3f)
    }

    @Test fun ribbonWidths() {
        val c = RoadShape.build(null)
        val r = RoadShape.ribbon(c, 2f, 1.5f)
        for (i in 0 until n) {
            assertEquals(2f, r.left[i * 2], 1e-4f)
            assertEquals(-1.5f, r.right[i * 2], 1e-4f)
            assertEquals(y(c, i), r.left[i * 2 + 1], 1e-4f)
        }
    }

    @Test fun ribbonOnCurveKeepsHalfWidths() {
        val c = RoadShape.build(0.05f)
        val r = RoadShape.ribbon(c, 2f, 1.5f)
        for (i in 1 until n - 1) {
            val l = hypot(r.left[i * 2] - x(c, i), r.left[i * 2 + 1] - y(c, i))
            val rr = hypot(r.right[i * 2] - x(c, i), r.right[i * 2 + 1] - y(c, i))
            assertEquals(2f, l, 1e-3f)
            assertEquals(1.5f, rr, 1e-3f)
        }
    }

    private fun length(d: FloatArray): Float {
        var l = 0f
        for (i in 1 until d.size / 2) l += hypot(d[i * 2] - d[(i - 1) * 2], d[i * 2 + 1] - d[(i - 1) * 2 + 1])
        return l
    }

    @Test fun dashesStraightSpacingAndOffset() {
        val c = RoadShape.build(null)
        val d = RoadShape.dashes(c, 0f, 3f, 9f, 1.8f)
        assertTrue(d.size >= 10)
        for (dash in d) for (i in 0 until dash.size / 2) assertEquals(1.8f, dash[i * 2], 1e-4f)
        // Starts 12 m apart (skip clipped first/last).
        for (i in 2 until d.size - 1) assertEquals(12f, abs(d[i][1] - d[i - 1][1]), 0.02f)
        for (i in 1 until d.size - 1) assertEquals(3f, length(d[i]), 0.01f)
    }

    @Test fun dashesSlideWithTravelDistance() {
        val c = RoadShape.build(null)
        val a = RoadShape.dashes(c, 0f)
        val b = RoadShape.dashes(c, 5f)
        // The dash that started at y=-12 (12 m ahead) is now at y=-7: moved 5 m toward the car (y less negative).
        val startsA = a.map { it[1] }
        val startsB = b.map { it[1] }
        assertTrue(startsA.any { abs(it - (-12f)) < 0.02f })
        assertTrue(startsB.any { abs(it - (-7f)) < 0.02f })
        // Phase repeats every 12 m of travel.
        val e = RoadShape.dashes(c, 12f)
        assertEquals(startsA.size, e.size)
    }

    @Test fun dashesOnCurveKeepLengthsAndGaps() {
        val c = RoadShape.build(0.05f)
        val d = RoadShape.dashes(c, 2f, 3f, 9f, 0f)
        assertTrue(d.size >= 8)
        for (i in 1 until d.size - 1) assertEquals(3f, length(d[i]), 0.06f)
        for (i in 2 until d.size - 1) {
            val g = hypot(d[i][0] - d[i - 1][0], d[i][1] - d[i - 1][1])
            assertEquals(12f, g, 0.4f)
        }
    }

    @Test fun dashesOnOffsetCurveStayOffset() {
        val c = RoadShape.build(0.03f)
        val d = RoadShape.dashes(c, 0f, 3f, 9f, 1.8f)
        val first = d.first { it[1] < -10f }
        var best = Float.MAX_VALUE
        for (i in 0 until n) best = minOf(best, hypot(first[0] - x(c, i), first[1] - y(c, i)))
        assertEquals(1.8f, best, 0.3f)
        assertTrue(first[0] > x(c, car + 5)) // to the left
    }

    /** A map line ahead with a right-angle left turn 20 m ahead (car frame: x = left). */
    private fun cornerAhead(): List<PointF> =
        (0..10).map { PointF(0f, -2f * it) } + (1..40).map { PointF(2f * it, -20f) }

    @Test fun aTightCornerNeverFoldsTheInsideEdge() {
        val c = RoadShape.build(0f, null, cornerAhead())
        // The left edge of a two-way road sits 5.25 m inside this left turn: it used to fold back over itself.
        val rib = RoadShape.ribbon(c, 5.25f, 1.75f)
        fun crossings(a: FloatArray): Int {
            var n = 0
            for (i in 0 until a.size / 2 - 1) for (j in i + 2 until a.size / 2 - 1) {
                fun o(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float) = (qx - px) * (ry - py) - (qy - py) * (rx - px)
                val ax = a[2 * i]; val ay = a[2 * i + 1]; val bx = a[2 * i + 2]; val by = a[2 * i + 3]
                val cx = a[2 * j]; val cy = a[2 * j + 1]; val dx = a[2 * j + 2]; val dy = a[2 * j + 3]
                if (o(ax, ay, bx, by, cx, cy) * o(ax, ay, bx, by, dx, dy) < 0 && o(cx, cy, dx, dy, ax, ay) * o(cx, cy, dx, dy, bx, by) < 0) n++
            }
            return n
        }
        assertEquals(0, crossings(rib.left))
        assertEquals(0, crossings(rib.right))
        // Away from the corner the edges keep their distance.
        assertEquals(5.25f, rib.left[2 * (RoadShape.CAR_INDEX + 2)], 0.01f)
        // A closed ring keeps its whole edge (its ends meeting isn't a fold).
        val ring = FloatArray(2 * 13) { k -> val a = (k / 2) * Math.PI / 6; if (k % 2 == 0) (12 * cos(a)).toFloat() else (12 * sin(a)).toFloat() }
        val rr = RoadShape.ribbon(ring, 4f, 4f)
        assertTrue((1 until 12).all { hypot(rr.left[2 * it], rr.left[2 * it + 1]) in 7.9f..8.1f })
    }

    @Test fun followingTheCarInABendLeavesNothingToEase() {
        // A steady 100 m left circle through the car; the car drives 0.5 m on and turns with it: last frame's road
        // carried along IS this frame's road - nothing left for the easing to lag behind.
        val rad = 100f
        val shape = FloatArray(RoadShape.POINTS * 2) { k ->
            val th = (k / 2 - RoadShape.CAR_INDEX) * RoadShape.STEP / rad
            if (k % 2 == 0) rad * (1 - cos(th)) else -rad * sin(th)
        }
        val d = 0.5f; val turn = -d / rad   // left = negative (the pose's right is positive)
        val step = MapRoad.Pose(-sin(turn / 2) * d, -cos(turn / 2) * d, turn)
        val moved = RoadShape.follow(shape, step)
        for (i in 0 until RoadShape.POINTS - 1)
            assertEquals("point $i", 0f, hypot(moved[2 * i] - shape[2 * i], moved[2 * i + 1] - shape[2 * i + 1]), 0.02f)
        assertTrue("no step, no change", shape === RoadShape.follow(shape, MapRoad.Pose.NONE))
    }
}
