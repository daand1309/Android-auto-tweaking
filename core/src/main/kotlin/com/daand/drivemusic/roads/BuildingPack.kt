package com.daand.drivemusic.roads

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.Inflater
import kotlin.math.cos
import kotlin.math.hypot

/** A building footprint from the offline buildings pack: its outline (1e-6 deg, not closed) and its height. */
class Building(val latE6: IntArray, val lonE6: IntArray, val heightM: Float) {
    val size get() = latE6.size
    val centreLatE6: Int = latE6.average().toInt()
    val centreLonE6: Int = lonE6.average().toInt()
}

/** In the land pack ("land-nl.bin", the same format) the height byte holds the kind: 1 water, 2 green, 3 wood. */
val Building.kind: Int get() = Math.round(heightM * 2)

/** Anything that can say which buildings are around a point (the real pack, or a fake in a test). */
fun interface BuildingSource {
    /** Buildings whose middle is within [radiusM] metres of the point, nearest first. */
    fun buildingsNear(latDeg: Double, lonDeg: Double, radiusM: Double): List<Building>
}

/**
 * Reader for the offline buildings pack ("DMRB" v1), built by tools/roads/build_buildings.py.
 *
 * ```
 * Header, 48 bytes, little-endian
 *    0  char[4] magic "DMRB"
 *    4  u32     version = 1
 *    8  u32     build date, yyyymmdd
 *   12  i32 x4  bbox min lat, min lon, max lat, max lon of the building middles (1e-6 deg)
 *   28  u32     tile height in 1e-6 deg of latitude (10000), 32 u32 tile width (15000): the road pack's tiles
 *   36  u32     tile count
 *   40  u32     building count
 *   44  u32     coordinate step in 1e-6 deg (4): stored coordinates are multiples of it
 * Tile index, tileCount x 12 bytes, sorted by key: u32 key = (row << 16) | col, u32 offset, u32 length
 * Tile blob: zlib (deflate with header) of
 *   varint n
 *   n x  varint nPoints (>= 3, the ring is not closed), u8 height in half metres,
 *        zigzag first point (lat, lon in steps) minus the previous building's first point (the first building:
 *        minus the tile's corner), then (nPoints - 1) x zigzag (dLat, dLon) from the previous point.
 * ```
 * A building sits in the tile its middle is in. Tiles are decoded on demand and cached.
 */
class BuildingPack private constructor(private val buf: ByteBuffer, private val cacheTiles: Int) : BuildingSource {
    val buildDate: Int
    private val minLat: Int; private val minLon: Int; private val maxLat: Int; private val maxLon: Int
    private val tileLat: Int; private val tileLon: Int
    private val tileCount: Int
    val buildingCount: Int
    private val step: Int

    private val cache = object : LinkedHashMap<Int, Array<Building>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Array<Building>>?) = size > cacheTiles
    }

    init {
        require(buf.capacity() >= HEADER_SIZE) { "pack too small" }
        buf.order(ByteOrder.LITTLE_ENDIAN)
        require(String(ByteArray(4) { buf.get(it) }, Charsets.ISO_8859_1) == "DMRB") { "not a buildings pack" }
        require(buf.getInt(4) == 1) { "unsupported buildings pack version" }
        buildDate = buf.getInt(8)
        minLat = buf.getInt(12); minLon = buf.getInt(16); maxLat = buf.getInt(20); maxLon = buf.getInt(24)
        tileLat = buf.getInt(28); tileLon = buf.getInt(32)
        tileCount = buf.getInt(36); buildingCount = buf.getInt(40); step = buf.getInt(44)
        require(tileLat > 0 && tileLon > 0 && step > 0 && tileLat % step == 0 && tileLon % step == 0 && tileCount >= 0 &&
            HEADER_SIZE.toLong() + INDEX_ENTRY.toLong() * tileCount <= buf.capacity()) { "damaged buildings pack" }
    }

    override fun buildingsNear(latDeg: Double, lonDeg: Double, radiusM: Double): List<Building> {
        val la = latDeg * 1e6; val lo = lonDeg * 1e6
        if (la < minLat - 20_000 || la > maxLat + 20_000 || lo < minLon - 20_000 || lo > maxLon + 20_000) return emptyList()
        val f = LocalFrame(latDeg, lonDeg)
        val dLat = radiusM / LocalFrame.M_PER_DEG * 1e6
        val dLon = radiusM / (LocalFrame.M_PER_DEG * cos(Math.toRadians(latDeg))) * 1e6
        val la0 = (la - dLat).toInt(); val la1 = (la + dLat).toInt()
        val lo0 = (lo - dLon).toInt(); val lo1 = (lo + dLon).toInt()
        if (la0 < 0 || lo0 < 0) return emptyList()
        val out = ArrayList<Pair<Double, Building>>()
        for (row in la0 / tileLat..la1 / tileLat) for (col in lo0 / tileLon..lo1 / tileLon) {
            for (b in tile(row, col)) {
                if (b.centreLatE6 < la0 || b.centreLatE6 > la1 || b.centreLonE6 < lo0 || b.centreLonE6 > lo1) continue
                val d = hypot(f.eastE6(b.centreLonE6), f.northE6(b.centreLatE6))
                if (d <= radiusM) out += d to b
            }
        }
        out.sortBy { it.first }
        return out.map { it.second }
    }

    @Synchronized
    fun tile(row: Int, col: Int): Array<Building> {
        val key = (row shl 16) or col
        cache[key]?.let { return it }
        val decoded = try { decode(row, col, key) } catch (e: Exception) { emptyArray() }   // damaged tile: no buildings, no crash
        cache[key] = decoded
        return decoded
    }

    private fun decode(row: Int, col: Int, key: Int): Array<Building> {
        var lo = 0; var hi = tileCount - 1; var at = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = Integer.compareUnsigned(buf.getInt(HEADER_SIZE + INDEX_ENTRY * mid), key)
            if (c == 0) { at = mid; break }
            if (c < 0) lo = mid + 1 else hi = mid - 1
        }
        if (at < 0) return emptyArray()
        val off = buf.getInt(HEADER_SIZE + INDEX_ENTRY * at + 4)
        val len = buf.getInt(HEADER_SIZE + INDEX_ENTRY * at + 8)
        require(off >= 0 && len >= 0 && off.toLong() + len <= buf.capacity())
        val packed = ByteArray(len)
        val dup = buf.duplicate(); dup.position(off); dup.get(packed)
        return parse(inflate(packed), row * tileLat / step, col * tileLon / step, step)
    }

    companion object {
        const val HEADER_SIZE = 48
        const val INDEX_ENTRY = 12
        private const val MAX_TILE_BYTES = 16 shl 20

        fun open(file: File, cacheTiles: Int = 16): BuildingPack? = try {
            RandomAccessFile(file, "r").use { raf -> BuildingPack(raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()), cacheTiles) }
        } catch (e: Exception) { null }

        fun fromBytes(bytes: ByteArray, cacheTiles: Int = 16): BuildingPack? = try {
            BuildingPack(ByteBuffer.wrap(bytes), cacheTiles)
        } catch (e: Exception) { null }

        /** Build date and size without mapping the file, or null if it is not a buildings pack. */
        fun peek(file: File): Pair<Int, Long>? = try {
            file.inputStream().use { input ->
                val h = ByteArray(HEADER_SIZE)
                if (input.read(h) != HEADER_SIZE) return null
                val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
                if (String(h, 0, 4, Charsets.ISO_8859_1) != "DMRB" || b.getInt(4) != 1) null else b.getInt(8) to file.length()
            }
        } catch (e: Exception) { null }

        private fun inflate(z: ByteArray): ByteArray {
            val inf = Inflater()
            try {
                inf.setInput(z)
                val out = java.io.ByteArrayOutputStream(z.size * 3)
                val chunk = ByteArray(16 * 1024)
                while (!inf.finished()) {
                    val n = inf.inflate(chunk)
                    if (n == 0 && (inf.needsInput() || inf.needsDictionary())) throw IllegalStateException("truncated tile")
                    out.write(chunk, 0, n)
                    require(out.size() <= MAX_TILE_BYTES)
                }
                return out.toByteArray()
            } finally { inf.end() }
        }

        /** One decompressed tile; [lat0]/[lon0] the tile's corner in steps. Internal for tests. */
        internal fun parse(raw: ByteArray, lat0: Int, lon0: Int, step: Int): Array<Building> {
            var pos = 0
            fun u8(): Int = raw[pos++].toInt() and 0xFF
            fun varint(): Int {
                var shift = 0; var n = 0
                while (true) {
                    val b = u8()
                    n = n or ((b and 0x7F) shl shift)
                    if (b < 0x80) return n
                    shift += 7
                    require(shift < 35)
                }
            }
            fun zz(z: Int) = (z ushr 1) xor -(z and 1)
            val n = varint()
            require(n in 0..1_000_000)
            var pla = lat0; var plo = lon0
            return Array(n) {
                val k = varint()
                require(k in 3..1000)
                val h = u8() / 2f
                val lat = IntArray(k); val lon = IntArray(k)
                var a = pla + zz(varint()); var b = plo + zz(varint())
                pla = a; plo = b
                lat[0] = a * step; lon[0] = b * step
                for (i in 1 until k) {
                    a += zz(varint()); b += zz(varint())
                    lat[i] = a * step; lon[i] = b * step
                }
                Building(lat, lon, h)
            }
        }
    }
}
