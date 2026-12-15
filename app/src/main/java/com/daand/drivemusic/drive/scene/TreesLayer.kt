package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView.Companion.BUILDING_OVAL_RX
import com.daand.drivemusic.DriveCar3DView.Companion.BUILDING_OVAL_RY
import com.daand.drivemusic.DriveCar3DView.Companion.BUILDING_OVAL_Y
import com.daand.drivemusic.DriveCar3DView.Companion.CROWN_COLOR
import com.daand.drivemusic.DriveCar3DView.Companion.SKIP_FADE
import com.daand.drivemusic.DriveCar3DView.Companion.TREE_CROWN_M
import com.daand.drivemusic.DriveCar3DView.Companion.TREE_CROWN_R_M
import com.daand.drivemusic.DriveCar3DView.Companion.TREE_MAX_CROWN
import com.daand.drivemusic.DriveCar3DView.Companion.TREE_TRUNK_M
import com.daand.drivemusic.DriveCar3DView.Companion.TREE_TRUNK_W_M
import com.daand.drivemusic.DriveCar3DView.Companion.TRUNK_COLOR
import com.daand.drivemusic.DriveCar3DView.Companion.benchSkip
import com.daand.drivemusic.DriveCar3DView

/** The trees beside the road: two paths, trunks and crowns. */
class TreesLayer(v: DriveCar3DView) : SceneLayer(v) {
    private val trunkPath = android.graphics.Path()
    private val crownPath = android.graphics.Path()
    private val trunkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TRUNK_COLOR }
    private val crownPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CROWN_COLOR }

    /**
     * The trees beside the road, far to near, standing upright through the camera: a thin trunk (1.2 m) and a round
     * crown (radius 2.2 m, centred 3.5 m up). All trunks are one path, all crowns another, so a forest is two draws.
     * Trunks and crowns fade out by the buildings' oval, in two bands far to near. (No lighter top on the crowns: that would need a third path and
     * draw; the crown is one flat dark green.)
     */
    fun draw(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val list = v.roadNow?.trees ?: return
        if (list.isEmpty()) return
        val cam = v.camera?.of(frame) ?: return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        val on = v.signalMoved()
        val w = dst.width(); val h = dst.height()
        val viewW = width.toFloat(); val viewH = height.toFloat()
        // The buildings' oval: trunks and crowns both fade out with distance through it.
        kit.fadeM.setScale(w * BUILDING_OVAL_RX / zoomNow, h * BUILDING_OVAL_RY / zoomNow)
        kit.fadeM.postTranslate(dst.centerX(), dst.top + h * BUILDING_OVAL_Y)
        kit.fadeOn = benchSkip and SKIP_FADE == 0; kit.fadeAlpha = alpha
        // The list is far to near: two bands (far half, then near half), each trunks then crowns, so a near trunk
        // is never under a far crown. Two reused paths, no layer.
        val n = list.size / 2
        val mid = n / 2
        for (band in 0..1) {
            val from = if (band == 0) 0 else mid
            val to = if (band == 0) mid else n
            trunkPath.rewind(); crownPath.rewind()
            var any = false
            for (k in from until to) {
                val x = list[2 * k] / u; val y = list[2 * k + 1] / u + on
                if (!kit.project3(cam, x, y, 0f, kit.sp0) || !kit.project3(cam, x, y, TREE_TRUNK_M / u, kit.sp3) ||
                    !kit.project3(cam, x, y, TREE_CROWN_M / u, kit.sp1) || !kit.project3(cam, x, y, (TREE_CROWN_M + TREE_CROWN_R_M) / u, kit.sp2)) continue
                val bx = dst.left + kit.sp0.x * w; val by = dst.top + kit.sp0.y * h
                val ty = dst.top + kit.sp3.y * h
                val cx = dst.left + kit.sp1.x * w; val cy = dst.top + kit.sp1.y * h
                val r = Math.abs(cy - (dst.top + kit.sp2.y * h))              // the crown's radius in pixels
                // The view's own size, not [dst] (the car's picture, smaller than the view when zoomed out behind the car).
                if (r < 2f * d || r > viewH * TREE_MAX_CROWN) continue    // a speck on the horizon / a big crown close to the camera (costly, hides the view)
                if (cx + r < 0f || cx - r > viewW || cy + r < 0f || by - r > viewH) continue   // off the view
                val half = r / TREE_CROWN_R_M * TREE_TRUNK_W_M / 2
                trunkPath.moveTo(bx - half, by); trunkPath.lineTo(bx + half, by); trunkPath.lineTo(bx + half, ty); trunkPath.lineTo(bx - half, ty); trunkPath.close()
                crownPath.addCircle(cx, cy, r, android.graphics.Path.Direction.CW)
                any = true
            }
            if (!any) continue
            kit.drawFaded(canvas, trunkPath, trunkPaint, 0.4f)
            kit.drawFaded(canvas, crownPath, crownPaint, 0.4f)
        }
    }
}
