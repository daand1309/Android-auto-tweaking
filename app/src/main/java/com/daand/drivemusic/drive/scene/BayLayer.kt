package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView
import com.daand.drivemusic.drive.Tint

/** The parking bay on the ground: tarmac and painted lines that slide back as the car drives off. */
class BayLayer(v: DriveCar3DView) : SceneLayer(v) {
    private val bayPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bayGround = Paint(Paint.ANTI_ALIAS_FLAG)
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
        bayGround.color = v.light[Tint.PARKING]
        val off = v.bayOffset.coerceAtLeast(0f)
        // The tarmac round the bays (it moves with them, so the ground itself is seen to slide away).
        val front = DriveCar.BAY_FRONT - 0.5f + off
        val soft = DriveCar.baySoftEnd(off) { a, b, share -> tarmac(canvas, dst, g, frame, front + a, front + b, share) }
        tarmac(canvas, dst, g, frame, front + soft, DriveCar.BAY_BACK + 0.6f + off, 1f)
        bayPaint.color = v.eggs.rainbowNow() ?: v.light[Tint.LINE]
        for (l in DriveCar.bayLines(off)) {
            if (l[0] != l[2]) { line(canvas, dst, g, frame, l[0], l[1], l[2], l[3], 1f); continue }
            // A line along the bay fades at its far end like the tarmac.
            val soft = DriveCar.baySoftEnd(off, DriveCar.BAY_LINE_SOFT) { a, b, share -> line(canvas, dst, g, frame, l[0], l[1] + a, l[0], l[1] + b, share) }
            line(canvas, dst, g, frame, l[0], l[1] + soft, l[0], l[3], 1f)
        }
        canvas.save()
        canvas.translate(ocx, ocy)
        canvas.scale(orx, ory)
        canvas.drawRect(-20f, -20f, 20f, 20f, kit.maskPaint)
        canvas.restore()
        canvas.restoreToCount(layer)
    }

    /** One line as a strip on the ground, so it narrows into the distance like a painted line does. */
    private fun line(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, x0: Float, y0: Float, x1: Float, y1: Float, share: Float) {
        val dx = x1 - x0; val dy = y1 - y0
        val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat().takeIf { it > 0f } ?: return
        val nx = -dy / len * DriveCar.BAY_LINE / 2; val ny = dx / len * DriveCar.BAY_LINE / 2
        bayQuad[0] = x0 + nx; bayQuad[1] = y0 + ny; bayQuad[2] = x1 + nx; bayQuad[3] = y1 + ny
        bayQuad[4] = x1 - nx; bayQuad[5] = y1 - ny; bayQuad[6] = x0 - nx; bayQuad[7] = y0 - ny
        bayPaint.alpha = (share * 255).toInt()
        kit.groundPath(g, frame, dst, bayQuad)?.let { canvas.drawPath(it, bayPaint) }
    }

    private fun tarmac(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, y0: Float, y1: Float, share: Float) {
        bayPts[1] = y0; bayPts[3] = y0; bayPts[5] = y1; bayPts[7] = y1
        bayGround.alpha = (share * 255).toInt()
        kit.groundPath(g, frame, dst, bayPts)?.let { canvas.drawPath(it, bayGround) }
    }
}
