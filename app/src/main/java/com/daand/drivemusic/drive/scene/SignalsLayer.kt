package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView.Companion.HEAD_M
import com.daand.drivemusic.DriveCar3DView.Companion.POLE_M
import com.daand.drivemusic.DriveCar3DView.Companion.SIGNAL_LAMPS
import com.daand.drivemusic.DriveCar3DView.Companion.SIGNAL_SHOW_M
import com.daand.drivemusic.DriveCar3DView

/** Traffic lights standing by the road (where they are; red or green isn't known, so the lamps stay dark). */
class SignalsLayer(v: DriveCar3DView) : SceneLayer(v) {
    // ---- Traffic lights standing by the road (where they are; red or green isn't known, so the lamps stay dark) ----
    private val polePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8C939C.toInt(); strokeCap = Paint.Cap.ROUND }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF15171A.toInt() }
    private val headEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF5A616B.toInt() }
    private val signalLampPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val headRect = RectF()
    /**
     * Each traffic light on the road ahead in [frame]'s perspective: a grey pole at the road's right edge with a
     * dark signal head on top, its three lamps faintly tinted (unlit: the live state is not public). Far ones
     * first; fading in from [SIGNAL_SHOW_M] like the stop line.
     */
    fun draw(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val list = v.roadNow?.signals
        if (list.isNullOrEmpty()) return
        val cam = v.camera?.of(frame) ?: return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        val on = v.signalMoved()
        for (i in list.indices.reversed()) {
            val s = list[i]
            val a = kit.signalFade(s.aheadM - on * u) * alpha
            if (a <= 0.01f) continue
            val x = s.poleX / u; val y = s.poleY / u + on
            if (!kit.project3(cam, x, y, 0f, kit.sp0) || !kit.project3(cam, x, y, POLE_M / u, kit.sp1)) continue
            val bx = dst.left + kit.sp0.x * dst.width(); val by = dst.top + kit.sp0.y * dst.height()
            val tx = dst.left + kit.sp1.x * dst.width(); val ty = dst.top + kit.sp1.y * dst.height()
            val hPx = by - ty
            if (hPx < 3f * d) continue                       // a speck on the horizon: nothing to see yet
            polePaint.alpha = (a * 255).toInt(); polePaint.strokeWidth = (hPx * 0.035f).coerceIn(1f * d, 6f * d)
            canvas.drawLine(bx, by, tx, ty, polePaint)
            // The head: the top 1.1 m of the pole, about a third as wide as it is tall.
            val headH = hPx * HEAD_M / POLE_M; val headW = headH * 0.36f
            headRect.set(tx - headW / 2, ty, tx + headW / 2, ty + headH)
            val rr = headW * 0.25f
            headPaint.alpha = (a * 255).toInt()
            canvas.drawRoundRect(headRect, rr, rr, headPaint)
            headEdge.alpha = (a * 200).toInt(); headEdge.strokeWidth = (headW * 0.06f).coerceAtLeast(0.6f * d)
            canvas.drawRoundRect(headRect, rr, rr, headEdge)
            val lr = headW * 0.3f
            for (k in 0 until 3) {
                signalLampPaint.color = SIGNAL_LAMPS[k]
                signalLampPaint.alpha = (a * 60).toInt()   // faint: unlit lenses, not a state
                canvas.drawCircle(tx, ty + headH * (k + 0.5f) / 3f, lr, signalLampPaint)
            }
        }
    }
}
