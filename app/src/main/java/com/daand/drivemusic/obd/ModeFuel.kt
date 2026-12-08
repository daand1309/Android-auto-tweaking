package com.daand.drivemusic.obd

/**
 * Fuel used per drive mode, across drives ("what does Eco really save?"): litres and km driven in each, from the
 * car's own fuel-rate readings (the OBD thread adds, the app saves on stopping: synchronized). Kept as "eco:litres:km;normal:...". Pure, unit tested.
 */
class ModeFuel(saved: String = "") {
    private val litres = HashMap<DriveStyle, Double>()
    private val km = HashMap<DriveStyle, Double>()

    init {
        saved.split(';').forEach { e ->
            val p = e.split(':')
            if (p.size == 3) {
                val st = DriveStyle.values().firstOrNull { it.key == p[0] } ?: return@forEach
                val l = p[1].toDoubleOrNull(); val k = p[2].toDoubleOrNull()
                if (l != null && k != null && l >= 0 && k >= 0) { litres[st] = l; km[st] = k }
            }
        }
    }

    /** [dtMs] of driving at [kmh] using [litresPerHour], in [style]. Gaps (no reading for a while) don't count. */
    @Synchronized fun add(style: DriveStyle, kmh: Int, litresPerHour: Double, dtMs: Long) {
        if (dtMs <= 0 || dtMs > MAX_GAP_MS || kmh < 0 || litresPerHour !in 0.0..40.0) return
        val h = dtMs / 3_600_000.0
        litres[style] = (litres[style] ?: 0.0) + litresPerHour * h
        km[style] = (km[style] ?: 0.0) + kmh * h
    }

    @Synchronized fun km(style: DriveStyle) = km[style] ?: 0.0

    /** Litres per 100 km in [style], once there's enough of it to mean something. */
    @Synchronized fun per100(style: DriveStyle): Double? {
        val k = km[style] ?: return null
        if (k < MIN_KM) return null
        return (litres[style] ?: 0.0) / k * 100
    }

    @Synchronized fun save(): String = DriveStyle.values().filter { km[it] != null }
        .joinToString(";") { "%s:%.3f:%.3f".format(java.util.Locale.ROOT, it.key, litres[it] ?: 0.0, km[it] ?: 0.0) }

    companion object {
        const val MAX_GAP_MS = 10_000L
        const val MIN_KM = 5.0
    }
}
