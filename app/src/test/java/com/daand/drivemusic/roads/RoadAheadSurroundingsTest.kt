package com.daand.drivemusic.roads

import com.daand.drivemusic.roads.TestScene.fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** Water, green and woods round the car on the test road, from the land fixture (same origin as the test scene). */
class RoadAheadSurroundingsTest {
    private val land = BuildingPack.fromBytes(javaClass.classLoader!!.getResourceAsStream("land-test.bin")!!.readBytes())!!

    @Test fun landLandsInTheCarFrame() {
        // Driving east along y = 0 at x = -100: the park (centre -90, 50) is just ahead-left, the pond (32, 27) 130 m on,
        // the wood 100+ m behind, the lake (centres ~200 m east) and the meadow (500 m off) out of reach.
        val m = MapMatcher(TestScene.pack).update(fix(-100.0, 0.4, 90.0))!!
        val r = RoadAhead.compute(TestScene.pack, m, null, land = land)
        assertTrue("water ahead: ${r.land.water.size}", r.land.water.isNotEmpty())
        assertEquals(2, r.land.water.size)                 // the pond and the ditch strip; the lake's pieces and the canal are > 200 m off
        assertEquals(1, r.land.green.size)                 // the park; the meadow is > 200 m off
        assertEquals(1, r.land.wood.size)
        val all = r.land.water + r.land.green + r.land.wood
        for (a in all) for (i in 0 until a.size / 2) {
            // Within the radius plus the piece's own size (the nearest-first test is on a piece's middle).
            assertTrue("point ${a[2 * i]}, ${a[2 * i + 1]} too far", hypot(a[2 * i], a[2 * i + 1]) <= RoadAhead.LAND_RADIUS_M + 80.0)
        }
        // The nearest water is the ditch (centre 100 m on, 80 m to the south = the car's right: x negative, y negative).
        assertTrue(r.land.water[0].let { w -> (0 until w.size / 2).all { w[2 * it + 1] < 0f } })
        assertEquals(0, RoadAhead.compute(TestScene.pack, m, null).land.count)   // no land map: none
    }

    @Test fun landIsCappedAndTheNearestPiecesStay() {
        // 200 water pieces at 1 m steps east of the car's position, nearest first as the real pack returns them.
        val m = MapMatcher(TestScene.pack).update(fix(-100.0, 0.4, 90.0))!!
        val many = BuildingSource { _, _, _ ->
            (0 until 200).map { k ->
                val x = -100.0 + 5.0 + k   // 5 .. 204 m east of the car
                Building(intArrayOf(la(1.0), la(1.0), la(3.0)), intArrayOf(lo(x), lo(x + 1.0), lo(x)), 0.5f)
            }
        }
        val r = RoadAhead.compute(TestScene.pack, m, null, land = many)
        assertEquals(RoadAhead.MAX_LAND, r.land.count)
        val xs = r.land.water.map { a -> -a[1] }   // metres ahead of the car
        assertTrue("nearest kept: ${xs.min()}", xs.min() < 7f)
        assertTrue("farthest dropped: ${xs.max()}", xs.max() < 160f)
    }

    private val trees = TreePack.fromBytes(javaClass.classLoader!!.getResourceAsStream("trees-test.bin")!!.readBytes())!!

    @Test fun treesNearestCappedAndClearOfTheCar() {
        // On the road at x = -60: the tree 4 m off the road is within 6 m (dropped), the one on the centre line 40 m
        // behind and the one 20 m off, 40 m ahead-ish, stay; the park (160+ m) and the row (110+ m) ... row end in reach.
        val m = MapMatcher(TestScene.pack).update(fix(-60.0, 0.4, 90.0))!!
        val r = RoadAhead.compute(TestScene.pack, m, null, trees = trees)
        assertTrue("size ${r.trees.size}", r.trees.size in 4..600)
        val d = (0 until r.trees.size / 2).map { hypot(r.trees[2 * it], r.trees[2 * it + 1]) }
        assertTrue("none within ${RoadAhead.TREE_CLEAR_M} m: ${d.min()}", d.all { it >= RoadAhead.TREE_CLEAR_M })
        assertTrue("far to near: $d", d.zipWithNext().all { (a, b) -> a >= b })
        assertTrue("the 40 m and 20 m trees are in: $d", d.any { Math.abs(it - 40.0) < 2.0 } && d.any { Math.abs(it - 40.0) < 8.0 })
        assertEquals(0, RoadAhead.compute(TestScene.pack, m, null).trees.size)   // no tree map: none
    }

    @Test fun treesAreCappedAtTheNearest300() {
        // 400 trees on a 5 m grid east of the car, 8..: only the nearest 300 stay, drawn far to near.
        val m = MapMatcher(TestScene.pack).update(fix(-100.0, 0.4, 90.0))!!
        val grid = SignalSource { _, _, _ ->
            (0 until 20).flatMap { i -> (0 until 20).map { j -> TrafficSignal(la(8.0 + 4.0 * j), lo(-100.0 + 8.0 + 4.0 * i), 0, Float.NaN) } }
        }
        val r = RoadAhead.compute(TestScene.pack, m, null, trees = grid)
        assertEquals(2 * RoadAhead.MAX_TREES, r.trees.size)
        val d = (0 until r.trees.size / 2).map { hypot(r.trees[2 * it], r.trees[2 * it + 1]) }
        assertTrue("far to near: ${d.take(5)}", d.zipWithNext().all { (a, b) -> a >= b })
        assertTrue(d.all { it <= RoadAhead.TREES_M && it >= RoadAhead.TREE_CLEAR_M })
        // The nearest tree (8 m east, 8 m north-ish) is kept: the cap drops the far end.
        assertTrue("nearest kept: ${d.last()}", d.last() < 15.0)
    }

    private fun la(y: Double) = Math.round(TestScene.lat(y) * 1e6).toInt()
    private fun lo(x: Double) = Math.round(TestScene.lon(x) * 1e6).toInt()
}
