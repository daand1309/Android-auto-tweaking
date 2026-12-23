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
    ROAD(Tint.ROAD, DriveCar3DView.NETWORK_DRAW_M), BRICK(Tint.BRICK, DriveCar3DView.NETWORK_DRAW_M), EDGE(Tint.EDGE, DriveCar3DView.NETWORK_DRAW_M),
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
 * points, in metres in the picture's own frame. What is painted on a road: [RoadPaint].
 */
object ScenePicture {
    /** Added to a colour: the dashes stay where they are on the road from one picture to the next. */
    private const val MOVES = 64
    private const val LINE_M = 0.15f
    private const val ROUND_ENDS = 1f; internal const val AREA = 2f; private const val HOUSE = 3f; private const val TREES = 4f; private const val LANE = 5f; internal const val BOARD = 6f; private const val SURFACES = 7f
    /** The parts of the real surfaces. */
    private const val THE_OTHERS = 0; private const val ROADS = 1; private const val THE_REST = 2

    /** [prefs]: which of the real surfaces are wanted (all). */
    fun of(r: RoadAhead.Result, jam: JamAhead? = null, prefs: com.daand.drivemusic.Prefs? = null): FloatArray {
        val out = Records(65_536)
        for (w in r.land.water) { out.area(Ink.WATER, w); out.outline(Ink.WATER_EDGE, w) }
        for (g in r.land.green) out.area(Ink.GREEN, g)
        for (w in r.land.wood) out.area(Ink.WOOD, w)
        for (p in r.parking) { out.area(Ink.PARKING, p); out.outline(Ink.PARKING_EDGE, p) }
        roads(r, prefs, out)
        queue(r, jam, out)
        for (s in MapRoad.signals(r, MapRoad.Pose.NONE, 0f)) out.area(Ink.STOP_LINE, s.stopLine)
        for (b in r.buildings) out.add(Ink.WALL, b.heightM, 0f, b.pts, kind = HOUSE)
        if (r.trees.isNotEmpty()) out.add(Ink.CROWN, 0f, 0f, r.trees, kind = TREES)
        return out.done()
    }

    /**
     * Every road round the car, ours among them: each piece with its own width and lines, so a road that splits round an
     * island is two halves there and one road again behind it. What goes round a whole crossing goes under the next layer
     * of tarmac: that leaves it only along the outside of all roads together, never across a side road's mouth.
     */
    private fun roads(r: RoadAhead.Result, prefs: com.daand.drivemusic.Prefs?, out: Records) {
        val ways = r.network.filter { it.points.size >= 2 }.map { w -> w to RoadPaint.of(w.cls, w.link, w.roundabout, w.oneway, w.lanesTotal, w.lanesPerDirection, w.widthM, w.maxSpeedKmh) }
        if (ways.isEmpty()) { beside(r, out); alone(r, out); return painted(r, out) }
        val lines = ways.map { (w, _) -> FloatArray(w.points.size * 2) { i -> w.points[i / 2].let { p -> if (i % 2 == 0) p.x else p.y } } }
        fun each(draw: (RoadPaint, FloatArray) -> Unit) { for ((i, w) in ways.withIndex()) draw(w.second, lines[i]) }
        // On somebody's own ground the real surfaces often have no road.
        for ((i, w) in ways.withIndex()) if (w.first.cls == com.daand.drivemusic.roads.RoadWay.CLASS_SERVICE) out.add(Ink.ROAD, w.second.left, w.second.right, lines[i], kind = ROUND_ENDS)
        // What goes over or under our road lies under it here, lines and all.
        val ours = level(r)
        val (own, others) = ways.indices.partition { ways[it].first.level == ours }
        fun edges(some: List<Int>, motorway: Boolean) {
            val those = some.filter { (ways[it].first.cls == 0) == motorway }
            for (i in those) ways[i].second.edge?.let { e -> out.put(Ink.LINE.ordinal, e.left, e.right, lines[i], e.dash, e.gap, along = ways[i].first.alongM) }
            for (i in those) ways[i].second.let { p -> out.add(Ink.ROAD, p.inner(p.left, p.edge?.left), p.inner(p.right, p.edge?.right), lines[i], kind = ROUND_ENDS) }
        }
        // Lines between lanes stop where their road ends on a crossing.
        val at = HashMap<RoadAhead.Pt, ArrayList<Int>>()
        for ((i, w) in ways.withIndex()) for ((k, p) in w.first.points.withIndex()) at.getOrPut(p) { ArrayList(2) }.let { it += i; if (k in 1 until w.first.points.size - 1) it += i }
        fun short(i: Int, end: RoadAhead.Pt) = at.getValue(end).let { arms -> if (arms.size < 3) 0f else arms.filter { it != i }.maxOfOrNull { ways[it].first.widthM / 2 } ?: 0f }
        fun lanes(some: List<Int>) {
            for (i in some) {
                val (w, paint) = ways[i]
                if (paint.lines.isEmpty()) continue
                val from = short(i, w.points.first())
                val l = cut(lines[i], from, length(lines[i]) - short(i, w.points.last())) ?: continue
                for (s in paint.lines) out.put((if (s.green) Ink.GREEN else Ink.LINE).ordinal, s.at + s.width / 2, s.at - s.width / 2, l, s.dash, s.gap, along = w.alongM + from)
            }
        }
        var from = out.instead(prefs, r, THE_OTHERS)
        beside(r, out)
        each { p, l -> if (p.kerb) out.add(Ink.EDGE, p.left + MapRoad.AROUND_EDGE_M, p.right - MapRoad.AROUND_EDGE_M, l, kind = ROUND_ENDS) }
        each { p, l -> out.add(Ink.ROAD, p.left, p.right, l, kind = ROUND_ENDS) }
        for (s in r.marks.shoulder) out.lane(Ink.ROAD, s)
        edges(others, motorway = false)
        out.insteadOf(from)
        // Between a motorway's lanes and its hard shoulder: no outline has that line.
        edges(others, motorway = true)
        lanes(others)
        from = out.instead(prefs, r, ROADS)
        if (others.isNotEmpty()) for (i in own) out.add(Ink.ROAD, ways[i].second.left, ways[i].second.right, lines[i])
        edges(own, motorway = false)
        out.insteadOf(from)
        edges(own, motorway = true)
        lanes(own)
        painted(r, out)
        // Islands, pavements and kerbs over the paint: that lies on a road or nowhere.
        out.instead(prefs, r, THE_REST)
    }

    /** What the map says is painted on our road and beside it. */
    private fun painted(r: RoadAhead.Result, out: Records) {
        for (b in r.marks.bus) out.lane(Ink.BUS, b)
        // (1: left out where a real cycle path runs beside it, which it then is.)
        for (c in r.marks.cycle) out.add(Ink.CYCLE, 1f, 0f, c, LANE)
        for (c in r.marks.cycleShared) out.add(Ink.CYCLE_SHARED, 1f, 0f, c, LANE)
        for (m in r.marks.white) out.area(Ink.PAINT, m)
    }

    private fun level(r: RoadAhead.Result) = if (r.tunnel) -1 else if (r.bridge) 1 else 0

    private fun length(line: FloatArray) = (2 until line.size step 2).sumOf { kotlin.math.hypot(line[it] - line[it - 2], line[it + 1] - line[it - 1]).toDouble() }.toFloat()

    private fun beside(r: RoadAhead.Result, out: Records) {
        for (c in r.marks.cyclePath) out.lane(Ink.CYCLE_PATH, c)
        for (s in r.marks.sidewalk) out.lane(Ink.WALK, s)
    }

    /** Only the road we are on is known. */
    private fun alone(r: RoadAhead.Result, out: Records) {
        val route = MapRoad.laneLine(r).takeIf { it.size >= 4 } ?: return
        val lay = MapRoad.layout(r)
        out.add(Ink.EDGE, lay.leftEdge + MapRoad.AROUND_EDGE_M, lay.rightEdge - MapRoad.AROUND_EDGE_M, route)
        for (s in r.marks.shoulder) out.lane(Ink.ROAD, s)
        out.add(Ink.ROAD, lay.leftEdge, lay.rightEdge, route)
        // Counted from the car.
        var behind = 0f
        for (i in 1..minOf(r.carIndex, route.size / 2 - 1)) behind += kotlin.math.hypot(route[2 * i] - route[2 * i - 2], route[2 * i + 1] - route[2 * i - 1])
        for (l in lay.lines) out.line(Ink.LINE.ordinal + MOVES, l.offset, route, l.dashed, -behind)
    }

    /** The queue ahead, over our own half of the road. */
    private fun queue(r: RoadAhead.Result, jam: JamAhead?, out: Records) {
        if (jam == null || jam.fromM.isNaN()) return
        val lay = MapRoad.layout(r)
        val ahead = MapRoad.aheadLine(r, MapRoad.Pose.NONE)
        cut(FloatArray(ahead.size * 2) { i -> ahead[i / 2].let { if (i % 2 == 0) it.x else it.y } }, maxOf(jam.fromM, 0f), jam.toM)
            ?.let { out.add(if (jam.kind == Jam.SLOW) Ink.JAM_SLOW else Ink.JAM, lay.mineLeft, lay.rightEdge, it) }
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
        private var records = 0; private var at = 0   // of the last [instead]
        fun put(colour: Int, left: Float, right: Float, points: FloatArray, dash: Float = 0f, gap: Float = 0f, kind: Float = 0f, along: Float = 0f, close: Boolean = false) {
            val more = if (close) 2 else 0
            if (n + 8 + points.size + more > a.size) a = a.copyOf(maxOf(a.size * 2, n + 8 + points.size + more))
            if (kind == SURFACES) at = n
            records++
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
        /** Where the map has the real surfaces, their [part] is drawn here, in place of what is added until [insteadOf]. */
        fun instead(prefs: com.daand.drivemusic.Prefs?, r: RoadAhead.Result, part: Int): Int {
            fun ink(i: Ink, wanted: Boolean?) = if (wanted == false) -1f else i.ordinal.toFloat()
            val walk = ink(Ink.WALK, prefs?.sidewalks)
            // By their number in the map: road, brick road, cycle path, pavement, parking, driveway, island; then the kerb and the lines.
            put(part, 0f, level(r).toFloat(), floatArrayOf(-1f, ink(Ink.ROAD, true), ink(Ink.BRICK, true), ink(Ink.CYCLE_PATH, prefs?.cyclePaths), walk,
                ink(Ink.PARKING, prefs?.parking), walk, walk, ink(Ink.EDGE, true), ink(Ink.LINE, true)), kind = SURFACES)
            return records
        }
        fun insteadOf(from: Int) { a[at + 1] = (records - from).toFloat() }
        fun done() = a.copyOf(n)
    }
}
