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

    @Test fun filmTheDemo() {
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
        org.junit.Assert.assertTrue("route changes ${jumps.count { it.first > 15f }}", jumps.count { it.first > 15f } <= 9)
        // Each left is news the app couldn't have had: the indicator going on (4x), or the car going on round a
        // roundabout past the exit straight on (4x). A bend of the road read as turning off (117 s) or the exit
        // indicator still on after a roundabout taking the next road right (151 s) used to add to them.
        org.junit.Assert.assertTrue("jumps of 1-15 m: ${jumps.count { it.first in 1f..15f }}", jumps.count { it.first in 1f..15f } <= 20)
        org.junit.Assert.assertTrue("slide $worstSlide", worstSlide < 2.5f)
        // Ghost roads (owner, 9 Dec 2026): the route eased on its own drifted up to 12.7 m beside its own street, which
        // the roads around draw exactly - two roads where there is one. On the map the route is the map's road.
        org.junit.Assert.assertEquals("frames with the route beside its own street", 0, ghosts.count { it > 0.5f })
    }
}
