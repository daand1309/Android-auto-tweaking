package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView.Companion.BAY_LINE_COLOR
import com.daand.drivemusic.DriveCar3DView

/** The parking bay on the ground: tarmac and painted lines that slide back as the car drives off. */
class BayLayer(v: DriveCar3DView) : SceneLayer(v) {
    private val bayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BAY_LINE_COLOR }
    private val bayGround = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1E2227.toInt() }
    private val bayQuad = FloatArray(8)
    private val bayPts = floatArrayOf(-1.9f, 0f, 1.9f, 0f, 1.9f, 0f, -1.9f, 0f)   // y set per frame: no allocation
    /**
     * The parking bay on the ground in [frame]'s perspective: a patch of tarmac and the painted lines, cut where
     * they would pass the camera, fading out towards the view's edges like the road.
     */
    fun draw(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, alpha: Float) {
        val ocx = dst.centerX(); val ocy = dst.bottom - dst.height() * 0.15f
        val orx = dst.width() * 0.62f / zoomNow; val ory = dst.height() * 0.75f / zoomNow
        val layer = canvas.saveLayerAlpha(maxOf(0f, ocx - orx), maxOf(0f, ocy - ory), minOf(width.toFloat(), ocx + orx),
            minOf(height.toFloat(), ocy + ory), (alpha * 255).toInt())
        val off = v.bayOffset.coerceAtLeast(0f)
        // The tarmac round the bays (it moves with them, so the ground itself is seen to slide away).
        bayPts[1] = DriveCar.BAY_FRONT - 0.5f + off; bayPts[3] = bayPts[1]; bayPts[5] = DriveCar.BAY_BACK + 0.6f + off; bayPts[7] = bayPts[5]
        kit.groundPath(g, frame, dst, bayPts)?.let { canvas.drawPath(it, bayGround) }
        bayPaint.color = v.eggs.rainbowNow() ?: BAY_LINE_COLOR
        val hw = DriveCar.BAY_LINE / 2
        for (l in DriveCar.bayLines(off)) {
            // Each line as a strip on the ground, so it narrows into the distance like a painted line does.
            val dx = l[2] - l[0]; val dy = l[3] - l[1]
            val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat().takeIf { it > 0f } ?: continue
            val nx = -dy / len * hw; val ny = dx / len * hw
            bayQuad[0] = l[0] + nx; bayQuad[1] = l[1] + ny; bayQuad[2] = l[2] + nx; bayQuad[3] = l[3] + ny
            bayQuad[4] = l[2] - nx; bayQuad[5] = l[3] - ny; bayQuad[6] = l[0] - nx; bayQuad[7] = l[1] - ny
            kit.groundPath(g, frame, dst, bayQuad)?.let { canvas.drawPath(it, bayPaint) }
        }
        canvas.save()
        canvas.translate(ocx, ocy)
        canvas.scale(orx, ory)
        canvas.drawRect(-20f, -20f, 20f, 20f, kit.maskPaint)
        canvas.restore()
        canvas.restoreToCount(layer)
    }
}
