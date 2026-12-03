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

    /** Where a spot lands in one frame: 0..1 of the frame image's width/height, and whether the car hides it. */
    data class Spot(val x: Float, val y: Float, val seen: Boolean)

    /** spot name -> one [Spot] per frame. Empty when the file is missing or damaged (the car shows without labels). */
    fun parseAnchors(json: String): Map<String, List<Spot>> = runCatching {
        val spots = JSONObject(json).getJSONObject("spots")
        spots.keys().asSequence().associateWith { k ->
            val a = spots.getJSONArray(k)
            (0 until a.length()).map { i -> a.getJSONArray(i).let { Spot(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getInt(2) == 1) } }
        }
    }.getOrDefault(emptyMap())

    /** A label: its text and colour (null = the normal text colour). */
    data class Label(val text: String, val color: Int?)

    /**
     * What each spot says. Bonnet: engine temperature and battery (or that Stop & Go has the engine resting);
     * roof: outside temperature; tailgate: fuel and range. A value the car doesn't share is left out.
     */
    fun labels(s: CarSnapshot?, rangeKm: Int?, resting: Boolean, dutch: Boolean): Map<String, Label> {
        if (s == null) return emptyMap()
        val out = HashMap<String, Label>()
        val coolant = s.coolantC
        val volts = s.volts
        val coolantColor = coolant?.let { c -> when { c < 60 -> CarDash.COLD; c >= 105 -> CarDash.HOT; else -> CarDash.GOOD } }
        val batteryBad = volts != null && ((s.engineRunning && volts < 12.8) || (!s.engineRunning && volts < 12.0))
        if (resting) out[BONNET] = Label(if (dutch) "Stop & Go: motor rust" else "Stop & Go: engine resting", CarDash.GOOD)
        else {
            val parts = listOfNotNull(coolant?.let { "$it °C" }, volts?.let { "%.1f V".format(Locale.ROOT, it) })
            if (parts.isNotEmpty()) out[BONNET] = Label(parts.joinToString(" · "), if (batteryBad) CarDash.HOT else coolantColor)
        }
        s.ambientC?.let { out[ROOF] = Label((if (dutch) "Buiten " else "Outside ") + "$it °C", if (it <= 3) CarDash.COLD else null) }
        val fuel = listOfNotNull(s.fuelPct?.let { "$it%" }, rangeKm?.let { "≈ $it km" })
        if (fuel.isNotEmpty()) out[REAR] = Label("⛽ " + fuel.joinToString(" · "), if (rangeKm != null && rangeKm < 60) CarDash.HOT else null)
        return out
    }

    const val AMBER = 0xFFFFB020.toInt()

    /**
     * The glow under the car: red = stop / be careful, amber = get it checked, blue turning green while the
     * engine warms up (20 -> 60 degC), green = all fine. 0 = no glow (no reading).
     */
    fun glow(s: CarSnapshot?): Int {
        if (s == null) return 0
        if (CarDash.warningIsSevere(s)) return CarDash.HOT
        if (CarDash.warning(s, false) != null) return AMBER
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
