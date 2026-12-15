package com.daand.drivemusic.roads

import kotlin.math.cos

/**
 * The invented scene in tools/roads/test/roads-test.osm (see make_test_osm.py), as the road pack the
 * build script made from it: app/src/test/resources/roads-test.bin. Positions are metres east (x) / north (y)
 * of the scene origin, converted the same flat way the Python script did.
 */
object TestScene {
    const val LAT0 = 52.0050
    const val LON0 = 5.0071
    private const val M_LAT = 111195.0

    fun lat(y: Double) = LAT0 + y / M_LAT
    fun lon(x: Double) = LON0 + x / (M_LAT * cos(Math.toRadians(LAT0)))

    val pack: RoadPack by lazy {
        val bytes = TestScene::class.java.getResourceAsStream("/roads-test.bin")!!.use { it.readBytes() }
        RoadPack.fromBytes(bytes)!!
    }

    fun near(x: Double, y: Double, r: Double, source: RoadSource = pack) = source.waysNear(lat(y), lon(x), r)

    fun fix(x: Double, y: Double, bearing: Double?, speed: Double = 10.0, acc: Double = 5.0) =
        MapMatcher.Fix(lat(y), lon(x), bearing, speed, acc)

    /** Local metres of a way's vertices (east, north). */
    fun xy(w: RoadWay): List<Pair<Double, Double>> {
        val f = LocalFrame(LAT0, LON0)
        return (0 until w.size).map { f.eastE6(w.lonE6[it]) to f.northE6(w.latE6[it]) }
    }
}
