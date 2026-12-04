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
     * The ground under the car in each frame's perspective (tools/car3d/ground.py): a 3x3 mapping per frame,
     * [u, v, w] = H [x, y, 1] for a ground point (model units, ahead = -y, the car's left = +x), seen at
     * (u / w, v / w) as 0..1 of the frame. w is 1 under the car and falls towards the camera: at or below
     * [MIN_W] the point is (nearly) behind it, so shapes are cut there first ([clip]).
     */
    class Ground(private val h: List<FloatArray>) {
        val frames get() = h.size
        fun w(frame: Int, x: Float, y: Float): Float = h.getOrNull(frame)?.let { it[6] * x + it[7] * y + it[8] } ?: 0f

        /** Where ground point ([x], [y]) is in [frame] (0..1 of the frame) into [out]; false = behind the camera. */
        fun project(frame: Int, x: Float, y: Float, out: android.graphics.PointF): Boolean {
            val m = h.getOrNull(frame) ?: return false
            val w = m[6] * x + m[7] * y + m[8]
            if (w < MIN_W) return false
            out.set((m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w)
            return true
        }

        /**
         * The part of polygon [pts] (x, y pairs) in front of the camera in [frame] (w >= [MIN_W]): one edge of
         * a Sutherland-Hodgman clip, since w is linear on the ground. Empty when nothing is left.
         */
        fun clip(frame: Int, pts: FloatArray): FloatArray {
            val out = ArrayList<Float>(pts.size + 4)
            val n = pts.size / 2
            for (i in 0 until n) {
                val ax = pts[2 * i]; val ay = pts[2 * i + 1]
                val bx = pts[2 * ((i + 1) % n)]; val by = pts[2 * ((i + 1) % n) + 1]
                val wa = w(frame, ax, ay) - MIN_W; val wb = w(frame, bx, by) - MIN_W
                if (wa >= 0) { out += ax; out += ay }
                if ((wa >= 0) != (wb >= 0)) {
                    val t = wa / (wa - wb)
                    out += ax + (bx - ax) * t; out += ay + (by - ay) * t
                }
            }
            return if (out.size < 6) FloatArray(0) else out.toFloatArray()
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
    /** Painted line width on the ground (10 cm). */
    const val BAY_LINE = (0.10 / METRES_PER_UNIT).toFloat()

    /** Dutch road markings between lanes: 3 m of line, 9 m gap. */
    const val DASH_M = 3.0; const val GAP_M = 9.0

    /** How far the road moves under the car in [dtMs] at [kmh], in model units. */
    fun roadMove(kmh: Int, dtMs: Long): Float = (kmh / 3.6 * dtMs / 1000.0 / METRES_PER_UNIT).toFloat()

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

    /** The engine running: the body trembles a little, more as it revs (px offset for [tMs], [rpm], [density]). */
    fun shake(rpm: Int?, tMs: Long, density: Float): Float {
        if (rpm == null || rpm < 400) return 0f
        val amp = (0.35f + 0.9f * (rpm.coerceAtMost(6000) / 6000f)) * density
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
        if (fuel.isNotEmpty() && REAR !in out) out[REAR] = Label("⛽ " + fuel.joinToString(" · "), if (rangeKm != null && rangeKm < 60) CarDash.HOT else null)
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
    fun holdStill(speedKmh: Int?, stillForMs: Long): Boolean =
        speedKmh != null && (speedKmh >= MOVING_KMH || stillForMs < SPIN_AFTER_STILL_MS)
}
