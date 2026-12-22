package com.daand.drivemusic.roads

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * One car road from the offline road map: its attributes and its (simplified) centreline.
 *
 * Coordinates are micro-degrees (1e-6 deg, ~0.11 m), in the direction OpenStreetMap drew the way.
 * [oneway] is relative to that drawing direction. Two ways that meet share the exact same end point,
 * which is how roads are connected ([RoadAhead]).
 */
class RoadWay(
    /** Index of the way in the pack (stable across tiles; the same way in two tiles has the same id). */
    val id: Int,
    /** One of the CLASS_* constants. */
    val cls: Int,
    /** A *_link slip road / ramp (class is then the parent class). */
    val link: Boolean,
    val roundabout: Boolean,
    val bridge: Boolean,
    val tunnel: Boolean,
    /** ONEWAY_NO / ONEWAY_FORWARD / ONEWAY_REVERSE (OSM oneway=-1). Motorways and roundabouts are already implied. */
    val oneway: Int,
    /** OSM layer, -4..3 (0 = on the ground). */
    val layer: Int,
    /** OSM lanes (both directions on a two-way road; the carriageway on a one-way road); 0 = unknown. */
    val lanes: Int,
    /** OSM width in decimetres, 0 = unknown. */
    val widthDm: Int,
    /** OSM maxspeed in km/h, 0 = unknown. */
    val maxSpeedKmh: Int,
    val latE6: IntArray,
    val lonE6: IntArray,
    /** The painted lanes (road pack version 2; none from a version 1 pack). */
    val marks: LaneMarks = LaneMarks.NONE,
    /** The street's name, else its road number (road pack version 3); null when it has none or the pack is older. */
    val name: String? = null,
) {
    val size get() = latE6.size
    val minLat: Int
    val maxLat: Int
    val minLon: Int
    val maxLon: Int

    init {
        var a = Int.MAX_VALUE; var b = Int.MIN_VALUE; var c = Int.MAX_VALUE; var d = Int.MIN_VALUE
        for (i in latE6.indices) {
            a = min(a, latE6[i]); b = max(b, latE6[i]); c = min(c, lonE6[i]); d = max(d, lonE6[i])
        }
        minLat = a; maxLat = b; minLon = c; maxLon = d
    }

    /** May the car drive along the drawing direction? */
    val allowsForward get() = oneway != ONEWAY_REVERSE
    /** May the car drive against the drawing direction? */
    val allowsBackward get() = oneway != ONEWAY_FORWARD
    val isOneway get() = oneway != ONEWAY_NO

    companion object {
        const val CLASS_MOTORWAY = 0
        const val CLASS_TRUNK = 1
        const val CLASS_PRIMARY = 2
        const val CLASS_SECONDARY = 3
        const val CLASS_TERTIARY = 4
        const val CLASS_UNCLASSIFIED = 5
        const val CLASS_RESIDENTIAL = 6
        const val CLASS_LIVING_STREET = 7
        const val CLASS_SERVICE = 8
        /** Only in the cycle-path pack ([RoadPack.CYCLE_MAGIC]): a separate cycle path, drawn, never driven. */
        const val CYCLE = 9
        /** Only in the sidewalk pack ([RoadPack.SIDEWALK_MAGIC]): a mapped sidewalk, drawn, never driven. */
        const val SIDEWALK = 10

        const val ONEWAY_NO = 0
        const val ONEWAY_FORWARD = 1
        const val ONEWAY_REVERSE = 2
    }
}

/**
 * What OpenStreetMap says is painted on a road (road pack version 2). Sides are of the way's drawing direction.
 * [turnForward] / [turnBackward]: one arrow per lane, left to right in that direction of travel, as [TURN_LEFT] ...
 * bits (0 = a lane without an arrow); null = not mapped. Cycle lanes: [CYCLE_LANE] (a marked lane) or
 * [CYCLE_SHARED] (a suggestion lane), 0 = none.
 */
class LaneMarks(
    val turnForward: ByteArray? = null,
    val turnBackward: ByteArray? = null,
    val cycleRight: Int = 0,
    val cycleLeft: Int = 0,
    val busRight: Boolean = false,
    val busLeft: Boolean = false,
    val shoulderRight: Boolean = false,
    val shoulderLeft: Boolean = false,
) {
    val isEmpty get() = turnForward == null && turnBackward == null && cycleRight == 0 && cycleLeft == 0 &&
        !busRight && !busLeft && !shoulderRight && !shoulderLeft

    companion object {
        val NONE = LaneMarks()
        const val TURN_LEFT = 1
        const val TURN_THROUGH = 2
        const val TURN_RIGHT = 4
        const val TURN_REVERSE = 8
        const val MERGE_LEFT = 16
        const val MERGE_RIGHT = 32
        const val CYCLE_LANE = 1
        const val CYCLE_SHARED = 2
    }
}

/** Anything that can say which roads are around a point (the real pack, or a fake in a test). */
interface RoadSource {
    /** Roads with any part within [radiusM] metres of the point, nearest first. Each way once. */
    fun waysNear(latDeg: Double, lonDeg: Double, radiusM: Double): List<RoadWay>
}

/** Flat-earth maths around a point; accurate to centimetres over the few hundred metres the app uses. */
class LocalFrame(val lat0: Double, val lon0: Double) {
    private val kx = M_PER_DEG * cos(Math.toRadians(lat0))
    /** Metres east of the origin. */
    fun east(lonDeg: Double) = (lonDeg - lon0) * kx
    /** Metres north of the origin. */
    fun north(latDeg: Double) = (latDeg - lat0) * M_PER_DEG
    fun eastE6(lonE6: Int) = (lonE6 / 1e6 - lon0) * kx
    fun northE6(latE6: Int) = (latE6 / 1e6 - lat0) * M_PER_DEG
    fun lat(northM: Double) = lat0 + northM / M_PER_DEG
    fun lon(eastM: Double) = lon0 + eastM / kx

    companion object {
        const val M_PER_DEG = 111_195.0
    }
}

/** To sort roads nearest first: to the millimetre, and of two equally near (they meet there) always the same one first. */
fun nearness(m: Double, way: RoadWay): Long = (Math.round(m * 1000) shl 32) or way.id.toLong()

/**
 * Reader for the offline road pack ("DMRP" v1 or v2), built by tools/roads/build_roads.py.
 *
 * File format, little-endian throughout (the README next to the build script is the same text):
 *
 * ```
 * Header, 48 bytes
 *    0  char[4] magic "DMRP"
 *    4  u32     version = 1, 2 or 3 (2 adds the painted lanes, 3 the street names)
 *    8  u32     build date, yyyymmdd
 *   12  i32     bbox min lat   (1e-6 deg)
 *   16  i32     bbox min lon
 *   20  i32     bbox max lat
 *   24  i32     bbox max lon
 *   28  u32     tile height in 1e-6 deg of latitude  (10000 = 0.010 deg)
 *   32  u32     tile width  in 1e-6 deg of longitude (15000 = 0.015 deg)
 *   36  u32     tile count
 *   40  u32     way count (distinct ways)
 *   44  u32     reserved, 0
 * Tile index, tileCount x 12 bytes, sorted ascending by key
 *   u32 key = (row << 16) | col     row = floor(lat / tileLat), col = floor(lon / tileLon)  (both >= 0)
 *   u32 offset of the tile blob from the start of the file
 *   u32 length of the tile blob in bytes
 * Tile blob (varint = LEB128 unsigned, zigzag(n) = (n << 1) xor (n >> 63))
 *   -- version 3 only: varint nNames, nNames x (varint byte length, UTF-8): the tile's street names --
 *   varint nWays
 *   nWays x
 *     varint idDelta            way id minus the previous way's id in this tile (first: the id itself)
 *     u8  A                     bits 0-3 class (0 motorway, 1 trunk, 2 primary, 3 secondary, 4 tertiary,
 *                               5 unclassified, 6 residential, 7 living_street, 8 service)
 *                               bit 4 link, bit 5 roundabout, bit 6 bridge, bit 7 tunnel
 *     u8  B                     bits 0-1 oneway (0 no, 1 along the drawing direction, 2 against it)
 *                               bits 2-4 layer + 4 (0..7)
 *                               bit 5 has lanes, bit 6 has width, bit 7 has maxspeed
 *     [u8 lanes]                if B bit 5
 *     [varint width in dm]      if B bit 6
 *     [u8 maxspeed km/h]        if B bit 7
 *     -- version 2 only: the painted lanes (sides of the drawing direction) --
 *     u8  X                     bit 0 turn lanes forward follow, bit 1 turn lanes backward follow,
 *                               bits 2-3 cycle lane right (0 none, 1 marked lane, 2 suggestion lane), bits 4-5 left,
 *                               bit 6 bus lane right, bit 7 bus lane left
 *     u8  Y                     bit 0 hard shoulder right, bit 1 hard shoulder left
 *     [u8 n, n x u8 arrows]     if X bit 0: turn lanes forward, left to right (bits: 1 left, 2 through, 4 right,
 *                               8 u-turn, 16 merge to the left, 32 merge to the right)
 *     [u8 n, n x u8 arrows]     if X bit 1: the same backward
 *     [varint name]             version 3: 1-based index into the tile's names, 0 = none
 *     varint nPoints            >= 2
 *     varint zigzag(lat0 - row * tileLat), varint zigzag(lon0 - col * tileLon)    first point
 *     (nPoints - 1) x (varint zigzag(dLat), varint zigzag(dLon))                  deltas from the previous point
 * ```
 *
 * A way that crosses tiles is stored whole in every tile it touches (same id), so a lookup never needs
 * a neighbour tile. The file is memory-mapped; tiles are decoded on demand and the most recent ones are
 * kept ([cacheTiles]). Safe to call from several threads.
 */
class RoadPack private constructor(private val buf: ByteBuffer, private val cacheTiles: Int, magic: String = MAGIC) : RoadSource {
    val version: Int
    /** yyyymmdd the pack was built. */
    val buildDate: Int
    val minLat: Int
    val minLon: Int
    val maxLat: Int
    val maxLon: Int
    val tileLat: Int
    val tileLon: Int
    val tileCount: Int
    val wayCount: Int
    val sizeBytes: Long get() = buf.capacity().toLong()

    private val cache = object : LinkedHashMap<Int, Array<RoadWay>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Array<RoadWay>>?) = size > cacheTiles
    }

    init {
        require(buf.capacity() >= HEADER_SIZE) { "pack too small" }
        buf.order(ByteOrder.LITTLE_ENDIAN)
        require((0 until 4).all { buf.get(it) == magic[it].code.toByte() }) { "not a $magic pack" }
        version = buf.getInt(4)
        require(version in 1..MAX_VERSION) { "unsupported road pack version $version" }
        buildDate = buf.getInt(8)
        minLat = buf.getInt(12); minLon = buf.getInt(16); maxLat = buf.getInt(20); maxLon = buf.getInt(24)
        tileLat = buf.getInt(28); tileLon = buf.getInt(32)
        tileCount = buf.getInt(36); wayCount = buf.getInt(40)
        require(tileLat > 0 && tileLon > 0 && tileCount >= 0 &&
            HEADER_SIZE.toLong() + INDEX_ENTRY.toLong() * tileCount <= buf.capacity()) { "damaged road pack" }
    }

    /** Is the point inside the area the pack covers (bounding box, with a small margin)? */
    fun covers(latDeg: Double, lonDeg: Double): Boolean {
        val la = latDeg * 1e6; val lo = lonDeg * 1e6
        return la >= minLat - 5000 && la <= maxLat + 5000 && lo >= minLon - 5000 && lo <= maxLon + 5000
    }

    override fun waysNear(latDeg: Double, lonDeg: Double, radiusM: Double): List<RoadWay> {
        val frame = LocalFrame(latDeg, lonDeg)
        val dLat = radiusM / LocalFrame.M_PER_DEG
        val dLon = radiusM / (LocalFrame.M_PER_DEG * cos(Math.toRadians(latDeg)))
        val la0 = Math.floor((latDeg - dLat) * 1e6).toInt(); val la1 = Math.floor((latDeg + dLat) * 1e6).toInt()
        val lo0 = Math.floor((lonDeg - dLon) * 1e6).toInt(); val lo1 = Math.floor((lonDeg + dLon) * 1e6).toInt()
        if (la0 < 0 || lo0 < 0) return emptyList()   // outside the (positive-coordinate) grid the pack uses
        val seen = HashSet<Int>()
        val out = ArrayList<Pair<Double, RoadWay>>()
        for (row in la0 / tileLat..la1 / tileLat) for (col in lo0 / tileLon..lo1 / tileLon) {
            for (w in tile(row, col)) {
                if (w.maxLat < la0 || w.minLat > la1 || w.maxLon < lo0 || w.minLon > lo1) continue
                if (!seen.add(w.id)) continue
                val d = distanceM(w, frame)
                if (d <= radiusM) out += d to w
            }
        }
        out.sortBy { nearness(it.first, it.second) }
        return out.map { it.second }
    }

    /** Distance from the frame's origin to the way, in metres. */
    private fun distanceM(w: RoadWay, f: LocalFrame): Double {
        var best = Double.MAX_VALUE
        var px = f.eastE6(w.lonE6[0]); var py = f.northE6(w.latE6[0])
        for (i in 1 until w.size) {
            val x = f.eastE6(w.lonE6[i]); val y = f.northE6(w.latE6[i])
            best = min(best, distToSegment(px, py, x, y))
            px = x; py = y
        }
        return best
    }

    private fun distToSegment(x1: Double, y1: Double, x2: Double, y2: Double): Double {
        val dx = x2 - x1; val dy = y2 - y1
        val s2 = dx * dx + dy * dy
        val t = if (s2 == 0.0) 0.0 else (-(x1 * dx + y1 * dy) / s2).coerceIn(0.0, 1.0)
        return hypot(x1 + t * dx, y1 + t * dy)
    }

    /** Ways stored in tile (row, col); empty if none or damaged. */
    @Synchronized
    fun tile(row: Int, col: Int): Array<RoadWay> {
        val key = (row shl 16) or col
        cache[key]?.let { return it }
        val decoded = try { decode(row, col, key) } catch (e: RuntimeException) { emptyArray() }  // damaged tile: no roads, no crash
        cache[key] = decoded
        return decoded
    }

    private fun decode(row: Int, col: Int, key: Int): Array<RoadWay> {
        // Binary search the sorted index (keys compared as unsigned).
        var lo = 0; var hi = tileCount - 1
        var at = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val k = buf.getInt(HEADER_SIZE + INDEX_ENTRY * mid)
            val c = Integer.compareUnsigned(k, key)
            if (c == 0) { at = mid; break }
            if (c < 0) lo = mid + 1 else hi = mid - 1
        }
        if (at < 0) return emptyArray()
        val off = buf.getInt(HEADER_SIZE + INDEX_ENTRY * at + 4)
        val len = buf.getInt(HEADER_SIZE + INDEX_ENTRY * at + 8)
        require(off >= 0 && len >= 0 && off.toLong() + len <= buf.capacity())
        val end = off + len
        val r = Reader(off)
        // Version 3: the tile's street names, each once.
        val names = if (version >= 3) {
            val nn = r.varint()
            require(nn in 0..100_000)
            Array(nn) {
                val ln = r.varint()
                require(ln in 0..1024 && r.pos + ln <= end)
                val b = ByteArray(ln)
                for (k in 0 until ln) b[k] = buf.get(r.pos + k)
                r.pos += ln
                String(b, Charsets.UTF_8)
            }
        } else emptyArray()
        val n = r.varint()
        val out = ArrayList<RoadWay>(n)
        var id = 0
        repeat(n) {
            id += r.varint()
            val a = r.u8(); val b = r.u8()
            val lanes = if (b and 0x20 != 0) r.u8() else 0
            val width = if (b and 0x40 != 0) r.varint() else 0
            val speed = if (b and 0x80 != 0) r.u8() else 0
            var marks = LaneMarks.NONE
            if (version >= 2) {
                val x = r.u8(); val y = r.u8()
                fun lanes(): ByteArray { val n = r.u8(); require(n in 1..8); return ByteArray(n) { r.u8().toByte() } }
                val fwd = if (x and 1 != 0) lanes() else null
                val bwd = if (x and 2 != 0) lanes() else null
                if (x != 0 || y != 0) marks = LaneMarks(fwd, bwd, (x shr 2) and 3, (x shr 4) and 3, x and 0x40 != 0,
                    x and 0x80 != 0, y and 1 != 0, y and 2 != 0)
            }
            var name: String? = null
            if (version >= 3) {
                val ni = r.varint()
                require(ni <= names.size)
                if (ni > 0) name = names[ni - 1]
            }
            val pts = r.varint()
            require(pts in 2..100_000)
            val lat = IntArray(pts); val lon = IntArray(pts)
            lat[0] = row * tileLat + unzigzag(r.varint())
            lon[0] = col * tileLon + unzigzag(r.varint())
            for (i in 1 until pts) {
                lat[i] = lat[i - 1] + unzigzag(r.varint())
                lon[i] = lon[i - 1] + unzigzag(r.varint())
            }
            out += RoadWay(id, a and 15, a and 0x10 != 0, a and 0x20 != 0, a and 0x40 != 0, a and 0x80 != 0,
                b and 3, ((b shr 2) and 7) - 4, lanes, width, speed, lat, lon, marks, name)
        }
        require(r.pos <= end)
        return out.toTypedArray()
    }

    private inner class Reader(var pos: Int) {
        fun u8(): Int = buf.get(pos++).toInt() and 0xFF
        fun varint(): Int {
            var shift = 0
            var n = 0
            while (true) {
                val b = u8()
                n = n or ((b and 0x7F) shl shift)
                if (b < 0x80) return n
                shift += 7
                require(shift < 35)
            }
        }
    }

    private fun unzigzag(z: Int) = (z ushr 1) xor -(z and 1)

    companion object {
        const val HEADER_SIZE = 48
        const val INDEX_ENTRY = 12
        private const val DEFAULT_CACHE_TILES = 24

        /** Maps the file; null if it is missing, too small or not a (supported) pack. */
        /** The road pack's magic; the cycle-path pack ([CYCLE_MAGIC], same layout, class [RoadWay.CYCLE]) has its own. */
        const val MAGIC = "DMRP"
        const val CYCLE_MAGIC = "DMCP"
        /** The sidewalk pack (same layout, class [RoadWay.SIDEWALK]). */
        const val SIDEWALK_MAGIC = "DMSW"

        fun open(file: File, cacheTiles: Int = DEFAULT_CACHE_TILES, magic: String = MAGIC): RoadPack? = try {
            RandomAccessFile(file, "r").use { raf ->
                RoadPack(raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()), cacheTiles, magic)
            }
        } catch (e: Exception) {
            null
        }

        /** For tests and tools: a pack held in memory. */
        fun fromBytes(bytes: ByteArray, cacheTiles: Int = DEFAULT_CACHE_TILES, magic: String = MAGIC): RoadPack? = try {
            RoadPack(ByteBuffer.wrap(bytes), cacheTiles, magic)
        } catch (e: Exception) {
            null
        }

        /** Build date and size of a pack file without mapping it, or null if it is not a pack. */
        /**
         * The newest pack version this app reads. [peek] (is a map on the phone?) and the reader both use it: 1.452
         * read v3 but its peek still said 1..2, so a downloaded v3 map counted as none (settings hidden, the demo
         * button asking for a download, the road bench timing out).
         */
        const val MAX_VERSION = 3

        fun peek(file: File, magic: String = MAGIC): Pair<Int, Long>? = try {
            file.inputStream().use { input ->
                val h = ByteArray(HEADER_SIZE)
                if (input.read(h) != HEADER_SIZE) return null
                val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
                if (String(h, 0, 4, Charsets.ISO_8859_1) != magic || b.getInt(4) !in 1..MAX_VERSION) null else b.getInt(8) to file.length()
            }
        } catch (e: Exception) {
            null
        }
    }
}
