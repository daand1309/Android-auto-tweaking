package com.daand.drivemusic

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

/** One spoken sentence as the voice made it (24 kHz, -1..1) made ready to play: no silence round it, always equally loud. Pure. */
object SpokenAudio {
    const val HZ = 24_000
    /** Between two sentences, and the longest there may be in one: about what George leaves himself (a comma 0.25, a full stop 0.3 s). */
    const val PAUSE_MS = 350
    private const val QUIET = 0.01f
    private const val KEEP = HZ / 20          // 50 ms on both sides, or the first and last sound are clipped
    private const val LOUDNESS = 0.1f         // -20 dB, about where the phone's own voices sit

    /** Null when it can't be the sentence: nothing to hear, far too short for its letters, or a voice that lost the thread and babbles on. */
    fun ready(samples: FloatArray, text: String): ShortArray? {
        val first = samples.indexOfFirst { abs(it) > QUIET }
        if (first < 0) return null
        val last = samples.indexOfLast { abs(it) > QUIET }
        val seconds = (last - first) / HZ.toFloat()
        val letters = text.count { it.isLetterOrDigit() }
        if (seconds < letters / 28f || seconds > letters / 5f + 2.5f) return null
        val from = (first - KEEP).coerceAtLeast(0); val to = (last + KEEP).coerceAtMost(samples.size)
        var sum = 0.0; var peak = 0f
        for (i in first..last) { val v = samples[i]; sum += v * v; if (abs(v) > peak) peak = abs(v) }
        val gain = min(LOUDNESS / sqrt(sum / (last - first + 1)).toFloat(), 0.95f / peak)
        // Longer pauses are cut to size: the library leaves 0.85 s where it cuts a long sentence in two, Daan up to 0.8 s of his own.
        val most = HZ * PAUSE_MS / 1000; val out = ShortArray(to - from); var n = 0; var quiet = 0
        for (i in from until to) {
            if (abs(samples[i]) > QUIET) quiet = 0 else if (++quiet > most) continue
            out[n++] = (samples[i] * gain * 32767).toInt().coerceIn(-32767, 32767).toShort()
        }
        return out.copyOf(n)
    }

    /** The silence between two pieces; each brings [KEEP] of its own on both sides. */
    fun between() = ShortArray(HZ * PAUSE_MS / 1000 - 2 * KEEP)

    /** Can it start with [inHand] seconds of speech made, and never fall silent? [left] = per piece still to come: seconds to make it, seconds it lasts. */
    fun lasts(inHand: Float, left: List<Pair<Float, Float>>): Boolean {
        var said = inHand; var made = 0f
        return left.all { (making, lasting) -> made += making; (made <= said).also { said += lasting } }
    }

    /**
     * How much slower a line has to be ([slower]), or null if it isn't rushed. Daan says one line in twenty at up to 20 letters a
     * second where 13 is his usual (at speed 0.9); [rate] is the speed the owner chose, so choosing a faster one still works.
     */
    fun rushed(pcm: ShortArray, text: String, rate: Float): Float? {
        val pace = text.count { it.isLetterOrDigit() } / (seconds(pcm) - 0.1f)
        val most = 16.5f * rate
        return if (pace > most) (13.5f * rate / pace).coerceAtLeast(0.6f) else null
    }

    private const val FRAME = 1024            // 43 ms: a few swings of a man's voice
    private const val REACH = 256
    private val hann = FloatArray(FRAME) { (0.5 - 0.5 * kotlin.math.cos(2 * Math.PI * it / FRAME)).toFloat() }

    /**
     * The same words at [by] (0.6 = 40% slower) of their speed and the same pitch: pieces laid half over each other, each taken where it
     * fits best on the one before (WSOLA). What the engine's own speed setting does too, without making the line a second time.
     */
    fun slower(pcm: ShortArray, by: Float): ShortArray {
        val half = FRAME / 2; val end = pcm.size - FRAME
        if (end < 0) return pcm
        val out = FloatArray((pcm.size / by).toInt() + 2 * FRAME)
        var from = 0; var at = 0
        while (at + FRAME <= out.size) {
            for (i in 0 until FRAME) out[at + i] += pcm[from + i] * hann[i]
            at += half
            val next = from + half
            val middle = (at * by).toInt()
            if (next > end || middle > end) break
            var best = Float.NEGATIVE_INFINITY
            for (k in (middle - REACH).coerceAtLeast(0)..(middle + REACH).coerceAtMost(end)) {
                var fit = 0f; var power = 1f
                for (i in 0 until FRAME step 2) { val v = pcm[k + i].toFloat(); fit += v * pcm[next + i]; power += v * v }
                fit /= sqrt(power)
                if (fit > best) { best = fit; from = k }
            }
        }
        return ShortArray(at + half) { out[it].toInt().coerceIn(-32767, 32767).toShort() }
    }

    fun seconds(pcm: ShortArray) = pcm.size / HZ.toFloat()
    fun decibels(pcm: ShortArray) = 20 * log10(sqrt(pcm.sumOf { (it / 32767.0) * (it / 32767.0) } / pcm.size))
}
