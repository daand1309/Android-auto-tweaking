package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.withClip
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView
import com.daand.drivemusic.Style
import com.daand.drivemusic.drive.Daylight
import com.daand.drivemusic.drive.Tint

/** What is behind and under everything: the sky with the real sun, the open ground to the horizon, and the dark the words stand on. */
class SkyLayer(v: DriveCar3DView) : SceneLayer(v) {
    private val sky = Paint(); private val ground = Paint(); private val sun = Paint(Paint.ANTI_ALIAS_FLAG); private val dark = Paint()
    private val at = android.graphics.Matrix()
    private var made: Daylight? = null
    private var tint = 0

    private fun down(c: IntArray, stops: FloatArray?) = LinearGradient(0f, 0f, 0f, 1f, c, stops, Shader.TileMode.CLAMP)

    fun draw(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val light = v.light
        if (made !== light) {
            made = light
            sky.shader = down(intArrayOf(light[Tint.SKY_TOP], light[Tint.SKY_MID], light[Tint.SKY_LOW]), floatArrayOf(0f, 0.6f, 1f))
            ground.shader = down(intArrayOf(light[Tint.SKY_LOW], Daylight.mix(light[Tint.SKY_LOW], light[Tint.GROUND], 0.6f), light[Tint.GROUND]), floatArrayOf(0f, 0.35f, 1f))
            val c = Daylight.mix(light[Tint.SKY_LOW], 0xFFFFFFFF.toInt(), 0.6f)
            sun.shader = RadialGradient(0f, 0f, 1f, intArrayOf(c, (c and 0xFFFFFF) or 0x66000000, c and 0xFFFFFF), floatArrayOf(0f, 0.16f, 1f), Shader.TileMode.CLAMP)
        }
        val a = (alpha * 255).toInt()
        val horizon = dst.top + DriveCar.HORIZON * dst.height()
        val w = width.toFloat(); val h = height.toFloat()
        at.setScale(1f, maxOf(horizon, 1f)); sky.shader.setLocalMatrix(at); sky.alpha = a
        if (horizon > 0f) canvas.drawRect(0f, 0f, w, horizon, sky)
        drawSun(canvas, dst, frame, horizon, alpha)
        at.setScale(1f, dst.height() * HAZE); at.postTranslate(0f, horizon); ground.shader.setLocalMatrix(at); ground.alpha = a
        canvas.drawRect(0f, maxOf(horizon, 0f), w, h, ground)
    }

    /** The sun where it really stands against the way the car is heading; gone below the horizon and high in the day. */
    private fun drawSun(canvas: Canvas, dst: RectF, frame: Int, horizon: Float, alpha: Float) {
        val light = v.light
        val heading = v.headingDeg?.invoke() ?: return
        if (light.elevation < -6f || horizon <= 0f) return
        val cam = v.camera?.of(frame) ?: return
        val off = Math.toRadians(light.azimuth - heading)
        val dx = -Math.sin(off).toFloat(); val dy = -Math.cos(off).toFloat(); val dz = Math.tan(Math.toRadians(light.elevation.toDouble())).toFloat()
        val far = cam[8] * dx + cam[9] * dy + cam[10] * dz
        if (far < 0.05f) return
        val x = dst.left + (cam[0] * dx + cam[1] * dy + cam[2] * dz) / far * dst.width()
        val y = dst.top + (cam[4] * dx + cam[5] * dy + cam[6] * dz) / far * dst.height()
        val r = dst.width() * 0.45f
        if (x < -r || x > width + r || y < -r) return
        at.setScale(r, r); at.postTranslate(x, y); sun.shader.setLocalMatrix(at)
        sun.alpha = (alpha * 230 * ((light.elevation + 6f) / 6f).coerceIn(0f, 1f)).toInt()
        canvas.withClip(0f, 0f, width.toFloat(), horizon) { drawCircle(x, y, r, sun) }
    }

    /** The dark at the top and bottom that white words need; [deep] = how high the bottom one reaches (px), in colour [ink], [foot] = how thick it ends. */
    fun drawInk(canvas: Canvas, deep: Float, ink: Int, alpha: Float, foot: Int = 0xF4) {
        if (inkTop == null || tint != ink) {
            tint = ink
            val rgb = ink and 0xFFFFFF
            inkTop = down(intArrayOf(0x660E1A30, 0x000E1A30), null)
            inkLow = down(intArrayOf(rgb, rgb or (0xD9 shl 24), rgb or (foot shl 24)), floatArrayOf(0f, 0.5f, 1f))
        }
        val w = width.toFloat(); val h = height.toFloat()
        dark.alpha = (alpha * 255).toInt()
        at.setScale(1f, h * 0.34f); inkTop!!.setLocalMatrix(at); dark.shader = inkTop
        canvas.drawRect(0f, 0f, w, h * 0.34f, dark)
        at.setScale(1f, deep); at.postTranslate(0f, h - deep); inkLow!!.setLocalMatrix(at); dark.shader = inkLow
        canvas.drawRect(0f, h - deep, w, h, dark)
    }
    private var inkTop: Shader? = null
    private var inkLow: Shader? = null

    companion object {
        /** Below the horizon, as a share of the car's picture's height, where the haze has gone (about 50 m from the camera). */
        const val HAZE = 0.20f
    }
}
