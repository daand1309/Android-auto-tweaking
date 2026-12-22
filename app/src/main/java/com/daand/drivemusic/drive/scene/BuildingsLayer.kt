package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView
import com.daand.drivemusic.drive.Tint

/** What stands up round the car: the 3D buildings along the real road (the buildings map) and the trees, nearest last. */
class BuildingsLayer(v: DriveCar3DView) : SceneLayer(v) {
    private val mesh = com.daand.drivemusic.drive.Buildings3D.Mesh()
    private val fill = Paint()
    private var colours = com.daand.drivemusic.drive.Buildings3D.Paint(0, 0, 0, 0, 0)
    private var lit: com.daand.drivemusic.drive.Daylight? = null
    /** Shown (0..1): they fade in when the map has them, and out when it doesn't. */
    private var shown = 0f
    private var lastBuildings: List<com.daand.drivemusic.drive.Buildings3D.Block> = emptyList()
    /** The pose that goes with [lastBuildings]: while they fade away they stay where they were, not jump. */
    private var lastPose = com.daand.drivemusic.drive.MapRoad.Pose.NONE

    /** All of it in [frame]'s perspective, painted far to near in one drawVertices. */
    fun draw(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val cam = v.camera?.of(frame) ?: return
        val r = v.road.geometry(android.os.SystemClock.uptimeMillis())
        val skip = DriveCar3DView.benchSkip
        val list = if (skip and DriveCar3DView.SKIP_BUILDINGS == 0) r?.buildings.orEmpty() else emptyList()
        val trees = v.roadNow?.trees?.takeIf { skip and DriveCar3DView.SKIP_TREES == 0 } ?: com.daand.drivemusic.roads.RoadAhead.NO_TREES
        if (list.isNotEmpty() || trees.isNotEmpty()) { lastBuildings = list; lastPose = r?.pose ?: com.daand.drivemusic.drive.MapRoad.Pose.NONE }
        val want = if (list.isNotEmpty() || trees.isNotEmpty()) 1f else 0f
        shown = if (flowing()) (shown + (want - shown) * fk(0.05f)).let { if (Math.abs(it - want) < 0.01f) want else it } else want
        if (shown != want) postInvalidateOnAnimation()
        if (shown < 0.01f) return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        // Where the road says the car is (the pose), plus what it drove since that was asked, straight on.
        val pose = lastPose
        val e = (v.travelled - v.travelledAtGeo) * u
        val ox = pose.ox - e * kotlin.math.sin(pose.turn); val oy = pose.oy - e * kotlin.math.cos(pose.turn)
        val l = v.light
        if (lit !== l) { lit = l; colours = com.daand.drivemusic.drive.Buildings3D.Paint(l[Tint.WALL], l[Tint.ROOF], l[Tint.TRUNK], l[Tint.CROWN], l[Tint.SKY_LOW]) }
        mesh.place(dst.left, dst.top, dst.width(), dst.height())
        mesh.build(lastBuildings, -oy, cam, u, colours, pose.turn, ox, trees, v.signalMoved() * u)
        if (mesh.vertCount == 0) return
        fill.alpha = (alpha * shown * 255).toInt().coerceIn(0, 255)
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, mesh.vertCount * 2, mesh.verts, 0, null, 0, mesh.colors, 0, null, 0, 0, fill)
    }
}
