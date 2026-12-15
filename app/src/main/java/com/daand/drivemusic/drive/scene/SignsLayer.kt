package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_BLACK
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_BLUE
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_CENTRE_M
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_EDGE
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_RED
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_SIZE_M
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_STACK_STEP_M
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_WHITE
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_YELLOW
import com.daand.drivemusic.Ui
import com.daand.drivemusic.DriveCar3DView

/** Road signs by the road (NDW's sign database, municipality borders), drawn as Dutch signs face-on. */
class SignsLayer(v: DriveCar3DView) : SceneLayer(v) {
    private val polePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8C939C.toInt(); strokeCap = Paint.Cap.ROUND }
    // ---- Road signs by the road (NDW's sign database, municipality borders): drawn as Dutch signs face-on ----
    private val rsFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rsLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val rsText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM }
    private val rsPath = android.graphics.Path()
    private val rsRect = RectF()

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
            drawSignFace(canvas, sg, cx, cy, ppm * SIGN_SIZE_M, a)
        }
    }
    /** One sign's face, [size] px across (a round sign's diameter), centred on ([cx], [cy]). */
    private fun drawSignFace(canvas: Canvas, sg: com.daand.drivemusic.drive.RoadAround.Sign, cx: Float, cy: Float, size: Float, a: Float) {
        val r = size / 2
        val al = (a * 255).toInt()
        fun fill(c: Int) { rsFill.color = c; rsFill.alpha = al }
        fun line(c: Int, w: Float) { rsLine.color = c; rsLine.alpha = al; rsLine.strokeWidth = w }
        fun text(t: String, y: Float, maxW: Float, maxH: Float, c: Int) {
            rsText.color = c; rsText.alpha = al
            rsText.textSize = maxH
            val w = rsText.measureText(t)
            if (w > maxW) rsText.textSize = maxH * maxW / w
            if (rsText.textSize < 5f * d) return
            canvas.drawText(t, cx, y - (rsText.ascent() + rsText.descent()) / 2, rsText)
        }
        when (sg.code) {
            com.daand.drivemusic.roads.RoadSign.SPEED -> {
                fill(SIGN_WHITE); canvas.drawCircle(cx, cy, r, rsFill)
                line(SIGN_RED, r * 0.2f); canvas.drawCircle(cx, cy, r * 0.9f, rsLine)
                if (sg.value > 0) text(sg.value.toString(), cy, r * 1.25f, r * 0.85f, SIGN_BLACK)
            }
            com.daand.drivemusic.roads.RoadSign.PRIORITY, com.daand.drivemusic.roads.RoadSign.PRIORITY_END -> {
                diamond(cx, cy, r); fill(SIGN_WHITE); canvas.drawPath(rsPath, rsFill)
                diamond(cx, cy, r * 0.62f); fill(SIGN_YELLOW); canvas.drawPath(rsPath, rsFill)
                diamond(cx, cy, r); line(SIGN_EDGE, r * 0.05f); canvas.drawPath(rsPath, rsLine)
                if (sg.code == com.daand.drivemusic.roads.RoadSign.PRIORITY_END) {
                    line(SIGN_BLACK, r * 0.07f)
                    for (k in -2..2) { val o = k * r * 0.2f; canvas.drawLine(cx - r * 0.5f + o, cy + r * 0.5f + o, cx + r * 0.5f + o, cy - r * 0.5f + o, rsLine) }
                }
            }
            com.daand.drivemusic.roads.RoadSign.GIVE_WAY -> {
                rsPath.reset(); rsPath.moveTo(cx - r, cy - r * 0.75f); rsPath.lineTo(cx + r, cy - r * 0.75f); rsPath.lineTo(cx, cy + r); rsPath.close()
                fill(SIGN_WHITE); canvas.drawPath(rsPath, rsFill)
                line(SIGN_RED, r * 0.18f); canvas.drawPath(rsPath, rsLine)
            }
            com.daand.drivemusic.roads.RoadSign.STOP -> {
                rsPath.reset()
                for (k in 0 until 8) {
                    val ang = Math.toRadians(22.5 + 45.0 * k)
                    val px = cx + r * Math.cos(ang).toFloat(); val py = cy + r * Math.sin(ang).toFloat()
                    if (k == 0) rsPath.moveTo(px, py) else rsPath.lineTo(px, py)
                }
                rsPath.close()
                fill(SIGN_RED); canvas.drawPath(rsPath, rsFill)
                line(SIGN_WHITE, r * 0.06f); canvas.drawPath(rsPath, rsLine)
                text("STOP", cy, r * 1.4f, r * 0.55f, SIGN_WHITE)
            }
            com.daand.drivemusic.roads.RoadSign.NO_ENTRY -> {
                fill(SIGN_RED); canvas.drawCircle(cx, cy, r, rsFill)
                fill(SIGN_WHITE); rsRect.set(cx - r * 0.7f, cy - r * 0.16f, cx + r * 0.7f, cy + r * 0.16f); canvas.drawRect(rsRect, rsFill)
            }
            com.daand.drivemusic.roads.RoadSign.NO_PARKING -> {
                fill(SIGN_BLUE); canvas.drawCircle(cx, cy, r, rsFill)
                line(SIGN_RED, r * 0.2f); canvas.drawCircle(cx, cy, r * 0.9f, rsLine)
                canvas.drawLine(cx - r * 0.64f, cy - r * 0.64f, cx + r * 0.64f, cy + r * 0.64f, rsLine)
            }
            com.daand.drivemusic.roads.RoadSign.PARKING -> {
                rsRect.set(cx - r, cy - r, cx + r, cy + r)
                fill(SIGN_BLUE); canvas.drawRoundRect(rsRect, r * 0.15f, r * 0.15f, rsFill)
                line(SIGN_WHITE, r * 0.06f); rsRect.inset(r * 0.08f, r * 0.08f); canvas.drawRoundRect(rsRect, r * 0.1f, r * 0.1f, rsLine)
                text("P", cy, r * 1.2f, r * 1.3f, SIGN_WHITE)
            }
            com.daand.drivemusic.roads.RoadSign.TOWN, com.daand.drivemusic.roads.RoadSign.TOWN_END, com.daand.drivemusic.roads.RoadSign.BORDER -> {
                // A place-name plate: white on blue, a little more than twice as wide as a round sign.
                val w = r * 2.6f; val h = r * (if (sg.code == com.daand.drivemusic.roads.RoadSign.BORDER) 1.05f else 0.85f)
                rsRect.set(cx - w, cy - h, cx + w, cy + h)
                fill(SIGN_BLUE); canvas.drawRoundRect(rsRect, r * 0.12f, r * 0.12f, rsFill)
                line(SIGN_WHITE, r * 0.06f); rsRect.inset(r * 0.1f, r * 0.1f); canvas.drawRoundRect(rsRect, r * 0.08f, r * 0.08f, rsLine)
                val name = sg.text.orEmpty()
                if (sg.code == com.daand.drivemusic.roads.RoadSign.BORDER) {
                    text("Gemeente", cy - h * 0.42f, w * 1.7f, h * 0.42f, SIGN_WHITE)
                    if (name.isNotEmpty()) text(name, cy + h * 0.25f, w * 1.8f, h * 0.62f, SIGN_WHITE)
                } else {
                    if (name.isNotEmpty()) text(name, cy, w * 1.8f, h * 0.9f, SIGN_WHITE)
                    if (sg.code == com.daand.drivemusic.roads.RoadSign.TOWN_END) {
                        line(SIGN_RED, r * 0.16f); canvas.drawLine(cx - w * 0.85f, cy + h * 0.7f, cx + w * 0.85f, cy - h * 0.7f, rsLine)
                    }
                }
            }
        }
    }

    private fun diamond(cx: Float, cy: Float, r: Float) {
        rsPath.reset(); rsPath.moveTo(cx, cy - r); rsPath.lineTo(cx + r, cy); rsPath.lineTo(cx, cy + r); rsPath.lineTo(cx - r, cy); rsPath.close()
    }
}
