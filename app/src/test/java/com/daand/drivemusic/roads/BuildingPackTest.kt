package com.daand.drivemusic.roads

import com.daand.drivemusic.roads.TestScene.fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater

/** The buildings pack (DMRB v1, tools/roads/build_buildings.py) read back, and buildings round the car on the test road. */
class BuildingPackTest {
    private val step = 4
    private val tileLat = 10000
    private val tileLon = 15000

    /** A square building [sizeM] across with its south-west corner at (x, y) metres from the test scene's origin. */
    private fun square(x: Double, y: Double, sizeM: Double): List<IntArray> = listOf(
        doubleArrayOf(x, y), doubleArrayOf(x + sizeM, y), doubleArrayOf(x + sizeM, y + sizeM), doubleArrayOf(x, y + sizeM),
    ).map { (px, py) -> intArrayOf(Math.round(TestScene.lat(py) * 1e6 / step).toInt(), Math.round(TestScene.lon(px) * 1e6 / step).toInt()) }

    private fun varint(o: ByteArrayOutputStream, v: Int) { var n = v; while (n >= 0x80) { o.write((n and 0x7F) or 0x80); n = n ushr 7 }; o.write(n) }
    private fun zz(n: Int) = (n shl 1) xor (n shr 31)

    /** Writes a pack the way build_buildings.py does: each building in the tile its middle is in. */
    private fun pack(buildings: List<Pair<List<IntArray>, Int>>): ByteArray {
        val tiles = sortedMapOf<Int, MutableList<Pair<List<IntArray>, Int>>>()
        for (b in buildings) {
            val la = b.first.sumOf { it[0] } * step / b.first.size; val lo = b.first.sumOf { it[1] } * step / b.first.size
            tiles.getOrPut(((la / tileLat) shl 16) or (lo / tileLon)) { ArrayList() } += b
        }
        val blobs = tiles.map { (key, list) ->
            val raw = ByteArrayOutputStream()
            varint(raw, list.size)
            var pla = (key ushr 16) * tileLat / step; var plo = (key and 0xFFFF) * tileLon / step
            for ((pts, hh) in list) {
                varint(raw, pts.size); raw.write(hh)
                varint(raw, zz(pts[0][0] - pla)); varint(raw, zz(pts[0][1] - plo))
                pla = pts[0][0]; plo = pts[0][1]
                for (i in 1 until pts.size) { varint(raw, zz(pts[i][0] - pts[i - 1][0])); varint(raw, zz(pts[i][1] - pts[i - 1][1])) }
            }
            val d = Deflater(9); d.setInput(raw.toByteArray()); d.finish()
            val out = ByteArrayOutputStream(); val buf = ByteArray(4096)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            key to out.toByteArray()
        }
        val head = ByteBuffer.allocate(48 + 12 * blobs.size).order(ByteOrder.LITTLE_ENDIAN)
        head.put("DMRB".toByteArray()).putInt(1).putInt(20261204)
        head.putInt(51_000_000).putInt(4_000_000).putInt(53_000_000).putInt(6_000_000)
        head.putInt(tileLat).putInt(tileLon).putInt(blobs.size).putInt(buildings.size).putInt(step)
        var off = 48 + 12 * blobs.size
        for ((k, b) in blobs) { head.putInt(k).putInt(off).putInt(b.size); off += b.size }
        val all = ByteArrayOutputStream(); all.write(head.array()); blobs.forEach { all.write(it.second) }
        return all.toByteArray()
    }

    @Test fun buildingsComeBackNearestFirstWithTheirHeight() {
        val p = BuildingPack.fromBytes(pack(listOf(square(20.0, 20.0, 10.0) to 17, square(-80.0, 5.0, 12.0) to 60, square(900.0, 0.0, 10.0) to 10)))!!
        assertEquals(20261204, p.buildDate)
        assertEquals(3, p.buildingCount)
        val near = p.buildingsNear(TestScene.LAT0, TestScene.LON0, 200.0)
        assertEquals(2, near.size)                                   // the one 900 m away is out of reach
        assertEquals(8.5f, near[0].heightM, 0.01f)                    // 17 half metres
        assertEquals(30f, near[1].heightM, 0.01f)
        assertEquals(4, near[0].size)
        // Stored to the 4e-6 degree step: within half a metre of where it was.
        val f = LocalFrame(TestScene.LAT0, TestScene.LON0)
        assertEquals(20.0, f.eastE6(near[0].lonE6[0]), 0.5); assertEquals(20.0, f.northE6(near[0].latE6[0]), 0.5)
        assertEquals(30.0, f.eastE6(near[0].lonE6[2]), 0.5); assertEquals(30.0, f.northE6(near[0].latE6[2]), 0.5)
    }

    @Test fun notAPackOrADamagedTileIsNoCrash() {
        assertNull(BuildingPack.fromBytes(ByteArray(10)))
        assertNull(BuildingPack.fromBytes(ByteArray(48).also { "DMRP".toByteArray().copyInto(it) }))   // a road pack is not a buildings pack
        val good = pack(listOf(square(20.0, 20.0, 10.0) to 17))
        val broken = good.copyOf().also { for (i in 60 + 12 until it.size) it[i] = 0x55 }
        assertEquals(emptyList<Building>(), BuildingPack.fromBytes(broken)!!.buildingsNear(TestScene.LAT0, TestScene.LON0, 200.0))
    }

    @Test fun roadAheadPutsTheBuildingsInTheCarFrame() {
        // Driving east along the test road at y = 0: a house 20-30 m north (the car's left) and 40-50 m ahead.
        val src = BuildingPack.fromBytes(pack(listOf(square(-260.0, 20.0, 10.0) to 17)))!!
        val m = MapMatcher(TestScene.pack).update(fix(-300.0, 0.4, 90.0))!!
        val r = RoadAhead.compute(TestScene.pack, m, null, buildings = src)
        assertEquals(1, r.buildings.size)
        val b = r.buildings[0]
        val xs = (0 until b.pts.size / 2).map { b.pts[2 * it] }; val ys = (0 until b.pts.size / 2).map { b.pts[2 * it + 1] }
        // x positive = left, plus the shift to the car's lane (1.5 m on this road); y negative = ahead.
        assertTrue("left of the car: $xs", xs.all { it > 20f && it < 33f })
        assertTrue("ahead of the car: $ys", ys.all { it < -38f && it > -52f })
        assertEquals(8.5f, b.heightM, 0.01f)
        assertTrue(RoadAhead.compute(TestScene.pack, m, null).buildings.isEmpty())   // no buildings map: none
    }

    @Test fun carParksComeOutFlatOnTheGroundRoundTheCar() {
        // The car parks map is the same format, height 0: a car park 20-50 m north, 40-70 m ahead.
        val parks = BuildingPack.fromBytes(pack(listOf(square(-260.0, 20.0, 30.0) to 0)))!!
        val m = MapMatcher(TestScene.pack).update(fix(-300.0, 0.4, 90.0))!!
        val r = RoadAhead.compute(TestScene.pack, m, null, parking = parks)
        assertEquals(1, r.parking.size)
        assertTrue("no buildings from a car parks map", r.buildings.isEmpty())
        val xs = (0 until r.parking[0].size / 2).map { r.parking[0][2 * it] }
        assertTrue("left of the car: $xs", xs.all { it > 20f && it < 53f })
        assertTrue(RoadAhead.compute(TestScene.pack, m, null).parking.isEmpty())   // no car parks map: none
    }
}
