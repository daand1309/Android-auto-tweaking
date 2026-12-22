package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_CENTRE_M
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_SIZE_M
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_STACK_STEP_M
import com.daand.drivemusic.DriveCar3DView

/** Road signs by the road (NDW's sign database, municipality borders), drawn as Dutch signs face-on. */
class SignsLayer(v: DriveCar3DView) : SceneLayer(v) {
    private val art = SceneArt(d)
    private val polePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8C939C.toInt(); strokeCap = Paint.Cap.ROUND }
    /** The signs on poles by the road's right edge, far to near, each facing the camera, fading like the lights. */
    fun draw(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val list = v.roadNow?.signs
        if (list.isNullOrEmpty()) return
        val cam = v.camera?.of(frame) ?: return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        val on = v.signalMoved()
        for (i in list.indices.reversed()) {
            val sg = list[i]
            val a = kit.signFade(sg.aheadM - on * u) * alpha
            if (a <= 0.01f) continue
            val x = sg.poleX / u; val y = sg.poleY / u + on
            val centreM = SIGN_CENTRE_M + sg.level * SIGN_STACK_STEP_M
            if (!kit.project3(cam, x, y, 0f, kit.sp0) || !kit.project3(cam, x, y, centreM / u, kit.sp1)) continue
            val bx = dst.left + kit.sp0.x * dst.width(); val by = dst.top + kit.sp0.y * dst.height()
            val cx = dst.left + kit.sp1.x * dst.width(); val cy = dst.top + kit.sp1.y * dst.height()
            val ppm = (by - cy) / centreM                       // pixels per metre at the sign
            if (ppm * SIGN_SIZE_M < 4f * d) continue           // a speck on the horizon
            if (sg.level == 0) {
                polePaint.alpha = (a * 255).toInt(); polePaint.strokeWidth = (ppm * 0.07f).coerceIn(1f * d, 5f * d)
                canvas.drawLine(bx, by, cx, cy, polePaint)
            }
            art.sign(canvas, sg, cx, cy, ppm * SIGN_SIZE_M, a)
        }
    }
}
