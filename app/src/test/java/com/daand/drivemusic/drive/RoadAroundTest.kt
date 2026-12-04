package com.daand.drivemusic.drive

import com.daand.drivemusic.DriveCar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadAroundTest {
    @Test fun twoWayRoadHasTheCarInTheRightLane() {
        val l = RoadLayout.TWO_WAY
        assertEquals(-1.75f, l.rightEdge, 1e-4f)
        assertEquals(5.25f, l.leftEdge, 1e-4f)
        assertEquals(listOf(RoadLayout.LaneLine(1.75f, true)), l.lines)
    }

    @Test fun motorwayHasDashedLanesAndNoOtherSide() {
        val l = RoadLayout.of(3, 0, 3.5f)
        assertEquals(-1.75f, l.rightEdge, 1e-4f)
        assertEquals(8.75f, l.leftEdge, 1e-4f)
        assertEquals(2, l.lines.size)
        assertTrue(l.lines.all { it.dashed })
    }

    @Test fun wideTwoWayRoadHasASolidLineBetweenDirections() {
        val l = RoadLayout.of(2, 2, 3.5f)
        assertEquals(3, l.lines.size)
        assertEquals(listOf(true, false, true), l.lines.map { it.dashed })
        assertEquals(5.25f, l.lines[1].offset, 1e-4f)
    }

    @Test fun steeringCurvatureFollowsTheBicycleModel() {
        assertEquals(0f, DriveCar.steeringCurvature(0f), 0f)
        // 154 deg at the wheel = 10 deg at the road wheels: tan(10 deg) / 2.67 m.
        assertEquals((Math.tan(Math.toRadians(10.0)) / 2.67).toFloat(), DriveCar.steeringCurvature(154f), 1e-5f)
        assertTrue(DriveCar.steeringCurvature(-90f) < 0f)
    }
}
