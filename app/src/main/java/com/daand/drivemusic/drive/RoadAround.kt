package com.daand.drivemusic.drive

/**
 * The road the 3D car stands on, around it: where it goes ([centre], from [RoadShape]) and what it looks like
 * across ([layout]), plus the side roads at junctions just ahead. Car frame, metres: x positive = the car's
 * LEFT, y negative = ahead; the centre line runs through the middle of the car's own lane.
 */
class RoadAround(
    val centre: FloatArray, val layout: RoadLayout, val sideRoads: List<SideRoad> = emptyList(),
    /** Buildings round the car (car frame, metres, as placed at the last GPS fix), drawn moved on by [pose]. */
    val buildings: List<Buildings3D.Block> = emptyList(), val pose: MapRoad.Pose = MapRoad.Pose.NONE,
    /** Drawn from the road map (side roads and lanes are real), not guessed. */
    val fromMap: Boolean = false,
    /** The map's speed limit on this road (km/h), 0 = not known. */
    val speedLimitKmh: Int = 0,
    /** Traffic lights on the road ahead, nearest first (from the traffic-lights map; empty without it). */
    val signals: List<Signal> = emptyList(),
    /** A live traffic jam on the road ahead (NDW), distances already moved on to now; null = none known. */
    val jam: com.daand.drivemusic.traffic.JamAhead? = null,
    /** What moved under the car since the last [RoadAround] ([MapRoad.Glide.step]); none without the map. */
    val step: MapRoad.Pose = MapRoad.Pose.NONE,
    /** Every road round the car ([MapRoad.network]): road-surface outlines as placed at the last GPS fix, drawn moved on by [pose]. */
    val network: List<FloatArray> = emptyList(),
    /** The roads around's outlines made wider by an edge line's width, drawn under [network] so only the outer boundary shows (same order as [network]). */
    val networkEdges: List<FloatArray> = emptyList(),
    /** The roads around's solid lane lines (middle of wide two-way roads), polylines in the same frame as [network]. */
    val networkSolid: List<FloatArray> = emptyList(),
    /** The roads around's dashed lane lines, one polyline per dash, in the same frame as [network]. */
    val networkDashes: List<FloatArray> = emptyList(),
    /** Car park areas round the car (closed outlines, x y pairs, as placed at the last GPS fix), drawn moved on by [pose]. */
    val parking: List<FloatArray> = emptyList(),
    /** Water, green areas and woods round the car (as placed at the last GPS fix), drawn moved on by [pose]. */
    val land: com.daand.drivemusic.roads.LandAround = com.daand.drivemusic.roads.LandAround.NONE,
    /** Road markings round the car (as placed at the last GPS fix, drawn moved on by [pose]). */
    val marks: com.daand.drivemusic.roads.MarksAround = com.daand.drivemusic.roads.MarksAround.NONE,
    /** The nearest garage with live free spaces (RDW), or null. */
    val garage: com.daand.drivemusic.traffic.GarageNear? = null,
    /** The street the car is on, from the road map (shown small under the car); null without a name. */
    val streetName: String? = null,
    /** Road signs by the road ahead (NDW, municipality borders), nearest first, moved on to now. */
    val signs: List<Sign> = emptyList(),
    /** Trees round the car (x y pairs, moved on to now, far to near); the array is reused between frames. */
    val trees: FloatArray = com.daand.drivemusic.roads.RoadAhead.NO_TREES,
    /** Places round the car (shops, fuel, ...), nearest first, in the picture's frame (the bird's-eye map moves them by [pose]). */
    val places: List<com.daand.drivemusic.roads.RoadAhead.Spot> = emptyList(),
    /** The same places' x y pairs moved on to now (reused between frames), for the 3D labels. */
    val placesNow: FloatArray = com.daand.drivemusic.roads.RoadAhead.NO_TREES,
) {
    /** The nearest traffic light still ahead (or just passed), or null. */
    val nextSignal: Signal? get() = signals.firstOrNull()

    /**
     * With the map: is there a road branching off to the [left] (else right) with its junction within [aheadM]
     * ahead? Null without the map (nothing known).
     */
    fun sideRoadThatWay(left: Boolean, aheadM: Float): Boolean? {
        if (!fromMap) return null
        return sideRoads.any { s ->
            val n = s.centre.size / 2
            !s.ring && n >= 2 && s.centre[1] <= 2f && s.centre[1] >= -aheadM &&
                (s.centre[2 * (n - 1)] - s.centre[0]).let { dx -> if (left) dx > 2f else dx < -2f }
        }
    }

    /**
     * A traffic light on the road ahead (car frame, metres): its stop line across the car's half of the road
     * ([stopLine], 4 corners as x y pairs), where its pole stands ([poleX], [poleY]), how far along the road it is
     * ([aheadM]) and its kind ([com.daand.drivemusic.roads.TrafficSignal.JUNCTION] / CROSSING). Only where it is:
     * whether it is red or green is not known (that data is not public).
     */
    class Signal(val stopLine: FloatArray, val poleX: Float, val poleY: Float, val aheadM: Float, val kind: Int)

    /** A road sign: its pole's foot (car frame, metres), how far ahead, what it says, and its place on the pole (0 = lowest). */
    class Sign(val poleX: Float, val poleY: Float, val aheadM: Float, val code: Int, val value: Int, val text: String?, val level: Int)

    /** A road branching off: its centre line (car frame, metres, from the junction outwards) and half its width. */
    class SideRoad(val centre: FloatArray, val halfWidth: Float, val ring: Boolean = false)
}

/**
 * The road across, in metres from the middle of the car's lane (positive = to the car's left): its edges and the
 * painted lines between lanes. Dutch roads: the car keeps to the right-hand lane of its own direction.
 */
data class RoadLayout(val rightEdge: Float, val leftEdge: Float, val lines: List<LaneLine>,
                      /** The left edge of the car's own direction's lanes (the middle of a two-way road). */
                      val mineLeft: Float = leftEdge) {
    data class LaneLine(val offset: Float, val dashed: Boolean)

    companion object {
        /** A Dutch lane (CROW: 3.25-3.5 m on most roads); the drawing doesn't need it closer than this. */
        const val LANE_M = 3.5f

        /** An ordinary road: one lane each way, a dashed line between (the road shown before the map was known). */
        val TWO_WAY = of(1, 1, LANE_M)

        /**
         * [mine] lanes in the car's direction, [other] the other way (0 = one-way), each [laneM] wide. The car is
         * in the rightmost of its own lanes, or [carLeftM] left of its middle. Lines between lanes of one direction are dashed; between the two
         * directions dashed on a road of two lanes, solid on wider roads.
         */
        fun of(mine: Int, other: Int, laneM: Float, carLeftM: Float = 0f): RoadLayout {
            val m = mine.coerceIn(1, 6); val o = other.coerceIn(0, 6)
            // [carLeftM]: the car this far left of the rightmost lane's middle (in another lane after a lane change).
            val right = -laneM / 2 - carLeftM
            val lines = ArrayList<LaneLine>()
            for (i in 1 until m + o) lines += LaneLine(right + i * laneM, dashed = i != m || m + o <= 2)
            return RoadLayout(right, right + (m + o) * laneM, lines, right + m * laneM)
        }
    }
}
