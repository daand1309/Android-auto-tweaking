package com.daand.drivemusic.drive

import android.content.Context
import android.graphics.PointF
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.daand.drivemusic.roads.MapMatcher
import com.daand.drivemusic.roads.RoadAhead
import com.daand.drivemusic.roads.RoadTracker

/**
 * The road map's road ([RoadAhead]) in the terms the 3D car's road is drawn in ([RoadShape], [RoadLayout]):
 * pure, unit tested. [RoadAhead] gives the middle of the road, already moved so the car sits in the rightmost
 * lane; the drawing wants the line through the middle of the car's own lane.
 */
object MapRoad {
    /**
     * The line through the car's lane ahead of the car (car frame, metres, from the car outwards), with the map
     * picture moved on by [movedM] (driven since the GPS fix it was made from: fixes come once a second).
     */
    fun aheadLine(r: RoadAhead.Result, movedM: Float): List<PointF> {
        if (r.centre.size < 2) return emptyList()
        val arr = FloatArray(r.centre.size * 2)
        r.centre.forEachIndexed { i, p -> arr[2 * i] = p.x; arr[2 * i + 1] = p.y + movedM }
        val lane = RoadShape.ribbon(arr, 0f, r.carOffsetM).right
        val out = ArrayList<PointF>()
        // Rear to front (y falling): start where the line passes the car (y = 0).
        for (i in 0 until lane.size / 2) {
            val x = lane[2 * i]; val y = lane[2 * i + 1]
            if (y > 0f) continue
            if (out.isEmpty() && i > 0 && lane[2 * i - 1] > 0f) {
                val px = lane[2 * i - 2]; val py = lane[2 * i - 1]
                val t = py / (py - y)
                out += PointF(px + (x - px) * t, 0f)
            }
            out += PointF(x, y)
        }
        return out
    }

    /** Lanes across: the car's direction and the other (none on a one-way road), at the map's lane width. */
    fun layout(r: RoadAhead.Result): RoadLayout {
        val mine = r.lanesPerDirection.coerceAtLeast(1)
        val other = if (r.oneway) 0 else (r.lanesTotal - mine).coerceAtLeast(1)
        return RoadLayout.of(mine, other, r.laneWidthM.takeIf { it in 2.5f..4.5f } ?: RoadLayout.LANE_M)
    }

    /**
     * The buildings round the car, ready to draw ([Buildings3D.Block]: outlined anticlockwise, roofs cut into
     * triangles). Made once per map result (the drawing moves them on by itself), so remembered for the last one.
     */
    fun buildings(r: RoadAhead.Result): List<Buildings3D.Block> {
        lastBlocks?.let { if (lastFor === r) return it }
        val out = r.buildings.mapNotNull { Buildings3D.block(it.pts, it.heightM) }
        lastFor = r; lastBlocks = out
        return out
    }
    @Volatile private var lastFor: RoadAhead.Result? = null
    @Volatile private var lastBlocks: List<Buildings3D.Block>? = null

    /** The side roads at junctions just ahead, moved on like [aheadLine]. */
    fun sideRoads(r: RoadAhead.Result, movedM: Float): List<RoadAround.SideRoad> = r.sideRoads.mapNotNull { s ->
        if (s.points.size < 2) null
        else RoadAround.SideRoad(FloatArray(s.points.size * 2) { i -> if (i % 2 == 0) s.points[i / 2].x else s.points[i / 2].y + movedM },
            (s.widthM / 2).coerceIn(2f, 8f))
    }
}

/**
 * Drive Mode's link to the road map: GPS fixes (also steering [CarMotion]'s heading) matched to the map on a
 * background thread while the screen shows. Positions stay in memory only, never logged or kept.
 */
class MapRoadFeed(context: Context, private val motion: CarMotion) {
    private val ctx = context.applicationContext
    private val feed = LocationFeed(ctx, motion)
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    private var tracker: RoadTracker? = null

    /** The latest road around the car from the map, and when (elapsed realtime) its fix was taken. */
    @Volatile var latest: RoadAhead.Result? = null; private set
    @Volatile var latestAt = 0L; private set
    /** The car's heading ([CarMotion.heading], radians) when [latest] was made: what it turned since moves the buildings. */
    @Volatile var latestHeading = 0f; private set

    private val listener = LocationFeed.Listener { lat, lon, bearing, speed, accuracy, atMs ->
        worker?.post {
            val t = tracker ?: return@post
            val fix = MapMatcher.Fix(lat, lon, bearing?.toDouble(), (speed ?: 0f).toDouble(), (accuracy ?: 25f).toDouble())
            val r = runCatching { t.onFix(fix) }.getOrNull()
            latestHeading = motion.heading()
            latest = r; latestAt = if (atMs > 0) atMs else SystemClock.elapsedRealtime()
        }
    }

    /** Start (if the owner turned the real road on and a map is installed); false when it didn't. */
    fun start(): Boolean {
        if (thread != null) return true
        if (!com.daand.drivemusic.Prefs(ctx).realRoad) return false
        val pack = com.daand.drivemusic.roads.RoadPackStore.open(ctx) ?: return false
        val prefs = com.daand.drivemusic.Prefs(ctx)
        tracker = RoadTracker(pack, if (prefs.buildings3d) com.daand.drivemusic.roads.BuildingPackStore.open(ctx) else null)
        thread = HandlerThread("road-map").also { it.start(); worker = Handler(it.looper) }
        feed.addListener(listener)
        feed.start()
        return true
    }

    fun stop() {
        feed.stop()
        feed.removeListener(listener)
        thread?.quitSafely()
        thread = null; worker = null; tracker = null
        latest = null
    }

    /** The map's road if it is fresh enough to draw (a fix in the last [FRESH_MS]), else null. */
    fun fresh(): RoadAhead.Result? = latest?.takeIf { SystemClock.elapsedRealtime() - latestAt < FRESH_MS }

    companion object { const val FRESH_MS = 3_000L }
}
