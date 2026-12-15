package com.daand.drivemusic.roads

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos

/** A named place from the offline places map: where it is (1e-6 deg), its [category] (see the constants) and its name. */
class Place(val latE6: Int, val lonE6: Int, val category: Int, val name: String) {
    companion object {
        const val SUPERMARKET = 1
        const val FUEL = 2
        const val CHARGING = 3
        const val FOOD = 4
        const val PHARMACY = 5
        const val BAKERY = 6
        const val SHOP = 7
    }
}

/** Anything that can say which places are around a point (the real pack, or a fake in a test). */
fun interface PlaceSource {
    fun placesNear(latDeg: Double, lonDeg: Double, radiusM: Double): List<Place>
}

/**
 * Reader for the offline places pack ("DMPL" v1), built by tools/roads/build_places.py from OpenStreetMap.
 *
 * ```
 * Header, 20 bytes, little-endian: char[4] "DMPL", u32 version = 1, u32 build date yyyymmdd, u32 count, u32 names
 * count x 12 bytes, sorted by latitude: i32 lat (1e-6 deg), i32 lon, u8 category, u8 name index bits 16-23, u16 name index bits 0-15
 * names x (u16 byte length, UTF-8)
 * ```
 * Read into memory whole (a few MB for the country).
 */
class PlacePack private constructor(buf: ByteBuffer) : PlaceSource {
    val buildDate: Int
    val count: Int
    private val lat: IntArray
    private val lon: IntArray
    private val category: ByteArray
    private val nameAt: IntArray
    private val names: Array<String>

    init {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        require(buf.capacity() >= HEADER_SIZE) { "pack too small" }
        require(String(ByteArray(4) { buf.get(it) }, Charsets.ISO_8859_1) == MAGIC) { "not a places pack" }
        require(buf.getInt(4) in 1..MAX_VERSION) { "unsupported places pack version" }
        buildDate = buf.getInt(8)
        count = buf.getInt(12)
        val nNames = buf.getInt(16)
        require(count in 0..MAX_COUNT && nNames in 0..MAX_NAMES && HEADER_SIZE.toLong() + RECORD.toLong() * count <= buf.capacity()) { "damaged places pack" }
        lat = IntArray(count); lon = IntArray(count); category = ByteArray(count); nameAt = IntArray(count)
        for (i in 0 until count) {
            val at = HEADER_SIZE + RECORD * i
            lat[i] = buf.getInt(at); lon[i] = buf.getInt(at + 4); category[i] = buf.get(at + 8); nameAt[i] = (buf.get(at + 9).toInt() and 0xFF shl 16) or (buf.getShort(at + 10).toInt() and 0xFFFF)   // byte 9 = top 8 bits
            require(i == 0 || lat[i] >= lat[i - 1]) { "places pack not sorted" }
        }
        var pos = HEADER_SIZE + RECORD * count
        names = Array(nNames) {
            require(pos + 2 <= buf.capacity())
            val len = buf.getShort(pos).toInt() and 0xFFFF
            require(pos + 2 + len <= buf.capacity()) { "damaged places pack" }
            val b = ByteArray(len)
            for (k in 0 until len) b[k] = buf.get(pos + 2 + k)
            pos += 2 + len
            String(b, Charsets.UTF_8)
        }
        require(pos == buf.capacity()) { "damaged places pack" }
    }

    fun at(i: Int) = Place(lat[i], lon[i], category[i].toInt() and 0xFF, names.getOrNull(nameAt[i]) ?: "")

    override fun placesNear(latDeg: Double, lonDeg: Double, radiusM: Double): List<Place> {
        val la = latDeg * 1e6; val lo = lonDeg * 1e6
        val dLat = radiusM / LocalFrame.M_PER_DEG * 1e6
        val dLon = radiusM / (LocalFrame.M_PER_DEG * cos(Math.toRadians(latDeg))) * 1e6
        val la0 = (la - dLat).toInt(); val la1 = (la + dLat).toInt()
        val lo0 = (lo - dLon).toInt(); val lo1 = (lo + dLon).toInt()
        var a = 0; var b = count
        while (a < b) { val m = (a + b) ushr 1; if (lat[m] < la0) a = m + 1 else b = m }
        val out = ArrayList<Place>()
        var i = a
        while (i < count && lat[i] <= la1) {
            if (lon[i] in lo0..lo1) out += at(i)
            i++
        }
        return out
    }

    companion object {
        const val MAGIC = "DMPL"
        const val HEADER_SIZE = 20
        const val RECORD = 12
        /** Raise with the reader and the builder: [peek] and the reader take the same versions. */
        const val MAX_VERSION = 1
        const val MAX_COUNT = 5_000_000
        const val MAX_NAMES = 1 shl 24

        fun open(file: File): PlacePack? = try {
            if (file.length() > 200_000_000L) null else fromBytes(file.readBytes())
        } catch (e: Exception) { null }

        fun fromBytes(bytes: ByteArray): PlacePack? = try { PlacePack(ByteBuffer.wrap(bytes)) } catch (e: Exception) { null }

        /** Build date and size without reading the whole file, or null if it is not a places pack. */
        fun peek(file: File): Pair<Int, Long>? = try {
            file.inputStream().use { input ->
                val h = ByteArray(HEADER_SIZE)
                if (input.read(h) != HEADER_SIZE) return null
                val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
                if (String(h, 0, 4, Charsets.ISO_8859_1) != MAGIC || b.getInt(4) !in 1..MAX_VERSION ||
                    HEADER_SIZE + RECORD.toLong() * b.getInt(12) > file.length()) null
                else b.getInt(8) to file.length()
            }
        } catch (e: Exception) { null }
    }
}
