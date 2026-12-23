package com.daand.drivemusic.drive

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** What is outside, in its colour at night, with the sun low, and by day (docs/DESIGN.md). */
enum class Tint(night: Long, low: Long, day: Long) {
    SKY_TOP(0xFF0C1738, 0xFF56628A, 0xFF4A82BC), SKY_MID(0xFF14264F, 0xFFB0978F, 0xFF8FB8DA), SKY_LOW(0xFF20396B, 0xFFF0C493, 0xFFDCE6EC),
    GROUND(0xFF0F1512, 0xFF6B6340, 0xFF8FA86F), GREEN(0xFF141C18, 0xFF4F5A30, 0xFF6D8F4E), WOOD(0xFF0F1712, 0xFF3A4424, 0xFF4F7440),
    WATER(0xFF0E1D33, 0xFF8A7F86, 0xFF5E8DB4), WATER_EDGE(0xFF1C2E4A, 0xFFB79E8C, 0xFF8DB2CF),
    ROAD(0xFF1A1D23, 0xFF35333A, 0xFF43474D), EDGE(0xFF6D7684, 0xFFA99C94, 0xFFC9CDD0), LINE(0xFFDDE4EC, 0xFFF3E8DC, 0xFFFFFFFF),
    BRICK(0xFF241E20, 0xFF4B3A36, 0xFF71605A),   // klinkers
    PARKING(0xFF1F2329, 0xFF454147, 0xFF565B62), WALK(0xFF24272D, 0xFF6B6055, 0xFFA9A89F),
    CYCLE_PATH(0xFF3A221E, 0xFF7A3B2A, 0xFF9B5446), CYCLE(0xFF5A2A25, 0xFF8A3D2C, 0xFFA8503F), CYCLE_SHARED(0xFF3B2623, 0xFF5E3A31, 0xFF7C5248),
    BUS(0xFF2F2322, 0xFF4A332E, 0xFF5E4540),
    WALL(0xFF3A3C48, 0xFF8F7263, 0xFFC9B8A8), ROOF(0xFF2A2A33, 0xFF6A4E46, 0xFF8C6A5C),
    CROWN(0xFF16221A, 0xFF47502A, 0xFF5C8246), TRUNK(0xFF1E1A18, 0xFF4A3A2C, 0xFF6B5744);

    internal val at = intArrayOf(night.toInt(), low.toInt(), day.toInt())
}

/** The light outside for a sun [elevation] degrees above the horizon, standing at [azimuth] (0 = north, 90 = east). */
class Daylight(val elevation: Float, val azimuth: Float) {
    private val colours = IntArray(Tint.entries.size) { i ->
        val c = Tint.entries[i].at
        if (elevation < LOW) mix(c[0], c[1], (elevation - DARK) / (LOW - DARK)) else mix(c[1], c[2], (elevation - LOW) / (HIGH - LOW))
    }

    operator fun get(t: Tint) = colours[t.ordinal]

    /** 0 = dark: the lamps light the road; 1 = daylight: they hardly show. */
    val day = ((elevation + 4f) / 12f).coerceIn(0f, 1f)

    companion object {
        /** Full night, the sun on the horizon, full day (degrees). */
        const val DARK = -8f; const val LOW = 2f; const val HIGH = 12f
        val NIGHT = Daylight(-30f, 0f)

        /** The Netherlands' middle: anywhere in the country the sun is within two degrees of this, so no position is needed. */
        private const val LAT = 52.2; private const val LON = 5.3

        /** At [ms] since 1970 (the usual low-precision solar position, good to a fraction of a degree). */
        fun at(ms: Long): Daylight {
            val d = ms / 86_400_000.0 - 10957.5                      // days since noon, 1 Jan 2000
            fun rad(x: Double) = Math.toRadians(x)
            val g = rad(357.529 + 0.98560028 * d)
            val l = rad(280.459 + 0.98564736 * d + 1.915 * sin(g) + 0.020 * sin(2 * g))
            val tilt = rad(23.439)
            val dec = asin(sin(tilt) * sin(l))
            val ra = atan2(cos(tilt) * sin(l), cos(l))
            val hour = rad(280.46061837 + 360.98564736629 * d + LON) - ra
            val lat = rad(LAT)
            val up = asin(sin(lat) * sin(dec) + cos(lat) * cos(dec) * cos(hour))
            val az = atan2(-sin(hour), Math.tan(dec) * cos(lat) - sin(lat) * cos(hour))
            return Daylight(Math.toDegrees(up).toFloat(), ((Math.toDegrees(az) + 360) % 360).toFloat())
        }

        /** The demo drive, [s] seconds in: day, sunset after 40 s, night after a minute, and day again within three. */
        fun demo(s: Float): Daylight { val turn = (s + 8f) * 2f; return Daylight(4f + 20f * cos(rad(turn)), (180f + turn) % 360f) }
        private fun rad(deg: Float) = Math.toRadians(deg.toDouble()).toFloat()

        fun mix(a: Int, b: Int, t: Float): Int {
            val k = t.coerceIn(0f, 1f)
            var out = 0
            for (s in intArrayOf(24, 16, 8, 0)) { val x = a ushr s and 0xFF; val y = b ushr s and 0xFF; out = out or (Math.round(x + (y - x) * k) shl s) }
            return out
        }
    }
}
