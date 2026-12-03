package com.daand.drivemusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.daand.drivemusic.obd.CarSnapshot

/**
 * The 3D car for Drive Mode's Car tab (see [DriveCar]): live values pinned to the bonnet, roof and tailgate
 * that follow the car as it turns (and fade when the car hides that spot), a glow under the car in the colour
 * of how it is, and the front three-quarter pose held still while you drive.
 */
class DriveCar3DView(context: Context) : Car3DView(context) {
    private val anchors: Map<String, List<DriveCar.Spot>> =
        runCatching { context.assets.open("car3d/anchors.json").use { DriveCar.parseAnchors(it.reader().readText()) } }.getOrDefault(emptyMap())
    private var labels: Map<String, DriveCar.Label> = emptyMap()
    private var glowColor = 0
    /** Shown opacity per spot (0..1), eased towards seen / hidden. */
    private val shown = HashMap<String, Float>()
    private var stillSince = 0L
    /** Live values pinned to the car (Drive Mode); the home screen shows the car clean (only what's open). */
    var showLabels = true
    /** Lamps: powered (target) and the shown level easing towards it; braking until [brakeUntil]. */
    private var powered = false
    private var power = 0f
    private var brakeUntil = 0L
    private var brake = 0f
    private var lastKmh: Int? = null
    /** Doors and lamps from the body computer (null = not known: lamps follow [powered] instead). */
    private var body: com.daand.drivemusic.obd.Body? = null
    private val blinkers = com.daand.drivemusic.obd.Body.Blinkers()
    /** Lamps shown (0..1), easing towards on / off. */
    private var lights = 0f
    private var lastKmhAt = 0L
    private val lampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
    }
    private val d = resources.displayMetrics.density

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f * d; style = Paint.Style.STROKE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 15 * resources.displayMetrics.scaledDensity; typeface = Typeface.DEFAULT_BOLD
        fontFeatureSettings = Style.TABULAR
    }

    init {
        contentDescription = "Your car in 3D with live values. Drag sideways to turn it."
        // Room above the roof for its label.
        topInset = (30 * d).toInt()
    }

    /** New reading (every second on the Car tab). */
    fun update(s: CarSnapshot?, rangeKm: Int?, resting: Boolean, dutch: Boolean) {
        val now = System.currentTimeMillis()
        val moving = (s?.speedKmh ?: 0) >= DriveCar.MOVING_KMH
        if (moving || stillSince == 0L) stillSince = now
        val hold = DriveCar.holdStill(s?.speedKmh, now - stillSince)
        autoSpin = !hold
        if (hold) glideTo(Car3D.START_FRAME)
        // Lamps: on while the car answers (ignition on); brake lights when slowing down hard.
        val nowPowered = s != null && com.daand.drivemusic.obd.LastReading.worthKeeping(s)
        // While the car answers and this car is on screen, ask for the doors and lamps too.
        val obd = com.daand.drivemusic.obd.ObdManager
        if (nowPowered && isShown) obd.wantBody()
        val b = if (nowPowered) obd.body() else null
        if (b != body) { body = b; invalidate() }
        blinkers.update(b, now)
        if (blinkers.left || blinkers.right) invalidate()
        if (s != null && DriveCar.braking(lastKmh, s.speedKmh, s.at - lastKmhAt)) brakeUntil = now + DriveCar.BRAKE_HOLD_MS
        if (s?.speedKmh != null && s.at != lastKmhAt) { lastKmh = s.speedKmh; lastKmhAt = s.at }
        if (nowPowered != powered) { powered = nowPowered; invalidate() }
        if (now < brakeUntil || brake > 0f) invalidate()
        val l = if (showLabels) DriveCar.labels(s, rangeKm, resting, dutch, b) else DriveCar.openLabels(b, dutch)
        val g = DriveCar.glow(s, b)
        if (l != labels || g != glowColor) { labels = l; glowColor = g; invalidate() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Drive Mode gives it a share of the screen: take exactly that.
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY)
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawUnder(canvas: Canvas, dst: RectF) {
        if (glowColor == 0) return
        // Under the wheels (the frames keep a margin of shadow below the car), not cut off by the view's edge.
        val cx = dst.centerX(); val cy = dst.bottom - dst.height() * 0.2f
        val rx = dst.width() * 0.42f; val ry = dst.height() * 0.12f
        glowPaint.shader = RadialGradient(0f, 0f, 1f, intArrayOf((glowColor and 0xFFFFFF) or (0x88 shl 24), (glowColor and 0xFFFFFF) or (0x33 shl 24), 0),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        canvas.save()
        canvas.translate(cx, cy); canvas.scale(rx, ry)
        canvas.drawCircle(0f, 0f, 1f, glowPaint)
        canvas.restore()
    }

    override fun drawOver(canvas: Canvas, dst: RectF, pos: Float) {
        if (anchors.isEmpty()) return
        var settling = false
        // Lamps first (under the labels). Power on: taillights, then the headlights sweep up after them.
        val now = System.currentTimeMillis()
        fun ease(cur: Float, target: Float, step: Float): Float {
            if (!Motion.enabled) return target
            val v = if (cur < target) minOf(target, cur + step) else maxOf(target, cur - step)
            if (v != target) settling = true
            return v
        }
        power = ease(power, if (powered) 1f else 0f, 0.035f)
        val b = body
        // Side lights from the body computer when it answers; otherwise lit while the car is powered.
        lights = ease(lights, if (b?.sideLights != null) (if (b.sideLights == true || b.frontFog == true) 1f else 0f) else power, 0.06f)
        val braking = b?.brake ?: (now < brakeUntil)
        brake = ease(brake, if (braking) 1f else 0f, 0.15f)
        if (b?.brake == null && now < brakeUntil) settling = true
        val red = 0xFFFF8070.toInt(); val deepRed = 0xFFFF2A1A.toInt()
        if (lights > 0f || brake > 0f || b?.reverse == true) {
            val tail = (lights / 0.6f).coerceAtMost(1f)
            val head = ((lights - 0.35f) / 0.65f).coerceIn(0f, 1f)
            for (k in DriveCar.HEADLIGHTS) anchors[k]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                lamp(canvas, dst, sp, DriveCar.lampLevel(sp, head), 0.09f, 0xFFFFF6E8.toInt(), 0xFFFFD9A0.toInt())
            }
            for (k in DriveCar.TAILLIGHTS) anchors[k]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f) * maxOf(tail * 0.55f, brake), 0.05f * (1 + 0.45f * brake), red, deepRed)
                if (b?.reverse == true) lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f) * 0.8f, 0.035f, 0xFFFFFFFF.toInt(), 0xFFE8F0FF.toInt())
            }
            if (brake > 0f) anchors[DriveCar.HIGH_BRAKE]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f) * brake, 0.04f, red, deepRed)
            }
        }
        // Indicators: amber, blinking at the car's own pace (about 85 a minute), front and back of that side.
        if (blinkers.left || blinkers.right) {
            val lit = (now / 350) % 2 == 0L
            if (lit) for ((side, on) in listOf(DriveCar.LEFT_LAMPS to blinkers.left, DriveCar.RIGHT_LAMPS to blinkers.right)) if (on)
                for (k in side) anchors[k]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                    lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f), 0.055f, 0xFFFFE0A0.toInt(), DriveCar.AMBER)
                }
            // Not every frame: a redraw at the next on/off switch is enough (and lets the screen settle in between).
            postInvalidateDelayed(350 - now % 350)
        }
        if (labels.isEmpty()) { if (settling) postInvalidateOnAnimation(); return }
        val placed = ArrayList<RectF>()
        // Roof first (top middle), then the sides: later labels move down out of the way of earlier ones.
        for (key in listOf(DriveCar.ROOF, DriveCar.BONNET, DriveCar.REAR)) {
            val label = labels[key] ?: continue
            val spot = anchors[key]?.let { DriveCar.spotAt(it, pos) } ?: continue
            val target = if (spot.seen) 1f else 0f
            val a0 = shown[key] ?: target
            val a = if (Motion.enabled) a0 + (target - a0) * 0.35f else target
            shown[key] = if (Math.abs(a - target) < 0.02f) target else a.also { settling = true }
            if (a < 0.02f) continue
            val px = dst.left + spot.x * dst.width(); val py = dst.top + spot.y * dst.height()
            val tw = text.measureText(label.text)
            val padH = 10 * d; val h = 30 * d
            val w = tw + 2 * padH
            val r = when (key) {
                DriveCar.ROOF -> RectF(px - w / 2, py - h - 18 * d, px + w / 2, py - 18 * d)
                else -> if (spot.x < 0.5f) RectF(px - 28 * d - w, py - h - 14 * d, px - 28 * d, py - 14 * d)
                        else RectF(px + 28 * d, py - h - 14 * d, px + 28 * d + w, py - 14 * d)
            }
            // Keep it on screen and clear of the labels already drawn.
            r.offset(maxOf(0f, 4 * d - r.left) - maxOf(0f, r.right - (width - 4 * d)), maxOf(0f, 2 * d - r.top))
            for (o in placed) if (RectF.intersects(o, r)) r.offset(0f, o.bottom - r.top + 4 * d)
            placed += r
            val alpha = (a * 255).toInt()
            val accent = label.color ?: Style.PRIMARY
            line.color = accent; line.alpha = (alpha * 0.8f).toInt()
            canvas.drawLine(px, py, px.coerceIn(r.left, r.right), py.coerceIn(r.top, r.bottom), line)
            dot.color = accent; dot.alpha = alpha; canvas.drawCircle(px, py, 4 * d, dot)
            dot.color = Style.BG; dot.alpha = alpha; canvas.drawCircle(px, py, 1.8f * d, dot)
            pill.color = Style.SURFACE; pill.alpha = (alpha * 0.92f).toInt()
            canvas.drawRoundRect(r, h / 2, h / 2, pill)
            line.alpha = alpha; canvas.drawRoundRect(r, h / 2, h / 2, line)
            text.color = label.color ?: Style.TEXT; text.alpha = alpha
            canvas.drawText(label.text, r.left + padH, r.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
        if (settling) postInvalidateOnAnimation()
    }

    /** One lamp's glow, added onto the car: a bright core in [core], a halo in [halo], [size] of the car's width. */
    private fun lamp(canvas: Canvas, dst: RectF, sp: DriveCar.Spot, level: Float, size: Float, core: Int, halo: Int) {
        if (level < 0.02f) return
        val x = dst.left + sp.x * dst.width(); val y = dst.top + sp.y * dst.height()
        val r = dst.width() * size * (0.55f + 0.45f * sp.facing)
        fun a(c: Int, f: Float) = (c and 0xFFFFFF) or ((f * 255).toInt().coerceIn(0, 255) shl 24)
        lampPaint.shader = RadialGradient(x, y, r, intArrayOf(a(core, level), a(halo, 0.55f * level), a(halo, 0.18f * level), 0),
            floatArrayOf(0f, 0.18f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(x, y, r, lampPaint)
    }
}
