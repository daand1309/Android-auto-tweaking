package com.daand.drivemusic

import com.daand.drivemusic.obd.CarSnapshot
import org.json.JSONObject
import java.util.Locale

/**
 * The 3D car on Drive Mode's Car tab ([DriveCar3DView]): live values pinned to the car, a glow under it
 * that says how the car is, and a pose that keeps still while driving. Pure, unit tested.
 */
object DriveCar {
    /** The spots rendered into assets/car3d/anchors.json (tools/car3d/anchors.py). */
    const val BONNET = "bonnet"; const val ROOF = "roof"; const val REAR = "rear"
    val SPOTS = listOf(BONNET, ROOF, REAR)
    /** The lamps, lit while the car is powered (the adapter connected and the car answering). */
    val HEADLIGHTS = listOf("head_l", "head_r")
    val TAILLIGHTS = listOf("tail_l", "tail_r")
    const val HIGH_BRAKE = "brake_high"
    /** All of them, in the order Rust knows them by (rust/render/src/lamps.rs). */
    val LAMPS = HEADLIGHTS + TAILLIGHTS + HIGH_BRAKE
    /**
     * The lamps on each side of the car, for the indicators. The model's front faces -y with z up, so the car's
     * own left is +x: the spots named "_r" in anchors.py (named by the picture's side, seen from the front).
     */
    val LEFT_LAMPS = listOf("head_r", "tail_r")
    val RIGHT_LAMPS = listOf("head_l", "tail_l")
    /** The doors' spots (on the body side at handle height), left-hand drive: front left is the driver's. */
    const val DOOR_DRIVER = "door_fl"; const val DOOR_PASSENGER = "door_fr"
    const val DOOR_REAR_LEFT = "door_rl"; const val DOOR_REAR_RIGHT = "door_rr"
    val DOORS = listOf(DOOR_DRIVER, DOOR_PASSENGER, DOOR_REAR_LEFT, DOOR_REAR_RIGHT)

    /**
     * The road under the car, per frame (tools/car3d/anchors.py): for each line (right edge, centre, far edge)
     * a point per [ys] (along the car, ahead = negative, in model units), as 0..1 of the frame; null where it
     * would be behind the camera.
     */
    class Road(val ys: FloatArray, val frames: List<List<List<android.graphics.PointF?>>>) {
        /** Where [y] along the car falls on [line] in [frame]: between the two samples around it, or null. */
        fun at(frame: Int, line: Int, y: Float): android.graphics.PointF? {
            val pts = frames.getOrNull(frame)?.getOrNull(line) ?: return null
            if (y < ys.first() || y > ys.last()) return null
            val step = ys[1] - ys[0]
            val i = ((y - ys[0]) / step).toInt().coerceIn(0, ys.size - 2)
            val a = pts[i] ?: return null; val b = pts[i + 1] ?: return null
            val f = (y - ys[i]) / step
            return android.graphics.PointF(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)
        }
        companion object {
            const val EDGE_RIGHT = 0; const val CENTRE = 1; const val EDGE_LEFT = 2
            fun parse(json: String): Road? = runCatching {
                val r = JSONObject(json).getJSONObject("road")
                val ys = r.getJSONArray("y").let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
                val fr = r.getJSONArray("frames")
                Road(ys, (0 until fr.length()).map { f -> fr.getJSONArray(f).let { lines -> (0 until lines.length()).map { l ->
                    lines.getJSONArray(l).let { pts -> (0 until pts.length()).map { i ->
                        if (pts.isNull(i)) null else pts.getJSONArray(i).let { p -> android.graphics.PointF(p.getDouble(0).toFloat(), p.getDouble(1).toFloat()) }
                    } }
                } } })
            }.getOrNull()
        }
    }

    /**
     * The whole camera of each turntable frame (tools/car3d/camera.py): a 3x4 projection, [u, v, w] =
     * P [x, y, z, 1] in model units (z up), seen at (u / w, v / w) as 0..1 of the frame; agrees with [Ground]
     * at z = 0. For things with height round the car (the buildings).
     */
    class Camera(private val p: List<FloatArray>) {
        val frames get() = p.size
        fun of(frame: Int): FloatArray? = p.getOrNull(frame)

        companion object {
            fun parse(json: String): Camera? = runCatching {
                val c = JSONObject(json).getJSONArray("camera")
                Camera((0 until c.length()).map { f -> c.getJSONArray(f).let { a -> FloatArray(12) { a.getDouble(it).toFloat() } } })
                    .takeIf { it.frames > 0 }
            }.getOrNull()
        }
    }

    /**
     * The ground under the car in each frame's perspective (tools/car3d/ground.py): a 3x3 mapping per frame,
     * [u, v, w] = H [x, y, 1] for a ground point (model units, ahead = -y, the car's left = +x), seen at
     * (u / w, v / w) as 0..1 of the frame. w is 1 under the car and falls towards the camera: at or below
     * [MIN_W] the point is (nearly) behind it, so shapes are cut there first ([clip]).
     */
    class Ground(private val h: List<FloatArray>) {
        val frames get() = h.size
        /**
         * Every ground point is seen [shiftY] model units further back (+y) than given: the road drawn since it was
         * last worked out (30 times a second) moves on with the car every frame instead of in 30 Hz steps.
         */
        var shiftY = 0f
        fun w(frame: Int, x: Float, y: Float): Float = h.getOrNull(frame)?.let { it[6] * x + it[7] * (y + shiftY) + it[8] } ?: 0f

        /** Where ground point ([x], [y]) is in [frame] (0..1 of the frame) into [out]; false = behind the camera. */
        fun project(frame: Int, x: Float, y: Float, out: android.graphics.PointF): Boolean {
            val m = h.getOrNull(frame) ?: return false
            val yy = y + shiftY
            val w = m[6] * x + m[7] * yy + m[8]
            if (w < MIN_W) return false
            out.set((m[0] * x + m[1] * yy + m[2]) / w, (m[3] * x + m[4] * yy + m[5]) / w)
            return true
        }

        /**
         * The part of polygon [pts] (x, y pairs) in front of the camera in [frame] (w >= [MIN_W]): one edge of
         * a Sutherland-Hodgman clip, since w is linear on the ground. Empty when nothing is left.
         */
        fun clip(frame: Int, pts: FloatArray): FloatArray {
            val buf = FloatArray(pts.size + pts.size / 2 + 4)
            val n = clipInto(frame, pts, buf)
            return if (n < 6) FloatArray(0) else buf.copyOf(n)
        }

        /**
         * [clip] into [out] (no allocation: drawn every frame for hundreds of road outlines). [out] needs room for
         * 1.5x [pts] + 4 floats (each edge adds at most one crossing). Returns the floats written; under 6 = nothing.
         */
        fun clipInto(frame: Int, pts: FloatArray, out: FloatArray): Int {
            var k = 0
            val n = pts.size / 2
            for (i in 0 until n) {
                val ax = pts[2 * i]; val ay = pts[2 * i + 1]
                val bx = pts[2 * ((i + 1) % n)]; val by = pts[2 * ((i + 1) % n) + 1]
                val wa = w(frame, ax, ay) - MIN_W; val wb = w(frame, bx, by) - MIN_W
                if (wa >= 0) { out[k++] = ax; out[k++] = ay }
                if ((wa >= 0) != (wb >= 0)) {
                    val t = wa / (wa - wb)
                    out[k++] = ax + (bx - ax) * t; out[k++] = ay + (by - ay) * t
                }
            }
            return k
        }

        companion object {
            const val MIN_W = 0.12f
            fun parse(json: String): Ground? = runCatching {
                val g = JSONObject(json).getJSONArray("ground")
                Ground((0 until g.length()).map { f -> g.getJSONArray(f).let { a -> FloatArray(9) { a.getDouble(it).toFloat() } } })
                    .takeIf { it.frames > 0 }
            }.getOrNull()
        }
    }

    /**
     * The parking bay the car stands in when parked: painted lines on the ground (x0, y0, x1, y1 in model
     * units), the car's bay and one either side, closed behind the car. [offset] moves it back (+y) as the car
     * drives out, so the bay slides away behind.
     */
    fun bayLines(offset: Float): List<FloatArray> {
        val front = BAY_FRONT + offset; val back = BAY_BACK + offset
        val sides = listOf(-BAY_W * 2.5f, -BAY_W * 1.5f, -BAY_W / 2, BAY_W / 2, BAY_W * 1.5f, BAY_W * 2.5f)
        return sides.map { x -> floatArrayOf(x, front, x, back) } + listOf(floatArrayOf(sides.first(), back, sides.last(), back))
    }

    /** The bay fades as it slides away: gone [BAY_FADE] units (about 10 m) after driving off. */
    fun bayAlpha(offset: Float): Float = (1f - offset / BAY_FADE).coerceIn(0f, 1f)

    /** One model unit in metres: the 4.30 m ASX is 1.09 units long in the model. */
    const val METRES_PER_UNIT = 4.30 / 1.09
    /** A Dutch parking bay: 2.5 m wide, 5 m long, round the 1.09-unit car (front at -0.545). */
    const val BAY_W = (2.5 / METRES_PER_UNIT).toFloat()
    const val BAY_FRONT = -0.62f
    const val BAY_BACK = BAY_FRONT + (5.0 / METRES_PER_UNIT).toFloat()
    const val BAY_FADE = 2.5f
    /** How far the far end of the bay's tarmac is faded once it slides, and in how many steps. */
    const val BAY_SOFT = 1.5f
    const val BAY_STEPS = 10
    /** The same for the painted lines along the bay (shorter than [BAY_SOFT]: they are only 5 m long). */
    const val BAY_LINE_SOFT = 1f

    /**
     * The far end of the bay's tarmac, [offset] driven out: sliding under the car it lies across the real road, and a
     * sharp end showed there as a line over the whole screen. [strip] gets each step (distance from the end, share of
     * the tarmac's strength); returns where the full tarmac begins. Parked: no steps, the edge of a real bay.
     */
    inline fun baySoftEnd(offset: Float, most: Float = BAY_SOFT, strip: (Float, Float, Float) -> Unit): Float {
        val soft = minOf(offset.coerceAtLeast(0f), most)
        if (soft > 0f) for (i in 0 until BAY_STEPS) strip(soft * i / BAY_STEPS, soft * (i + 1) / BAY_STEPS, (i + 1f) / (BAY_STEPS + 1))
        return soft
    }
    /** Painted line width on the ground (10 cm). */
    const val BAY_LINE = (0.10 / METRES_PER_UNIT).toFloat()

    /** Dutch road markings between lanes: 3 m of line, 9 m gap. */
    const val DASH_M = 3.0; const val GAP_M = 9.0

    /** How far the road moves under the car in [dtMs] at [kmh], in model units. */
    fun roadMove(kmh: Int, dtMs: Long): Float = roadMove(kmh.toFloat(), dtMs)
    fun roadMove(kmh: Float, dtMs: Long): Float = (kmh / 3.6 * dtMs / 1000.0 / METRES_PER_UNIT).toFloat()

    /**
     * The centre-line dashes between [from] and [to] (along the car, model units) when the road has moved
     * [travelled] units: (start, end) of each, cut to that stretch. The car drives towards -y, so they move to +y.
     */
    fun dashes(travelled: Float, from: Float, to: Float): List<Pair<Float, Float>> {
        val period = ((DASH_M + GAP_M) / METRES_PER_UNIT).toFloat(); val len = (DASH_M / METRES_PER_UNIT).toFloat()
        val shift = ((travelled % period) + period) % period
        val out = ArrayList<Pair<Float, Float>>()
        // Dashes start at shift + k * period: the last start at or before [from], then every period on.
        var y = from - (((from - shift) % period) + period) % period
        while (y < to) {
            val a = maxOf(y, from); val b = minOf(y + len, to)
            if (b > a) out += a to b
            y += period
        }
        return out
    }

    /** How far it trembles at most (px): 0 with the engine off. */
    fun trembles(rpm: Int?, density: Float): Float = if (rpm == null || rpm < 400) 0f else (0.35f + 0.9f * (rpm.coerceAtMost(6000) / 6000f)) * density

    /** The engine running: the body trembles a little, more as it revs (px offset for [tMs], [rpm], [density]). */
    fun shake(rpm: Int?, tMs: Long, density: Float): Float {
        val amp = trembles(rpm, density)
        // Two uneven waves, so it trembles rather than bobs.
        return amp * (0.6f * Math.sin(tMs / 1000.0 * 2 * Math.PI * 9.0).toFloat() + 0.4f * Math.sin(tMs / 1000.0 * 2 * Math.PI * 14.3).toFloat())
    }

    /**
     * Where a spot lands in one frame: 0..1 of the frame image's width/height, whether the car hides it, and
     * for a lamp how much it points at you (1 = straight at you).
     */
    data class Spot(val x: Float, val y: Float, val seen: Boolean, val facing: Float = 1f)

    /** A spot between two frames ([pos] in frames, fractional while turning): position and facing blended. */
    fun spotAt(spots: List<Spot>, pos: Float): Spot? {
        if (spots.isEmpty()) return null
        val n = spots.size
        val lo = Math.floor(pos.toDouble()).toInt(); val f = pos - lo
        val a = spots[Math.floorMod(lo, n)]; val b = spots[Math.floorMod(lo + 1, n)]
        // Across the back of the car (one side hidden) the blend would cross the body: take the nearer frame.
        if (a.seen != b.seen || Math.abs(a.x - b.x) > 0.25f) return if (f < 0.5f) a else b
        return Spot(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f, a.seen, a.facing + (b.facing - a.facing) * f)
    }

    /** How bright a lamp's glow is (0..1): hidden = 0, side-on dim, pointing at you full - times how powered. */
    fun lampLevel(spot: Spot, power: Float): Float =
        if (!spot.seen) 0f else (0.25f + 0.75f * spot.facing).coerceIn(0f, 1f) * power.coerceIn(0f, 1f)

    /** Slowing down at least this hard (km/h per second) lights the brake lights. */
    const val BRAKING_KMH_PER_S = 5.0
    /** And keeps them lit this long after the last hard slowing down (readings come once a second). */
    const val BRAKE_HOLD_MS = 1_500L

    /** Braking, from two speed readings [dtMs] apart. */
    fun braking(prevKmh: Int?, kmh: Int?, dtMs: Long): Boolean =
        prevKmh != null && kmh != null && dtMs in 200..3_000 && (prevKmh - kmh) * 1000.0 / dtMs >= BRAKING_KMH_PER_S

    /** spot name -> one [Spot] per frame. Empty when the file is missing or damaged (the car shows without labels). */
    fun parseAnchors(json: String): Map<String, List<Spot>> = runCatching {
        val spots = JSONObject(json).getJSONObject("spots")
        spots.keys().asSequence().associateWith { k ->
            val a = spots.getJSONArray(k)
            (0 until a.length()).map { i -> a.getJSONArray(i).let {
                Spot(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getInt(2) == 1, if (it.length() > 3) it.getDouble(3).toFloat() else 1f)
            } }
        }
    }.getOrDefault(emptyMap())

    /** A label: its text and colour (null = the normal text colour). */
    data class Label(val text: String, val color: Int?)

    /**
     * What each spot says. Bonnet: engine temperature and battery (or that Stop & Go has the engine resting);
     * roof: outside temperature; tailgate: fuel and range. A value the car doesn't share is left out.
     */
    fun labels(s: CarSnapshot?, rangeKm: Int?, resting: Boolean, dutch: Boolean, body: com.daand.drivemusic.obd.Body? = null): Map<String, Label> {
        if (s == null) return emptyMap()
        val out = HashMap<String, Label>()
        // Something open comes first, where it is.
        out.putAll(openLabels(body, dutch))
        val coolant = s.coolantC
        val volts = s.volts
        val coolantColor = coolant?.let { c -> when { c < 60 -> CarDash.COLD; c >= 105 -> CarDash.HOT; else -> CarDash.GOOD } }
        val batteryBad = volts != null && ((s.engineRunning && volts < 12.8) || (!s.engineRunning && volts < 12.0))
        if (BONNET in out) { /* the open bonnet says more than the values */ }
        else if (resting) out[BONNET] = Label(if (dutch) "Stop & Go: motor rust" else "Stop & Go: engine resting", CarDash.GOOD)
        else {
            val parts = listOfNotNull(coolant?.let { "$it °C" }, volts?.let { "%.1f V".format(Locale.ROOT, it) })
            if (parts.isNotEmpty()) out[BONNET] = Label(parts.joinToString(" · "), if (batteryBad) CarDash.HOT else coolantColor)
        }
        if (ROOF !in out) s.ambientC?.let { out[ROOF] = Label((if (dutch) "Buiten " else "Outside ") + "$it °C", if (it <= 3) CarDash.COLD else null) }
        val fuel = listOfNotNull(s.fuelPct?.let { "$it%" }, rangeKm?.let { "≈ $it km" })
        if (fuel.isNotEmpty() && REAR !in out) out[REAR] = Label(fuel.joinToString(" · "), if (rangeKm != null && rangeKm < 60) CarDash.HOT else null)
        return out
    }

    /**
     * What's open, pinned where it is: the bonnet on the bonnet, the tailgate on the tailgate, the doors on the
     * roof. The home screen's car shows only these (it shows no values).
     */
    fun openLabels(body: com.daand.drivemusic.obd.Body?, dutch: Boolean): Map<String, Label> {
        if (body == null) return emptyMap()
        val out = HashMap<String, Label>()
        if (body.bonnetOpen == true) out[BONNET] = Label(if (dutch) "Motorkap open" else "Bonnet open", AMBER)
        if (body.tailgateOpen == true) out[REAR] = Label(if (dutch) "Achterklep open" else "Tailgate open", AMBER)
        // Each door on the door itself (the view moves it to the roof when that side is out of sight).
        for ((key, open) in listOf(DOOR_DRIVER to body.driverOpen, DOOR_PASSENGER to body.passengerOpen,
                DOOR_REAR_LEFT to body.rearLeftOpen, DOOR_REAR_RIGHT to body.rearRightOpen))
            if (open == true) out[key] = Label(doorName(key, dutch) + (if (dutch) " open" else " open"), AMBER)
        return out
    }

    fun doorName(key: String, dutch: Boolean): String = when (key) {
        DOOR_DRIVER -> if (dutch) "Bestuurdersdeur" else "Driver's door"
        DOOR_PASSENGER -> if (dutch) "Passagiersdeur" else "Passenger door"
        DOOR_REAR_LEFT -> if (dutch) "Achterdeur links" else "Rear left door"
        else -> if (dutch) "Achterdeur rechts" else "Rear right door"
    }

    const val AMBER = 0xFFFFB020.toInt()

    /**
     * The glow under the car: red = stop / be careful, amber = get it checked, blue turning green while the
     * engine warms up (20 -> 60 degC), green = all fine. 0 = no glow (no reading).
     */
    fun glow(s: CarSnapshot?, body: com.daand.drivemusic.obd.Body? = null): Int {
        if (s == null) return 0
        if (CarDash.warningIsSevere(s)) return CarDash.HOT
        if (CarDash.warning(s, false) != null || body?.openDoors()?.isNotEmpty() == true) return AMBER
        val c = s.coolantC ?: return CarDash.GOOD
        return blend(CarDash.COLD, CarDash.GOOD, ((c - 20) / 40f).coerceIn(0f, 1f))
    }

    fun blend(a: Int, b: Int, f: Float): Int {
        fun ch(shift: Int) = (((a shr shift) and 0xFF) * (1 - f) + ((b shr shift) and 0xFF) * f).toInt().coerceIn(0, 255) shl shift
        return ch(24) or ch(16) or ch(8) or ch(0)
    }

    /** Spin by itself only once parked this long: a car turning at every red light would pull the eye. */
    const val SPIN_AFTER_STILL_MS = 30_000L
    const val MOVING_KMH = 5

    /**
     * Hold still at the front three-quarter view (true) or show off by turning (false). Moving, or not
     * long stopped: hold. No reading at all (adapter off, not connected): turn.
     */
    /**
     * Drive Mode's camera, like a Tesla: parked, the car from the front in its bay; driving, the view swings
     * round behind it and zooms out to follow it. Stays behind at red lights and in queues while the engine runs;
     * back to the front once the engine is off, the driver's door opens, or it has stood still [PARKED_AFTER_MS]. No reading: parked.
     * [chasing] is what it shows now.
     */
    fun chase(chasing: Boolean, speedKmh: Int?, engineRunning: Boolean, stillForMs: Long, driverDoorOpen: Boolean = false): Boolean = when {
        speedKmh == null -> false
        speedKmh >= MOVING_KMH -> true
        !engineRunning -> false
        // Standing still with the driver's door open: getting out, not waiting at a light.
        driverDoorOpen -> false
        else -> chasing && stillForMs < PARKED_AFTER_MS
    }
    /** Standing still this long with the engine running (a long red light, a queue, a level crossing still counts). */
    const val PARKED_AFTER_MS = 300_000L
    /** A speed or revs reading missing for this long means it's really gone (one gap is just a missed question). */
    const val READING_GONE_MS = 3_000L
    /** Parked: straight from the front. Driving: from behind (the turntable frames, 5 degrees apart). */
    const val PARKED_FRAME = 0
    const val CHASE_FRAME = 36
    /** The horizon in the car's pictures, however it is turned: this many times their height below their top (so, above it). */
    const val HORIZON = -0.551f
    /** How far below the horizon the ground is [m] metres ahead, against the picture's height (the pictures' own camera). */
    fun belowHorizon(m: Float) = 1.141f / (1f + 0.0814f * m)
    /** The car's size behind it while driving, against parked (more road and town round it). */
    const val CHASE_ZOOM = 0.92f
    /** On the home screen: three quarters from the front. */
    const val HOME_FRAME = 8
    /** The same with the phone on its side: small enough that the horizon stays in view. */
    const val WIDE_ZOOM = 0.54f
    /** How long the camera takes to swing round (ms). */
    const val SWING_MS = 1_800L

    fun holdStill(speedKmh: Int?, stillForMs: Long): Boolean =
        speedKmh != null && (speedKmh >= MOVING_KMH || stillForMs < SPIN_AFTER_STILL_MS)

    // ---- What the car is doing, on the ground round it (all in model units; ahead = -y, the car's left = +x) ----

    /** Metres to model units. */
    fun units(metres: Double): Float = (metres / METRES_PER_UNIT).toFloat()

    const val FRONT_Y = -0.545f; const val REAR_Y = 0.545f; const val HALF_W = 0.225f
    /** How far a headlight sits from the car's middle line. */
    const val HEADLIGHT_X = 0.16f
    /** Neighbouring lane centres: the car drives in the right lane (Dutch traffic), lanes about 3.6 m wide. */
    const val LANE_LEFT_X = 0.92f; const val LANE_RIGHT_X = -0.92f
    /** Indicator hints: a lane change above this speed, a junction turn below. */
    const val LANE_HINT_KMH = 30
    const val BLINK_MS = 350L

    /**
     * One headlight's beam on the ground as a trapezoid (x, y pairs, near edge first): from the bumper out to
     * [lengthM], [startHalfM] wide at the lamp and [endHalfM] at the far end (half widths), the far end bent
     * [endShiftM] towards the car's left (+) or right (-) of the lamp's own line. [lamp] = +1 for the car's left lamp.
     */
    fun beamQuad(lamp: Int, lengthM: Double, startHalfM: Double, endHalfM: Double, endShiftM: Double): FloatArray {
        val x0 = lamp * HEADLIGHT_X; val x1 = x0 + units(endShiftM)
        val y0 = FRONT_Y - 0.01f; val y1 = y0 - units(lengthM)
        val s0 = units(startHalfM); val s1 = units(endHalfM)
        return floatArrayOf(x0 + s0, y0, x0 - s0, y0, x1 - s1, y1, x1 + s1, y1)
    }

    /** Low beam (about 25 m, dipped to the right for right-hand traffic), then high beam (60 m, wider), per lamp. */
    fun lowBeamQuad(lamp: Int, scale: Float = 1f) = beamQuad(lamp, 25.0 * scale, 0.45, 1.5 * scale.coerceAtLeast(0.6f), 0.4 * lamp - 0.9)
    fun highBeamQuad(lamp: Int, scale: Float = 1f) = beamQuad(lamp, 60.0 * scale, 0.5, 2.8 * scale.coerceAtLeast(0.6f), 0.5 * lamp)
    /** A wide, short pool in front of the car for the front fog lamps. */
    fun fogQuad(): FloatArray = beamQuad(0, 11.0, 1.1, 4.0, 0.0)

    /** The white pool behind the car when reversing, as a trapezoid. */
    fun reversePoolQuad(): FloatArray {
        val y0 = REAR_Y + 0.01f; val y1 = y0 + units(5.0)
        return floatArrayOf(-units(0.9), y0, units(0.9), y0, units(2.4), y1, -units(2.4), y1)
    }

    /** Steering wheel turns to road wheel angle: the ASX's ratio, and its wheelbase (m). */
    const val STEERING_RATIO = 15.4
    const val WHEELBASE_M = 2.67

    /** The path's curvature (1/m, left = positive) with the steering wheel at [steeringDeg] (bicycle model). */
    fun steeringCurvature(steeringDeg: Float): Float =
        (Math.tan(Math.toRadians(steeringDeg / STEERING_RATIO)) / WHEELBASE_M).toFloat()

    /**
     * The two guide lines behind the car when reversing: [lengthM] of path from the rear bumper at the car's
     * width plus a margin, [points] points each, as x, y pairs [left, right] in model units. [steeringDeg] is the
     * steering wheel angle (left = positive, null or 0 = straight); the lines follow a constant-curvature arc (bicycle
     * model) and bend the way the car's tail will swing.
     */
    fun reverseGuides(steeringDeg: Float?, lengthM: Double = 3.0, points: Int = 13): List<FloatArray> {
        val n = points.coerceAtLeast(2)
        val delta = Math.toRadians((steeringDeg ?: 0f).toDouble() / STEERING_RATIO)
        val kappa = Math.tan(delta) / WHEELBASE_M          // 1/m, left = positive
        val half = (HALF_W + 0.03f) * METRES_PER_UNIT   // metres
        val left = FloatArray(2 * n); val right = FloatArray(2 * n)
        for (i in 0 until n) {
            val s = lengthM * i / (n - 1)
            val fwd: Double; val side: Double; val yaw = -kappa * s
            if (Math.abs(kappa) < 1e-6) { fwd = -s; side = 0.0 }
            else { fwd = -Math.sin(kappa * s) / kappa; side = (1 - Math.cos(kappa * s)) / kappa }
            // The car's own left at this pose, in (forward, left) axes.
            val lf = -Math.sin(yaw); val ll = Math.cos(yaw)
            for ((arr, o) in listOf(left to half, right to -half)) {
                val of = fwd + lf * o; val ol = side + ll * o
                arr[2 * i] = units(ol); arr[2 * i + 1] = REAR_Y - units(of)
            }
        }
        return listOf(left, right)
    }

    /** Where chevron [i] of [count] lights up as the wave runs ahead: 0..1 for [phase] 0..1 of one blink cycle. */
    fun chevronAlpha(i: Int, count: Int, phase: Float): Float =
        (1f - Math.abs(phase * (count + 1) - (i + 0.5f)) / 1.1f).coerceIn(0f, 1f)

    /** Smooth pulse in time with the indicator: 1 at the start of the lit half, 0 at the start of the dark half. */
    fun blinkPulse(nowMs: Long): Float {
        val t = (nowMs % (2 * BLINK_MS)).toFloat() / (2 * BLINK_MS)
        return (0.5 + 0.5 * Math.cos(2 * Math.PI * t)).toFloat()
    }

    /** Where in the blink cycle (0..1) [nowMs] is. */
    fun blinkPhase(nowMs: Long): Float = (nowMs % (2 * BLINK_MS)).toFloat() / (2 * BLINK_MS)

    /** Lane the indicator points at: x of its centre (left = +1, right = -1). */
    fun laneX(side: Int): Float = if (side > 0) LANE_LEFT_X else LANE_RIGHT_X

    /**
     * One chevron (V pointing ahead) in the lane [side] (+1 left, -1 right), number [i] of [count] counting away
     * from the car, as a 6-point polygon (x, y pairs): 0.3 units wide, arms 0.065 thick, spaced 0.28 apart from
     * beside the car's rear half to ahead of its front (where the lane is seen best).
     */
    fun chevron(side: Int, i: Int, count: Int = 4): FloatArray {
        val cx = laneX(side)
        val tipY = FRONT_Y + 0.9f - i * 0.28f
        val w = 0.15f; val h = 0.12f; val t = 0.065f
        return floatArrayOf(cx, tipY, cx + w, tipY + h, cx + w, tipY + h + t, cx, tipY + t, cx - w, tipY + h + t, cx - w, tipY + h)
    }

    /**
     * A turn arrow on the ground in front of the car for a junction turn: [side] +1 left, -1 right. The shaft is
     * a quarter-ish arc (x, y pairs, [points] of them) from just ahead of the bumper, and [head] the triangle on its end.
     */
    class TurnArrow(val shaft: FloatArray, val head: FloatArray)

    fun turnArrow(side: Int, points: Int = 10): TurnArrow {
        val r = units(5.0); val y0 = FRONT_Y + 0.05f
        val maxA = Math.toRadians(60.0)
        val n = points.coerceAtLeast(2)
        val shaft = FloatArray(2 * n)
        for (i in 0 until n) {
            val a = maxA * i / (n - 1)
            // Circle centre sits to the side; the arc starts heading straight ahead and bends towards it.
            shaft[2 * i] = side * r * (1 - Math.cos(a)).toFloat()
            shaft[2 * i + 1] = y0 - r * Math.sin(a).toFloat()
        }
        val ex = shaft[2 * n - 2]; val ey = shaft[2 * n - 1]
        // Direction at the end, and the head's three corners.
        val dx = side * Math.sin(maxA).toFloat(); val dy = -Math.cos(maxA).toFloat()
        val nx = -dy; val ny = dx
        val tip = units(1.4); val hw = units(0.9)
        val head = floatArrayOf(ex + dx * tip, ey + dy * tip, ex + nx * hw, ey + ny * hw, ex - nx * hw, ey - ny * hw)
        return TurnArrow(shaft, head)
    }

    /** What the indicator shows on the ground: a lane change (fast), a junction turn (slow) or nothing. */
    enum class IndicatorHint { NONE, LANE, TURN }
    /**
     * The distance to the next traffic light as the chip shows it: to 5 m under 20 m (never 0), to 10 m under
     * 100 m, to 50 m beyond; a number that steps calmly rather than flickering every metre.
     */
    fun signalDistance(aheadM: Float): Int = when {
        aheadM < 20f -> (Math.round(aheadM / 5f) * 5).coerceAtLeast(5)
        aheadM < 100f -> Math.round(aheadM / 10f) * 10
        else -> Math.round(aheadM / 50f) * 50
    }

    /**
     * By speed alone: fast = a lane change, slow = a turn. With the road map ([sideRoadThatWay]: is there a road
     * branching off on the indicated side just ahead?): a side road there below [TURN_MAP_KMH] is a turn; none,
     * at any speed above walking pace, a lane change or pulling over, so the chevrons.
     */
    fun indicatorHint(left: Boolean, right: Boolean, speedKmh: Int, sideRoadThatWay: Boolean? = null): IndicatorHint = when {
        left == right -> IndicatorHint.NONE
        sideRoadThatWay == true && speedKmh < TURN_MAP_KMH -> IndicatorHint.TURN
        sideRoadThatWay == false && speedKmh >= 10 -> IndicatorHint.LANE
        speedKmh >= LANE_HINT_KMH -> IndicatorHint.LANE
        else -> IndicatorHint.TURN
    }
    /** Below this, indicating towards a mapped side road is taken as turning into it. */
    const val TURN_MAP_KMH = 70
    /** A side road counts for the indicator when its junction is this close ahead (metres). */
    const val TURN_MAP_AHEAD_M = 60f
}
