package com.daand.drivemusic

import java.util.Locale

/** Texts for the car screen's tiles (MainActivity.carScreen). Pure, unit tested. */
object CarScreen {
    fun volts(v: Double?): String = v?.let { "%.1f V".format(Locale.US, it) } ?: "–"

    /** "12 min", "3 h", "2 d" since the car was parked. */
    fun since(parkedAt: Long, now: Long): String {
        val mins = ((now - parkedAt).coerceAtLeast(0) / 60_000)
        return when {
            mins < 60 -> "$mins min"
            mins < 48 * 60 -> "${mins / 60} h"
            else -> "${mins / (24 * 60)} d"
        }
    }

    /** "2027-04-29" -> "29-04-2027" (Dutch order); anything else as it is, empty -> "–". */
    fun apk(date: String): String {
        val m = Regex("""^(\d{4})-(\d{2})-(\d{2})""").find(date.trim()) ?: return date.ifBlank { "–" }
        val (y, mo, d) = m.destructured
        return "$d-$mo-$y"
    }

    /**
     * The home card shows the 3D car first. The owner's own photo shows only when they chose it (picked a photo
     * or "Show my own photo"), or when they hid the turning car. An existing photo no longer hides the 3D car.
     */
    fun showOwnPhoto(hasPhoto: Boolean, preferOwnPhoto: Boolean, showTurntable: Boolean): Boolean =
        hasPhoto && (preferOwnPhoto || !showTurntable)
}
