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
}
