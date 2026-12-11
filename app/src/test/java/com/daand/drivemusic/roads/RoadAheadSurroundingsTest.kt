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
        // On the road at x = -60 heading east. In the fixture: a tree on the centre line 40 m behind, one 4 m off the
        // road (within 6 m of the car: dropped), one at (-20, 20) (~44.7 m), two samples of the row at y = 10
        // (x = 50 and 58: ~110 and ~118 m; the next, 66, is past 120 m) and the park (160+ m off, out of reach).
        val m = MapMatcher(TestScene.pack).update(fix(-60.0, 0.4, 90.0))!!
        val r = RoadAhead.compute(TestScene.pack, m, null, trees = trees)
        val f = LocalFrame(m.lat, m.lon)
        fun from(x: Double, y: Double) = hypot(f.east(TestScene.lon(x)), f.north(TestScene.lat(y)))
        val expected = listOf(from(58.0, 10.0), from(50.0, 10.0), from(-20.0, 20.0), from(-100.0, 0.0))   // far to near
            .filter { it <= RoadAhead.TREES_M }
        val d = (0 until r.trees.size / 2).map { hypot(r.trees[2 * it], r.trees[2 * it + 1]).toDouble() }
        assertEquals("every tree in range: $d", expected.size, d.size)
        assertTrue("at least the two near ones", d.size >= 2)
        assertTrue("size within 600 floats", r.trees.size <= 600)
        for ((got, want) in d.zip(expected)) assertEquals(want, got, 1.0)       // also: far to near (the car frame sits ~1 m off the road's middle, in its lane)
        assertEquals(44.7, from(-20.0, 20.0), 0.1)
        // Without the clearance the tree 4 m off the road would be in the list: it is within 6 m of the car.
        val inRange = trees.signalsNear(m.lat, m.lon, RoadAhead.TREES_M)
        assertEquals(expected.size + 1, inRange.size)
        assertTrue(inRange.any { hypot(f.eastE6(it.lonE6), f.northE6(it.latE6)) < RoadAhead.TREE_CLEAR_M })
        assertTrue("none within ${RoadAhead.TREE_CLEAR_M} m", d.all { it >= RoadAhead.TREE_CLEAR_M })
        assertEquals(0, RoadAhead.compute(TestScene.pack, m, null).trees.size)   // no tree map: none
    }

    @Test fun treesAreCappedAtTheNearest() {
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

    @Test fun placesAreCappedAtTheNearestWithinRange() {
        // 400 places on a grid east of the car; one 3 m from it (inside the clear zone), some past 150 m: the nearest 40 stay, nearest first.
        val m = MapMatcher(TestScene.pack).update(fix(-100.0, 0.4, 90.0))!!
        val grid = PlaceSource { _, _, _ ->
            (0 until 20).flatMap { i -> (0 until 20).map { j -> Place(la(8.0 + 9.0 * j), lo(-100.0 + 8.0 + 9.0 * i), Place.SHOP, "p$i-$j") } } +
                Place(la(2.0), lo(-100.0), Place.FUEL, "too close")
        }
        val r = RoadAhead.compute(TestScene.pack, m, null, places = grid)
        assertEquals(RoadAhead.MAX_PLACES, r.places.size)
        val d = r.places.map { hypot(it.x, it.y).toDouble() }
        assertTrue("nearest first: ${d.take(5)}", d.zipWithNext().all { (a, b) -> a <= b })
        assertTrue(d.all { it in RoadAhead.PLACE_CLEAR_M..RoadAhead.PLACES_M })
        assertTrue(r.places.none { it.name == "too close" })
        // Fewer in reach than the cap: only those within 150 m.
        val far = PlaceSource { _, _, _ -> listOf(Place(la(10.0), lo(-100.0 + 100.0), Place.SHOP, "in"), Place(la(10.0), lo(-100.0 + 400.0), Place.SHOP, "out")) }
        assertEquals(listOf("in"), RoadAhead.compute(TestScene.pack, m, null, places = far).places.map { it.name })
        assertTrue(RoadAhead.compute(TestScene.pack, m, null).places.isEmpty())   // no places map: none
    }

    private fun la(y: Double) = Math.round(TestScene.lat(y) * 1e6).toInt()
    private fun lo(x: Double) = Math.round(TestScene.lon(x) * 1e6).toInt()
}
