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
     * Where the car is now in a map picture made at the last GPS fix: it drove [MapRoad.pose]'s distance along
     * its lane since. A point p of the picture is now at R(turn) (p - o): moved back by the way driven, and
     * turned the other way by what the road turned (positive [turn] = the road bent right). Following the road
     * like this, a bend between two fixes (they come once a second) is driven round, not slid through.
     */
    class Pose(val ox: Float, val oy: Float, val turn: Float) {
        private val c = kotlin.math.cos(turn); private val s = kotlin.math.sin(turn)
        fun x(px: Float, py: Float) = (px - ox) * c - (py - oy) * s
        fun y(px: Float, py: Float) = (px - ox) * s + (py - oy) * c
        companion object { val NONE = Pose(0f, 0f, 0f) }
    }

    /** The line through the car's lane, rear to front (car frame, metres), as the map picture has it. */
    private fun laneLine(r: RoadAhead.Result): FloatArray {
        val arr = FloatArray(r.centre.size * 2)
        r.centre.forEachIndexed { i, p -> arr[2 * i] = p.x; arr[2 * i + 1] = p.y }
        return RoadShape.ribbon(arr, 0f, r.carOffsetM).right
    }

    /** [movedM] driven along the car's lane since the picture was made (see [Pose]); none for nothing driven. */
    fun pose(r: RoadAhead.Result, movedM: Float): Pose {
        if (r.centre.size < 2 || movedM <= 0f) return Pose.NONE
        val lane = laneLine(r)
        val n = lane.size / 2
        // Arc length along the lane, zero where it passes the car (y = 0).
        val s = FloatArray(n)
        for (i in 1 until n) s[i] = s[i - 1] + kotlin.math.hypot(lane[2 * i] - lane[2 * i - 2], lane[2 * i + 1] - lane[2 * i - 1])
        var s0 = 0f
        for (i in 1 until n) {
            val ya = lane[2 * i - 1]; val yb = lane[2 * i + 1]
            if (ya > 0f && yb <= 0f) { s0 = s[i - 1] + (s[i] - s[i - 1]) * (ya / (ya - yb)); break }
        }
        fun at(d: Float, out: FloatArray) {
            val t = d.coerceIn(0f, s[n - 1])
            var i = 1
            while (i < n - 1 && s[i] < t) i++
            val f = if (s[i] - s[i - 1] < 1e-6f) 0f else ((t - s[i - 1]) / (s[i] - s[i - 1])).coerceIn(0f, 1f)
            out[0] = lane[2 * i - 2] + (lane[2 * i] - lane[2 * i - 2]) * f
            out[1] = lane[2 * i - 1] + (lane[2 * i + 1] - lane[2 * i - 1]) * f
        }
        val a = FloatArray(2); val b = FloatArray(2); val p0 = FloatArray(2); val p1 = FloatArray(2)
        fun angle(d: Float): Float {
            at(d - 3f, a); at(d + 3f, b)
            return kotlin.math.atan2(-(b[0] - a[0]), -(b[1] - a[1]))   // 0 = straight ahead (-y), positive = bent right
        }
        at(s0, p0); at(s0 + movedM, p1)
        return Pose(p1[0] - p0[0], p1[1] - p0[1], angle(s0 + movedM) - angle(s0))
    }

    /**
     * The line through the car's lane ahead of the car (car frame, metres, from the car outwards), with the map
     * picture moved on by [pose] (driven since the GPS fix it was made from: fixes come once a second).
     */
    fun aheadLine(r: RoadAhead.Result, pose: Pose): List<PointF> {
        if (r.centre.size < 2) return emptyList()
        val raw = laneLine(r)
        val lane = FloatArray(raw.size)
        for (i in 0 until raw.size / 2) { lane[2 * i] = pose.x(raw[2 * i], raw[2 * i + 1]); lane[2 * i + 1] = pose.y(raw[2 * i], raw[2 * i + 1]) }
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
    fun sideRoads(r: RoadAhead.Result, pose: Pose): List<RoadAround.SideRoad> = r.sideRoads.mapNotNull { s ->
        if (s.points.size < 2) null
        else RoadAround.SideRoad(FloatArray(s.points.size * 2) { i ->
            val p = s.points[i / 2]
            if (i % 2 == 0) pose.x(p.x, p.y) else pose.y(p.x, p.y)
        }, (s.widthM / 2).coerceIn(2f, 8f))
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
    /** The GPS speed (m/s) at that fix, null without one: moves the map on when the car's own speed isn't read. */
    @Volatile var latestSpeedMs: Float? = null; private set

    private val listener = LocationFeed.Listener { lat, lon, bearing, speed, accuracy, atMs ->
        worker?.post {
            val t = tracker ?: return@post
            val fix = MapMatcher.Fix(lat, lon, bearing?.toDouble(), (speed ?: 0f).toDouble(), (accuracy ?: 25f).toDouble())
            // The picture is turned to the car's heading: the gyro-smoothed one (CarMotion, nudged by every fix)
            // rather than the raw GPS bearing, which wobbles a few degrees from fix to fix (6 m at 120 m ahead).
            val heading = if (motion.hasHeading()) Math.toDegrees(motion.heading().toDouble()) else bearing?.toDouble()
            val r = runCatching { t.onFix(fix, heading) }.getOrNull()
            latestHeading = motion.heading()
            latestSpeedMs = speed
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
