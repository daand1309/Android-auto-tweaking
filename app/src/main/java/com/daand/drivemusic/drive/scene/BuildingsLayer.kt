package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView.Companion.BUILDING_OVAL_RX
import com.daand.drivemusic.DriveCar3DView.Companion.BUILDING_OVAL_RY
import com.daand.drivemusic.DriveCar3DView.Companion.BUILDING_OVAL_Y
import com.daand.drivemusic.DriveCar3DView.Companion.BUILDING_ROOF
import com.daand.drivemusic.DriveCar3DView.Companion.BUILDING_WALL
import com.daand.drivemusic.DriveCar3DView.Companion.SKIP_FADE
import com.daand.drivemusic.DriveCar3DView.Companion.benchSkip
import com.daand.drivemusic.DriveCar3DView

/** The 3D buildings along the real road (the buildings map). */
class BuildingsLayer(v: DriveCar3DView) : SceneLayer(v) {
    // ---- 3D buildings along the real road (the buildings map) ----
    private val buildingMesh = com.daand.drivemusic.drive.Buildings3D.Mesh()
    private val buildingPaint = Paint()
    private val buildingLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x40D8DEE6 }
    private val BUILDING_LINE_ALPHA = 0x40
    private var buildingVerts = FloatArray(0)
    private var buildingLines = FloatArray(0)
    /** Buildings shown (0..1): they rise out of the ground when the map has them, and sink when it doesn't. */
    private var buildingsShown = 0f
    private var lastBuildings: List<com.daand.drivemusic.drive.Buildings3D.Block> = emptyList()
    /** The pose that goes with [lastBuildings]: while they sink away they stay where they were, not jump. */
    private var lastPose = com.daand.drivemusic.drive.MapRoad.Pose.NONE
    /**
     * The buildings round the car in [frame]'s perspective: flat-shaded blocks, painted far to near in one
     * drawVertices, with thin outlines; buildings over the car's picture only when they stand behind it; the
     * same fade oval as the road (a taller one: buildings rise above it).
     */
    fun draw(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val cam = v.camera?.of(frame) ?: return
        val r = v.road.geometry(android.os.SystemClock.uptimeMillis())
        val list = r?.buildings.orEmpty()
        if (list.isNotEmpty()) { lastBuildings = list; lastPose = r?.pose ?: com.daand.drivemusic.drive.MapRoad.Pose.NONE }
        val want = if (list.isNotEmpty()) 1f else 0f
        buildingsShown = if (flowing()) (buildingsShown + (want - buildingsShown) * fk(0.05f)).let { if (Math.abs(it - want) < 0.01f) want else it } else want
        if (buildingsShown < 0.01f || lastBuildings.isEmpty()) return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        // Where the road says the car is (the pose), plus what it drove since that was asked, straight on.
        val pose = lastPose
        val e = (v.travelled - v.travelledAtGeo) * u
        val ox = pose.ox - e * kotlin.math.sin(pose.turn); val oy = pose.oy - e * kotlin.math.cos(pose.turn)
        buildingMesh.build(lastBuildings, -oy, cam, u, BUILDING_WALL, BUILDING_ROOF, pose.turn, ox)
        val n = buildingMesh.vertCount
        if (n == 0) return
        if (buildingVerts.size < n * 2) buildingVerts = FloatArray(buildingMesh.verts.size)
        val sv = buildingMesh.verts
        for (i in 0 until n) {
            buildingVerts[2 * i] = dst.left + sv[2 * i] * dst.width()
            buildingVerts[2 * i + 1] = dst.top + sv[2 * i + 1] * dst.height()
        }
        // Their own fade oval: higher and wider than the road's (buildings stand up above the car).
        val ocx = dst.centerX(); val ocy = dst.top + dst.height() * BUILDING_OVAL_Y
        val orx = dst.width() * BUILDING_OVAL_RX / zoomNow; val ory = dst.height() * BUILDING_OVAL_RY / zoomNow
        // Faded by a white oval gradient the vertex colours are multiplied with (texture coordinates = the points
        // themselves), not by an offscreen layer masked afterwards - that was a whole extra pass per frame.
        kit.fadeM.setScale(orx, ory); kit.fadeM.postTranslate(ocx, ocy)
        val ba = (alpha * buildingsShown * 255).toInt().coerceIn(0, 255)
        val faded = benchSkip and SKIP_FADE == 0
        buildingPaint.alpha = ba
        buildingPaint.shader = if (faded) kit.fadeShader(buildingPaint, 0xFFFFFFFF.toInt(), 0.4f) else null
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, n * 2, buildingVerts, 0, if (faded) buildingVerts else null, 0,
            buildingMesh.colors, 0, null, 0, 0, buildingPaint)
        buildingPaint.shader = null
        val ln = buildingMesh.lineCount
        if (ln > 0) {
            if (buildingLines.size < ln) buildingLines = FloatArray(buildingMesh.lines.size)
            val sl = buildingMesh.lines
            for (i in 0 until ln / 2) {
                buildingLines[2 * i] = dst.left + sl[2 * i] * dst.width()
                buildingLines[2 * i + 1] = dst.top + sl[2 * i + 1] * dst.height()
            }
            buildingLine.strokeWidth = 1f * d
            buildingLine.alpha = (BUILDING_LINE_ALPHA * ba / 255)
            if (faded) buildingLine.shader = kit.fadeShader(buildingLine, buildingLine.color, 0.4f)
            canvas.drawLines(buildingLines, 0, ln, buildingLine)
            buildingLine.shader = null
        }
    }
}
