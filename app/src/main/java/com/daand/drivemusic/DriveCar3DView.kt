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
    private val anchorsJson = runCatching { context.assets.open("car3d/anchors.json").use { it.reader().readText() } }.getOrDefault("")
    private val anchors: Map<String, List<DriveCar.Spot>> = DriveCar.parseAnchors(anchorsJson)
    private val road: DriveCar.Road? = DriveCar.Road.parse(anchorsJson)
    /** Drive Mode: the car stands on a road that moves with your speed while you drive (room kept below it). */
    var showRoad = false
        set(v) { field = v; bottomRoom = if (v && road != null) 0.16f else 0f }
    private var roadShown = 0f
    /** How far the road has moved under the car (model units), and when the last frame was drawn. */
    private var travelled = 0f
    private var lastDrawAt = 0L
    private var speedKmh = 0
    private var rpm: Int? = null
    /** Labels shown (0..1): Drive Mode lets them fade in once the car has arrived from the home screen. */
    var labelAlpha = 1f
        set(v) { field = v; invalidate() }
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
    /** How bright the headlights are (side lights only: a dim parking glow) and how far towards high beam. */
    private var beam = 0f
    private var high = 0f
    private var lastKmhAt = 0L
    private val lampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
    }
    private val d = resources.displayMetrics.density

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f * d; style = Paint.Style.STROKE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14 * resources.displayMetrics.scaledDensity; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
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
        speedKmh = s?.speedKmh ?: 0
        val newRpm = s?.rpm?.takeIf { s.engineRunning }
        if ((newRpm == null) != (rpm == null)) invalidate()
        rpm = newRpm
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

    /** Continuous motion is allowed: the app's own setting and the phone's "remove animations". */
    private fun moving() = Motion.enabled && android.animation.ValueAnimator.areAnimatorsEnabled()

    override fun carShake(): Float =
        if (moving() && powered) DriveCar.shake(rpm, android.os.SystemClock.uptimeMillis(), d) else 0f

    override fun drawUnder(canvas: Canvas, dst: RectF) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (lastDrawAt == 0L) 0L else minOf(now - lastDrawAt, 100L)
        lastDrawAt = now
        val rd = road
        if (rd != null && showRoad) {
            // On the road while the engine runs or the car moves, and the car faces the way it was drawn for.
            val n = frameCount
            val facing = n > 0 && Math.abs(Car3D.shortestTurn(pos, Car3D.START_FRAME, n)) < 0.6f
            val want = if (powered && (rpm != null || speedKmh > 0) && facing) 1f else 0f
            roadShown = if (moving()) (roadShown + (want - roadShown) * 0.08f).let { if (Math.abs(it - want) < 0.01f) want else it } else want
            if (roadShown > 0f) {
                if (moving()) travelled += DriveCar.roadMove(speedKmh, dt)
                drawRoad(canvas, dst, rd, Car3D.frameAt(pos, n))
            }
        }
        drawGlow(canvas, dst)
    }

    private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF24282E.toInt() }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0xFF7A808A.toInt() }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT; color = 0xFFE6E6E6.toInt() }
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt(), 0), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
    }
    private val roadPath = android.graphics.Path()
    // Reused every frame by drawOver (no new collections while the car is animating).
    private val shownLabels = HashMap<String, DriveCar.Label>()
    private val hiddenDoors = ArrayList<String>()
    private val placed = ArrayList<RectF>()
    private val pinOrder: List<String> by lazy { listOf(DriveCar.ROOF, DriveCar.BONNET, DriveCar.REAR) + DriveCar.DOORS }

    /** The road in [frame]'s perspective: surface, edges and moving centre dashes, fading out away from the car. */
    private fun drawRoad(canvas: Canvas, dst: RectF, rd: DriveCar.Road, frame: Int) {
        fun x(p: android.graphics.PointF) = dst.left + p.x * dst.width()
        fun y(p: android.graphics.PointF) = dst.top + p.y * dst.height()
        // Only the fade oval's box (the mask below clears everything outside it): far less to fill per frame.
        val ocx = dst.centerX(); val ocy = dst.bottom - dst.height() * 0.15f
        val orx = dst.width() * 0.62f; val ory = dst.height() * 0.75f
        val layer = canvas.saveLayerAlpha(maxOf(0f, ocx - orx), maxOf(0f, ocy - ory), minOf(width.toFloat(), ocx + orx),
            minOf(height.toFloat(), ocy + ory), (roadShown * 255).toInt())
        roadPath.reset()
        val right = rd.ys.toList().mapNotNull { rd.at(frame, DriveCar.Road.EDGE_RIGHT, it) }
        val left = rd.ys.toList().mapNotNull { rd.at(frame, DriveCar.Road.EDGE_LEFT, it) }
        if (right.size > 1 && left.size > 1) {
            right.forEachIndexed { i, p -> if (i == 0) roadPath.moveTo(x(p), y(p)) else roadPath.lineTo(x(p), y(p)) }
            left.asReversed().forEach { p -> roadPath.lineTo(x(p), y(p)) }
            roadPath.close()
            canvas.drawPath(roadPath, roadPaint)
            edgePaint.strokeWidth = 2f * d
            for (line in listOf(right, left)) for (i in 1 until line.size) canvas.drawLine(x(line[i - 1]), y(line[i - 1]), x(line[i]), y(line[i]), edgePaint)
        }
        dashPaint.strokeWidth = 3f * d
        for ((a, b) in DriveCar.dashes(travelled, rd.ys.first(), rd.ys.last())) {
            var prev: android.graphics.PointF? = null
            for (k in 0..4) {
                val p = rd.at(frame, DriveCar.Road.CENTRE, a + (b - a) * k / 4f)
                if (p != null && prev != null) canvas.drawLine(x(prev), y(prev), x(p), y(p), dashPaint)
                prev = p
            }
        }
        // Fade out towards the view's edges: an oval around where the car stands.
        canvas.save()
        canvas.translate(ocx, ocy)
        canvas.scale(orx, ory)
        canvas.drawRect(-20f, -20f, 20f, 20f, maskPaint)
        canvas.restore()
        canvas.restoreToCount(layer)
    }

    private var glowShaderColor = 0
    /** Lamp gradients drawn once on a unit circle per colour pair and brightness step, then scaled into place. */
    private val lampShaders = HashMap<Triple<Int, Int, Int>, Shader>()

    private fun drawGlow(canvas: Canvas, dst: RectF) {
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
        // The lamps from the body computer when it answers (taught 4 Dec: side lights, low and high beam,
        // fogs); otherwise lit while the car is powered.
        val known = b?.sideLights != null
        val lit = b != null && (b.sideLights == true || b.lowBeam == true || b.highBeam == true || b.frontFog == true || b.rearFog == true)
        lights = ease(lights, if (known) (if (lit) 1f else 0f) else power, 0.06f)
        val beamTarget = when {
            !known -> ((lights - 0.35f) / 0.65f).coerceIn(0f, 1f)
            b?.highBeam == true || b?.lowBeam == true -> 1f
            b?.sideLights == true || b?.frontFog == true -> 0.3f   // the small parking lamps in the headlight units
            else -> 0f
        }
        beam = ease(beam, beamTarget, 0.06f)
        high = ease(high, if (b?.highBeam == true) 1f else 0f, 0.08f)
        val braking = b?.brake ?: (now < brakeUntil)
        brake = ease(brake, if (braking) 1f else 0f, 0.15f)
        if (b?.brake == null && now < brakeUntil) settling = true
        val red = 0xFFFF8070.toInt(); val deepRed = 0xFFFF2A1A.toInt()
        if (lights > 0f || brake > 0f || b?.reverse == true) {
            val tail = (lights / 0.6f).coerceAtMost(1f)
            // High beam: a wider, whiter glow than low beam.
            for (k in DriveCar.HEADLIGHTS) anchors[k]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                lamp(canvas, dst, sp, DriveCar.lampLevel(sp, beam), 0.09f * (1 + 0.4f * high),
                    if (high > 0.5f) 0xFFFFFFFF.toInt() else 0xFFFFF6E8.toInt(), if (high > 0.5f) 0xFFE8F0FF.toInt() else 0xFFFFD9A0.toInt())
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
        // The road moving, the engine trembling, the road fading in or out: draw again next frame.
        if (moving() && ((roadShown > 0f && speedKmh > 0) || (powered && rpm != null) || (roadShown > 0f && roadShown < 1f))) settling = true
        // Open doors: an amber glow on the door; a door out of sight (the other side) is named on the roof instead.
        shownLabels.clear(); shownLabels.putAll(labels); hiddenDoors.clear(); placed.clear()
        for (k in DriveCar.DOORS) {
            if (k !in labels) continue
            val sp = anchors[k]?.let { DriveCar.spotAt(it, pos) }
            if (sp == null || !sp.seen) { shownLabels.remove(k); hiddenDoors += labels.getValue(k).text; continue }
            lamp(canvas, dst, sp, 0.75f, 0.07f, 0xFFFFE0A0.toInt(), DriveCar.AMBER)
        }
        if (hiddenDoors.isNotEmpty()) shownLabels[DriveCar.ROOF] = DriveCar.Label(hiddenDoors.joinToString(" · "), DriveCar.AMBER)
        if (shownLabels.isEmpty() || labelAlpha <= 0f) { if (settling) postInvalidateOnAnimation(); return }
        // Roof first (top middle), then the sides: later labels move down out of the way of earlier ones.
        for (key in pinOrder) {
            val label = shownLabels[key] ?: continue
            val spot = anchors[key]?.let { DriveCar.spotAt(it, pos) } ?: continue
            val target = if (spot.seen) 1f else 0f
            val a0 = shown[key] ?: target
            val a = if (Motion.enabled) a0 + (target - a0) * 0.35f else target
            shown[key] = if (Math.abs(a - target) < 0.02f) target else a.also { settling = true }
            if (a < 0.02f) continue
            val px = dst.left + spot.x * dst.width(); val py = dst.top + spot.y * dst.height()
            val tw = text.measureText(label.text)
            val padH = 11 * d; val h = 28 * d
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
            val alpha = (a * labelAlpha * 255).toInt()
            // Like Tesla's callouts: just the words and a hairline down to the spot - no bubble. A soft shadow
            // keeps the words readable where they cross the car or the road.
            line.color = Style.TEXT2; line.alpha = (alpha * 0.6f).toInt()
            canvas.drawLine(px, py, px.coerceIn(r.left + padH, r.right - padH), r.bottom - 4 * d, line)
            dot.color = label.color ?: Style.TEXT; dot.alpha = alpha; canvas.drawCircle(px, py, 2.4f * d, dot)
            text.setShadowLayer(6 * d, 0f, 0f, Style.BG)
            text.color = label.color ?: Style.TEXT; text.alpha = alpha
            canvas.drawText(label.text, r.left + padH, r.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
        if (settling) postInvalidateOnAnimation()
    }

    /** What the car looks like now, to carry on exactly so on the next screen (see [Handoff]). */
    fun handoffState(rect: RectF?) = Handoff(rect, pos, power, lights, roadShown, travelled, System.currentTimeMillis())

    /** Carry on from [h]: turned the same way, lamps as lit as they were. */
    fun takeOver(h: Handoff) {
        position = h.pos; power = h.power; lights = h.lights; roadShown = h.road; travelled = h.travelled
        invalidate()
    }

    /**
     * The car between the home screen and Drive Mode: where its picture was on the screen and how it looked.
     * Same process, so a plain object; only used within [Handoff.FRESH_MS] of being made.
     */
    data class Handoff(val rect: RectF?, val pos: Float, val power: Float, val lights: Float, val road: Float,
                       val travelled: Float, val at: Long) {
        fun fresh(now: Long = System.currentTimeMillis()) = now - at < FRESH_MS
        companion object { const val FRESH_MS = 3_000L }
    }

    companion object {
        /** Home -> Drive Mode (set by the home screen just before it opens Drive Mode). */
        @Volatile var toDriveMode: Handoff? = null
        /** Drive Mode -> home (set by Drive Mode as it flies the car back). */
        @Volatile var toHome: Handoff? = null
    }

    /** One lamp's glow, added onto the car: a bright core in [core], a halo in [halo], [size] of the car's width. */
    private fun lamp(canvas: Canvas, dst: RectF, sp: DriveCar.Spot, level: Float, size: Float, core: Int, halo: Int) {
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
