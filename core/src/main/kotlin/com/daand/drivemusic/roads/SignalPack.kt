package com.daand.drivemusic.roads

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.hypot

/**
 * A traffic light from the offline traffic-lights map: where it stands (1e-6 deg), [kind] ([JUNCTION] or
 * [CROSSING], lights for a pedestrian crossing) and the direction of travel it is for ([facingDeg], clockwise
 * from north), NaN when it is for every direction or not known.
 */
class TrafficSignal(val latE6: Int, val lonE6: Int, val kind: Int, val facingDeg: Float) {
    companion object {
        const val JUNCTION = 0
        const val CROSSING = 1
    }
}

/** Anything that can say which traffic lights are around a point (the real pack, or a fake in a test). */
fun interface SignalSource {
    /** Traffic lights within [radiusM] metres of the point (any order). */
    fun signalsNear(latDeg: Double, lonDeg: Double, radiusM: Double): List<TrafficSignal>
}

/**
 * Reader for the offline traffic-lights pack ("DMTL" v1), built by tools/roads/build_signals.py. Only where the
 * lights are: their live state (red / green) is not public in the Netherlands.
 *
 * ```
 * Header, 20 bytes, little-endian
 *    0  char[4] magic "DMTL"
 *    4  u32     version = 1
 *    8  u32     build date, yyyymmdd
 *   12  u32     count
 *   16  u32     reserved
 * count x 10 bytes, sorted by latitude then longitude:
 *   i32 lat (1e-6 deg), i32 lon (1e-6 deg), u8 kind (0 junction, 1 pedestrian crossing),
 *   u8 facing in 1.5 degree steps clockwise from north (0..239), 255 = every direction / unknown
 * ```
 * Small (the whole of the Netherlands is a few hundred KB), so it is read into memory whole.
 */
class SignalPack private constructor(buf: ByteBuffer, magic: String = MAGIC) : SignalSource {
    val buildDate: Int
    val count: Int
    private val lat: IntArray
    private val lon: IntArray
    private val kind: ByteArray
    private val facing: ByteArray

    init {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        require(buf.capacity() >= HEADER_SIZE) { "pack too small" }
        require(String(ByteArray(4) { buf.get(it) }, Charsets.ISO_8859_1) == magic) { "not a $magic pack" }
        require(buf.getInt(4) == 1) { "unsupported traffic-lights pack version" }
        buildDate = buf.getInt(8)
        count = buf.getInt(12)
        require(count in 0..MAX_COUNT && HEADER_SIZE.toLong() + RECORD.toLong() * count == buf.capacity().toLong()) { "damaged traffic-lights pack" }
        lat = IntArray(count); lon = IntArray(count); kind = ByteArray(count); facing = ByteArray(count)
        for (i in 0 until count) {
            val at = HEADER_SIZE + RECORD * i
            lat[i] = buf.getInt(at); lon[i] = buf.getInt(at + 4); kind[i] = buf.get(at + 8); facing[i] = buf.get(at + 9)
            require(i == 0 || lat[i] >= lat[i - 1]) { "traffic-lights pack not sorted" }
        }
    }

    fun at(i: Int): TrafficSignal {
        val f = facing[i].toInt() and 0xFF
        return TrafficSignal(lat[i], lon[i], kind[i].toInt() and 0xFF, if (f < 240) f * 1.5f else Float.NaN)
    }

    override fun signalsNear(latDeg: Double, lonDeg: Double, radiusM: Double): List<TrafficSignal> {
        val la = latDeg * 1e6; val lo = lonDeg * 1e6
        val dLat = radiusM / LocalFrame.M_PER_DEG * 1e6
        val dLon = radiusM / (LocalFrame.M_PER_DEG * cos(Math.toRadians(latDeg))) * 1e6
        val la0 = (la - dLat).toInt(); val la1 = (la + dLat).toInt()
        val lo0 = (lo - dLon).toInt(); val lo1 = (lo + dLon).toInt()
        // First record at or above la0 (records are sorted by latitude).
        var a = 0; var b = count
        while (a < b) { val m = (a + b) ushr 1; if (lat[m] < la0) a = m + 1 else b = m }
        val f = LocalFrame(latDeg, lonDeg)
        val out = ArrayList<TrafficSignal>()
        var i = a
        while (i < count && lat[i] <= la1) {
            if (lon[i] in lo0..lo1 && hypot(f.eastE6(lon[i]), f.northE6(lat[i])) <= radiusM) out += at(i)
            i++
        }
        return out
    }

    companion object {
        const val MAGIC = "DMTL"
        const val HEADER_SIZE = 20
        const val RECORD = 10
        private const val MAX_COUNT = 5_000_000

        fun open(file: File, magic: String = MAGIC): SignalPack? = try {
            if (file.length() > HEADER_SIZE + RECORD.toLong() * MAX_COUNT) null else fromBytes(file.readBytes(), magic)
        } catch (e: Exception) { null }

        fun fromBytes(bytes: ByteArray, magic: String = MAGIC): SignalPack? = try { SignalPack(ByteBuffer.wrap(bytes), magic) } catch (e: Exception) { null }

        /** Build date and size without reading the whole file, or null if it is not a traffic-lights pack. */
        fun peek(file: File, magic: String = MAGIC): Pair<Int, Long>? = try {
            file.inputStream().use { input ->
                val h = ByteArray(HEADER_SIZE)
                if (input.read(h) != HEADER_SIZE) return null
                val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
                if (String(h, 0, 4, Charsets.ISO_8859_1) != magic || b.getInt(4) != 1 ||
                    HEADER_SIZE + RECORD.toLong() * b.getInt(12) != file.length()) null
                else b.getInt(8) to file.length()
            }
        } catch (e: Exception) { null }
    }
}

/**
 * The road-markings pack ("DMMK" v1, tools/roads/build_markings.py): the traffic-lights pack's format with its own
 * magic. Each point is a [TrafficSignal] whose kind is [ZEBRA], [GIVE_WAY] or [STOP]; facing = the direction of
 * travel a give way / stop is for (NaN: not given; a zebra is for both).
 */
object RoadMarks {
    const val MAGIC = "DMMK"
    const val ZEBRA = 0
    const val GIVE_WAY = 1
    const val STOP = 2

    fun open(file: File): SignalPack? = SignalPack.open(file, MAGIC)
    fun fromBytes(bytes: ByteArray): SignalPack? = SignalPack.fromBytes(bytes, MAGIC)
    fun peek(file: File): Pair<Int, Long>? = SignalPack.peek(file, MAGIC)
}

/**
 * The tree pack ("DMTR" v1, tools/roads/build_trees.py): the traffic-lights pack's format with its own magic. Each
 * point is one tree (kind 0, no facing); tree rows are already sampled every 8 m by the builder.
 */
object TreePack {
    const val MAGIC = "DMTR"

    fun open(file: File): SignalPack? = SignalPack.open(file, MAGIC)
    fun fromBytes(bytes: ByteArray): SignalPack? = SignalPack.fromBytes(bytes, MAGIC)
    fun peek(file: File): Pair<Int, Long>? = SignalPack.peek(file, MAGIC)
}
