package com.daand.drivemusic.drive

import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView
import com.daand.drivemusic.Style
import com.daand.drivemusic.roads.RoadAhead
import com.daand.drivemusic.traffic.Jam
import com.daand.drivemusic.traffic.JamAhead

/**
 * What things are drawn in, by their number for Rust. The first eight mean something to it (rust/render/src/lib.rs); the
 * rest only colours the ground, up to [reachM] ahead, where that kind of thing stops being sent.
 */
enum class Ink(private val tint: Tint, val reachM: Float = 1f, private val alpha: Int = 255) {
    SKY_TOP(Tint.SKY_TOP), SKY_MID(Tint.SKY_MID), SKY_LOW(Tint.SKY_LOW), GROUND(Tint.GROUND),
    WALL(Tint.WALL), ROOF(Tint.ROOF), TRUNK(Tint.TRUNK), CROWN(Tint.CROWN),
    WATER(Tint.WATER, DriveCar3DView.LAND_DRAW_M), WATER_EDGE(Tint.WATER_EDGE, DriveCar3DView.LAND_DRAW_M),
    GREEN(Tint.GREEN, DriveCar3DView.LAND_DRAW_M), WOOD(Tint.WOOD, DriveCar3DView.LAND_DRAW_M),
    PARKING(Tint.PARKING, DriveCar3DView.PARKING_DRAW_M), PARKING_EDGE(Tint.LINE, DriveCar3DView.PARKING_DRAW_M, 0x55),
    CYCLE_PATH(Tint.CYCLE_PATH, DriveCar3DView.CYCLE_DRAW_M), WALK(Tint.WALK, DriveCar3DView.SIDEWALK_DRAW_M),
    ROAD(Tint.ROAD, DriveCar3DView.NETWORK_DRAW_M), EDGE(Tint.EDGE, DriveCar3DView.NETWORK_DRAW_M),
    LINE(Tint.LINE, DriveCar3DView.NETWORK_DRAW_M), FAINT_LINE(Tint.LINE, DriveCar3DView.MARKS_DRAW_M, 150),
    BUS(Tint.BUS, DriveCar3DView.MARKS_DRAW_M), CYCLE(Tint.CYCLE, DriveCar3DView.MARKS_DRAW_M), CYCLE_SHARED(Tint.CYCLE_SHARED, DriveCar3DView.MARKS_DRAW_M),
    PAINT(Tint.LINE, DriveCar3DView.MARKS_DRAW_M), STOP_LINE(Tint.LINE, DriveCar3DView.SIGNAL_SHOW_M, 235),
    JAM_SLOW(Tint.LINE, DriveCar3DView.NETWORK_DRAW_M, 85), JAM(Tint.LINE, DriveCar3DView.NETWORK_DRAW_M, 85);

    private fun of(l: Daylight): Int {
        val c = when (this) { JAM_SLOW -> Style.AMBER; JAM -> Style.DANGER; else -> l[tint] }
        return (c and 0xFFFFFF) or (alpha shl 24)
    }

    companion object {
        fun colours(l: Daylight) = IntArray(entries.size) { entries[it].of(l) }
        val REACH = FloatArray(entries.size) { entries[it].reachM }
    }
}

/**
 * One map picture as the Rust scene takes it (rust/render/src/picture.rs): one record after the other, in drawing order,
 * each 8 numbers (colour, left edge, right edge, dash, gap, kind, metres along at its first point, points) and then its
 * points, in metres in the picture's own frame. The rules for lanes are [MapRoad.networkArt]'s.
 */
object ScenePicture {
    /** Added to a colour: the dashes stay where they are on the road from one picture to the next. */
    private const val MOVES = 64
    private const val LINE_M = 0.15f
    private const val ROUND_ENDS = 1f; internal const val AREA = 2f; private const val HOUSE = 3f; private const val TREES = 4f; private const val LANE = 5f; internal const val BOARD = 6f

    fun of(r: RoadAhead.Result, jam: JamAhead? = null): FloatArray {
        val out = Records(65_536)
        for (w in r.land.water) { out.area(Ink.WATER, w); out.outline(Ink.WATER_EDGE, w) }
        for (g in r.land.green) out.area(Ink.GREEN, g)
        for (w in r.land.wood) out.area(Ink.WOOD, w)
        for (p in r.parking) { out.area(Ink.PARKING, p); out.outline(Ink.PARKING_EDGE, p) }
        for (c in r.marks.cyclePath) out.lane(Ink.CYCLE_PATH, c)
        for (s in r.marks.sidewalk) out.lane(Ink.WALK, s)
        roads(r, out)
        for (b in r.marks.bus) out.lane(Ink.BUS, b)
        for (c in r.marks.cycle) out.lane(Ink.CYCLE, c)
        for (c in r.marks.cycleShared) out.lane(Ink.CYCLE_SHARED, c)
        route(r, jam, out)
        for (m in r.marks.white) out.area(Ink.PAINT, m)
        for (s in MapRoad.signals(r, MapRoad.Pose.NONE, 0f)) out.area(Ink.STOP_LINE, s.stopLine)
        for (b in r.buildings) out.add(Ink.WALL, b.heightM, 0f, b.pts, kind = HOUSE)
        if (r.trees.isNotEmpty()) out.add(Ink.CROWN, 0f, 0f, r.trees, kind = TREES)
        return out.done()
    }

    /** All roads' tarmac, ours last, over the lines of the others. */
    private fun roads(r: RoadAhead.Result, out: Records) {
        class Way(val line: FloatArray, val half: Float, val lanes: Int, val mine: Int, val oneway: Boolean)
        val ways = r.network.filter { it.points.size >= 2 }.map { w ->
            Way(FloatArray(w.points.size * 2) { i -> w.points[i / 2].let { p -> if (i % 2 == 0) p.x else p.y } },
                (w.widthM / 2).coerceIn(2f, 8f), w.lanesTotal, if (w.oneway) w.lanesTotal else w.lanesPerDirection.coerceIn(1, maxOf(1, w.lanesTotal - 1)), w.oneway)
        }
        val route = MapRoad.laneLine(r).takeIf { it.size >= 4 }
        val lay = MapRoad.layout(r)
        // First a little wider in the edge colour, then the tarmac: an outline only round the outside of all roads together.
        if (route != null) out.add(Ink.EDGE, lay.leftEdge + MapRoad.AROUND_EDGE_M, lay.rightEdge - MapRoad.AROUND_EDGE_M, route)
        for (w in ways) out.add(Ink.EDGE, w.half + MapRoad.AROUND_EDGE_M, -w.half - MapRoad.AROUND_EDGE_M, w.line, kind = ROUND_ENDS)
        for (w in ways) out.add(Ink.ROAD, w.half, -w.half, w.line, kind = ROUND_ENDS)
        for (s in r.marks.shoulder) out.lane(Ink.ROAD, s)
        for (w in ways) for (i in 1 until w.lanes) {
            val at = -w.half + i * 2 * w.half / w.lanes
            out.line(Ink.FAINT_LINE.ordinal, at, w.line, dashed = i != w.mine || w.oneway || w.lanes <= 2, along = 0f)
        }
        if (route != null) out.add(Ink.ROAD, lay.leftEdge, lay.rightEdge, route)
    }

    /** What is on our own road: the queue ahead and the lane lines. */
    private fun route(r: RoadAhead.Result, jam: JamAhead?, out: Records) {
        val route = MapRoad.laneLine(r).takeIf { it.size >= 4 } ?: return
        val lay = MapRoad.layout(r)
        if (jam != null && !jam.fromM.isNaN()) {
            val ahead = MapRoad.aheadLine(r, MapRoad.Pose.NONE)
            cut(FloatArray(ahead.size * 2) { i -> ahead[i / 2].let { if (i % 2 == 0) it.x else it.y } }, maxOf(jam.fromM, 0f), jam.toM)
                ?.let { out.add(if (jam.kind == Jam.SLOW) Ink.JAM_SLOW else Ink.JAM, lay.mineLeft, lay.rightEdge, it) }
        }
        // Counted from the car.
        var behind = 0f
        for (i in 1..minOf(r.carIndex, route.size / 2 - 1)) behind += kotlin.math.hypot(route[2 * i] - route[2 * i - 2], route[2 * i + 1] - route[2 * i - 1])
        for (l in lay.lines) out.line(Ink.LINE.ordinal + MOVES, l.offset, route, l.dashed, -behind)
    }

    /** The piece of [line] from [from] to [to] metres along it, or null. */
    internal fun cut(line: FloatArray, from: Float, to: Float): FloatArray? {
        val out = ArrayList<Float>()
        var s = 0f
        for (i in 1 until line.size / 2) {
            val ax = line[2 * i - 2]; val ay = line[2 * i - 1]; val bx = line[2 * i]; val by = line[2 * i + 1]
            val l = kotlin.math.hypot(bx - ax, by - ay)
            if (l > 0f && s + l > from && s < to) {
                fun at(m: Float) { val t = ((m - s) / l).coerceIn(0f, 1f); out += ax + (bx - ax) * t; out += ay + (by - ay) * t }
                if (out.isEmpty()) at(from)
                at(to)
            }
            s += l
        }
        return out.toFloatArray().takeIf { it.size >= 4 }
    }

    internal class Records(room: Int) {
        private var a = FloatArray(room); private var n = 0
        fun put(colour: Int, left: Float, right: Float, points: FloatArray, dash: Float = 0f, gap: Float = 0f, kind: Float = 0f, along: Float = 0f, close: Boolean = false) {
            val more = if (close) 2 else 0
            if (n + 8 + points.size + more > a.size) a = a.copyOf(maxOf(a.size * 2, n + 8 + points.size + more))
            a[n++] = colour.toFloat(); a[n++] = left; a[n++] = right; a[n++] = dash; a[n++] = gap; a[n++] = kind; a[n++] = along
            a[n++] = ((points.size + more) / 2).toFloat()
            System.arraycopy(points, 0, a, n, points.size); n += points.size
            if (close) { a[n++] = points[0]; a[n++] = points[1] }
        }
        fun add(ink: Ink, left: Float, right: Float, line: FloatArray, kind: Float = 0f) = put(ink.ordinal, left, right, line, kind = kind)
        fun area(ink: Ink, outline: FloatArray) = add(ink, 0f, 0f, outline, AREA)
        /** ... beside a road: rounded in the bends as the road is. */
        fun lane(ink: Ink, outline: FloatArray) = add(ink, 0f, 0f, outline, LANE)
        fun outline(ink: Ink, points: FloatArray) { if (points.size >= 6) put(ink.ordinal, LINE_M, -LINE_M, points, close = true) }
        fun line(colour: Int, at: Float, line: FloatArray, dashed: Boolean, along: Float) =
            put(colour, at + LINE_M / 2, at - LINE_M / 2, line, if (dashed) DriveCar.DASH_M.toFloat() else 0f, DriveCar.GAP_M.toFloat(), along = along)
        fun done() = a.copyOf(n)
    }
}
