package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.daand.drivemusic.CarDash
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.Motion
import com.daand.drivemusic.DriveCar3DView
import com.daand.drivemusic.drive.Tint

/** The car's lamps glowing on the picture, the colour glow under it, and the eased lamp / scene state they share with the ground effects. */
class LampsLayer(v: DriveCar3DView) : SceneLayer(v) {
    private val lampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The eased state of the lamps (power, headlights, tail, brake, indicators) one frame on; true while something is still easing. */
    fun ease(): Boolean {
        var settling = false
        // Lamps first (under the labels). Power on: taillights, then the headlights sweep up after them.
        val now = System.currentTimeMillis()
        fun ease(cur: Float, target: Float, step: Float): Float {
            if (!Motion.enabled) return target
            val st = step * v.frameK
            val nv = if (cur < target) minOf(target, cur + st) else maxOf(target, cur - st)
            if (nv != target) settling = true
            return nv
        }
        v.power = ease(v.power, if (v.powered) 1f else 0f, 0.035f)
        val b = v.body
        // The lamps from the body computer when it answers (taught 4 Dec: side lights, low and high beam,
        // fogs); otherwise lit while the car is powered.
        val known = b?.sideLights != null
        val lit = b != null && (b.sideLights == true || b.dipped || b.highBeam == true || b.frontFog == true || b.rearFog == true)
        v.lights = ease(v.lights, if (known) (if (lit) 1f else 0f) else v.power, 0.06f)
        val beamTarget = when {
            !known -> ((v.lights - 0.35f) / 0.65f).coerceIn(0f, 1f)
            b?.highBeam == true || b?.dipped == true -> 1f
            b?.sideLights == true || b?.frontFog == true -> 0.3f   // the small parking lamps in the headlight units
            else -> 0f
        }
        v.beam = ease(v.beam, beamTarget, 0.06f)
        v.high = ease(v.high, if (b?.highBeam == true) 1f else 0f, 0.08f)
        v.wet = ease(v.wet, if (b?.wipers == true) 1f else 0f, 0.03f)
        v.rev = ease(v.rev, if (b?.reverse == true) 1f else 0f, 0.1f)
        v.lowGround = ease(v.lowGround, if (b?.dipped == true || b?.highBeam == true) 1f else 0f, 0.06f)
        v.fogGround = ease(v.fogGround, if (b?.frontFog == true) 1f else 0f, 0.08f)
        val hintOn = v.blinkers.left != v.blinkers.right
        if (hintOn) {
            v.hintSide = if (v.blinkers.left) 1 else -1
            val sideRoad = v.roadNow?.sideRoadThatWay(v.blinkers.left, DriveCar.TURN_MAP_AHEAD_M)
            v.hintTurn = DriveCar.indicatorHint(v.blinkers.left, v.blinkers.right, v.speedKmh, sideRoad) == DriveCar.IndicatorHint.TURN
        }
        v.hintShown = ease(v.hintShown, if (hintOn) 1f else 0f, 0.12f)
        if (moving() && v.hintShown > 0f) settling = true   // the chevrons run ahead
        val braking = b?.brake ?: (now < v.brakeUntil)
        v.brake = ease(v.brake, if (braking) 1f else 0f, 0.15f)
        if (b?.brake == null && now < v.brakeUntil) settling = true
        return settling
    }

    /** What the car does, for Rust to draw, in the order it reads them (rust/render/src/lamps.rs, Car::read). */
    fun numbers(map: Boolean): FloatArray {
        val b = v.body
        val lit = (System.currentTimeMillis() / 350) % 2 == 0L
        // Lamplight adds to what light there is: all of it in the dark, little at dusk, none by day.
        fun bright(l: com.daand.drivemusic.drive.Daylight) = l[Tint.GROUND].let { (it shr 16 and 255) + (it shr 8 and 255) + (it and 255) }.toFloat()
        val night = ((bright(com.daand.drivemusic.drive.Daylight.NIGHT) / bright(v.light) - 0.13f) / 0.87f).coerceIn(0f, 1f)
        val glow = glowNow()
        fun on(yes: Boolean) = if (yes) 1f else 0f
        return floatArrayOf((v.lights / 0.6f).coerceAtMost(1f), v.beam, v.high, v.brake, on(b?.reverse == true),
            on(lit && v.blinkers.left), on(lit && v.blinkers.right),
            v.lowGround * (1f - 0.5f * v.high) * night, v.high * night, v.fogGround * night, v.rev * night,
            if (moving() && v.powered) DriveCar.trembles(v.rpm, d) else 0f, on(map),
            (glow shr 16 and 255) / 255f, (glow shr 8 and 255) / 255f, (glow and 255) / 255f, on(glow != 0), v.wet)
    }

    companion object { /** Where in [numbers] the engine's trembling is. */ const val TREMBLES = 11 }

    /** Draws them on the car's picture; true while something is still easing. */
    fun draw(canvas: Canvas, dst: RectF, pos: Float): Boolean {
        var settling = ease()
        val now = System.currentTimeMillis()
        val b = v.body
        val red = 0xFFFF8070.toInt(); val deepRed = 0xFFFF2A1A.toInt()
        if (v.lights > 0f || v.brake > 0f || b?.reverse == true) {
            val tail = (v.lights / 0.6f).coerceAtMost(1f)
            // High beam: a wider, whiter glow than low beam.
            for (k in DriveCar.HEADLIGHTS) v.anchors[k]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                lamp(canvas, dst, sp, DriveCar.lampLevel(sp, v.beam), 0.09f * (1 + 0.4f * v.high),
                    if (v.high > 0.5f) 0xFFFFFFFF.toInt() else 0xFFFFF6E8.toInt(), if (v.high > 0.5f) 0xFFE8F0FF.toInt() else 0xFFFFD9A0.toInt())
            }
            for (k in DriveCar.TAILLIGHTS) v.anchors[k]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f) * maxOf(tail * 0.55f, v.brake), 0.05f * (1 + 0.45f * v.brake), red, deepRed)
                if (b?.reverse == true) lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f) * 0.8f, 0.035f, 0xFFFFFFFF.toInt(), 0xFFE8F0FF.toInt())
            }
            if (v.brake > 0f) v.anchors[DriveCar.HIGH_BRAKE]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f) * v.brake, 0.04f, red, deepRed)
            }
        }
        // Indicators: amber, blinking at the car's own pace (about 85 a minute), front and back of that side.
        if (v.blinkers.left || v.blinkers.right) {
            val lit = (now / 350) % 2 == 0L
            if (lit) for ((side, on) in listOf(DriveCar.LEFT_LAMPS to v.blinkers.left, DriveCar.RIGHT_LAMPS to v.blinkers.right)) if (on)
                for (k in side) v.anchors[k]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                    lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f), 0.055f, 0xFFFFE0A0.toInt(), DriveCar.AMBER)
                }
            // Not every frame: a redraw at the next on/off switch is enough (and lets the screen settle in between).
            postInvalidateDelayed(350 - now % 350)
        }
        // The road moving, the engine trembling, the road fading in or out: draw again next frame.
        if (moving() && v.powered && v.rpm != null) settling = true
        if (flowing() && ((v.roadShown > 0f && v.speedKmh > 0) || (v.roadShown > 0f && v.roadShown < 1f) ||
                (v.parkShown > 0f && v.parkShown < 1f) || (v.speedKmh > 0 && v.bayOffset in 0f..DriveCar.BAY_FADE - 0.001f))) settling = true
        return settling
    }

    private var glowShaderColor = 0
    /** Lamp gradients drawn once on a unit circle per colour pair and brightness step, then scaled into place. */
    private val lampShaders = HashMap<Triple<Int, Int, Int>, Shader>()
    /** The colour under the car, or 0. On the road only what needs a look: a green sheen on grass by day said nothing. */
    private fun glowNow(): Int {
        val c = v.eggs.rainbowNow() ?: v.glowColor
        return if (v.showRoad && c == v.glowColor && c != CarDash.HOT && c != DriveCar.AMBER) 0 else c
    }
    fun drawGlow(canvas: Canvas, dst: RectF) {
        val glowColor = glowNow()
        if (glowColor == 0) return
        // Under the wheels (the frames keep a margin of shadow below the car), not cut off by the view's edge.
        val cx = dst.centerX(); val cy = dst.bottom - dst.height() * 0.2f
        val rx = dst.width() * 0.42f; val ry = dst.height() * 0.12f
        // The same colour as last time: keep its gradient (a new one every frame while driving is wasted work).
        if (glowShaderColor != glowColor || glowPaint.shader == null) {
            glowPaint.shader = RadialGradient(0f, 0f, 1f, intArrayOf((glowColor and 0xFFFFFF) or (0x88 shl 24), (glowColor and 0xFFFFFF) or (0x33 shl 24), 0),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            glowShaderColor = glowColor
        }
        canvas.save()
        canvas.translate(cx, cy); canvas.scale(rx, ry)
        canvas.drawCircle(0f, 0f, 1f, glowPaint)
        canvas.restore()
    }
    /** One lamp's glow, added onto the car: a bright core in [core], a halo in [halo], [size] of the car's width. */
    fun lamp(canvas: Canvas, dst: RectF, sp: DriveCar.Spot, level: Float, size: Float, core: Int, halo: Int) {
        if (level < 0.02f) return
        val x = dst.left + sp.x * dst.width(); val y = dst.top + sp.y * dst.height()
        val r = dst.width() * size * (0.55f + 0.45f * sp.facing)
        fun a(c: Int, f: Float) = (c and 0xFFFFFF) or ((f * 255).toInt().coerceIn(0, 255) shl 24)
        val step = (level.coerceIn(0f, 1f) * 32).toInt()
        val lv = step / 32f
        val key = Triple(core, halo, step)
        lampPaint.shader = lampShaders.getOrPut(key) {
            RadialGradient(0f, 0f, 1f, intArrayOf(a(core, lv), a(halo, 0.55f * lv), a(halo, 0.18f * lv), 0),
                floatArrayOf(0f, 0.18f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.save()
        canvas.translate(x, y); canvas.scale(r, r)
        canvas.drawCircle(0f, 0f, 1f, lampPaint)
        canvas.restore()
    }
}
