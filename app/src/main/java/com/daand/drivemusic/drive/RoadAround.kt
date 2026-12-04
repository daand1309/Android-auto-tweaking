package com.daand.drivemusic.drive

/**
 * The road the 3D car stands on, around it: where it goes ([centre], from [RoadShape]) and what it looks like
 * across ([layout]), plus the side roads at junctions just ahead. Car frame, metres: x positive = the car's
 * LEFT, y negative = ahead; the centre line runs through the middle of the car's own lane.
 */
class RoadAround(
    val centre: FloatArray, val layout: RoadLayout, val sideRoads: List<SideRoad> = emptyList(),
    /** Buildings round the car (car frame, metres), drawn moved on by [buildingsMovedM] towards the back. */
    val buildings: List<Buildings3D.Block> = emptyList(), val buildingsMovedM: Float = 0f,
    /** How far the car turned right (radians) since the buildings were placed. */
    val buildingsTurnRad: Float = 0f,
    /** Drawn from the road map (side roads and lanes are real), not guessed. */
    val fromMap: Boolean = false,
    /** The map's speed limit on this road (km/h), 0 = not known. */
    val speedLimitKmh: Int = 0,
) {
    /**
     * With the map: is there a road branching off to the [left] (else right) with its junction within [aheadM]
     * ahead? Null without the map (nothing known).
     */
    fun sideRoadThatWay(left: Boolean, aheadM: Float): Boolean? {
        if (!fromMap) return null
        return sideRoads.any { s ->
            val n = s.centre.size / 2
            n >= 2 && s.centre[1] <= 2f && s.centre[1] >= -aheadM &&
                (s.centre[2 * (n - 1)] - s.centre[0]).let { dx -> if (left) dx > 2f else dx < -2f }
        }
    }

    /** A road branching off: its centre line (car frame, metres, from the junction outwards) and half its width. */
    class SideRoad(val centre: FloatArray, val halfWidth: Float)
}

/**
 * The road across, in metres from the middle of the car's lane (positive = to the car's left): its edges and the
 * painted lines between lanes. Dutch roads: the car keeps to the right-hand lane of its own direction.
 */
data class RoadLayout(val rightEdge: Float, val leftEdge: Float, val lines: List<LaneLine>) {
    data class LaneLine(val offset: Float, val dashed: Boolean)

    companion object {
        /** A Dutch lane (CROW: 3.25-3.5 m on most roads); the drawing doesn't need it closer than this. */
        const val LANE_M = 3.5f

        /** An ordinary road: one lane each way, a dashed line between (the road shown before the map was known). */
        val TWO_WAY = of(1, 1, LANE_M)

        /**
         * [mine] lanes in the car's direction, [other] the other way (0 = one-way), each [laneM] wide. The car is
         * in the rightmost of its own lanes. Lines between lanes of one direction are dashed; between the two
         * directions dashed on a road of two lanes, solid on wider roads.
         */
        fun of(mine: Int, other: Int, laneM: Float): RoadLayout {
            val m = mine.coerceIn(1, 6); val o = other.coerceIn(0, 6)
            val right = -laneM / 2
            val lines = ArrayList<LaneLine>()
            for (i in 1 until m + o) lines += LaneLine(right + i * laneM, dashed = i != m || m + o <= 2)
            return RoadLayout(right, right + (m + o) * laneM, lines)
        }
    }
}
