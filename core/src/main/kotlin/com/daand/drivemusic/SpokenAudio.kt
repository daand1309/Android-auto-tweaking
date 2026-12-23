package com.daand.drivemusic

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

/** One spoken sentence as the voice made it (24 kHz, -1..1) made ready to play: no silence round it, always equally loud. Pure. */
object SpokenAudio {
    const val HZ = 24_000
    /** Between two sentences: long enough to breathe, so nothing sounds rushed. */
    const val PAUSE_MS = 450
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
        return ShortArray(to - from) { (samples[from + it] * gain * 32767).toInt().coerceIn(-32767, 32767).toShort() }
    }

    /**
     * How much slower a line has to be said again, or null if it isn't rushed. Daan says one line in twenty at up to 20 letters a
     * second where 13 is his usual (at speed 0.9); [rate] is the speed the owner chose, so choosing a faster one still works.
     */
    fun rushed(pcm: ShortArray, text: String, rate: Float): Float? {
        val pace = text.count { it.isLetterOrDigit() } / (seconds(pcm) - 0.1f)
        val most = 16.5f * rate
        return if (pace > most) (13.5f * rate / pace).coerceAtLeast(0.6f) else null
    }

    fun seconds(pcm: ShortArray) = pcm.size / HZ.toFloat()
    fun decibels(pcm: ShortArray) = 20 * log10(sqrt(pcm.sumOf { (it / 32767.0) * (it / 32767.0) } / pcm.size))
}
