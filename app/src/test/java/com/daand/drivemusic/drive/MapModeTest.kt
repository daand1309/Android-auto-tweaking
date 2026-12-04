package com.daand.drivemusic.drive

import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar.IndicatorHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Drive Mode with the road map: the indicator hint knows the side roads. */
class MapModeTest {
    private val straight = FloatArray(RoadShape.POINTS * 2) { if (it % 2 == 0) 0f else (RoadShape.CAR_INDEX - it / 2) * RoadShape.STEP }

    /** A side road whose junction is [aheadM] ahead, going off to the left (+x) or right. */
    private fun side(aheadM: Float, left: Boolean) =
        RoadAround.SideRoad(floatArrayOf(0f, -aheadM, if (left) 30f else -30f, -aheadM - 2f), 3f)

    @Test fun sideRoadsCountOnlyFromTheMapAndOnTheirOwnSide() {
        val guessed = RoadAround(straight, RoadLayout.TWO_WAY, listOf(side(20f, left = true)))
        assertNull(guessed.sideRoadThatWay(true, 60f))
        val map = RoadAround(straight, RoadLayout.TWO_WAY, listOf(side(20f, left = true)), fromMap = true)
        assertEquals(true, map.sideRoadThatWay(true, 60f))
        assertEquals(false, map.sideRoadThatWay(false, 60f))
        assertEquals(false, RoadAround(straight, RoadLayout.TWO_WAY, listOf(side(90f, left = true)), fromMap = true).sideRoadThatWay(true, 60f))
    }

    @Test fun theMapTurnsTheHintIntoATurnOrALaneChange() {
        // Without the map: speed decides.
        assertEquals(IndicatorHint.LANE, DriveCar.indicatorHint(true, false, 50))
        assertEquals(IndicatorHint.TURN, DriveCar.indicatorHint(true, false, 20))
        // A road branching off that way: a turn, even at 50.
        assertEquals(IndicatorHint.TURN, DriveCar.indicatorHint(true, false, 50, sideRoadThatWay = true))
        // Nothing to turn into: a lane change (or pulling over), even at 20.
        assertEquals(IndicatorHint.LANE, DriveCar.indicatorHint(false, true, 20, sideRoadThatWay = false))
        // Motorway speed: a lane change, whatever branches off.
        assertEquals(IndicatorHint.LANE, DriveCar.indicatorHint(false, true, 100, sideRoadThatWay = true))
        assertEquals(IndicatorHint.NONE, DriveCar.indicatorHint(true, true, 50, sideRoadThatWay = true))
    }
}
