package com.daand.drivemusic.roads

import com.daand.drivemusic.RustEngine
import com.daand.drivemusic.drive.DemoDrive
import com.daand.drivemusic.drive.DemoRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The road engine in Rust against the one in Kotlin: the same fixes into both, every part of the two pictures compared
 * ([RustRoads.difference]). (Plain JUnit: a native library loads into one class loader, and Robolectric brings its own.)
 */
class RustRoadsTest {
    companion object {
        /** Gradle builds it for this computer; without it this fails, never skips. */
        @JvmStatic @BeforeClass fun load() = System.load(System.getProperty("bijrijder.library")!!)

        private val fixtures = File("../core/src/test/resources")
        /** The published maps, when they are here. */
        private val published = File(System.getProperty("demo.maps") ?: "/tmp/claude-0/s/644402674415/scratchpad/maps3")
    }

    @Test fun theRealSurfacesAreOpenedAndDrawnThroughTheBridge() {
        val map = RustEngine.surfacesNew(File(fixtures, "surfaces-test.bin").path)
        assertTrue(map != 0L)
        assertEquals("another map", 0L, RustEngine.surfacesNew(File(fixtures, "roads-test.bin").path))
        val data = floatArrayOf(0f, 0f, 0f, 0f, 0f, 7f, 0f, 5f) + FloatArray(10) { it.toFloat() }
        for (lat in listOf(52.005, Double.NaN)) for (m in listOf(map, 0L)) {
            val p = RustEngine.pictureNew(data, 90.0, m, lat, 5.0042, 1.75f)
            assertTrue(p != 0L); RustEngine.pictureFree(p)
        }
        RustEngine.surfacesFree(map); RustEngine.surfacesFree(0L)
    }

    /** Both engines on the same maps, each learning into a memory of its own. */
    private class Both(private val files: List<File?>, marks: Boolean = true, learn: Boolean = true) {
        private val kotlinLearned = RouteMemory(null)
        private val rustLearned = RouteMemory(null)
        private fun roads(i: Int, magic: String) = files[i]?.let { RoadPack.open(it, magic = magic)!! }
        private fun blocks(i: Int) = files[i]?.let { BuildingPack.open(it)!! }
        val pack = RoadPack.open(files[0]!!)!!
        private val kotlin = RoadTracker(pack, blocks(1), files[2]?.let { SignalPack.open(it)!! }, kotlinLearned.takeIf { learn }, blocks(3),
            marks, files[4]?.let { RoadMarks.open(it)!! }, roads(5, RoadPack.CYCLE_MAGIC), files[6]?.let { SignPack.open(it)!! }, blocks(7),
            files[8]?.let { TreePack.open(it)!! }, roads(9, RoadPack.SIDEWALK_MAGIC), files[10]?.let { PlacePack.open(it)!! })
        private val rust = RustRoads.open(files.map { it?.path }, marks, "DMRM 1\n".takeIf { learn })!!
        private var last: Pair<RoadAhead.Result?, RoadAhead.Result?> = null to null
        var fixes = 0; var held = 0; var kotlinNs = 0L; var rustNs = 0L
        val differ = sortedMapOf<String, Int>()
        val seen = sortedMapOf<String, Int>()

        fun fix(fix: MapMatcher.Fix, heading: Double?, hint: Int, turning: Int, slowing: Boolean, moved: DoubleArray?, nowMs: Long) {
            val t0 = System.nanoTime()
            val k = kotlin.onFix(fix, heading, hint, turning, slowing, moved, 1000, nowMs)
            val t1 = System.nanoTime()
            val r = rust.onFix(fix, heading, hint, turning, slowing, moved, 1000, nowMs)
            kotlinNs += t1 - t0; rustNs += System.nanoTime() - t1
            for (l in rust.learned) rustLearned.record(l.latE6, l.lonE6, l.inDeg, l.outDeg)
            fixes++
            val kept = k != null && k === last.first
            if (kept) held++
            val d = RustRoads.difference(kotlin, k, rust, r) ?: "a picture kept".takeIf { kept != (r != null && r === last.second) }
            if (d != null) differ.merge(d, 1, Int::plus)
            if (k != null) count(k)
            last = k to r
        }

        /** So that a comparison of nothing with nothing shows. */
        private fun count(r: RoadAhead.Result) {
            fun add(what: String, n: Int) { if (n > 0) seen.merge(what, n, Int::plus) }
            add("side roads", r.sideRoads.size); add("roundabouts", r.rings.size); add("lights", r.signals.size); add("signs", r.signs.size)
            add("slower ahead", r.coming.slow.size); add("buildings", r.buildings.size); add("car parks", r.parking.size); add("land", r.land.count)
            add("white", r.marks.white.size); add("cycle lanes", r.marks.cycle.size + r.marks.cycleShared.size); add("bus lanes", r.marks.bus.size)
            add("shoulders", r.marks.shoulder.size); add("cycle paths", r.marks.cyclePath.size); add("sidewalks", r.marks.sidewalk.size)
            add("trees", r.trees.size / 2); add("places", r.places.size); add("lane left", if (r.laneLeftM > 2) 1 else 0)
        }

        fun agree(what: String, least: Int) {
            println("RUSTROADS $what: $fixes fixes, held $held, learned ${kotlinLearned.size}, lane changes ${rust.laneChanges}, " +
                "Kotlin ${kotlinNs / fixes / 1000} us, Rust ${rustNs / fixes / 1000} us each; differ $differ; seen $seen")
            assertEquals("the two engines differ in $what", emptyMap<String, Int>(), differ.toMap())
            assertEquals("what they learned", kotlinLearned.text().lines().sorted(), rustLearned.text().lines().sorted())
            assertEquals("fixes", true, fixes >= least)
            rust.close()
        }
    }

    /**
     * Drives at random over the map from ([lat], [lon]): along its roads, off at any junction, with a phone's errors, the
     * indicator and the gyroscope sometimes right and sometimes not, lane changes, stops and the odd lost heading.
     */
    private fun Both.wander(seed: Long, lat: Double, lon: Double, radius: Double, drives: Int, fixesEach: Int) {
        val rnd = Random(seed)
        fun at(w: RoadWay, v: Int) = doubleArrayOf(w.latE6[v] / 1e6, w.lonE6[v] / 1e6)
        repeat(drives) {
            val kx = 111_195.0 * cos(Math.toRadians(lat))
            val from = pack.waysNear(lat + rnd.nextGaussian() * radius / 111_195, lon + rnd.nextGaussian() * radius / kx, 300.0)
            if (from.isEmpty()) return@repeat
            var way = from[rnd.nextInt(from.size)]
            var v = rnd.nextInt(way.size); var dir = if (rnd.nextBoolean()) 1 else -1
            var speed = 3 + rnd.nextInt(25).toDouble()
            var done = 0.0   // metres along this stretch
            var heading = 0.0; var before: DoubleArray? = null
            for (n in 0 until fixesEach) {
                if (rnd.nextInt(12) == 0) speed = if (rnd.nextInt(5) == 0) 0.0 else 3 + rnd.nextInt(25).toDouble()
                done += speed
                var here = at(way, v)
                for (step in 0 until 200) {
                    if (v + dir !in 0 until way.size) dir = -dir
                    val next = at(way, v + dir)
                    here = at(way, v)
                    val dx = (next[1] - here[1]) * kx; val dy = (next[0] - here[0]) * 111_195
                    val len = Math.hypot(dx, dy)
                    if (len > 0.01) heading = (Math.toDegrees(Math.atan2(dx, dy)) + 360) % 360
                    if (done < len) { val t = done / len; here = doubleArrayOf(here[0] + (next[0] - here[0]) * t, here[1] + (next[1] - here[1]) * t); break }
                    done -= len; v += dir
                    // Another road off this point?
                    if (rnd.nextInt(3) == 0) {
                        val o = pack.waysNear(next[0], next[1], 1.0).filter { it.id != way.id && (0 until it.size).any { i -> it.latE6[i] == way.latE6[v] && it.lonE6[i] == way.lonE6[v] } }
                        if (o.isNotEmpty()) {
                            val w = o[rnd.nextInt(o.size)]
                            v = (0 until w.size).first { i -> w.latE6[i] == way.latE6[v] && w.lonE6[i] == way.lonE6[v] }
                            way = w; dir = if (rnd.nextBoolean()) 1 else -1
                        }
                    }
                }
                // Across the road now and then: a lane change.
                val across = if (n / 10 % 3 == 1) (if (seed % 2 == 0L) 1.2 else -1.2) else 0.0
                val h = Math.toRadians(heading)
                val moved = if (rnd.nextInt(15) == 0) null else doubleArrayOf(speed * sin(h) - across * cos(h), speed * cos(h) + across * sin(h))
                val error = if (rnd.nextInt(20) == 0) 25.0 else 4.0
                val seenHeading = if (rnd.nextInt(25) == 0) null else heading + rnd.nextGaussian() * 6
                val fix = MapMatcher.Fix(here[0] + rnd.nextGaussian() * error / 111_195, here[1] + rnd.nextGaussian() * error / kx, seenHeading, speed,
                    3 + rnd.nextInt(20).toDouble(), headingTrusted = rnd.nextInt(4) != 0)
                val turned = before?.let { ((heading - it[0] + 540) % 360) - 180 } ?: 0.0
                fix(fix, seenHeading, hint = if (rnd.nextInt(4) == 0) rnd.nextInt(3) - 1 else 0,
                    turning = if (abs(turned) > 20) (if (turned > 0) 1 else -1) else if (rnd.nextInt(15) == 0) rnd.nextInt(3) - 1 else 0,
                    slowing = rnd.nextInt(5) == 0, moved, 1_000_000L * it + 1000L * n)
                before = doubleArrayOf(heading)
            }
        }
    }

    private fun Both.demo(asset: String) {
        val route = DemoRoute.parse(File("src/main/assets/$asset").readText())!!
        for (t in 0L until route.totalMs step 1000) {
            val s = route.state(t)
            val k = s.curvature
            val turning = when { s.speedMs < 2.5f -> 0; k > 1f / 35 -> -1; k < -1f / 35 -> 1; else -> 0 }
            fix(MapMatcher.Fix(s.lat, s.lon, s.headingDeg, s.speedMs.toDouble(), 4.0, headingTrusted = true), s.headingDeg, s.indicator, turning, false, null, t)
        }
    }

    private fun fixture(vararg names: String?) = List(11) { i -> names.getOrNull(i)?.let { File(fixtures, "$it-test.bin") } }

    /** The small maps in the project: also where the published ones aren't (CI). */
    @Test fun theSameOnTheTestMaps() {
        val b = Both(fixture("roads", "land", "signals", "land", "markings", "cycle", "signs", "land", "trees", "sidewalk", "places"))
        for (seed in 1L..8L) b.wander(seed, TestScene.LAT0, TestScene.LON0, 300.0, drives = 8, fixesEach = 60)
        b.agree("the test maps", least = 1500)
    }

    @Test fun theSameOnOlderMapsAndWithNothingElse() {
        for (old in listOf("roads-test-v1", "roads-test-v2")) {
            val b = Both(listOf(File(fixtures, "$old.bin")) + List(10) { null }, marks = old.endsWith("2"), learn = false)
            b.wander(5, TestScene.LAT0, TestScene.LON0, 300.0, drives = 8, fixesEach = 60)
            b.agree(old, least = 400)
        }
    }

    private fun netherlands(): Both {
        val files = listOf("roads", "buildings", "signals", "parking", "markings", "cycleways", "signs", "land", "trees", "sidewalks", "places")
            .map { File(published, "$it-nl.bin") }
        assumeTrue("not all the published maps are in $published", files.all { it.exists() })
        return Both(files)
    }

    @Test fun theSameThroughNoordwijk() = netherlands().run { demo(DemoDrive.ASSET); agree("Noordwijk", 400) }
    @Test fun theSameThroughLeiden() = netherlands().run { demo(DemoDrive.LEIDEN); agree("Leiden", 900) }
    @Test fun theSameAnywhereRoundLeiden() = netherlands().run { wander(11, 52.16, 4.49, 3000.0, 20, 60); agree("round Leiden", 800) }

    /** As the app does it: fixes that agree don't stop the comparison, a failure does, and there is a picture at every fix. */
    @Test fun theAppsComparisonGoesOn() {
        val maps = fixture("roads").map { it?.path }
        fun drive(c: RoadsCompared, fixes: Int, memory: RouteMemory? = null) {
            val t = RoadTracker(RoadPack.open(File(maps[0]!!))!!, marks = true, memory = memory)
            for (n in 0 until fixes) {
                val fix = TestScene.fix(-320.0 + 10 * n, 0.0, 90.0); val now = 1000L * n
                assertNotNull(c.both(t, { t.onFix(fix, nowMs = now) }) { it.onFix(fix, nowMs = now) })
            }
        }
        RoadsCompared { RustRoads.open(maps, marks = true, memory = null) }.use { drive(it, 9); assertTrue(it.line(), it.line()!!.startsWith("ENGINE: roads by Rust, 9 fixes, 0 differ from Kotlin's; ")) }
        RoadsCompared { RustRoads.open(maps, marks = true, memory = null)!!.also { it.close() } }.use { drive(it, 3); assertTrue("a broken engine", "by Kotlin" in it.line()!!) }
        RoadsCompared { null }.use { assertNull("not driven", it.line()); drive(it, 3); assertTrue("no engine", "by Kotlin" in it.line()!!) }
        // Kotlin learns the way at a junction and Rust, without a memory, doesn't: seen, though the pictures are the same.
        RoadsCompared { RustRoads.open(maps, marks = true, memory = null) }.use { drive(it, 30, RouteMemory(null)); assertTrue(it.line(), "usual ways" in it.line()!!) }
    }

    /** Rust's picture is the one drawn, "not on a mapped road" too; from its first failure on Kotlin's, which kept up all along. */
    @Test fun rustsPictureIsDrawnAndKotlinsTakesOver() {
        val maps = fixture("roads").map { it?.path }
        val t = RoadTracker(RoadPack.open(File(maps[0]!!))!!, marks = true)
        var n = 0; var kotlins: RoadAhead.Result? = null
        RoadsCompared { RustRoads.open(maps, marks = true, memory = null) }.use { c ->
            fun fix(rusts: (RustRoads, MapMatcher.Fix, Long) -> RoadAhead.Result?): RoadAhead.Result? {
                val fix = TestScene.fix(-320.0 + 10 * n, 0.0, 90.0); val now = 1000L * n++
                return c.both(t, { t.onFix(fix, nowMs = now).also { kotlins = it } }) { rusts(it, fix, now) }
            }
            var rusts: RoadAhead.Result? = null
            val works = { r: RustRoads, f: MapMatcher.Fix, now: Long -> r.onFix(f, nowMs = now).also { rusts = it } }
            repeat(3) { assertSame(fix(works), rusts); assertNotNull(rusts); assertNotSame(kotlins, rusts) }
            assertNull("Rust says: not on a mapped road", fix { _, _, _ -> null })
            assertNotNull(kotlins)
            assertSame(fix { _, _, _ -> error("broken") }, kotlins)
            assertSame("not asked again", fix(works), kotlins)
            assertTrue(c.line(), "4 fixes, 1 differ (on the map 1x) from Kotlin's, then Rust stopped and Kotlin took over" in c.line()!!)
        }
    }

    /** A map that is cut off or damaged gives no road or less of it, never a crash. */
    @Test fun damagedMapsDoNoHarm() {
        val rnd = Random(3)
        val names = listOf("roads", "land", "signals", "land", "markings", "cycle", "signs", "land", "trees", "sidewalk", "places")
        val dir = java.nio.file.Files.createTempDirectory("maps").toFile()
        try {
            repeat(60) { round ->
                val files = names.mapIndexed { i, name ->
                    val b = File(fixtures, "$name-test.bin").readBytes()
                    val bad = if (round % 3 == 0) b.copyOf(rnd.nextInt(b.size)) else b.also { x -> repeat(1 + round / 6) { x[rnd.nextInt(x.size)] = rnd.nextInt().toByte() } }
                    File(dir, "$i.bin").also { it.writeBytes(bad) }.path
                }
                RustRoads.open(files, marks = true, memory = "DMRM 1\n52005000 5007100 3 0:x\n")?.use { r ->
                    for (n in 0 until 40) r.onFix(TestScene.fix(-400.0 + 20 * n, 0.0, 90.0), nowMs = 1000L * n)
                }
            }
        } finally { dir.deleteRecursively() }
        assertNull("no road map", RustRoads.open(List(11) { null }, marks = true, memory = null))
        assertNotNull(RustRoads.open(fixture("roads").map { it?.path }, marks = true, memory = "nonsense")?.also { it.close() })
    }
}
