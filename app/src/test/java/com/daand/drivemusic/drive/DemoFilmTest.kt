package com.daand.drivemusic.drive

import com.daand.drivemusic.roads.MapMatcher
import com.daand.drivemusic.roads.RoadPack
import com.daand.drivemusic.roads.RoadTracker
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.math.hypot

/**
 * The whole demo drive through Noordwijk, every frame (30 a second) the way Drive Mode builds its road: the demo's
 * fixes once a second into [RoadTracker] on the real road map, [MapRoad.Glide] with the demo's heading,
 * [MapRoad.aheadLine], [RoadShape.build] with the demo's curvature and trail, the drawing's easing. Prints the worst
 * moments (time into the demo, what happened). Skipped without the road map (-Ddemo.roads=... or the scratch copy).
 */
@RunWith(RobolectricTestRunner::class)
class DemoFilmTest {
    private val route = DemoRoute.parse(File("src/main/assets/${DemoDrive.ASSET}").readText())!!

    private fun distToLine(px: Float, py: Float, c: FloatArray): Float {
        var best = Float.MAX_VALUE
        for (i in 0 until c.size / 2 - 1) {
            val ax = c[2 * i]; val ay = c[2 * i + 1]; val bx = c[2 * i + 2]; val by = c[2 * i + 3]
            val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
            val t = if (l2 < 1e-6f) 0f else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
            best = minOf(best, hypot(px - ax - dx * t, py - ay - dy * t))
        }
        return best
    }

    private val leiden by lazy { DemoRoute.parse(File("src/main/assets/${DemoDrive.LEIDEN}").readText())!! }

    @Test fun filmTheDemo() = film(route, swings = 9, shifts = 20)

    /** Longer, with a new lane count every few hundred metres (each shifts the road's middle a little). */
    @Test fun filmLeiden() = film(leiden, swings = 9, shifts = 65)

    private fun film(route: DemoRoute, swings: Int, shifts: Int) {
        val f = File(System.getProperty("demo.roads") ?: "/tmp/claude-0/s/644402674415/scratchpad/roads-nl.bin")
        assumeTrue("no road map at ${f.path}", f.exists())
        val pack = RoadPack.open(f)!!
        val tracker = RoadTracker(pack)
        val glide = MapRoad.Glide()
        val frameMs = 33L
        var map: com.daand.drivemusic.roads.RoadAhead.Result? = null; var fixAt = -10_000L
        var eased: FloatArray? = null; var prevE: FloatArray? = null
        val events = ArrayList<String>()
        var frames = 0; var mapFrames = 0; var shortFrames = 0; var noMap = 0
        var worstJump = 0f; var worstSlide = 0f
        val jumps = ArrayList<Pair<Float, Long>>()
        val slides = ArrayList<Pair<Float, Long>>()
        val ghosts = ArrayList<Float>()
        var t = 0L
        while (t < route.totalMs) {
            val s = route.state(t)
            if (t / 1000L != (t - frameMs) / 1000L || t == 0L) {
                val k = s.curvature
                val turning = when { s.speedMs < 2.5f -> 0; k > 1f / 35 -> -1; k < -1f / 35 -> 1; else -> 0 }
                val r = tracker.onFix(MapMatcher.Fix(s.lat, s.lon, s.headingDeg, s.speedMs.toDouble(), 4.0, headingTrusted = true),
                    s.headingDeg, s.indicator, turning)
                if (r == null) { if (map != null) events += "t=${t / 1000}s map lost"; map = null }
                else if (r !== map) {
                    map = r; fixAt = t
                }
            }
            // The OBD speed the app uses: whole km/h, 4 readings a second.
            val kmh = Math.round(route.state(t - t % 250).speedMs * 3.6f)
            val speedMs = kmh / 3.6f
            val pose = glide.shown(map, fixAt, speedMs, t, s.headingDeg)
            val ahead = map?.let { MapRoad.aheadLine(it, pose) }?.takeIf { it.size >= 2 }
            val trail = route.trail(s).takeIf { it.size >= 3 }
            val k = if (s.speedMs > 2.5f) s.curvature else 0f
            val target = RoadShape.build(k, trail, ahead)
            val share = 1f - Math.pow(0.7, frameMs / 100.0).toFloat()
            val moving = speedMs > 0.5f
            // As DriveCar3DView.roadGeometry: on the map the route is drawn exactly where the map has it.
            val e = eased?.takeIf { moving && ahead == null }?.let { RoadShape.ease(RoadShape.follow(it, glide.step), target, share) } ?: target.copyOf()
            eased = e
            run {
                var g = 0f
                for (i in RoadShape.CAR_INDEX..RoadShape.CAR_INDEX + 30) g = maxOf(g, hypot(e[2 * i] - target[2 * i], e[2 * i + 1] - target[2 * i + 1]))
                ghosts += g
            }
            frames++
            if (map != null) mapFrames++ else if (s.speedMs > 0.5f) noMap++
            if (ahead != null) {
                var len = 0f
                for (i in 1 until ahead.size) len += hypot(ahead[i].x - ahead[i - 1].x, ahead[i].y - ahead[i - 1].y)
                if (len < 50f && s.speedMs > 0.5f) shortFrames++
            }
            // The car slides: the drawn road's middle line, level with the car, off the car.
            val ci = RoadShape.CAR_INDEX
            val slide = kotlin.math.abs(e[2 * ci])
            slides += slide to t
            worstSlide = maxOf(worstSlide, slide)
            val pe = prevE
            if (pe != null) {
                // Against last frame's road carried along by what the car did (turning in a bend is not a jump).
                val carried = RoadShape.follow(pe.copyOf(), glide.step)
                var m = 0f
                for (i in ci + 2..ci + 30) m = maxOf(m, distToLine(e[2 * i], e[2 * i + 1], carried))
                jumps += m to t
                worstJump = maxOf(worstJump, m)
            }
            prevE = e.copyOf()
            t += frameMs
        }
        ghosts.sort(); println("DEMOFILM ghost (drawn route off the map's road) median %.2f p90 %.2f p99 %.2f max %.2f, frames over 2 m: %d".format(ghosts[ghosts.size / 2], ghosts[ghosts.size * 9 / 10], ghosts[ghosts.size * 99 / 100], ghosts.last(), ghosts.count { it > 2f }))
        println("DEMOFILM frames=$frames on map=$mapFrames moving without map=$noMap short road=$shortFrames")
        println("DEMOFILM worst jump per frame ${"%.2f".format(worstJump)} m, worst slide ${"%.2f".format(worstSlide)} m")
        println("DEMOFILM jump sizes: 0.3-1 m ${jumps.count { it.first in 0.3f..1f }}, 1-3 m ${jumps.count { it.first in 1f..3f }}, 3-8 m ${jumps.count { it.first in 3f..8f }}, > 8 m ${jumps.count { it.first > 15f }}")
        println("DEMOFILM jumps > 0.5 m: ${jumps.count { it.first > 0.5f }}, slides > 1 m: ${slides.count { it.first > 1f }}")
        for ((m, at) in jumps.sortedByDescending { it.first }.take(15)) {
            val s = route.state(at)
            println("DEMOFILM jump %.2f m at %.1fs  %.0f km/h  heading %.0f  ind %d".format(m, at / 1000.0, s.speedMs * 3.6, s.headingDeg, s.indicator))
        }
        for ((m, at) in slides.sortedByDescending { it.first }.take(8)) println("DEMOFILM slide %.2f m at %.1fs".format(m, at / 1000.0))
        events.take(40).forEach { println("DEMOFILM $it") }
        // Pinned (9 Dec 2026, before: 1759 frames with almost no road ahead, 4513 jumps, the road drawn backwards
        // pulling away, sweeps through the side at every new route): the road is always there, moves only with the
        // car, and changes only where the route ahead changes (a turn signalled, a junction passed).
        org.junit.Assert.assertEquals("frames with almost no road ahead", 0, shortFrames)
        org.junit.Assert.assertTrue("route changes ${jumps.count { it.first > 15f }}", jumps.count { it.first > 15f } <= swings)
        // Each left is news the app couldn't have had: the indicator going on (4x), or the car going on round a
        // roundabout past the exit straight on (4x). A bend of the road read as turning off (117 s) or the exit
        // indicator still on after a roundabout taking the next road right (151 s) used to add to them.
        org.junit.Assert.assertTrue("jumps of 1-15 m: ${jumps.count { it.first in 1f..15f }}", jumps.count { it.first in 1f..15f } <= shifts)
        org.junit.Assert.assertTrue("slide $worstSlide", worstSlide < 2.5f)
        // Ghost roads (owner, 9 Dec 2026): the route eased on its own drifted up to 12.7 m beside its own street, which
        // the roads around draw exactly - two roads where there is one. On the map the route is the map's road.
        org.junit.Assert.assertEquals("frames with the route beside its own street", 0, ghosts.count { it > 0.5f })
    }

    /** A slowly wandering error (Ornstein-Uhlenbeck): sigma standing, tau seconds to forget. */
    private class Wander(private val rnd: java.util.Random, private val sigma: Double, private val tauS: Double) {
        private var v = rnd.nextGaussian() * sigma
        fun step(dtS: Double): Double { val a = Math.exp(-dtS / tauS); v = v * a + sigma * Math.sqrt(1 - a * a) * rnd.nextGaussian(); return v }
    }

    private class Steady(val alongP99: Double, val acrossP99: Double, val lurchFixP99: Double, val lurchRestP99: Double, val lurchOver05: Int, val frames: Int)

    /**
     * The demo through a real phone's eyes (19 Dec 2026): the demo's own fixes are exact, which is why it looked fine
     * while real drives jumped. Here the GPS has 4 m of noise a second plus 3 m of slow drift, the gyro heading 2 deg
     * of drift, the speed 1.5% scale error. Measures a thing fixed in the world 20-60 m ahead (a house, a side road):
     * where it is drawn against where it really is, along the way and across it, and how much that moves in a frame
     * (60 Hz frames), on the frame a fix lands in and the others.
     */
    private fun realPhone(pack: RoadPack, keep: Float, noisy: Boolean, route: DemoRoute = this.route): Steady {
        val was = MapRoad.Glide.keepAlong
        MapRoad.Glide.keepAlong = keep
        try {
            val tracker = RoadTracker(pack)
            val glide = MapRoad.Glide()
            val rnd = java.util.Random(11)
            val driftE = Wander(rnd, 3.0, 15.0); val driftN = Wander(rnd, 3.0, 15.0); val gyro = Wander(rnd, 2.0, 30.0)
            val frameMs = 17L
            var map: com.daand.drivemusic.roads.RoadAhead.Result? = null; var fixAt = 0L
            val along = ArrayList<Double>(); val across = ArrayList<Double>()
            val stepFix = ArrayList<Double>(); val stepRest = ArrayList<Double>()
            val offs = ArrayList<Double>()
            var prevK = -1; var prevDx = 0.0; var prevDy = 0.0; var fixFrames = 0
            var t = 0L
            while (t < route.totalMs) {
                val s = route.state(t)
                val hdgErr = if (noisy) gyro.step(frameMs / 1000.0) else 0.0
                val hdg = (s.headingDeg + hdgErr + 360.0) % 360.0
                if (t % 1000L < frameMs) {
                    fixFrames = 4
                    val nE = if (noisy) rnd.nextGaussian() * 4.0 + driftE.step(1.0) else 0.0
                    val nN = if (noisy) rnd.nextGaussian() * 4.0 + driftN.step(1.0) else 0.0
                    val lat = s.lat + nN / 111_320.0; val lon = s.lon + nE / (111_320.0 * Math.cos(Math.toRadians(s.lat)))
                    val turning = when { s.speedMs < 2.5f -> 0; s.curvature > 1f / 35 -> -1; s.curvature < -1f / 35 -> 1; else -> 0 }
                    val r = tracker.onFix(MapMatcher.Fix(lat, lon, hdg, s.speedMs.toDouble(), 5.0, headingTrusted = true), hdg, s.indicator, turning)
                    if (r == null) map = null else if (r !== map) { map = r; fixAt = t }
                    if (r != null) {
                        val fr0 = com.daand.drivemusic.roads.LocalFrame(s.lat, s.lon)
                        val off = hypot(fr0.east(r.originLon), fr0.north(r.originLat))
                        offs += off
                    }
                }
                val kmh = Math.round(route.state(t - t % 250).speedMs * 3.6f * (if (noisy) 1.015f else 1f))
                val pose = glide.shown(map, fixAt, kmh / 3.6f, t, hdg)
                val m = map
                if (m != null && t > 4000L && s.speedMs > 3f) {
                    val fr = com.daand.drivemusic.roads.LocalFrame(s.lat, s.lon)
                    val h = Math.toRadians(s.headingDeg)
                    var kk = -1; var tx = 0.0; var ty = 0.0; var pe = 0.0; var pn = 0.0
                    for (k in 1..60) {
                        val w = route.state((4000L * k).coerceAtMost(route.totalMs))
                        val dE = fr.east(w.lon); val dN = fr.north(w.lat)
                        val fwd = dE * Math.sin(h) + dN * Math.cos(h)
                        if (fwd in 20.0..60.0 && kotlin.math.abs(dN * Math.sin(h) - dE * Math.cos(h)) < 12.0) { kk = k; ty = -fwd; tx = dN * Math.sin(h) - dE * Math.cos(h); pe = dE; pn = dN; break }
                    }
                    if (kk >= 0) {
                        val q = MapRoad.toCar(m, pe - fr.east(m.originLon), pn - fr.north(m.originLat))
                        val dx = pose.x(q[0], q[1]) - tx; val dy = pose.y(q[0], q[1]) - ty
                        along += kotlin.math.abs(dy); across += kotlin.math.abs(dx)
                        if (kk == prevK) (if (fixFrames > 0) stepFix else stepRest) += hypot(dy - prevDy, dx - prevDx)
                        prevK = kk; prevDx = dx; prevDy = dy
                    } else prevK = -1
                }
                if (fixFrames > 0) fixFrames--
                t += frameMs
            }
            offs.sort(); println("DEMOSTEADY ${if (noisy) "noisy" else "exact"} keep $keep: picture origin from the car: median %.1f m, p90 %.1f, p99 %.1f, over 30 m: %d of %d fixes".format(offs[offs.size / 2], offs[offs.size * 9 / 10], offs[offs.size * 99 / 100], offs.count { it > 30.0 }, offs.size))
            fun q(l: List<Double>, f: Double) = if (l.isEmpty()) 0.0 else l.sorted()[((l.size - 1) * f).toInt()]
            return Steady(q(along, 0.99), q(across, 0.99), q(stepFix, 0.99), q(stepRest, 0.99), (stepFix + stepRest).count { it > 0.5 }, along.size)
        } finally { MapRoad.Glide.keepAlong = was }
    }

    @Test fun theWorldStaysSteadyOnARealMapWithARealPhone() {
        val f = File(System.getProperty("demo.roads") ?: "/tmp/claude-0/s/644402674415/scratchpad/roads-nl.bin")
        assumeTrue("no road map at ${f.path}", f.exists())
        val pack = RoadPack.open(f)!!
        val results = HashMap<String, Steady>()
        for ((label, keep, noisy) in listOf(Triple("exact phone", 0.8f, false), Triple("real phone, whole fix taken", 0f, true), Triple("real phone, as the app is", 0.8f, true))) {
            val r = realPhone(pack, keep, noisy)
            println("DEMOSTEADY %-28s along p99 %.2f m, across p99 %.2f m | lurch per frame: fix p99 %.2f, other p99 %.2f, over 0.5 m: %d of %d".format(
                label, r.alongP99, r.acrossP99, r.lurchFixP99, r.lurchRestP99, r.lurchOver05, r.frames))
            results[label] = r
        }
        // Whole fix taken (what the app did before 19 Dec 2026): 15 m off along the road, 272 frames of 11606 lurching
        // over half a metre. As the app is now: half that error, and the lurches gone.
        val before = results.getValue("real phone, whole fix taken"); val now = results.getValue("real phone, as the app is")
        org.junit.Assert.assertTrue("lurch at a fix ${now.lurchFixP99}", now.lurchFixP99 < 0.6)
        org.junit.Assert.assertTrue("lurch between fixes ${now.lurchRestP99}", now.lurchRestP99 < 0.3)
        org.junit.Assert.assertTrue("frames lurching over 0.5 m: ${now.lurchOver05} (was ${before.lurchOver05})", now.lurchOver05 <= 30)
        org.junit.Assert.assertTrue("along the way ${now.alongP99} against ${before.alongP99}", now.alongP99 < before.alongP99 * 0.7)
    }

    /** The same through Leiden's north (many lanes, slip roads, 100 km/h on the A44): the world stays as steady there. */
    @Test fun theWorldStaysSteadyThroughLeiden() {
        val f = File(System.getProperty("demo.roads") ?: "/tmp/claude-0/s/644402674415/scratchpad/roads-nl.bin")
        assumeTrue("no road map at ${f.path}", f.exists())
        val r = realPhone(RoadPack.open(f)!!, 0.8f, true, leiden)
        println("DEMOSTEADY %-28s along p99 %.2f m, across p99 %.2f m | lurch per frame: fix p99 %.2f, other p99 %.2f, over 0.5 m: %d of %d".format(
            "Leiden, as the app is", r.alongP99, r.acrossP99, r.lurchFixP99, r.lurchRestP99, r.lurchOver05, r.frames))
        org.junit.Assert.assertTrue("lurch at a fix ${r.lurchFixP99}", r.lurchFixP99 < 0.6)
        org.junit.Assert.assertTrue("lurch between fixes ${r.lurchRestP99}", r.lurchRestP99 < 0.3)
        org.junit.Assert.assertTrue("frames lurching over 0.5 m: ${r.lurchOver05}", r.lurchOver05 <= 30)
    }
}
