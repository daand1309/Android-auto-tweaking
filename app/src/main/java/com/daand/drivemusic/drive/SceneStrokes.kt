package com.daand.drivemusic.drive

import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.roads.RoadAhead

/**
 * The roads of one map picture as the Rust scene takes them (rust/render/src/strokes.rs): one stroke after the other, in
 * drawing order, each 8 numbers (colour, left edge, right edge, dash, gap, round ends, metres along at its first point,
 * points) and then its points, in metres in the picture's own frame. The rules for lanes are [MapRoad.networkArt]'s.
 */
object SceneStrokes {
    const val ROAD = 1; const val EDGE = 2; const val LINE = 3; const val FAINT_LINE = 4
    /** Added to a colour: the dashes stay where they are on the road from one picture to the next. */
    private const val MOVES = 64
    private const val LINE_M = 0.15f

    fun of(r: RoadAhead.Result): FloatArray {
        val out = Strokes()
        class Way(val line: FloatArray, val half: Float, val lanes: Int, val mine: Int, val oneway: Boolean)
        val ways = r.network.filter { it.points.size >= 2 }.map { w ->
            Way(FloatArray(w.points.size * 2) { i -> w.points[i / 2].let { p -> if (i % 2 == 0) p.x else p.y } },
                (w.widthM / 2).coerceIn(2f, 8f), w.lanesTotal, if (w.oneway) w.lanesTotal else w.lanesPerDirection.coerceIn(1, maxOf(1, w.lanesTotal - 1)), w.oneway)
        }
        val route = MapRoad.laneLine(r).takeIf { it.size >= 4 }
        val lay = MapRoad.layout(r)
        // First a little wider in the edge colour, then the tarmac: an outline only round the outside of all roads together.
        if (route != null) out.add(EDGE, lay.leftEdge + MapRoad.AROUND_EDGE_M, lay.rightEdge - MapRoad.AROUND_EDGE_M, route)
        for (w in ways) out.add(EDGE, w.half + MapRoad.AROUND_EDGE_M, -w.half - MapRoad.AROUND_EDGE_M, w.line, round = true)
        for (w in ways) out.add(ROAD, w.half, -w.half, w.line, round = true)
        for (w in ways) for (i in 1 until w.lanes) {
            val at = -w.half + i * 2 * w.half / w.lanes
            out.line(FAINT_LINE, at, LINE_M, w.line, dashed = i != w.mine || w.oneway || w.lanes <= 2, along = 0f)
        }
        if (route == null) return out.done()
        // Our own road over the lines of the others.
        out.add(ROAD, lay.leftEdge, lay.rightEdge, route)
        // Counted from the car.
        var behind = 0f
        for (i in 1..minOf(r.carIndex, route.size / 2 - 1)) behind += kotlin.math.hypot(route[2 * i] - route[2 * i - 2], route[2 * i + 1] - route[2 * i - 1])
        for (l in lay.lines) out.line(LINE + MOVES, l.offset, LINE_M, route, l.dashed, -behind)
        return out.done()
    }

    private class Strokes {
        private var a = FloatArray(8192); private var n = 0
        fun add(colour: Int, left: Float, right: Float, line: FloatArray, dash: Float = 0f, gap: Float = 0f, round: Boolean = false, along: Float = 0f) {
            if (n + 8 + line.size > a.size) a = a.copyOf(maxOf(a.size * 2, n + 8 + line.size))
            for (x in floatArrayOf(colour.toFloat(), left, right, dash, gap, if (round) 1f else 0f, along, (line.size / 2).toFloat())) a[n++] = x
            System.arraycopy(line, 0, a, n, line.size); n += line.size
        }
        fun line(colour: Int, at: Float, wide: Float, line: FloatArray, dashed: Boolean = false, along: Float = 0f) =
            add(colour, at + wide / 2, at - wide / 2, line, if (dashed) DriveCar.DASH_M.toFloat() else 0f, DriveCar.GAP_M.toFloat(), along = along)
        fun done() = a.copyOf(n)
    }
}
