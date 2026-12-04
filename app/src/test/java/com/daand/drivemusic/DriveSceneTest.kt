package com.daand.drivemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ground shapes round the 3D car: beams, reversing guides, the indicator's hint. Pure geometry. */
class DriveSceneTest {
    private fun ys(q: FloatArray) = (0 until q.size / 2).map { q[2 * it + 1] }
    private fun xs(q: FloatArray) = (0 until q.size / 2).map { q[2 * it] }

    @Test fun lowBeamReachesAbout25MetresAheadOfTheBumper() {
        val q = DriveCar.lowBeamQuad(1)
        assertEquals(DriveCar.FRONT_Y - 0.01f, q[1], 1e-5f)
        val len = (q[1] - q[5]) * DriveCar.METRES_PER_UNIT
        assertEquals(25.0, len, 0.1)
        assertTrue("fans out", Math.abs(q[4] - q[6]) > Math.abs(q[0] - q[2]))
    }

    @Test fun highBeamIsLongerAndWiderThanLow() {
        val low = DriveCar.lowBeamQuad(-1); val high = DriveCar.highBeamQuad(-1)
        assertTrue(high[5] < low[5])
        assertTrue(Math.abs(high[4] - high[6]) > Math.abs(low[4] - low[6]))
        assertEquals(60.0, (high[1] - high[5]) * DriveCar.METRES_PER_UNIT, 0.1)
    }

    @Test fun lampsSitOnTheirOwnSide() {
        assertTrue(xs(DriveCar.lowBeamQuad(1)).take(2).all { it > 0f - 0.1f } && DriveCar.lowBeamQuad(1)[0] > DriveCar.lowBeamQuad(-1)[0])
    }

    @Test fun fogPoolIsShortAndWide() {
        val q = DriveCar.fogQuad()
        assertTrue((q[1] - q[5]) * DriveCar.METRES_PER_UNIT < 15.0)
        assertTrue(Math.abs(q[4] - q[6]) > DriveCar.HALF_W * 2)
    }

    @Test fun reversePoolIsBehindTheCar() {
        assertTrue(ys(DriveCar.reversePoolQuad()).all { it > DriveCar.REAR_Y })
    }

    @Test fun straightGuidesRunBackFromTheRearBumperBesideTheCar() {
        val (l, r) = DriveCar.reverseGuides(null)
        val n = l.size / 2
        assertEquals(DriveCar.REAR_Y, l[1], 1e-5f)
        assertEquals(DriveCar.REAR_Y + DriveCar.units(3.0), l[2 * n - 1], 1e-4f)
        for (i in 0 until n) {
            assertEquals(l[0], l[2 * i], 1e-5f)
            assertEquals(-l[0], r[2 * i], 1e-5f)
        }
        assertTrue("wider than the car", l[0] > DriveCar.HALF_W)
        assertTrue("on the car's left", l[0] > 0f && r[0] < 0f)
        assertEquals(DriveCar.reverseGuides(0f)[0].toList(), l.toList())
    }

    @Test fun guidesBendTheWayTheTailSwings() {
        val left = DriveCar.reverseGuides(270f)
        val right = DriveCar.reverseGuides(-270f)
        val n = left[0].size / 2
        assertTrue("wheel left, tail goes left (+x)", left[0][2 * n - 2] > left[0][0] + 0.01f)
        assertTrue("wheel right, tail goes right (-x)", right[0][2 * n - 2] < right[0][0] - 0.01f)
        // Mirror images of each other.
        assertEquals(left[0][2 * n - 2], -right[1][2 * n - 2], 1e-4f)
        // The lines stay one car width apart (parallel arcs, a little shorter or longer at the ends).
        val gap = Math.hypot((left[0][2 * n - 2] - left[1][2 * n - 2]).toDouble(), (left[0][2 * n - 1] - left[1][2 * n - 1]).toDouble())
        assertEquals(2 * (DriveCar.HALF_W + 0.03), gap, 0.01)
    }

    @Test fun guideArcMatchesTheBicycleModel() {
        // 360 deg at the wheel = 23.4 deg road wheels: radius = wheelbase / tan(23.4 deg).
        val steer = 360f
        val r = DriveCar.WHEELBASE_M / Math.tan(Math.toRadians(steer / DriveCar.STEERING_RATIO))
        val centre = DriveCar.reverseGuides(steer, lengthM = 3.0, points = 31)
        // Midpoint between the two lines is the rear axle path: lateral offset after 3 m.
        val n = 31
        val mx = (centre[0][2 * n - 2] + centre[1][2 * n - 2]) / 2
        val expected = DriveCar.units((1 - Math.cos(3.0 / r)) * r)
        assertEquals(expected, mx, 0.002f)
    }

    @Test fun chevronsPointAheadInTheNeighbouringLane() {
        val left = DriveCar.chevron(1, 0); val right = DriveCar.chevron(-1, 0)
        assertTrue(xs(left).average() > 0.8 && xs(right).average() < -0.8)
        // Tip (first point) is the furthest ahead.
        assertEquals(ys(left).min(), left[1])
        assertTrue("next chevron is further ahead", DriveCar.chevron(1, 1)[1] < left[1])
    }

    @Test fun chevronWaveRunsAheadAndFades() {
        assertTrue(DriveCar.chevronAlpha(0, 4, 0.1f) > DriveCar.chevronAlpha(3, 4, 0.1f))
        assertTrue(DriveCar.chevronAlpha(3, 4, 0.8f) > DriveCar.chevronAlpha(0, 4, 0.8f))
        assertEquals(0f, DriveCar.chevronAlpha(0, 4, 2f), 0f)
    }

    @Test fun blinkPulseFollowsTheIndicator() {
        assertEquals(1f, DriveCar.blinkPulse(0), 1e-5f)
        assertEquals(0f, DriveCar.blinkPulse(DriveCar.BLINK_MS), 1e-5f)
        assertEquals(1f, DriveCar.blinkPulse(DriveCar.BLINK_MS * 2), 1e-5f)
        assertEquals(0.5f, DriveCar.blinkPhase(DriveCar.BLINK_MS), 1e-5f)
    }

    @Test fun hintDependsOnSpeedAndSide() {
        assertEquals(DriveCar.IndicatorHint.NONE, DriveCar.indicatorHint(false, false, 80))
        assertEquals("hazards show no hint", DriveCar.IndicatorHint.NONE, DriveCar.indicatorHint(true, true, 80))
        assertEquals(DriveCar.IndicatorHint.LANE, DriveCar.indicatorHint(true, false, 30))
        assertEquals(DriveCar.IndicatorHint.TURN, DriveCar.indicatorHint(false, true, 29))
    }

    @Test fun turnArrowBendsTowardsItsSide() {
        val l = DriveCar.turnArrow(1); val r = DriveCar.turnArrow(-1)
        val n = l.shaft.size / 2
        assertEquals(0f, l.shaft[0], 1e-5f)
        assertTrue(l.shaft[l.shaft.size - 2] > 0.2f)
        assertTrue(r.shaft[r.shaft.size - 2] < -0.2f)
        assertTrue("starts at the bumper", Math.abs(l.shaft[1] - DriveCar.FRONT_Y) < 0.1f)
        assertTrue("runs ahead", l.shaft[2 * n - 1] < l.shaft[1])
        assertEquals(6, l.head.size)
    }
}
