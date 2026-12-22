package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView.Companion.CHEVRONS
import com.daand.drivemusic.DriveCar3DView

/** What the car is doing, drawn on the ground at every angle: headlight cones, rain streaks, reversing guides, the indicator's hint. */
class GroundFxLayer(v: DriveCar3DView) : SceneLayer(v) {
    // ---- The road scene: what the car is doing, drawn on the ground at every angle ----
    private val sceneAdd = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
    }
    private val sceneNorm = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sceneLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    /** Per colour: light along a strip (unit x: dark under the bumper, bright just ahead, fading out) times a soft tent across it (unit y -1..1). */
    private val sceneShaders = HashMap<Int, Shader>()
    private val triPts = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f)
    private val triDst = FloatArray(6)
    private val gradMatrix = android.graphics.Matrix()
    private val pA = android.graphics.PointF()
    private val pB = android.graphics.PointF()
    private val pC = android.graphics.PointF()
    private val stripTmp = FloatArray(8)
    private val lowQ = arrayOf(DriveCar.lowBeamQuad(1), DriveCar.lowBeamQuad(-1))
    private val highQ = arrayOf(DriveCar.highBeamQuad(1), DriveCar.highBeamQuad(-1))
    private val fogQ = DriveCar.fogQuad()
    private val poolQ = DriveCar.reversePoolQuad()
    private val lampX = floatArrayOf(DriveCar.HEADLIGHT_X, -DriveCar.HEADLIGHT_X)

    private fun sceneShader(color: Int): Shader = sceneShaders.getOrPut(color) {
        fun a(f: Float) = (color and 0xFFFFFF) or ((f * 255).toInt() shl 24)
        val along = android.graphics.LinearGradient(0f, 0f, 1f, 0f, intArrayOf(a(0f), a(1f), a(0.62f), a(0.2f), a(0f)),
            floatArrayOf(0f, 0.05f, 0.35f, 0.7f, 1f), Shader.TileMode.CLAMP)
        val tent = android.graphics.LinearGradient(0f, -1f, 0f, 1f, intArrayOf(0, 0x26000000, 0x99000000.toInt(), -0x1000000, 0x99000000.toInt(), 0x26000000, 0),
            floatArrayOf(0f, 0.12f, 0.3f, 0.5f, 0.7f, 0.88f, 1f), Shader.TileMode.CLAMP)
        android.graphics.ComposeShader(along, tent, android.graphics.PorterDuff.Mode.DST_IN)
    }

    /**
     * Light on the ground along the middle of trapezoid [q] (see [DriveCar.beamQuad]): one soft strip, as wide as the
     * trapezoid is on average, brightest just past its start and fading to nothing at the far end, drawn as one
     * gradient mapped onto the ground by three projected points. Cut where the ground would pass the camera, so
     * the light has faded before the cut.
     */
    private fun fillGround(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, q: FloatArray, color: Int, strength: Float, paint: Paint) {
        if (strength < 0.012f) return
        val ax = (q[0] + q[2]) / 2; val ay = (q[1] + q[3]) / 2; val bx = (q[4] + q[6]) / 2; val by = (q[5] + q[7]) / 2
        val half = (Math.abs(q[0] - q[2]) + Math.abs(q[4] - q[6])) / 4
        val lim = DriveCar.Ground.MIN_W * 1.3f
        val wa = g.w(frame, ax, ay); val wb = g.w(frame, bx, by)
        if (wa < lim) return
        val t = if (wb >= lim) 1f else (wa - lim) / (wa - wb)
        if (t < 0.05f) return
        val ex = ax + (bx - ax) * t; val ey = ay + (by - ay) * t
        val len = Math.hypot((bx - ax).toDouble(), (by - ay).toDouble()).toFloat()
        if (len < 1e-4f) return
        val nx = -(by - ay) / len * half; val ny = (bx - ax) / len * half
        if (!g.project(frame, ax, ay, pA) || !g.project(frame, ex, ey, pB) || !g.project(frame, ax + nx, ay + ny, pC)) return
        triDst[0] = dst.left + pA.x * dst.width(); triDst[1] = dst.top + pA.y * dst.height()
        triDst[2] = dst.left + pB.x * dst.width(); triDst[3] = dst.top + pB.y * dst.height()
        triDst[4] = dst.left + pC.x * dst.width(); triDst[5] = dst.top + pC.y * dst.height()
        val det = (triDst[2] - triDst[0]) * (triDst[5] - triDst[1]) - (triDst[4] - triDst[0]) * (triDst[3] - triDst[1])
        if (Math.abs(det) < 4f) return
        gradMatrix.setPolyToPoly(triPts, 0, triDst, 0, 3)
        val sh = sceneShader(color)
        sh.setLocalMatrix(gradMatrix)
        paint.shader = sh
        paint.alpha = (strength.coerceIn(0f, 1f) * 255).toInt()
        // The area to fill: the strip a good deal wider than its soft edges, so they are never cut.
        stripTmp[0] = ax + nx * 1.7f; stripTmp[1] = ay + ny * 1.7f; stripTmp[2] = ex + nx * 1.7f; stripTmp[3] = ey + ny * 1.7f
        stripTmp[4] = ex - nx * 1.7f; stripTmp[5] = ey - ny * 1.7f; stripTmp[6] = ax - nx * 1.7f; stripTmp[7] = ay - ny * 1.7f
        kit.groundPath(g, frame, dst, stripTmp)?.let { canvas.drawPath(it, paint) }
        paint.shader = null
    }

    private fun cone(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, q: FloatArray, color: Int, strength: Float) =
        fillGround(canvas, dst, g, frame, q, color, strength, sceneAdd)

    fun draw(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, roadK: Float, sceneA: Float) {
        val lowS = v.lowGround * (1f - 0.5f * v.high)
        val wetK = v.wet * roadK
        val hint = v.hintShown * roadK
        if (sceneA < 0.01f || (lowS < 0.01f && v.high < 0.01f && v.fogGround < 0.01f && v.rev < 0.01f && wetK < 0.01f && hint < 0.01f)) return
        val ocx = dst.centerX(); val ocy = dst.bottom - dst.height() * 0.15f
        val orx = dst.width() * 0.62f / zoomNow; val ory = dst.height() * 0.75f / zoomNow
        // An offscreen layer only while the scene fades in or out (its alpha over everything at once); fully shown,
        // the light pools and streaks fade on their own gradients near the car and need no extra pass per frame.
        val layered = sceneA < 0.99f
        val layer = if (!layered) canvas.save() else canvas.saveLayerAlpha(maxOf(0f, ocx - orx), maxOf(0f, ocy - ory),
            minOf(width.toFloat(), ocx + orx), minOf(height.toFloat(), ocy + ory), (sceneA * 255).toInt())
        // Headlights: they light the road at night and hardly show by day.
        val night = 1f - 0.88f * v.light.day
        if (lowS > 0.01f) for (q in lowQ) cone(canvas, dst, g, frame, q, 0xFFFFD9A0.toInt(), lowS * night)
        if (v.high > 0.01f) for (q in highQ) cone(canvas, dst, g, frame, q, 0xFFEAF1FF.toInt(), v.high * 0.9f * night)
        if (v.fogGround > 0.01f) cone(canvas, dst, g, frame, fogQ, 0xFFFFE9B8.toInt(), v.fogGround * 0.8f * night)
        // Rain: the lamps mirrored in the wet road, streaking towards the camera.
        if (wetK > 0.01f) {
            val head = maxOf(lowS, v.high, v.fogGround * 0.6f)
            for (x in lampX) {
                streak(canvas, dst, g, frame, x, DriveCar.FRONT_Y - 0.02f, DriveCar.FRONT_Y - 1.0f, 0.05f, 0xFFFFE6C0.toInt(), wetK * head * 0.5f)
                streak(canvas, dst, g, frame, x, DriveCar.FRONT_Y - 0.02f, DriveCar.FRONT_Y - 1.0f, 0.11f, 0xFFFFE6C0.toInt(), wetK * head * 0.22f)
            }
            val tail = maxOf(v.lights * 0.5f, v.brake)
            for (x in lampX) {
                streak(canvas, dst, g, frame, x * 1.2f, DriveCar.REAR_Y + 0.02f, DriveCar.REAR_Y + 0.9f, 0.045f, 0xFFFF3A2A.toInt(), wetK * tail * 0.5f)
                streak(canvas, dst, g, frame, x * 1.2f, DriveCar.REAR_Y + 0.02f, DriveCar.REAR_Y + 0.9f, 0.1f, 0xFFFF3A2A.toInt(), wetK * tail * 0.2f)
            }
        }
        // Reversing: a white pool behind and guide lines (bent with the steering when it is wired up).
        if (v.rev > 0.01f) {
            cone(canvas, dst, g, frame, poolQ, 0xFFEAF2FF.toInt(), v.rev * 0.8f)
            drawGuides(canvas, dst, g, frame, v.rev)
        }
        if (hint > 0.01f) drawHint(canvas, dst, g, frame, hint)
        if (layered) {
            canvas.save()
            canvas.translate(ocx, ocy)
            canvas.scale(orx, ory)
            canvas.drawRect(-20f, -20f, 20f, 20f, kit.maskPaint)
            canvas.restore()
        }
        canvas.restoreToCount(layer)
    }

    private fun streak(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, x: Float, y0: Float, y1: Float, hw: Float, color: Int, strength: Float) {
        stripTmp[0] = x + hw; stripTmp[1] = y0; stripTmp[2] = x - hw; stripTmp[3] = y0
        stripTmp[4] = x - hw; stripTmp[5] = y1; stripTmp[6] = x + hw; stripTmp[7] = y1
        fillGround(canvas, dst, g, frame, stripTmp, color, strength, sceneAdd)
    }

    private fun drawGuides(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, k: Float) {
        val lines = DriveCar.reverseGuides(v.steeringDeg)
        val n = lines[0].size / 2
        sceneLine.color = 0xFFFFFFFF.toInt(); sceneLine.strokeWidth = 2.2f * d
        for (line in lines) {
            var px = 0f; var py = 0f; var have = false
            for (i in 0 until n) {
                if (!g.project(frame, line[2 * i], line[2 * i + 1], kit.gp)) { have = false; continue }
                val x = dst.left + kit.gp.x * dst.width(); val y = dst.top + kit.gp.y * dst.height()
                if (have) { sceneLine.alpha = (k * (0.62f - 0.4f * i / (n - 1)) * 255).toInt(); canvas.drawLine(px, py, x, y, sceneLine) }
                px = x; py = y; have = true
            }
        }
        // Distance ticks across at 1, 2 and 3 m.
        sceneLine.strokeWidth = 1.6f * d
        for (i in intArrayOf(n / 3, 2 * n / 3, n - 1)) {
            if (!g.project(frame, lines[0][2 * i], lines[0][2 * i + 1], kit.gp)) continue
            val x0 = dst.left + kit.gp.x * dst.width(); val y0 = dst.top + kit.gp.y * dst.height()
            if (!g.project(frame, lines[1][2 * i], lines[1][2 * i + 1], kit.gp)) continue
            sceneLine.alpha = (k * (0.5f - 0.3f * i / (n - 1)) * 255).toInt()
            canvas.drawLine(x0, y0, dst.left + kit.gp.x * dst.width(), dst.top + kit.gp.y * dst.height(), sceneLine)
        }
    }

    /** The indicator's hint: chevrons running into the next lane above [DriveCar.LANE_HINT_KMH], else a turn arrow. */
    private fun drawHint(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, k: Float) {
        val now = System.currentTimeMillis()
        val lit = (now / DriveCar.BLINK_MS) % 2 == 0L
        val side = v.hintSide
        sceneNorm.color = DriveCar.AMBER
        if (!v.hintTurn) {
            val cx = DriveCar.laneX(side); val hw = 0.4f
            val env = if (moving()) DriveCar.blinkPulse(now) else if (lit) 1f else 0.15f
            stripTmp[0] = cx + hw; stripTmp[1] = 0.6f; stripTmp[2] = cx - hw; stripTmp[3] = 0.6f
            stripTmp[4] = cx - hw; stripTmp[5] = -1.7f; stripTmp[6] = cx + hw; stripTmp[7] = -1.7f
            fillGround(canvas, dst, g, frame, stripTmp, DriveCar.AMBER, k * env * 0.3f, sceneAdd)
            val phase = if (lit) DriveCar.blinkPhase(now) * 2f else 2f
            for (i in 0 until CHEVRONS) {
                val a = if (moving()) (if (lit) 0.12f + 0.88f * DriveCar.chevronAlpha(i, CHEVRONS, phase) else 0f) else (if (lit) 0.8f else 0.12f)
                val far = 1f - 0.55f * i / CHEVRONS
                sceneNorm.alpha = (k * a * far * 0.85f * 255).toInt().coerceIn(0, 255)
                if (sceneNorm.alpha > 2) kit.groundPath(g, frame, dst, DriveCar.chevron(side, i, CHEVRONS))?.let { canvas.drawPath(it, sceneNorm) }
            }
        } else {
            val env = if (moving()) 0.12f + 0.88f * DriveCar.blinkPulse(now) else if (lit) 1f else 0.15f
            val arrow = DriveCar.turnArrow(side)
            val n = arrow.shaft.size / 2
            sceneLine.color = DriveCar.AMBER; sceneLine.strokeWidth = 4f * d
            for (i in 1 until n) {
                if (!g.project(frame, arrow.shaft[2 * i - 2], arrow.shaft[2 * i - 1], kit.gp)) continue
                val x0 = dst.left + kit.gp.x * dst.width(); val y0 = dst.top + kit.gp.y * dst.height()
                if (!g.project(frame, arrow.shaft[2 * i], arrow.shaft[2 * i + 1], kit.gp)) continue
                sceneLine.alpha = (k * env * (0.85f - 0.4f * i / n) * 255).toInt().coerceIn(0, 255)
                canvas.drawLine(x0, y0, dst.left + kit.gp.x * dst.width(), dst.top + kit.gp.y * dst.height(), sceneLine)
            }
            sceneNorm.alpha = (k * env * 0.8f * 255).toInt().coerceIn(0, 255)
            kit.groundPath(g, frame, dst, arrow.head)?.let { canvas.drawPath(it, sceneNorm) }
        }
    }
}
