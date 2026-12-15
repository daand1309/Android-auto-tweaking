package com.daand.drivemusic.roads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The places pack (places-nl.bin, "DMPL") read back from the fixture (tools/roads/test/make_places_test_osm.py). */
class PlacePackTest {
    private val bytes = javaClass.classLoader!!.getResourceAsStream("places-test.bin")!!.readBytes()
    private val pack get() = PlacePack.fromBytes(bytes)!!
    private val frame = LocalFrame(TestScene.LAT0, TestScene.LON0)

    @Test fun namedPlacesAreThereAndUnnamedAreDropped() {
        val all = pack.placesNear(TestScene.LAT0, TestScene.LON0, 1000.0)
        assertEquals(7, pack.count)
        assertEquals(pack.count, all.size)
        val byName = all.associateBy { it.name }
        assertEquals(setOf("Test Market", "Test Fuel", "Test Charge", "Test Bakery", "Test Food", "Test Pharmacy", "Test Flowers"), byName.keys)
        assertEquals(Place.SUPERMARKET, byName["Test Market"]!!.category)
        assertEquals(Place.FUEL, byName["Test Fuel"]!!.category)
        assertEquals(Place.CHARGING, byName["Test Charge"]!!.category)
        assertEquals(Place.BAKERY, byName["Test Bakery"]!!.category)
        assertEquals(Place.FOOD, byName["Test Food"]!!.category)
        assertEquals(Place.PHARMACY, byName["Test Pharmacy"]!!.category)
        assertEquals(Place.SHOP, byName["Test Flowers"]!!.category)   // named by brand, the middle of its way
        val f = byName["Test Flowers"]!!
        assertEquals(100.0, frame.eastE6(f.lonE6), 2.0)
        assertEquals(40.0, frame.northE6(f.latE6), 1.0)
    }

    @Test fun searchIsByDistance() {
        val near = pack.placesNear(TestScene.lat(20.0), TestScene.lon(30.0), 10.0)
        assertEquals(listOf("Test Market"), near.map { it.name })
    }

    @Test fun peekMatchesReaderAndANewerVersionIsRefused() {
        val f = File.createTempFile("places", ".bin").also { it.writeBytes(bytes); it.deleteOnExit() }
        val peek = PlacePack.peek(f)
        assertNotNull(peek)
        assertEquals(bytes.size.toLong(), peek!!.second)
        assertNotNull(PlacePack.open(f))
        val version = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(4)
        assertTrue(version in 1..PlacePack.MAX_VERSION)
        val newer = bytes.copyOf().also { it[4] = (PlacePack.MAX_VERSION + 1).toByte() }
        val nf = File.createTempFile("places-newer", ".bin").also { it.writeBytes(newer); it.deleteOnExit() }
        assertNull(PlacePack.peek(nf))
        assertNull(PlacePack.fromBytes(newer))
        assertNull(PlacePack.fromBytes(bytes.copyOf().also { it[3] = 'X'.code.toByte() }))
    }

    @Test fun aNameIndexPast65535Reads() {
        val n = 70_001
        val names = (0 until n).map { "n$it".toByteArray() }
        val b = java.nio.ByteBuffer.allocate(20 + 12 + names.sumOf { 2 + it.size }).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("DMPL".toByteArray()).putInt(1).putInt(20261211).putInt(1).putInt(n)
        b.putInt(52_250_000).putInt(4_430_000).put(1).put((70_000 shr 16).toByte()).putShort((70_000 and 0xFFFF).toShort())
        names.forEach { b.putShort(it.size.toShort()).put(it) }
        assertEquals("n70000", PlacePack.fromBytes(b.array())!!.at(0).name)
    }
}
