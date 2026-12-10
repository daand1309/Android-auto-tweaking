package com.daand.drivemusic.roads

import com.daand.drivemusic.roads.TestScene.fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** Road markings round the car ([RoadAhead.compute] with marks on) on the invented scene, and the markings pack. */
class MarkingsTest {
    private fun ahead(x: Double, y: Double, bearing: Double, markings: SignalSource? = null, marks: Boolean = true): RoadAhead.Result {
        val m = MapMatcher(TestScene.pack).update(fix(x, y, bearing))!!
        return RoadAhead.compute(TestScene.pack, m, marks = marks, markings = markings)
    }

    /** Middle of a polygon (car frame: x = left, y negative = ahead). */
    private fun mid(a: FloatArray): Pair<Float, Float> {
        var x = 0f; var y = 0f
        for (i in 0 until a.size / 2) { x += a[2 * i]; y += a[2 * i + 1] }
        return x / (a.size / 2) to y / (a.size / 2)
    }

    private fun point(x: Double, y: Double, kind: Int, facing: Float = Float.NaN) =
        TrafficSignal((TestScene.lat(y) * 1e6).toInt(), (TestScene.lon(x) * 1e6).toInt(), kind, facing)

    @Test fun offWhenNotWanted() {
        assertSame(MarksAround.NONE, ahead(-300.0, 0.0, 90.0, marks = false).marks)
    }

    @Test fun cycleAndBusLanesRunAlongTheRoad() {
        // CURVE: cycleway:both=lane, busway:right=lane. Driving east on it, its drawing direction.
        val m = ahead(-300.0, 0.0, 90.0).marks
        // A cycle strip each side of the road (6 m wide, the car 1.5 m right of the middle: x = left).
        assertEquals(2, m.cycle.size)
        val xs = m.cycle.map { mid(it).first }.sorted()
        assertEquals(-0.9f, xs[0], 0.2f)   // right edge of the road, 1.2 m wide
        assertEquals(3.9f, xs[1], 0.2f)
        // The strips run the whole near part of the way, from 100 m behind to 100 m ahead (vertices -400, -200, 0).
        assertTrue(m.cycle.all { a -> (0 until a.size / 2).any { a[2 * it + 1] > 99f } && (0 until a.size / 2).any { a[2 * it + 1] < -99f } })
        // The bus lane: no room for it beside a cycle lane on a 6 m road, so not painted.
        assertTrue(m.bus.isEmpty())
        assertTrue(m.cycleShared.isEmpty())
    }

    @Test fun laneArrowsBeforeTheEndOfTheWay() {
        // CURVE's backward lanes ("through;right") end at its start, (-400, 0): 100 m behind a car driving east,
        // on the north half of the road (the car's left).
        val m = ahead(-300.0, 0.0, 90.0).marks
        val behind = m.white.map { mid(it) }.filter { it.second in 80f..100f }
        assertTrue("arrows painted there", behind.size >= 4)
        assertTrue("in the other direction's lanes", behind.all { it.first > 0f })
    }

    @Test fun motorwayGetsItsHardShoulder() {
        val m = ahead(1000.0, -200.0, 0.0).marks
        assertTrue(m.shoulder.isNotEmpty())
        // shoulder=right on a road drawn northwards, driven northwards: on the car's right.
        assertTrue(m.shoulder.all { mid(it).first < 0f })
    }

    @Test fun everyRoundaboutEntryGetsSharksTeeth() {
        // Driving west towards the roundabout at (-1000, 0) (R = 20 m) on its east arm: teeth just before it.
        val m = ahead(-880.0, 0.0, 270.0).marks
        val teeth = m.white.filter { it.size == 6 }
        assertTrue(teeth.isNotEmpty())
        val ys = teeth.map { -mid(it).second }
        // About 98 m ahead (the arm meets the ring 100 m on, the teeth clear of the ring's half width + 1 m).
        assertTrue("east arm's teeth: $ys", ys.any { it in 90f..100f })
        // Only on the half of the road coming in (the car's right: x < 0 plus the lane offset).
        val eastArm = teeth.filter { -mid(it).second in 90f..100f }
        assertTrue(eastArm.all { mid(it).first < 1f })
    }

    @Test fun zebraAndGiveWayFromTheMarkingsMap() {
        val pack = SignalSource { _, _, _ ->
            listOf(point(-250.0, 0.0, RoadMarks.ZEBRA),
                // On SIDE (north from the T at (-200, 0)), for traffic heading south to the junction.
                point(-200.0, 30.0, RoadMarks.GIVE_WAY, 180f))
        }
        val m = ahead(-300.0, 0.0, 90.0, pack).marks
        val bars = m.white.filter { it.size == 8 && mid(it).second in -52f..-48f }
        assertTrue("zebra bars across the road", bars.size >= 5)
        val teeth = m.white.filter { it.size == 6 && hypot(mid(it).first - 30f, mid(it).second + 100f) < 8f }
        assertTrue("give-way teeth on the side road", teeth.size >= 2)
    }

    @Test fun aGiveWayOnTheJunctionPointIsPulledBackClearOfTheRoad() {
        // Mapped on the T's point itself, no direction: on SIDE, which way traffic goes is towards the junction;
        // the teeth stand clear of CURVE's half width.
        val pack = SignalSource { _, _, _ -> listOf(point(-200.0, 0.4, RoadMarks.GIVE_WAY)) }
        val m = ahead(-300.0, 0.0, 90.0, pack).marks
        val teeth = m.white.filter { it.size == 6 && mid(it).second in -106f..-94f }
        assertTrue(teeth.isNotEmpty())
        // On SIDE, north of CURVE (x = left), not in the middle of the junction.
        assertTrue(teeth.all { mid(it).first > 4f })
    }

    @Test fun cyclePathsBesideTheRoad() {
        // cycle-test.bin (the same scene, --cycleways): a fietspad 8 m south of CURVE, a designated path at x = 560.
        val bytes = TestScene::class.java.getResourceAsStream("/cycle-test.bin")!!.use { it.readBytes() }
        assertTrue("a road-pack reader doesn't take it", RoadPack.fromBytes(bytes) == null)
        val cycles = RoadPack.fromBytes(bytes, magic = RoadPack.CYCLE_MAGIC)!!
        assertEquals(2, cycles.waysNear(TestScene.LAT0, TestScene.LON0, 2000.0).size)
        assertTrue(cycles.waysNear(TestScene.LAT0, TestScene.LON0, 2000.0).all { it.cls == RoadWay.CYCLE })
        val m = MapMatcher(TestScene.pack).update(fix(-300.0, 0.0, 90.0))!!
        val r = RoadAhead.compute(TestScene.pack, m, cycleways = cycles)
        // Without road markings asked for: only the cycle path, on the car's right (south), 2.5 m wide.
        assertTrue(r.marks.white.isEmpty() && r.marks.cycle.isEmpty())
        assertEquals(1, r.marks.cyclePath.size)
        val xs = r.marks.cyclePath[0].let { a -> (0 until a.size / 2).map { a[2 * it] } }
        // 8 m south of the road's middle, the car 1.5 m right of it: x (left) about -6.5, 1.25 m either side.
        assertEquals(-6.5f, (xs.min() + xs.max()) / 2, 0.3f)
        assertEquals(2.5f, xs.max() - xs.min(), 0.2f)
        // And the road map's own pack never has them (cycle paths aren't roads to match a car to).
        assertTrue(TestScene.pack.waysNear(TestScene.LAT0, TestScene.LON0, 2000.0).none { it.cls == RoadWay.CYCLE })
    }

    @Test fun sidewalksBesideTheRoad() {
        // sidewalk-test.bin: one 6 m north of CURVE (no width: 1.8 m strip), one 5 m south (width 2 m); a private one dropped.
        val bytes = TestScene::class.java.getResourceAsStream("/sidewalk-test.bin")!!.use { it.readBytes() }
        val walks = RoadPack.fromBytes(bytes, magic = RoadPack.SIDEWALK_MAGIC)!!
        val m = MapMatcher(TestScene.pack).update(fix(-300.0, 0.0, 90.0))!!
        val r = RoadAhead.compute(TestScene.pack, m, sidewalks = walks)
        assertTrue(r.marks.white.isEmpty() && r.marks.cyclePath.isEmpty())
        assertEquals(2, r.marks.sidewalk.size)
        // (x left, width) of each strip, left one first; the car sits 1.5 m right of the road's middle.
        val strips = r.marks.sidewalk.map { a -> (0 until a.size / 2).map { a[2 * it] }.let { xs -> (xs.min() + xs.max()) / 2 to xs.max() - xs.min() } }
            .sortedByDescending { it.first }
        assertEquals(7.5f, strips[0].first, 0.3f); assertEquals(1.8f, strips[0].second, 0.2f)
        assertEquals(-3.5f, strips[1].first, 0.3f); assertEquals(2.0f, strips[1].second, 0.2f)
        // No sidewalk map: none; and the road map never holds them.
        assertTrue(RoadAhead.compute(TestScene.pack, m).marks.sidewalk.isEmpty())
        assertTrue(TestScene.pack.waysNear(TestScene.LAT0, TestScene.LON0, 2000.0).none { it.cls == RoadWay.SIDEWALK })
    }

    @Test fun theMarkingsPackReads() {
        val bytes = TestScene::class.java.getResourceAsStream("/markings-test.bin")!!.use { it.readBytes() }
        val p = RoadMarks.fromBytes(bytes)
        assertNotNull(p)
        val all = p!!.signalsNear(TestScene.LAT0, TestScene.LON0, 1000.0)
        assertEquals(4, all.size)
        assertEquals(listOf(RoadMarks.ZEBRA, RoadMarks.ZEBRA, RoadMarks.GIVE_WAY, RoadMarks.STOP), all.map { it.kind }.sorted())
        assertEquals(180f, all.first { it.kind == RoadMarks.GIVE_WAY }.facingDeg, 0.01f)
        // A traffic-lights reader doesn't take it (other magic).
        assertTrue(SignalPack.fromBytes(bytes) == null)
    }
}
