package com.daand.drivemusic.drive

/**
 * What a road looks like from above, by its kind and limit: how far its tarmac goes and what is painted on it. All in
 * metres from its line on the map, positive = left of the direction it was drawn in.
 *
 * The patterns are the usual Dutch ones (SWOV, "Herkenbare vormgeving"; ANWB, "Strepen op de weg"), not this very road's
 * own paint, which no open data has: a motorway with unbroken edge lines and a hard shoulder; 100 km/h with a double
 * middle line and green in it; 80 with broken edge lines and a double middle line; 60 with broken edge lines only; in
 * town kerbs, with a broken middle line on the through roads and nothing at 30.
 */
class RoadPaint(val left: Float, val right: Float, val kerb: Boolean, val edge: Edge?, val lines: List<Line>) {
    /** Both edge lines at once: from the outside of the left one to the outside of the right one. What is inside them is tarmac again. */
    class Edge(val left: Float, val right: Float, val dash: Float = 0f, val gap: Float = 0f)
    /** One line, unbroken when [dash] is 0. */
    class Line(val at: Float, val dash: Float = 0f, val gap: Float = 0f, val width: Float = LINE_M, val green: Boolean = false)

    /** Where the tarmac inside the edge line [e] begins; without one the road's own [side]. */
    fun inner(side: Float, e: Float?) = if (e == null) side else if (side > 0) e - LINE_M else e + LINE_M

    companion object {
        const val LINE_M = 0.15f
        /** Tarmac outside a country road's edge line. */
        private const val EDGE_IN_M = 0.2f
        /** Beside a motorway's lanes, on the left and on the right (measured round Leiden: 11.8 m of tarmac for two lanes of 3.6). */
        private const val MEDIAN_M = 0.8f; private const val SHOULDER_M = 3.5f
        private const val MOTORWAY_LANE_M = 3.6f
        /** Between the two middle lines of a 100 km/h road and of an 80 one, middle to middle. */
        private const val GREEN_M = 0.5f; private const val DOUBLE_M = 0.3f
        /** Narrower than this no road has a middle line: the lanes would be too narrow for a lorry. */
        private const val MIDDLE_LINE_FROM_M = 5.6f
        private const val EDGE_LINE_FROM_M = 4.5f

        fun of(cls: Int, link: Boolean, roundabout: Boolean, oneway: Boolean, lanes: Int, lanesOneWay: Int, widthM: Float, limitKmh: Int): RoadPaint {
            val n = lanes.coerceAtLeast(1)
            val half = (widthM / 2).coerceIn(1.5f, 12f)
            val limit = if (limitKmh > 0) limitKmh else if (cls <= 1) 100 else 50
            // Lines between the lanes, counted from the right edge.
            fun between(half: Float, dash: Float, gap: Float, middle: Boolean): List<Line> {
                val mine = if (oneway) n else lanesOneWay.coerceIn(1, maxOf(1, n - 1))
                return (1 until n).mapNotNull { i ->
                    val at = -half + i * 2 * half / n
                    if (i != mine || oneway) Line(at, dash, gap) else if (!middle) null else if (n == 2) Line(at, dash, gap) else Line(at)
                }
            }
            if (cls == 0 && !roundabout) {
                val lane = minOf(widthM / n, MOTORWAY_LANE_M) * n / 2
                val shoulder = if (link && widthM < 6f) MEDIAN_M else SHOULDER_M
                return RoadPaint(lane + MEDIAN_M, -lane - shoulder, false, Edge(lane, -lane), between(lane, 3f, 9f, true))
            }
            if (limit < 60 || roundabout) {
                val painted = (limit > 30 && cls <= 5 && (oneway || widthM >= MIDDLE_LINE_FROM_M)) || n > 2
                return RoadPaint(half, -half, true, null, if (painted) between(half, 3f, 3f, true) else emptyList())
            }
            val out = half - EDGE_IN_M
            val middle = !oneway && widthM >= MIDDLE_LINE_FROM_M && limit >= 70
            val edge = when {
                widthM < EDGE_LINE_FROM_M -> null
                limit >= 90 -> Edge(out, -out)
                limit >= 70 -> Edge(out, -out, 3f, 3f)
                else -> Edge(out, -out, 1f, 3f)
            }
            val lines = ArrayList(between(half, 3f, 9f, false))
            if (middle) {
                val at = -half + lanesOneWay.coerceIn(1, maxOf(1, n - 1)) * 2 * half / maxOf(n, 2)
                val apart = if (limit >= 90) GREEN_M else DOUBLE_M
                if (limit >= 90) lines += Line(at, width = apart, green = true)
                lines += Line(at + apart / 2); lines += Line(at - apart / 2)
            }
            return RoadPaint(half, -half, false, edge, lines)
        }
    }
}
