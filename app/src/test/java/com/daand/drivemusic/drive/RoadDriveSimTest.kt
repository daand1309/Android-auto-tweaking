package com.daand.drivemusic.drive

import com.daand.drivemusic.roads.RoadTracker
import com.daand.drivemusic.roads.TestScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Whole drives through the test scene, frame by frame the way Drive Mode draws them: a GPS fix a second (4 m of
 * noise; matched with the gyro's heading as the app does - the GPS bearing lags a second) into [RoadTracker], [MapRoad.Glide] with the gyro's heading, [MapRoad.aheadLine], [RoadShape.build], and
 * the drawing's easing carried along by [MapRoad.Glide.step] ([RoadShape.follow]). Owner, 8 Dec 2026: "when bends
 * happen or side roads appear the road will glitch" - these pin what was found: the road trailing the map by 5 m in a
 * bend, 97 m swings turning off at a junction, 99 m at a roundabout's exit, road edges folding at corners.
 */
@RunWith(RobolectricTestRunner::class)
class RoadDriveSimTest {
    private class Drive(val lagM: Float, val worstMapJumpM: Float, val worstDrawnJumpM: Float, val foldFrames: Int,
                        val emptyFrames: Int, val bigJumps: List<Long>, val report: String = "",
                        val alongP99: Double = 0.0, val stepFixP99: Double = 0.0)

    /** Car on CURVE: east along y=-1.75 to x=0, a left circle round (0,150), then north. */
    private fun curve(s: Double): DoubleArray {
        val r = 151.75
        if (s < 320.0) return doubleArrayOf(-320.0 + s, -1.75, 90.0)
        val arc = r * Math.PI / 2
        if (s < 320.0 + arc) { val a = (s - 320.0) / r; return doubleArrayOf(r * sin(a), 150 - r * cos(a), 90.0 - Math.toDegrees(a)) }
        return doubleArrayOf(151.75, 150.0 + (s - 320.0 - arc), 0.0)
    }

    /** Left at the T junction (-200,0) into SIDE: an 8 m arc to heading north. */
    private fun leftTurn(s: Double): DoubleArray {
        val r = 8.0; val straight = -206.25 + 320.0
        if (s < straight) return doubleArrayOf(-320.0 + s, -1.75, 90.0)
        val arc = r * Math.PI / 2
        if (s < straight + arc) { val a = (s - straight) / r; return doubleArrayOf(-206.25 + r * sin(a), 6.25 - r * cos(a), 90.0 - Math.toDegrees(a)) }
        return doubleArrayOf(-198.25, 6.25 + (s - straight - arc), 0.0)
    }

    /**
     * The roundabout (R 20 at (-1000,0)): in from the east, round the north side, out to the west, with 8 m entry
     * and exit curves tangent to the ring (a real car doesn't corner instantly onto it).
     */
    private fun ring(s: Double): DoubleArray {
        val r = 8.0; val a1 = Math.toDegrees(Math.atan2(5.714, 19.163)); val turn = 90.0 - a1
        val arcIn = r * Math.toRadians(turn); val ringLen = 20 * Math.toRadians(180.0 - 2 * a1)
        val s1 = 73.17; val s2 = s1 + arcIn; val s3 = s2 + ringLen; val s4 = s3 + arcIn
        fun onArc(cx: Double, cy: Double, h: Double) = doubleArrayOf(
            cx - r * cos(Math.toRadians(h)), cy + r * sin(Math.toRadians(h)), (h + 360) % 360)
        return when {
            s < s1 -> doubleArrayOf(-900.0 - s, 0.0, 270.0)
            s < s2 -> onArc(-973.17, 8.0, 270.0 + Math.toDegrees((s - s1) / r))
            s < s3 -> { val a = Math.toRadians(a1) + (s - s2) / 20; doubleArrayOf(-1000 + 20 * cos(a), 20 * sin(a), (360 - Math.toDegrees(a)) % 360) }
            s < s4 -> onArc(-1026.83, 8.0, 360 - (180 - a1) + Math.toDegrees((s - s3) / r))
            else -> doubleArrayOf(-1026.83 - (s - s4), 0.0, 270.0)
        }
    }

    private fun distToLine(px: Float, py: Float, c: FloatArray): Float {
        var best = Float.MAX_VALUE
        for (i in 0 until c.size / 2 - 1) {
            val ax = c[2 * i]; val ay = c[2 * i + 1]; val dx = c[2 * i + 2] - ax; val dy = c[2 * i + 3] - ay
            val l2 = dx * dx + dy * dy
            val t = if (l2 < 1e-6f) 0f else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
            best = minOf(best, hypot(ax + dx * t - px, ay + dy * t - py))
        }
        return best
    }

    private fun folds(a: FloatArray): Int {
        var c = 0
        // Orientation with a tolerance: two pieces of one straight line far apart are not a crossing (float rounding).
        fun o(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float): Float {
            val v = (qx - px).toDouble() * (ry - py) - (qy - py).toDouble() * (rx - px)
            return if (kotlin.math.abs(v) < 1e-3) 0f else v.toFloat()
        }
        for (i in 0 until a.size / 2 - 1) for (j in i + 2 until a.size / 2 - 1) {
            val ax = a[2 * i]; val ay = a[2 * i + 1]; val bx = a[2 * i + 2]; val by = a[2 * i + 3]
            val cx = a[2 * j]; val cy = a[2 * j + 1]; val dx = a[2 * j + 2]; val dy = a[2 * j + 3]
            if (o(ax, ay, bx, by, cx, cy) * o(ax, ay, bx, by, dx, dy) < 0 && o(cx, cy, dx, dy, ax, ay) * o(cx, cy, dx, dy, bx, by) < 0) c++
        }
        return c
    }

    /** Drive [path] at [v] m/s for [durMs]; the indicator on left within [indicateM] of the T junction. */
    private fun drive(path: (Double) -> DoubleArray, v: Float, durMs: Long, indicateM: Double = -1.0,
                      gpsLagS: Double = 1.0, noiseM: Double = 4.0, frameMs: Long = 33L): Drive {
        val tracker = RoadTracker(TestScene.pack, null, null, null)
        val glide = MapRoad.Glide()
        val rnd = java.util.Random(7)
        // Steadiness (19 Dec 2026): where the drawn road is against where the car's path really goes, 10 / 30 / 60 m
        // ahead, and how much that error changes from one frame to the next - on frames with a new GPS fix and on the rest.
        val aheadM = intArrayOf(10, 30, 60)
        val prevErr = arrayOfNulls<Double>(3)
        val errs = Array(3) { ArrayList<Double>() }
        val stepFix = Array(3) { ArrayList<Double>() }; val stepRest = Array(3) { ArrayList<Double>() }
        var fixFrames = 0
        // A thing fixed in the world (a building, a side road): where it is drawn against where it really is, along the car's way (dy) and across it (dx).
        val frameLL = com.daand.drivemusic.roads.LocalFrame(TestScene.LAT0, TestScene.LON0)
        val wDy = ArrayList<Double>(); val wDx = ArrayList<Double>()
        val wStepFixDy = ArrayList<Double>(); val wStepRestDy = ArrayList<Double>(); val wStepFixDx = ArrayList<Double>(); val wStepRestDx = ArrayList<Double>()
        var wPrevK = -1; var wPrevDy = 0.0; var wPrevDx = 0.0
        var map: com.daand.drivemusic.roads.RoadAhead.Result? = null; var fixAt = 0L
        var eased: FloatArray? = null; var prevT: FloatArray? = null; var prevE: FloatArray? = null
        var lag = 0f; var jumpT = 0f; var jumpE = 0f; var foldFrames = 0; var empty = 0
        val big = ArrayList<Long>()
        var hdg = path(0.0)[2]
        var t = 0L
        while (t < durMs) {
            val s = v * t / 1000.0
            val c = path(s); val c2 = path(s + 1.0)
            // The gyro's heading: the path's, turning at most 60 deg/s (a car can't turn on the spot).
            val diff = ((c[2] - hdg + 540) % 360) - 180
            hdg = (hdg + diff.coerceIn(-60.0 * frameMs / 1000, 60.0 * frameMs / 1000) + 360) % 360
            val k = Math.toRadians(((c[2] - c2[2] + 540) % 360) - 180).toFloat()
            val fixNow = t == 0L || t / 1000L != (t - frameMs) / 1000L
            if (fixNow) fixFrames = 4
            if (fixNow) {
                val hint = if (hypot(c[0] + 200, c[1]) < indicateM && c[1] < 3) -1 else 0
                val turning = when { k > 1f / 35 -> -1; k < -1f / 35 -> 1; else -> 0 }
                // As MapRoadFeed: matched with the gyro's heading, not the GPS bearing (which lags [gpsLagS] behind:
                // only the position comes from the GPS here).
                check(gpsLagS >= 0)
                val r = tracker.onFix(TestScene.fix(c[0] + rnd.nextGaussian() * noiseM, c[1] + rnd.nextGaussian() * noiseM, hdg, v.toDouble(), 5.0),
                    hdg, hint, turning)
                // As MapRoadFeed: a picture kept over a fix stays dated from its own fix.
                if (r != null && r !== map) { map = r; fixAt = t }
            }
            val pose = glide.shown(map, fixAt, v, t, hdg)
            val ahead = map?.let { MapRoad.aheadLine(it, pose) }?.takeIf { it.size >= 2 }
            if (map != null && ahead == null) empty++
            val target = RoadShape.build(k, null, ahead)
            val share = 1f - Math.pow(0.7, frameMs / 100.0).toFloat()
            val e = eased?.let { RoadShape.ease(RoadShape.follow(it, glide.step), target, share) }
                ?: target.copyOf()
            eased = e
            val i60 = RoadShape.CAR_INDEX + 30
            lag = maxOf(lag, hypot(e[2 * i60] - target[2 * i60], e[2 * i60 + 1] - target[2 * i60 + 1]))
            val lay = map?.let { MapRoad.layout(it) } ?: RoadLayout.TWO_WAY
            val rib = RoadShape.ribbon(e, lay.leftEdge, -lay.rightEdge)
            if (folds(rib.left) + folds(rib.right) > 0) foldFrames++
            val pt = prevT; val pe = prevE
            if (pt != null && pe != null) {
                // How far the road ahead (to 60 m, where it turns least with the car) moved beyond the car's own move.
                val d = v * frameMs / 1000f
                fun jump(a: FloatArray, b: FloatArray): Float {
                    var m = 0f
                    for (i in RoadShape.CAR_INDEX + 2..i60) m = maxOf(m, distToLine(b[2 * i], b[2 * i + 1] - d, a))
                    return m
                }
                val jt = jump(target, pt)
                if (jt > 12f) big += t
                jumpT = maxOf(jumpT, jt); jumpE = maxOf(jumpE, jump(e, pe))
            }
            prevT = target.copyOf(); prevE = e.copyOf()
            if (map != null && t > 3000L) for (j in 0..2) {
                val p = path(s + aheadM[j]); val h = Math.toRadians(c[2])
                val err = e[2 * (RoadShape.CAR_INDEX + aheadM[j] / 2)] - ((p[1] - c[1]) * sin(h) - (p[0] - c[0]) * cos(h))   // the car frame counts left as plus
                prevErr[j]?.let { (if (fixFrames > 0) stepFix[j] else stepRest[j]).add(kotlin.math.abs(err - it)) }
                prevErr[j] = err; errs[j].add(err)
            }
            val m = map
            if (m != null && t > 3000L) {
                val h = Math.toRadians(c[2])
                var kk = -1; var ty = 0.0; var tx = 0.0; var wp = path(0.0)
                for (k in 0..400) {
                    val q = path(80.0 * k); val dE = q[0] - c[0]; val dN = q[1] - c[1]
                    val fwd = dE * sin(h) + dN * cos(h)
                    if (fwd in 20.0..60.0) { kk = k; wp = q; ty = -fwd; tx = dN * sin(h) - dE * cos(h); break }
                }
                if (kk >= 0) {
                    val ex = wp[0] - frameLL.east(m.originLon); val ny = wp[1] - frameLL.north(m.originLat)
                    val q = MapRoad.toCar(m, ex, ny)
                    val dx = pose.x(q[0], q[1]) - tx; val dy = pose.y(q[0], q[1]) - ty
                    if (kk == wPrevK) {
                        (if (fixFrames > 0) wStepFixDy else wStepRestDy).add(kotlin.math.abs(dy - wPrevDy))
                        (if (fixFrames > 0) wStepFixDx else wStepRestDx).add(kotlin.math.abs(dx - wPrevDx))
                    }
                    wPrevK = kk; wPrevDy = dy; wPrevDx = dx; wDy.add(dy); wDx.add(dx)
                }
            }
            if (fixFrames > 0) fixFrames--
            t += frameMs
        }
        fun q(l: List<Double>, f: Double) = if (l.isEmpty()) 0.0 else l.sorted()[((l.size - 1) * f).toInt()]
        val rep = (0..2).joinToString("\n") { j ->
            val spread = q(errs[j].map { kotlin.math.abs(it - q(errs[j], 0.5)) }, 0.99)
            "%2d m ahead: error p99 %.2f m | per-frame change: fix frames p99 %.2f max %.2f, other p99 %.2f max %.2f".format(
                aheadM[j], spread, q(stepFix[j], 0.99), q(stepFix[j], 1.0), q(stepRest[j], 0.99), q(stepRest[j], 1.0))
        }
        val rep2 = rep + "\nworld point 20-60 m ahead: along-way error p99 %.2f | step fix p99 %.2f max %.2f, other p99 %.2f max %.2f ;; across-way error p99 %.2f | step fix p99 %.2f max %.2f, other p99 %.2f max %.2f".format(
            q(wDy.map { kotlin.math.abs(it) }, 0.99), q(wStepFixDy, 0.99), q(wStepFixDy, 1.0), q(wStepRestDy, 0.99), q(wStepRestDy, 1.0),
            q(wDx.map { kotlin.math.abs(it) }, 0.99), q(wStepFixDx, 0.99), q(wStepFixDx, 1.0), q(wStepRestDx, 0.99), q(wStepRestDx, 1.0))
        return Drive(lag, jumpT, jumpE, foldFrames, empty, big, rep2, q(wDy.map { kotlin.math.abs(it) }, 0.99), q(wStepFixDy, 0.99))
    }

    @Test fun inABendTheRoadKeepsUpWithTheMap() {
        val d = drive(::curve, 14f, 45_000L)
        // Used to trail the map (and the side roads, lights and buildings drawn from it) by 5 m at 60 m ahead.
        assertTrue("lag ${d.lagM}", d.lagM < 1.5f)
        assertTrue("jump ${d.worstMapJumpM}", d.worstMapJumpM < 2f)
        assertEquals(0, d.foldFrames); assertEquals(0, d.emptyFrames)
    }

    @Test fun turningOffAtAJunctionDoesNotSwing() {
        val d = drive(::leftTurn, 7f, 25_000L, indicateM = 50.0)
        // At the junction the route used to swing 97 m (a fix on the junction point: straight on) and back.
        assertTrue("jumps at ${d.bigJumps}", d.bigJumps.isEmpty())
        assertTrue("drawn jump ${d.worstDrawnJumpM}", d.worstDrawnJumpM < 5f)
        assertEquals("the inside edge of the corner never folds", 0, d.foldFrames)
        assertEquals(0, d.emptyFrames)
    }

    @Test fun aRoundaboutExitDoesNotSwing() {
        val d = drive(::ring, 7f, 30_000L)
        // A fix on the exit point used to swing the route round the ring and back (99 m), the road even vanishing.
        assertTrue("map jump ${d.worstMapJumpM}", d.worstMapJumpM < 12f)
        assertTrue("drawn jump ${d.worstDrawnJumpM}", d.worstDrawnJumpM < 5f)
        assertEquals(0, d.emptyFrames)
        assertEquals(0, d.foldFrames)
    }

    /**
     * A thing fixed in the world (a house, a side road) drawn against where it really is, with 4 m of GPS noise a
     * second and frames at 60 Hz. Before (19 Dec 2026) every fix's noise was drawn in full: 8.5-9.6 m off, and 0.8-0.9 m
     * lurching in the one frame a fix landed in (natural motion 0.1-0.2 m a frame); now the speed driven carries the
     * position and a fix corrects it by a fifth.
     */
    @Test fun theWorldStaysSteadyBetweenFixes() {
        for ((name, path, v, dur) in listOf(Quad("curve", ::curve, 14f, 45_000L), Quad("left turn", ::leftTurn, 7f, 25_000L), Quad("roundabout", ::ring, 7f, 30_000L))) {
            val d = drive(path, v, dur, if (name == "left turn") 50.0 else -1.0, frameMs = 17L)
            println("STEADY $name\n" + d.report)
            assertTrue("$name: along-the-way error p99 ${d.alongP99}", d.alongP99 < 5.5)
            assertTrue("$name: lurch at a fix p99 ${d.stepFixP99}", d.stepFixP99 < 0.3)
        }
    }
    private data class Quad(val a: String, val b: (Double) -> DoubleArray, val c: Float, val d: Long)
}
