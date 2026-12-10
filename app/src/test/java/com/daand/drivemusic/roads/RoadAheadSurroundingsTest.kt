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

    private fun la(y: Double) = Math.round(TestScene.lat(y) * 1e6).toInt()
    private fun lo(x: Double) = Math.round(TestScene.lon(x) * 1e6).toInt()
}
