package com.daand.drivemusic

import java.util.Calendar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The hidden extras (owner's pick, 8 Dec 2026), all on the phone only - nothing is ever sent to the car:
 * - **Seasons**: all December snow falls over Drive Mode's car; New Year's Eve from 18:00 (until 03:00) fireworks
 *   go off behind it. April 1st has its own greeting line ([GreetingText.occasionLine]).
 * - **Rainbow road**: tap the 3D car 7 times quickly: the ground under it cycles through the rainbow for 20 s.
 * - **Turbo**: long-press the drive-mode button: a mode the car doesn't have, with a warp streak behind the car.
 * The pictures only while the car stands still (never something to look at while driving). Pure, unit tested;
 * drawn by [DriveCar3DView].
 */
object EasterEggs {
    enum class Scene { NONE, SNOW, FIREWORKS }

    fun scene(cal: Calendar): Scene {
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)
        val h = cal.get(Calendar.HOUR_OF_DAY)
        return when {
            m == 12 && d == 31 && h >= 18 -> Scene.FIREWORKS
            m == 1 && d == 1 && h < 3 -> Scene.FIREWORKS
            m == 12 -> Scene.SNOW
            else -> Scene.NONE
        }
    }

    const val RAINBOW_TAPS = 7
    const val TAP_WINDOW_MS = 3_000L
    const val RAINBOW_MS = 20_000L
    const val TURBO_MS = 15_000L

    /** Counts quick taps: [tap] is true on the [need]th within [windowMs] (then starts counting afresh). */
    class Taps(private val need: Int = RAINBOW_TAPS, private val windowMs: Long = TAP_WINDOW_MS) {
        private val at = ArrayDeque<Long>()
        fun tap(now: Long): Boolean {
            at.addLast(now)
            while (at.isNotEmpty() && now - at.first() > windowMs) at.removeFirst()
            if (at.size < need) return false
            at.clear()
            return true
        }
    }

    /** A fully saturated colour [phase] of the way round the colour wheel (0..1, wraps), opaque ARGB. */
    fun rainbow(phase: Float): Int {
        val h = ((phase % 1f) + 1f) % 1f * 6f
        val i = h.toInt()
        val f = h - i
        val up = (255 * f).toInt(); val down = 255 - up
        val (r, g, b) = when (i) {
            0 -> Triple(255, up, 0)
            1 -> Triple(down, 255, 0)
            2 -> Triple(0, 255, up)
            3 -> Triple(0, down, 255)
            4 -> Triple(up, 0, 255)
            else -> Triple(255, 0, down)
        }
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** A steady random in 0..1 for (i, salt): the same every frame, so flakes and sparks keep their own paths. */
    fun rnd(i: Int, salt: Int): Float {
        var x = i * 374_761_393 + salt * 668_265_263
        x = (x xor (x ushr 13)) * 1_274_126_177
        x = x xor (x ushr 16)
        return (x and 0xFFFFFF) / 16_777_216f
    }

    const val FLAKES = 46

    /** Snow and fireworks only brighten the first minute after parking, fading over the next 1.5 s: then Drive Mode stops drawing. */
    const val AMBIENT_MS = 60_000L
    fun ambient(stillMs: Long): Float = if (stillMs < AMBIENT_MS) 1f else ((AMBIENT_MS + 1_500L - stillMs) / 1_500f).coerceIn(0f, 1f)

    /**
     * Snowflake [i] at [tMs]: [out] = x, y (0..1 of the view, y down), radius (dp), opacity. Each falls at its own
     * pace (7..14 s top to bottom) and sways; nearer flakes (bigger) fall faster and are brighter.
     */
    fun flake(i: Int, tMs: Long, out: FloatArray) {
        val near = rnd(i, 1)
        val fall = 14_000f - 7_000f * near
        val y = ((tMs / fall + rnd(i, 2)) % 1f) * 1.1f - 0.05f
        val sway = 0.018f * sin((tMs / (1_800f + 900f * rnd(i, 3)) + rnd(i, 4) * 6.28f).toDouble()).toFloat()
        out[0] = rnd(i, 5) + sway
        out[1] = y
        out[2] = 1.2f + 2.3f * near
        out[3] = 0.35f + 0.5f * near
    }

    const val BURSTS = 3
    const val BURST_MS = 2_400L
    const val SPARKS = 28

    /**
     * Firework [b]'s spark [s] at [tMs]: [out] = x, y (0..1 of the view), opacity. Bursts take turns, each
     * somewhere new in the sky and in a new colour ([burstColor]).
     */
    fun spark(b: Int, s: Int, tMs: Long, out: FloatArray) {
        val offset = b * BURST_MS / BURSTS
        val round = (tMs + offset) / BURST_MS
        val age = ((tMs + offset) % BURST_MS) / BURST_MS.toFloat()
        val seed = (round * BURSTS + b).toInt()
        val cx = 0.15f + 0.7f * rnd(seed, 7)
        val cy = 0.12f + 0.25f * rnd(seed, 8)
        val angle = 2 * PI * (s + 0.3f * rnd(s, seed)) / SPARKS
        val speed = 0.16f + 0.05f * rnd(s, seed + 1)
        val r = speed * (1f - (1f - age) * (1f - age))           // flies out fast, slows down
        out[0] = cx + r * cos(angle).toFloat() * 0.6f
        out[1] = cy + r * sin(angle).toFloat() + 0.08f * age * age  // and sinks
        out[2] = if (age < 0.08f) age / 0.08f else (1f - age) * (1f - age) / 0.846f
    }

    /** Burst [b]'s colour at [tMs] (opaque ARGB): new each time it goes off. */
    fun burstColor(b: Int, tMs: Long): Int {
        val round = (tMs + b * BURST_MS / BURSTS) / BURST_MS
        return rainbow(rnd((round * BURSTS + b).toInt(), 9))
    }
}
