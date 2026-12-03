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
        val doors = body.openDoors(dutch, lids = false)
        if (doors.isNotEmpty()) out[ROOF] = Label("Open: " + doors.joinToString(", "), AMBER)
        return out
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
