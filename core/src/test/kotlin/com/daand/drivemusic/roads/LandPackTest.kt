package com.daand.drivemusic.roads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The land pack (land-nl.bin: the buildings pack's format, the height byte = kind) read back from the Task-1 fixture. */
class LandPackTest {
    private val bytes = javaClass.classLoader!!.getResourceAsStream("land-test.bin")!!.readBytes()
    private val pack get() = BuildingPack.fromBytes(bytes)!!

    private fun near(x: Double, y: Double, r: Double) = pack.buildingsNear(TestScene.lat(y), TestScene.lon(x), r)

    @Test fun kindsReadBack() {
        val pond = near(32.0, 27.0, 15.0)
        assertEquals(listOf(1), pond.map { it.kind })
        assertEquals(listOf(2), near(-90.0, 50.0, 15.0).map { it.kind })
        assertEquals(listOf(3), near(-200.0, -80.0, 15.0).map { it.kind })
    }

    @Test fun aLakeIsOnePiecePerTile() {
        val f = LocalFrame(TestScene.LAT0, TestScene.LON0)
        val lake = near(205.0, 110.0, 80.0).filter { it.kind == 1 }
        assertEquals(2, lake.size)
        val tileLon = 15000
        // A piece belongs to the tile its middle is in and ends at the tile's border (a point on the border may sit on either side).
        val tiles = lake.map { b -> b.centreLonE6 / tileLon }
        assertEquals(2, tiles.toSet().size)
        for ((b, t) in lake.zip(tiles)) assertTrue("a piece stays in its tile", b.lonE6.all { it in t * tileLon..(t + 1) * tileLon })
        assertTrue(lake.all { f.northE6(it.latE6[0]) in 55.0..165.0 })
    }

    @Test fun peekMatchesReader() {
        val f = File.createTempFile("land", ".bin").also { it.writeBytes(bytes); it.deleteOnExit() }
        val peek = BuildingPack.peek(f)
        assertNotNull(peek)
        assertEquals(bytes.size.toLong(), peek!!.second)
        assertNotNull(BuildingPack.open(f))
        val version = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(4)
        assertTrue(version in 1..1)
        // A newer format than the reader knows: not installed (peek) and not readable, no crash.
        val newer = bytes.copyOf().also { it[4] = (version + 1).toByte() }
        val nf = File.createTempFile("land-newer", ".bin").also { it.writeBytes(newer); it.deleteOnExit() }
        assertNull(BuildingPack.peek(nf))
        assertNull(BuildingPack.fromBytes(newer))
    }
}
