package com.daand.drivemusic

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * The soft "ding-dong" Drive Mode plays when a door, the tailgate or the bonnet opens. Made here (two
 * bell-like notes with a quick fade), not a sound file; played as a UI sound, quietly, so it doesn't sit on
 * top of the music.
 */
object DoorChime {
    private const val RATE = 22_050
    /** Two notes a sixth apart (E6 then G5), each a bell: a sine with a soft second partial, fading out. */
    val DOOR = listOf(1318.5 to 0.0, 784.0 to 0.16)
    /** The rainbow road's (an easter egg): a rising C major arpeggio, C6 E6 G6 C7. */
    val RAINBOW = listOf(1046.5 to 0.0, 1318.5 to 0.08, 1568.0 to 0.16, 2093.0 to 0.24)
    private const val TAIL_S = 0.46
    private const val VOLUME = 0.32

    /** The samples (pure, tested): 16-bit mono at [RATE] Hz, starting and ending in silence. */
    fun samples(notes: List<Pair<Double, Double>> = DOOR): ShortArray {
        val n = (RATE * length(notes)).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / RATE
            var v = 0.0
            for ((f, start) in notes) {
                val u = t - start
                if (u < 0) continue
                val attack = minOf(1.0, u / 0.008)                   // no click at the start
                val decay = exp(-u * 7.0)
                v += attack * decay * (sin(2 * PI * f * u) + 0.25 * sin(2 * PI * 2 * f * u))
            }
            val tail = minOf(1.0, (n - i).toDouble() / (RATE * 0.03))  // and none at the end
            out[i] = (v * tail * VOLUME / 1.25 * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
        }
        return out
    }

    private fun length(notes: List<Pair<Double, Double>>) = notes.maxOf { it.second } + TAIL_S
    private val pcm = HashMap<List<Pair<Double, Double>>, ShortArray>()
    @Volatile private var lastAt = 0L

    /** Plays the chime (at most once a second, so two doors opening together give one chime). */
    fun play(context: Context, notes: List<Pair<Double, Double>> = DOOR) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastAt < 1_000L) return
        lastAt = now
        Thread({
            runCatching {
                val data = synchronized(pcm) { pcm.getOrPut(notes) { samples(notes) } }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(data.size * 2).build()
                track.write(data, 0, data.size)
                track.play()
                Thread.sleep((length(notes) * 1000).toLong() + 150)
                track.release()
            }
        }, "door-chime").apply { isDaemon = true }.start()
    }
}
