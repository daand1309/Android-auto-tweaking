package com.daand.drivemusic.roads

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos

/**
 * A road sign from the offline traffic-signs map: where it stands (1e-6 deg), its [code] (see the constants), the
 * direction of travel it is for ([facingDeg], clockwise from north), an A1's speed ([value] km/h, 0 = not known) and
 * the place on an H1 / H2 / municipality-border sign ([text]).
 */
class RoadSign(val latE6: Int, val lonE6: Int, val code: Int, val facingDeg: Float, val value: Int, val text: String?) {
    companion object {
        const val SPEED = 1          // A1
        const val PRIORITY = 2       // B1
        const val PRIORITY_END = 3   // B2
        const val GIVE_WAY = 4       // B6
        const val STOP = 5           // B7
        const val NO_ENTRY = 6       // C2
        const val NO_PARKING = 7     // E1
        const val PARKING = 8        // E4
        const val TOWN = 9           // H1: built-up area begins
        const val TOWN_END = 10      // H2
        const val BORDER = 20        // into another municipality
    }
}

/** Anything that can say which road signs are around a point (the real pack, or a fake in a test). */
fun interface SignSource {
    fun signsNear(latDeg: Double, lonDeg: Double, radiusM: Double): List<RoadSign>
}

/**
 * Reader for the offline traffic-signs pack ("DMTS" v1), built by tools/roads/build_signs.py from NDW's national
 * traffic-sign database and PDOK's municipality borders.
 *
 * ```
 * Header, 20 bytes, little-endian
 *    0  char[4] magic "DMTS"
 *    4  u32     version = 1
 *    8  u32     build date, yyyymmdd
 *   12  u32     count
 *   16  u32     names
 * count x 12 bytes, sorted by latitude then longitude:
 *   i32 lat (1e-6 deg), i32 lon, u8 code, u8 facing (1.5 degree steps, 0..239),
 *   u16 value (A1: km/h; H1, H2, border: the index of the name)
 * names x (u16 byte length, UTF-8)
 * ```
 * A few MB for the whole country: read into memory whole.
 */
class SignPack private constructor(buf: ByteBuffer) : SignSource {
    val buildDate: Int
    val count: Int
    private val lat: IntArray
    private val lon: IntArray
    private val code: ByteArray
    private val facing: ByteArray
    private val value: ShortArray
    private val names: Array<String>

    init {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        require(buf.capacity() >= HEADER_SIZE) { "pack too small" }
        require(String(ByteArray(4) { buf.get(it) }, Charsets.ISO_8859_1) == MAGIC) { "not a traffic-signs pack" }
        require(buf.getInt(4) == 1) { "unsupported traffic-signs pack version" }
        buildDate = buf.getInt(8)
        count = buf.getInt(12)
        val nNames = buf.getInt(16)
        require(count in 0..MAX_COUNT && nNames in 0..MAX_NAMES && HEADER_SIZE.toLong() + RECORD.toLong() * count <= buf.capacity()) { "damaged traffic-signs pack" }
        lat = IntArray(count); lon = IntArray(count); code = ByteArray(count); facing = ByteArray(count); value = ShortArray(count)
        for (i in 0 until count) {
            val at = HEADER_SIZE + RECORD * i
            lat[i] = buf.getInt(at); lon[i] = buf.getInt(at + 4); code[i] = buf.get(at + 8); facing[i] = buf.get(at + 9)
            value[i] = buf.getShort(at + 10)
            require(i == 0 || lat[i] >= lat[i - 1]) { "traffic-signs pack not sorted" }
        }
        var pos = HEADER_SIZE + RECORD * count
        names = Array(nNames) {
            require(pos + 2 <= buf.capacity())
            val len = buf.getShort(pos).toInt() and 0xFFFF
            require(pos + 2 + len <= buf.capacity()) { "damaged traffic-signs pack" }
            val b = ByteArray(len)
            for (k in 0 until len) b[k] = buf.get(pos + 2 + k)
            pos += 2 + len
            String(b, Charsets.UTF_8)
        }
        require(pos == buf.capacity()) { "damaged traffic-signs pack" }
    }

    fun at(i: Int): RoadSign {
        val c = code[i].toInt() and 0xFF
        val v = value[i].toInt() and 0xFFFF
        val named = c == RoadSign.TOWN || c == RoadSign.TOWN_END || c == RoadSign.BORDER
        return RoadSign(lat[i], lon[i], c, (facing[i].toInt() and 0xFF) * 1.5f, if (named) 0 else v, if (named) names.getOrNull(v) else null)
    }

    override fun signsNear(latDeg: Double, lonDeg: Double, radiusM: Double): List<RoadSign> {
        val la = latDeg * 1e6; val lo = lonDeg * 1e6
        val dLat = radiusM / LocalFrame.M_PER_DEG * 1e6
        val dLon = radiusM / (LocalFrame.M_PER_DEG * cos(Math.toRadians(latDeg))) * 1e6
        val la0 = (la - dLat).toInt(); val la1 = (la + dLat).toInt()
        val lo0 = (lo - dLon).toInt(); val lo1 = (lo + dLon).toInt()
        var a = 0; var b = count
        while (a < b) { val m = (a + b) ushr 1; if (lat[m] < la0) a = m + 1 else b = m }
        val out = ArrayList<RoadSign>()
        var i = a
        while (i < count && lat[i] <= la1) {
            if (lon[i] in lo0..lo1) out += at(i)
            i++
        }
        return out
    }

    companion object {
        const val MAGIC = "DMTS"
        const val HEADER_SIZE = 20
        const val RECORD = 12
        const val MAX_COUNT = 5_000_000
        const val MAX_NAMES = 100_000

        fun open(file: File): SignPack? = try {
            if (file.length() > 200_000_000L) null else fromBytes(file.readBytes())
        } catch (e: Exception) { null }

        fun fromBytes(bytes: ByteArray): SignPack? = try { SignPack(ByteBuffer.wrap(bytes)) } catch (e: Exception) { null }

        /** Build date and size without reading the whole file, or null if it is not a traffic-signs pack. */
        fun peek(file: File): Pair<Int, Long>? = try {
            file.inputStream().use { input ->
                val h = ByteArray(HEADER_SIZE)
                if (input.read(h) != HEADER_SIZE) return null
                val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
                if (String(h, 0, 4, Charsets.ISO_8859_1) != MAGIC || b.getInt(4) != 1 ||
                    HEADER_SIZE + RECORD.toLong() * b.getInt(12) > file.length()) null
                else b.getInt(8) to file.length()
            }
        } catch (e: Exception) { null }
    }
}
