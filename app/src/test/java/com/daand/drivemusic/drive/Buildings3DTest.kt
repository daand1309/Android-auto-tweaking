package com.daand.drivemusic.drive

import com.daand.drivemusic.DriveCar
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)   // org.json for the camera
class Buildings3DTest {
    private val cam by lazy { DriveCar.Camera.parse(File("src/main/assets/car3d/anchors.json").readText())!! }
    private val u = DriveCar.METRES_PER_UNIT.toFloat()

    @Test fun outlinesAreTurnedAnticlockwiseAndRoofsCutIntoTriangles() {
        val cw = floatArrayOf(0f, 0f, 0f, 10f, 10f, 10f, 10f, 0f)              // clockwise
        val b = Buildings3D.block(cw, 8f)!!
        assertTrue(Buildings3D.area(b.pts) > 0f)
        assertEquals(6, b.roof.size)                                           // a square: two triangles
        // An L-shape (concave): 4 triangles, covering exactly its area.
        val l = Buildings3D.block(floatArrayOf(0f, 0f, 10f, 0f, 10f, 4f, 4f, 4f, 4f, 10f, 0f, 10f), 6f)!!
        assertEquals(12, l.roof.size)
        var area = 0f
        for (t in 0 until l.roof.size / 3) {
            val a = l.roof[3 * t]; val bb = l.roof[3 * t + 1]; val c = l.roof[3 * t + 2]
            area += Buildings3D.area(floatArrayOf(l.pts[2 * a], l.pts[2 * a + 1], l.pts[2 * bb], l.pts[2 * bb + 1], l.pts[2 * c], l.pts[2 * c + 1]))
        }
        assertEquals(64f, area, 0.01f)
        assertNull(Buildings3D.block(floatArrayOf(0f, 0f, 1f, 1f), 5f))       // not an outline
        assertNull(Buildings3D.block(floatArrayOf(0f, 0f, 0f, 10f, 10f, 10f, 10f, 0f), 0f))
    }

    @Test fun theCameraCentreIsWhereEveryRayMeets() {
        for (f in listOf(0, 9, 18, 36)) {
            val p = cam.of(f)!!
            val c = Buildings3D.cameraCentre(p)!!
            // P [C, 1] = 0: the camera's own position has no image.
            for (r in 0 until 3) assertEquals(0f, p[4 * r] * c[0] + p[4 * r + 1] * c[1] + p[4 * r + 2] * c[2] + p[4 * r + 3], 1e-3f)
            assertTrue("the camera looks down on the car from above it", c[2] > 0.3f)
        }
    }

    @Test fun aBuildingBehindTheCarIsDrawnOneInFrontOfItIsNot() {
        // Frame 9: the front three-quarter view the car holds while driving; the camera is ahead-right of the car.
        val p = cam.of(9)!!
        val c = Buildings3D.cameraCentre(p)!!
        val m = Buildings3D.Mesh()
        // Far behind the car (away from the camera), on the far side: seen.
        val behind = Buildings3D.block(floatArrayOf(10f, 30f, 20f, 30f, 20f, 40f, 10f, 40f), 9f)!!
        m.build(listOf(behind), 0f, p, u, 0xFF5C6570.toInt(), 0xFF7A838E.toInt())
        assertTrue(m.vertCount > 0)
        // Between the car and the camera, over the car in the picture: not drawn.
        val cx = c[0] * u * 0.5f; val cy = c[1] * u * 0.5f
        val between = Buildings3D.block(floatArrayOf(cx - 2f, cy - 2f, cx + 2f, cy - 2f, cx + 2f, cy + 2f, cx - 2f, cy + 2f), 9f)!!
        m.build(listOf(between), 0f, p, u, 0xFF5C6570.toInt(), 0xFF7A838E.toInt())
        assertEquals(0, m.vertCount)
        // Standing on the car's own spot: left out.
        m.build(listOf(Buildings3D.block(floatArrayOf(-3f, -3f, 3f, -3f, 3f, 3f, -3f, 3f), 9f)!!), 0f, p, u, 0xFF5C6570.toInt(), 0xFF7A838E.toInt())
        assertEquals(0, m.vertCount)
    }

    @Test fun onlyWallsFacingTheCameraAndFarOnesFirst() {
        val p = cam.of(9)!!
        val m = Buildings3D.Mesh()
        val near = Buildings3D.block(floatArrayOf(12f, 10f, 22f, 10f, 22f, 20f, 12f, 20f), 8f)!!
        val far = Buildings3D.block(floatArrayOf(12f, 60f, 22f, 60f, 22f, 70f, 12f, 70f), 8f)!!
        m.build(listOf(near, far), 0f, p, u, 0xFF5C6570.toInt(), 0xFF7A838E.toInt())
        // A box shows at most two walls (camera below the roofs: no roof): 2 x 2 triangles x 3 corners each, per building.
        assertTrue(m.vertCount in 6..24)
        // Moved on by 60 m the far one passes behind... and the near one with it: what's drawn changes.
        val before = m.verts.copyOf(m.vertCount * 2)
        m.build(listOf(near, far), 5f, p, u, 0xFF5C6570.toInt(), 0xFF7A838E.toInt())
        assertTrue(!before.contentEquals(m.verts.copyOf(m.vertCount * 2)))
    }

    @Test fun shadeKeepsTheColourAndSetsAlpha() {
        assertEquals(0x80102030.toInt(), Buildings3D.shade(0xFF102030.toInt(), 1f, 0x80))
        assertEquals(0xFF081018.toInt(), Buildings3D.shade(0xFF102030.toInt(), 0.5f, 255))
        assertArrayEquals(intArrayOf(0, 1, 2), Buildings3D.triangulate(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f)))
        assertNotNull(Buildings3D.cameraCentre(floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 1f)))
    }

    @Test fun turningRightSwingsWhatWasAheadToTheLeft() {
        // A house straight ahead; the car turns right 0.3 rad since: the house is drawn where the same house,
        // turned 0.3 rad anticlockwise about the car (towards the car's left, x positive), would be.
        // Frame 36: seen from behind the car, so it stands beyond it.
        val p = cam.of(36)!!
        val m = Buildings3D.Mesh()
        val pts = floatArrayOf(-5f, -40f, 5f, -40f, 5f, -30f, -5f, -30f)
        m.build(listOf(Buildings3D.block(pts, 8f)!!), 0f, p, u, 0xFF5C6570.toInt(), 0xFF7A838E.toInt())
        val straight = m.verts.copyOf(m.vertCount * 2)
        m.build(listOf(Buildings3D.block(pts, 8f)!!), 0f, p, u, 0xFF5C6570.toInt(), 0xFF7A838E.toInt(), turnRad = 0.3f)
        val turned = m.verts.copyOf(m.vertCount * 2)
        val c = kotlin.math.cos(0.3f); val sn = kotlin.math.sin(0.3f)
        val rotated = FloatArray(pts.size) { k -> val x = pts[k - k % 2]; val y = pts[k - k % 2 + 1]; if (k % 2 == 0) x * c - y * sn else x * sn + y * c }
        m.build(listOf(Buildings3D.block(rotated, 8f)!!), 0f, p, u, 0xFF5C6570.toInt(), 0xFF7A838E.toInt())
        val reference = m.verts.copyOf(m.vertCount * 2)
        assertTrue(straight.isNotEmpty() && reference.isNotEmpty())
        assertTrue(!straight.contentEquals(turned))
        assertTrue("swung to the left of the picture", turned[0] < straight[0])
        assertEquals(reference.size, turned.size)
        for (i in reference.indices) assertEquals(reference[i], turned[i], 1e-3f)
    }
}
