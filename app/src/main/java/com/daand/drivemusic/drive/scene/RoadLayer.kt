package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView.Companion.CYCLE_DRAW_M
import com.daand.drivemusic.DriveCar3DView.Companion.LAND_DRAW_M
import com.daand.drivemusic.DriveCar3DView.Companion.MARKS_DRAW_M
import com.daand.drivemusic.DriveCar3DView.Companion.PARKING_DRAW_M
import com.daand.drivemusic.DriveCar3DView.Companion.ROAD_EASE
import com.daand.drivemusic.DriveCar3DView.Companion.ROAD_EVERY_MS
import com.daand.drivemusic.DriveCar3DView.Companion.SIDEWALK_DRAW_M
import com.daand.drivemusic.DriveCar3DView.Companion.SKIP_AA
import com.daand.drivemusic.DriveCar3DView.Companion.SKIP_AROUND
import com.daand.drivemusic.DriveCar3DView.Companion.SKIP_CYCLE
import com.daand.drivemusic.DriveCar3DView.Companion.SKIP_FADE
import com.daand.drivemusic.DriveCar3DView.Companion.SKIP_LAND
import com.daand.drivemusic.DriveCar3DView.Companion.SKIP_MARKS
import com.daand.drivemusic.DriveCar3DView.Companion.SKIP_PARKING
import com.daand.drivemusic.DriveCar3DView.Companion.SKIP_SIDEWALK
import com.daand.drivemusic.DriveCar3DView.Companion.benchSkip
import com.daand.drivemusic.Style
import com.daand.drivemusic.DriveCar3DView
import com.daand.drivemusic.drive.Tint

/** The road under and around the car: its geometry (asked for 30 times a second), the land, car parks, cycle paths, sidewalks, the roads around, the route, paint and the jam tint. */
class RoadLayer(v: DriveCar3DView) : SceneLayer(v) {
    private var roadGeo: RoadGeo? = null
    private var easedCentre: FloatArray? = null
    private var roadGeoAt = 0L
    private fun fill() = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun stroke(w: Float, cap: Paint.Cap = Paint.Cap.BUTT) = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = cap; strokeWidth = w * d }
    // Their colours follow the light outside: see [relight].
    private val roadPaint = fill()
    private val edgePaint = stroke(2f, Paint.Cap.ROUND)
    /** The edge line of the roads around: drawn as a wider fill under their tarmac. */
    private val aroundEdgePaint = fill()
    /** Lane lines of the roads around: the route's dash colour, fainter. */
    private val aroundLinePaint = stroke(2.5f)
    private val dashPaint = stroke(3f)
    private val linesPath = android.graphics.Path()
    private val stopPaint = fill(); private val markPaint = fill()
    private val cyclePaint = fill(); private val cycleSharedPaint = fill(); private val busPaint = fill()
    private val cyclePathPaint = fill(); private val sidewalkPaint = fill()
    private val waterPaint = fill(); private val waterEdge = stroke(1.5f)
    private val greenPaint = fill(); private val woodPaint = fill()
    private val parkingPaint = fill(); private val parkingEdge = stroke(1.5f)
    private val jamPaint = fill()
    private val stopTmp = FloatArray(8)
    private val wetPaint = fill().apply { color = 0xFF07090C.toInt() }
    private var lit: com.daand.drivemusic.drive.Daylight? = null

    private fun relight() {
        val l = v.light
        if (lit === l) return
        lit = l
        roadPaint.color = l[Tint.ROAD]; aroundEdgePaint.color = l[Tint.EDGE]
        aroundLinePaint.color = l[Tint.LINE]; aroundLinePaint.alpha = 150
        stopPaint.color = l[Tint.LINE]
        cyclePaint.color = l[Tint.CYCLE]; cycleSharedPaint.color = l[Tint.CYCLE_SHARED]; busPaint.color = l[Tint.BUS]
        cyclePathPaint.color = l[Tint.CYCLE_PATH]; sidewalkPaint.color = l[Tint.WALK]
        waterPaint.color = l[Tint.WATER]; waterEdge.color = l[Tint.WATER_EDGE]
        greenPaint.color = l[Tint.GREEN]; woodPaint.color = l[Tint.WOOD]
        parkingPaint.color = l[Tint.PARKING]; parkingEdge.color = l[Tint.LINE]; parkingEdge.alpha = 0x55
    }

    /** The road around the car in model units (see [geometry]): rebuilt when the road source has news. */
    internal class RoadGeo(val centreM: FloatArray, val layout: com.daand.drivemusic.drive.RoadLayout,
                          val surface: FloatArray, val edges: List<FloatArray>, val solid: List<FloatArray>, val sides: List<FloatArray>,
                          val buildings: List<com.daand.drivemusic.drive.Buildings3D.Block> = emptyList(),
                          /** Roundabouts' edges (both sides of each ring), so a ring reads as a roundabout. */
                          val ringEdges: List<FloatArray> = emptyList(),
                          val pose: com.daand.drivemusic.drive.MapRoad.Pose = com.daand.drivemusic.drive.MapRoad.Pose.NONE,
                          /** Every road round the car (model units, moved on to now), drawn under the rest. */
                          val network: List<FloatArray> = emptyList(),
                          /** Car park areas round the car (model units, moved on to now), drawn under the roads. */
                          val parking: List<FloatArray> = emptyList(),
                          /** Water, green areas and woods (model units, moved on to now), drawn under everything. */
                          val land: com.daand.drivemusic.roads.LandAround = com.daand.drivemusic.roads.LandAround.NONE,
                          /** Road markings (model units, moved on to now), by paint. */
                          val marks: com.daand.drivemusic.roads.MarksAround = com.daand.drivemusic.roads.MarksAround.NONE,
                          /** The roads around made wider by an edge line (drawn under them), their solid lane lines and their dashes. */
                          val aroundEdges: List<FloatArray> = emptyList(), val aroundSolid: List<FloatArray> = emptyList(),
                          val aroundDashes: List<FloatArray> = emptyList())

    internal fun geometry(now: Long): RoadGeo {
        roadGeo?.let { if (now - roadGeoAt < ROAD_EVERY_MS) return it }
        val since = if (roadGeoAt == 0L) ROAD_EVERY_MS else minOf(now - roadGeoAt, 500L)
        val share = 1f - Math.pow((1f - ROAD_EASE).toDouble(), since / 100.0).toFloat()
        val r = runCatching { v.roadAround?.invoke() }.getOrNull()
        v.roadNow = r
        // Eased towards the new shape (the map comes once a second, the steering in steps): the road flows, never jumps.
        val target = r?.centre ?: straightRoad
        // First carried along by what moved under the car since last time (the map's dead reckoning), so the easing
        // only smooths real changes (a new route ahead, the map coming or going) and never trails the car in a bend.
        val eased = easedCentre?.takeIf { it.size == target.size }
            ?.let { prev -> r?.step?.let { com.daand.drivemusic.drive.RoadShape.follow(prev, it) } ?: prev }
        // On the map the route is drawn exactly where the map has it: everything round it (the roads around, side
        // roads, markings, car parks, buildings) comes straight from the map, so easing the route alone put it beside
        // its own street - a ghost road, over 2 m off in 11% of the demo's frames, up to 12.7 m (9 Dec 2026). The
        // map's picture is already smooth (the glide between fixes); only the gyro's guess, off the map, is eased.
        val centre = if (eased == null || !flowing() || r?.fromMap == true) target.copyOf()
            else com.daand.drivemusic.drive.RoadShape.ease(eased, target, share)
        easedCentre = centre
        val lay = r?.layout ?: com.daand.drivemusic.drive.RoadLayout.TWO_WAY
        val rs = com.daand.drivemusic.drive.RoadShape
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        fun units(a: FloatArray) = FloatArray(a.size) { a[it] / u }
        val rib = rs.ribbon(centre, lay.leftEdge, -lay.rightEdge)
        val left = units(rib.left); val right = units(rib.right)
        val surface = FloatArray(left.size + right.size)
        System.arraycopy(left, 0, surface, 0, left.size)
        for (k in 0 until right.size / 2) { val from = right.size / 2 - 1 - k; surface[left.size + 2 * k] = right[2 * from]; surface[left.size + 2 * k + 1] = right[2 * from + 1] }
        val solid = lay.lines.filter { !it.dashed }.map { units(rs.ribbon(centre, it.offset, 0f).left) }
        val ringEdges = ArrayList<FloatArray>()
        val sides = r?.sideRoads.orEmpty().map { sr ->
            val sb = rs.ribbon(sr.centre, sr.halfWidth, sr.halfWidth)
            val l = units(sb.left); val rr = units(sb.right)
            if (sr.ring) { ringEdges += l; ringEdges += rr }
            FloatArray(l.size + rr.size).also { out ->
                System.arraycopy(l, 0, out, 0, l.size)
                for (k in 0 until rr.size / 2) { val from = rr.size / 2 - 1 - k; out[l.size + 2 * k] = rr[2 * from]; out[l.size + 2 * k + 1] = rr[2 * from + 1] }
            }
        }
        v.travelledAtGeo = v.travelled
        // Every road round the car: its outlines (fixed per GPS fix) moved on by the pose, into buffers kept while the
        // fix's picture lasts (rebuilt 30 times a second: no new arrays each time).
        // Only the pieces that can show: the 300 m are there so the road is never missing, but past ~160 m (the
        // drawn route ends at 120 m) nothing is visible.
        val pose = r?.pose ?: com.daand.drivemusic.drive.MapRoad.Pose.NONE
        return RoadGeo(centre, lay, surface, listOf(left, right), solid, sides, r?.buildings.orEmpty(), ringEdges,
            pose, networkPosed.update(r?.network.orEmpty(), pose, u), parkingPosed.update(r?.parking.orEmpty(), pose, u, PARKING_DRAW_M),
            r?.land?.takeIf { it.count > 0 }?.let { l ->
                com.daand.drivemusic.roads.LandAround(landPosed[0].update(l.water, pose, u, LAND_DRAW_M),
                    landPosed[1].update(l.green, pose, u, LAND_DRAW_M), landPosed[2].update(l.wood, pose, u, LAND_DRAW_M))
            } ?: com.daand.drivemusic.roads.LandAround.NONE,
            r?.marks?.takeIf { !it.isEmpty }?.let { m ->
                // Paint and cycle paths far off are a few pixels in the fade: drawn nearer than the roads (less to fill).
                com.daand.drivemusic.roads.MarksAround(markPosed[0].update(m.white, pose, u, MARKS_DRAW_M), markPosed[1].update(m.cycle, pose, u, MARKS_DRAW_M),
                    markPosed[2].update(m.cycleShared, pose, u, MARKS_DRAW_M), markPosed[3].update(m.bus, pose, u, MARKS_DRAW_M), markPosed[4].update(m.shoulder, pose, u),
                    markPosed[5].update(m.cyclePath, pose, u, CYCLE_DRAW_M), markPosed[6].update(m.sidewalk, pose, u, SIDEWALK_DRAW_M))
            } ?: com.daand.drivemusic.roads.MarksAround.NONE,
            aroundEdges = aroundEdgePosed.update(r?.networkEdges.orEmpty(), pose, u),
            aroundSolid = aroundSolidPosed.update(r?.networkSolid.orEmpty(), pose, u, MARKS_DRAW_M),
            aroundDashes = aroundDashPosed.update(r?.networkDashes.orEmpty(), pose, u, MARKS_DRAW_M))
            .also { roadGeo = it; roadGeoAt = now }
    }
    private val straightRoad by lazy { com.daand.drivemusic.drive.RoadShape.build(null) }
    private val networkPosed = Posed()
    private val aroundEdgePosed = Posed()
    private val aroundSolidPosed = Posed()
    private val aroundDashPosed = Posed()
    private val parkingPosed = Posed()
    private val landPosed = Array(3) { Posed() }
    private val markPosed = Array(7) { Posed() }


    /**
     * The road in [frame]'s perspective: where it goes (straight, or bending with the car and the map), its
     * surface and side roads, edges, lane lines (dashes moving with the car), darker when wet; fading out away
     * from the car.
     */
    private val groundPaints by lazy { arrayOf(roadPaint, aroundEdgePaint, aroundLinePaint, parkingPaint, parkingEdge, waterPaint, waterEdge, greenPaint, woodPaint, cyclePathPaint, sidewalkPaint, markPaint, cyclePaint, cycleSharedPaint, busPaint) }

    fun drawRoad(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, alpha: Float) {
        val geo = geometry(android.os.SystemClock.uptimeMillis())
        // The road is worked out 30 times a second; in between it moves on with the car every frame (a 120 Hz screen
        // otherwise showed it stepping forward - owner, 9 Dec 2026: "the roads look very jumpy").
        g.shiftY = v.signalMoved()
        try { drawRoadShifted(canvas, dst, g, frame, alpha, geo) } finally { g.shiftY = 0f }
    }

    private fun drawRoadShifted(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, alpha: Float, geo: RoadGeo) {
        relight()
        val skip = benchSkip
        val aa = skip and SKIP_AA == 0
        if (groundPaints[0].isAntiAlias != aa) for (pt in groundPaints) pt.isAntiAlias = aa
        // Ground pieces wholly off the view or past the haze are not built into the paths (owner, 9 Dec 2026: "have it not
        // render things that cant be seen"); the haze itself is in each paint, not an offscreen layer masked afterwards.
        kit.haze(dst, v)
        kit.fadeOn = skip and SKIP_FADE == 0; kit.fadeAlpha = alpha
        // Water, green areas and woods flat on the ground, under everything (the land map): water with a faint lighter
        // edge, green and wood plain fills. One path and one draw per kind.
        if (skip and SKIP_LAND == 0 && geo.land.count > 0) {
            if (kit.unionGround(g, frame, dst, geo.land.water)) { kit.drawFaded(canvas, kit.unionPath, waterPaint, LAND_DRAW_M); kit.drawFaded(canvas, kit.unionPath, waterEdge, LAND_DRAW_M) }
            if (kit.unionGround(g, frame, dst, geo.land.green)) kit.drawFaded(canvas, kit.unionPath, greenPaint, LAND_DRAW_M)
            if (kit.unionGround(g, frame, dst, geo.land.wood)) kit.drawFaded(canvas, kit.unionPath, woodPaint, LAND_DRAW_M)
        }
        // Car parks next (above the land): a slightly lighter, flat tarmac with a faint edge. One path for all of
        // them, filled and outlined: with the roads within 300 m drawn, a draw per piece came to 100+ a frame - and the
        // phone's GPU work grows with them (owner, 9 Dec 2026: "major performance issue" in the view from behind).
        if (skip and SKIP_PARKING == 0 && kit.unionGround(g, frame, dst, geo.parking)) { kit.drawFaded(canvas, kit.unionPath, parkingPaint, PARKING_DRAW_M); kit.drawFaded(canvas, kit.unionPath, parkingEdge, PARKING_DRAW_M) }
        // Cycle paths beside the roads (the cycle-path map), under the roads where they cross.
        if (skip and SKIP_CYCLE == 0) kit.fillGround(canvas, g, frame, dst, geo.marks.cyclePath, cyclePathPaint, CYCLE_DRAW_M)
        // Sidewalks (the sidewalk map): pale strips over the cycle paths, under the roads.
        if (skip and SKIP_SIDEWALK == 0) kit.fillGround(canvas, g, frame, dst, geo.marks.sidewalk, sidewalkPaint, SIDEWALK_DRAW_M)
        // The roads around, the side roads and hard shoulders: all plain tarmac, so one path and one draw.
        // First the same roads a touch wider in the edge colour: the tarmac on top then leaves an outline only round the
        // outside of all of them together (an edge line never runs across a junction or between two carriageways that touch).
        if (skip and SKIP_AROUND == 0 && kit.unionGround(g, frame, dst, geo.aroundEdges)) kit.drawFaded(canvas, kit.unionPath, aroundEdgePaint)
        if (skip and SKIP_AROUND == 0 && kit.unionGround(g, frame, dst, geo.network, geo.sides, geo.marks.shoulder)) kit.drawFaded(canvas, kit.unionPath, roadPaint)
        // Lane lines of the roads around (the opposite carriageway, crossing roads): faint, under the route's tarmac,
        // so the route's own surface covers them wherever it runs over the same road. One path, one draw.
        if (skip and SKIP_AROUND == 0 && (geo.aroundSolid.isNotEmpty() || geo.aroundDashes.isNotEmpty())) {
            linesPath.reset()
            for (sl in geo.aroundSolid) kit.lineInto(dst, g, frame, sl, linesPath)
            for (dash in geo.aroundDashes) kit.lineInto(dst, g, frame, dash, linesPath)
            if (!linesPath.isEmpty) kit.drawFaded(canvas, linesPath, aroundLinePaint, MARKS_DRAW_M)
        }
        kit.groundPath(g, frame, dst, geo.surface)?.let {
            kit.drawFaded(canvas, it, roadPaint)
            // Rain: the tarmac darker and glossier (the lamps' reflections come with the scene).
            if (v.wet > 0.01f) { wetPaint.alpha = (v.wet * 0.38f * 255).toInt(); kit.drawFaded(canvas, it, wetPaint) }
        }
        // Coloured lanes (the road map's tags): red cycle lanes, softer suggestion lanes, darker bus lanes.
        if (skip and SKIP_MARKS == 0) {
            kit.fillGround(canvas, g, frame, dst, geo.marks.bus, busPaint, MARKS_DRAW_M)
            kit.fillGround(canvas, g, frame, dst, geo.marks.cycle, cyclePaint, MARKS_DRAW_M)
            kit.fillGround(canvas, g, frame, dst, geo.marks.cycleShared, cycleSharedPaint, MARKS_DRAW_M)
        }
        // A live traffic jam on the road ahead: the car's half of the road tinted where the queue stands.
        v.roadNow?.jam?.let { j ->
            if (j.fromM.isNaN()) return@let
            val band = com.daand.drivemusic.drive.RoadShape.band(geo.centreM, maxOf(j.fromM, 0f), j.toM,
                geo.layout.mineLeft, geo.layout.rightEdge) ?: return@let
            for (k in band.indices) band[k] /= DriveCar.METRES_PER_UNIT.toFloat()
            jamPaint.color = if (j.kind == com.daand.drivemusic.traffic.Jam.SLOW) Style.AMBER else Style.DANGER
            jamPaint.alpha = 85
            kit.groundPath(g, frame, dst, band)?.let { kit.drawFaded(canvas, it, jamPaint) }
        }
        val rb = v.eggs.rainbowNow()
        edgePaint.color = rb ?: v.light[Tint.EDGE]; dashPaint.color = rb ?: v.light[Tint.LINE]
        // Every edge in one path, every lane line and dash in another: one draw each instead of dozens.
        linesPath.reset()
        for (e in geo.edges) kit.lineInto(dst, g, frame, e, linesPath)
        for (e in geo.ringEdges) kit.lineInto(dst, g, frame, e, linesPath)
        if (!linesPath.isEmpty) kit.drawFaded(canvas, linesPath, edgePaint)
        linesPath.reset()
        for (sl in geo.solid) kit.lineInto(dst, g, frame, sl, linesPath)
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        for (ln in geo.layout.lines) if (ln.dashed) {
            // The dashes' phase as of when the road was worked out: the ground shift moves them on from there.
            for (dash in com.daand.drivemusic.drive.RoadShape.dashes(geo.centreM, v.travelledAtGeo * u, offsetX = ln.offset)) {
                for (k in dash.indices) dash[k] /= u
                kit.lineInto(dst, g, frame, dash, linesPath)
            }
        }
        if (!linesPath.isEmpty) kit.drawFaded(canvas, linesPath, dashPaint)
        // White paint the map knows: lane arrows, zebras, shark's teeth, stop lines.
        markPaint.color = rb ?: v.light[Tint.LINE]
        if (skip and SKIP_MARKS == 0) kit.fillGround(canvas, g, frame, dst, geo.marks.white, markPaint, MARKS_DRAW_M)
        // Traffic lights ahead (the traffic-lights map): the painted stop line across the car's half of the road.
        v.roadNow?.signals?.let { list ->
            val on = v.signalMoved()
            for (s in list) {
                val a = kit.signalFade(s.aheadM - on * u)
                if (a <= 0.01f) continue
                for (k in 0 until 8) stopTmp[k] = s.stopLine[k] / u      // moved on by the ground shift
                stopPaint.alpha = (a * 235).toInt()
                kit.groundPath(g, frame, dst, stopTmp)?.let { kit.drawFaded(canvas, it, stopPaint) }
            }
        }
    }
}
