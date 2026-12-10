package com.daand.drivemusic.roads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The tree pack (trees-nl.bin: the traffic-lights pack's layout, magic "DMTR") read back from the fixture. */
class TreePackTest {
    private val bytes = javaClass.classLoader!!.getResourceAsStream("trees-test.bin")!!.readBytes()
    private val pack get() = TreePack.fromBytes(bytes)!!
    private val frame = LocalFrame(TestScene.LAT0, TestScene.LON0)

    private fun xy(t: TrafficSignal) = frame.eastE6(t.lonE6) to frame.northE6(t.latE6)

    @Test fun everythingIsThere() {
        // 3 single trees + a 20 x 20 park + the sampled row.
        val all = pack.signalsNear(TestScene.LAT0, TestScene.LON0, 1000.0)
        assertEquals(pack.count, all.size)
        assertTrue("trees: ${all.size}", all.size == 403 + 6)
        assertTrue(all.all { it.kind == 0 && it.facingDeg.isNaN() })
    }

    @Test fun rowsAreSampled() {
        // The 40 m row at y = 10, x = 50..90, every 8 m: 6 points +- 1 (6 here: 0, 8, ..., 40). (The park's trees are 20+ m off it.)
        val row = pack.signalsNear(TestScene.lat(10.0), TestScene.lon(70.0), 24.0)
            .map { xy(it) }.filter { Math.abs(it.second - 10.0) < 2.0 && it.first in 49.0..91.0 }
        assertTrue("row points: ${row.size}", row.size == 6)
        val xs = row.map { it.first }.sorted()
        for (k in 1 until xs.size) assertEquals(8.0, xs[k] - xs[k - 1], 0.5)
    }

    @Test fun peekMatchesReader() {
        val f = File.createTempFile("trees", ".bin").also { it.writeBytes(bytes); it.deleteOnExit() }
        val peek = TreePack.peek(f)
        assertNotNull(peek)
        assertEquals(bytes.size.toLong(), peek!!.second)
        assertNotNull(TreePack.open(f))
        val version = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(4)
        assertTrue(version in 1..1)
        // A newer format than the reader knows: not installed (peek) and not readable, no crash.
        val newer = bytes.copyOf().also { it[4] = (version + 1).toByte() }
        val nf = File.createTempFile("trees-newer", ".bin").also { it.writeBytes(newer); it.deleteOnExit() }
        assertNull(TreePack.peek(nf))
        assertNull(TreePack.fromBytes(newer))
        // Another pack's magic is not a tree pack.
        assertNull(TreePack.fromBytes(bytes.copyOf().also { it[3] = 'X'.code.toByte() }))
    }
}
