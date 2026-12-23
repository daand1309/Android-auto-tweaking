package com.daand.drivemusic.roads

import com.daand.drivemusic.RustEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The road engine in Rust (rust/engine), [RoadTracker]'s twin: the same fixes in, the same picture out. Call it from one
 * thread at a time, and [close] it.
 */
class RustRoads private constructor(private var engine: Long) : AutoCloseable {
    /** A way the car took at a junction, for [RouteMemory.record]. */
    class Learned(val latE6: Int, val lonE6: Int, val inDeg: Double, val outDeg: Double)

    /** Learned at the last fix. */
    var learned: List<Learned> = emptyList(); private set
    var laneChanges = 0; private set
    private var shown: RoadAhead.Result? = null

    /** As [RoadTracker.onFix]; a picture that is kept is the same object. */
    fun onFix(fix: MapMatcher.Fix, carHeadingDeg: Double? = fix.bearingDeg, hint: Int = 0, turning: Int = 0, slowing: Boolean = false,
              movedEN: DoubleArray? = null, movedMs: Long = 0L, nowMs: Long = 0L): RoadAhead.Result? {
        val nan = Double.NaN
        fun flag(b: Boolean) = if (b) 1.0 else 0.0
        val r = Reader(RustEngine.roadsFix(engine, doubleArrayOf(fix.lat, fix.lon, fix.bearingDeg ?: nan, fix.speedMps, fix.accuracyM,
            flag(fix.headingTrusted), carHeadingDeg ?: nan, hint.toDouble(), turning.toDouble(), flag(slowing),
            movedEN?.get(0) ?: nan, movedEN?.get(1) ?: nan, movedMs.toDouble(), nowMs.toDouble())))
        laneChanges = r.int()
        learned = r.all { Learned(int(), int(), double(), double()) }
        when (r.int()) { 0 -> shown = null; 2 -> shown = r.picture() }
        return shown
    }

    override fun close() { RustEngine.roadsFree(engine); engine = 0 }

    /** What rust/engine/src/wire.rs wrote, read back in the same order. */
    private class Reader(bytes: ByteArray) {
        private val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun int() = b.getInt()
        fun double() = b.getDouble()
        private fun float() = b.getFloat()
        private fun yes() = b.get() != 0.toByte()
        private fun text() = ByteArray(int()).also { b.get(it) }.decodeToString()
        fun <T> all(each: Reader.() -> T): List<T> = List(int()) { each() }
        private fun line() = all { RoadAhead.Pt(float(), float()) }
        private fun outline() = FloatArray(2 * int()) { float() }
        private fun outlines() = all { outline() }
        private fun road() = RoadAhead.Ring(line(), float(), int(), int(), yes(), int(), yes(), yes(), int(), float(), int())
        private fun slow() = RoadEvents.Slow(float(), int(), int())

        // (Kotlin works out arguments in the order they are written, named ones too.)
        fun picture() = RoadAhead.Result(
            centre = line(), carIndex = int(), roadClass = int(),
            link = yes(), roundabout = yes(), bridge = yes(), tunnel = yes(), oneway = yes(),
            lanesTotal = int(), lanesPerDirection = int(), laneWidthM = float(), widthM = float(), carOffsetM = float(),
            maxSpeedKmh = int(), headingDeg = double(), originLat = double(), originLon = double(), laneLeftM = float(),
            streetName = text().ifEmpty { null },
            sideRoads = all { RoadAhead.SideRoad(int(), float(), yes(), line(), float()) },
            buildings = all { RoadAhead.Footprint(outline(), float()) },
            signals = all { RoadAhead.Signal(float(), float(), float(), float(), float(), int()) },
            rings = all { road() },
            nextJunction = all { RoadAhead.NextJunction(int(), int(), float(), double()) }.firstOrNull(),
            coming = RoadEvents.Coming(all { slow() }, all { slow() }.firstOrNull()),
            network = all { road() },
            parking = outlines(),
            land = LandAround(outlines(), outlines(), outlines()),
            marks = MarksAround(outlines(), outlines(), outlines(), outlines(), outlines(), outlines(), outlines()),
            signs = all { RoadAhead.Sign(float(), float(), float(), float(), float(), int(), int(), text().ifEmpty { null }) },
            trees = outline(),
            places = all { RoadAhead.Spot(float(), float(), int(), text()) },
        )
    }

    companion object {
        /**
         * On these maps: roads, buildings, traffic lights, car parks, markings, cycle paths, signs, water and green, trees,
         * sidewalks, places (null: not wanted, or not there). [memory]: [RouteMemory.text], null = the usual ways are not used.
         */
        fun open(paths: List<String?>, marks: Boolean, memory: String?): RustRoads? =
            RustEngine.roadsNew(paths.toTypedArray(), marks, memory).takeIf { it != 0L }?.let(::RustRoads)

        /** Where two engines' pictures of one fix part: the part's name, never what is in it (this goes in the log); null = nowhere. */
        fun difference(a: RoadAhead.Result?, b: RoadAhead.Result?): String? = when {
            a == null && b == null -> null
            a == null || b == null -> "on the map"
            else -> parts(a).zip(parts(b)).firstOrNull { (x, y) -> !same(x.second, y.second) }?.first?.first
        }

        /** After the same fix to both: their pictures, and what they remember for later ones. */
        fun difference(t: RoadTracker, a: RoadAhead.Result?, rust: RustRoads, b: RoadAhead.Result?): String? {
            fun ways(l: List<Learned>) = l.map { listOf(it.latE6, it.lonE6, it.inDeg, it.outDeg) }
            return difference(a, b) ?: "lane changes".takeIf { t.lanes.changes != rust.laneChanges }
                ?: "usual ways".takeIf { !same(ways(t.learned), ways(rust.learned)) }
        }

        private fun parts(r: RoadAhead.Result): List<Pair<String, Any?>> {
            fun roads(l: List<RoadAhead.Ring>) = l.map { listOf(it.points, it.widthM, it.lanesTotal, it.lanesPerDirection, it.oneway, it.cls, it.link, it.roundabout, it.maxSpeedKmh, it.alongM, it.level) }
            fun slow(s: RoadEvents.Slow) = listOf(s.aheadM, s.kmh, s.kind)
            return listOf(
                "road" to listOf(r.roadClass, r.link, r.roundabout, r.bridge, r.tunnel, r.oneway, r.maxSpeedKmh, r.streetName),
                "lanes" to listOf(r.lanesTotal, r.lanesPerDirection, r.laneWidthM, r.widthM, r.carOffsetM, r.laneLeftM),
                "heading" to r.headingDeg,
                "place" to listOf(r.originLat * M_PER_DEG, r.originLon * M_PER_DEG),
                "route" to listOf(r.carIndex, r.centre),
                "side roads" to r.sideRoads.map { listOf(it.roadClass, it.widthM, it.oneway, it.points, it.aheadM) },
                "roundabouts" to roads(r.rings),
                "junction" to r.nextJunction?.let { listOf(it.latE6, it.lonE6, it.aheadM, it.inDeg) },
                "coming" to listOf(r.coming.slow.map(::slow), r.coming.faster?.let(::slow)),
                "roads around" to roads(r.network),
                "traffic lights" to r.signals.map { listOf(it.x, it.y, it.dx, it.dy, it.aheadM, it.kind) },
                "signs" to r.signs.map { listOf(it.x, it.y, it.dx, it.dy, it.aheadM, it.code, it.value, it.text) },
                "buildings" to r.buildings.map { listOf(it.pts, it.heightM) },
                "car parks" to r.parking,
                "land" to with(r.land) { listOf(water, green, wood) },
                "markings" to with(r.marks) { listOf(white, cycle, cycleShared, bus, shoulder) },
                "paths" to listOf(r.marks.cyclePath, r.marks.sidewalk),
                "trees" to r.trees,
                "places" to r.places.map { listOf(it.x, it.y, it.category, it.name) },
            )
        }

        private const val M_PER_DEG = 111_195.0
        /** Metres, degrees: a rounding, not a difference. */
        private const val NOTHING = 0.01

        private fun same(a: Any?, b: Any?): Boolean = when {
            a is List<*> && b is List<*> -> a.size == b.size && a.indices.all { same(a[it], b[it]) }
            a is FloatArray && b is FloatArray -> a.size == b.size && a.indices.all { Math.abs(a[it] - b[it]) <= NOTHING }
            a is RoadAhead.Pt && b is RoadAhead.Pt -> Math.abs(a.x - b.x) <= NOTHING && Math.abs(a.y - b.y) <= NOTHING
            a is Float && b is Float -> Math.abs(a - b) <= NOTHING
            a is Double && b is Double -> Math.abs(a - b) <= NOTHING
            else -> a == b
        }
    }
}
