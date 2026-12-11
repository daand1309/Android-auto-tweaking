package com.daand.drivemusic

import com.daand.drivemusic.drive.BirdsEye
import com.daand.drivemusic.drive.MapRoad
import com.daand.drivemusic.drive.PinchZoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pinch to zoom out, then the flat map: the pure parts (mapping and the car frame -> screen transform). */
class BirdsEyeTest {
    private fun screen(f: FloatArray, x: Float, y: Float) = floatArrayOf(f[0] * x + f[1] * y + f[2], f[3] * x + f[4] * y + f[5])

    @Test fun pinchZoomsTheScene3DFirstThenBlendsIntoTheMap() {
        assertEquals(1f, PinchZoom.userZoom(1f), 0f); assertEquals(0f, PinchZoom.birdsEye(1f), 0f)
        assertEquals(0.35f, PinchZoom.userZoom(0.35f), 0f); assertEquals(0f, PinchZoom.birdsEye(0.35f), 0f)
        assertEquals(0.35f, PinchZoom.userZoom(0.25f), 0f); assertEquals(0.57f, PinchZoom.birdsEye(0.25f), 0.01f)
        assertEquals(1f, PinchZoom.birdsEye(0.175f), 0f); assertEquals(1f, PinchZoom.birdsEye(0.05f), 0f)
        assertEquals(PinchZoom.MIN_3D, PinchZoom.floor(false), 0f); assertEquals(PinchZoom.MIN_BIRDS, PinchZoom.floor(true), 0f)
    }

    @Test fun aPointAheadLandsAboveTheCar() {
        val f = FloatArray(6); BirdsEye.affine(MapRoad.Pose.NONE, 500f, 700f, 2f, 0f, f)
        val ahead = screen(f, 0f, -100f)
        assertEquals(500f, ahead[0], 0.01f); assertEquals(700f - 200f, ahead[1], 0.01f)
        // The car's left (x positive) is the screen's left.
        assertTrue(screen(f, 10f, 0f)[0] < 500f)
        // Driven 5 m since the picture: what it shows is 5 m further back.
        BirdsEye.affine(MapRoad.Pose.NONE, 500f, 700f, 2f, 5f, f)
        assertEquals(710f, screen(f, 0f, 0f)[1], 0.01f)
    }

    @Test fun theMapTurnsWithThePoseHeadingUp() {
        // The road turned right by 90 deg (turn +pi/2): what was straight ahead (0, -100) is now to the car's left.
        val f = FloatArray(6); BirdsEye.affine(MapRoad.Pose(0f, 0f, (Math.PI / 2).toFloat()), 500f, 700f, 1f, 0f, f)
        val p = screen(f, 0f, -100f)
        assertEquals(400f, p[0], 0.01f); assertEquals(700f, p[1], 0.01f)
        // The pose's own origin (where the car is now) lands on the car's spot.
        BirdsEye.affine(MapRoad.Pose(3f, -20f, 0.4f), 500f, 700f, 2f, 0f, f)
        val c = screen(f, 3f, -20f)
        assertEquals(500f, c[0], 0.01f); assertEquals(700f, c[1], 0.01f)
    }

    @Test fun theMapShowsUpTo300MetresAheadAtFullBirdsEye() {
        val h = 1000f
        val ahead = BirdsEye.CAR_AT * BirdsEye.metresShown(1f)
        assertEquals(306f, ahead, 1f)
        assertTrue(BirdsEye.metresShown(0f) < BirdsEye.metresShown(0.5f))
        assertEquals(h / 450f, h / BirdsEye.metresShown(1f), 0.001f)
    }
}
