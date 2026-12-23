package com.daand.drivemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SpokenAudioTest {
    private val said = "The oil is ready, sir."
    private fun clip(seconds: Double, level: Float, lead: Double = 0.3, tail: Double = 0.6): FloatArray {
        val hz = SpokenAudio.HZ
        return FloatArray((lead * hz).toInt()) + FloatArray((seconds * hz).toInt()) { level * sin(it * 2 * PI * 200 / hz).toFloat() } + FloatArray((tail * hz).toInt())
    }

    @Test
    fun theSilenceGoesAndEveryLineIsEquallyLoud() {
        for (level in listOf(0.05f, 0.1f, 0.3f)) {
            val pcm = SpokenAudio.ready(clip(1.5, level), said)!!
            assertEquals(1.6f, SpokenAudio.seconds(pcm), 0.02f)
            assertEquals(-20.3, SpokenAudio.decibels(pcm), 0.3)
        }
    }

    @Test
    fun aRushedLineIsSaidAgainSlower() {
        val line = "Ik laat u weer verder genieten."      // 25 letters
        assertNull("calm", SpokenAudio.rushed(SpokenAudio.ready(clip(2.0, 0.1f), line)!!, line, 0.9f))
        assertEquals("20 a second becomes 12", 0.6f, SpokenAudio.rushed(SpokenAudio.ready(clip(1.23, 0.1f), line)!!, line, 0.9f)!!, 0.02f)
        assertNull("asked for a fast voice", SpokenAudio.rushed(SpokenAudio.ready(clip(1.23, 0.1f), line)!!, line, 1.4f))
    }

    @Test
    fun slowerIsLongerAtTheSamePitchAndLoudness() {
        // A voice of 120 Hz with an overtone, saying "words" of a quarter of a second.
        val pcm = ShortArray(48_000) { i -> val t = i / 24_000.0
            ((kotlin.math.sin(2 * Math.PI * 120 * t) + 0.5 * kotlin.math.sin(2 * Math.PI * 240 * t)) * 6_000 * (if ((t * 4).toInt() % 2 == 0) 1.0 else 0.2)).toInt().toShort() }
        fun swings(s: ShortArray) = (1 until s.size).count { s[it - 1] < 0 && s[it] >= 0 } / SpokenAudio.seconds(s)
        val slow = SpokenAudio.slower(pcm, 0.7f)
        assertEquals(2.0 / 0.7, SpokenAudio.seconds(slow).toDouble(), 0.1)
        assertEquals("the same pitch", swings(pcm), swings(slow), 4f)
        assertEquals("as loud", SpokenAudio.decibels(pcm), SpokenAudio.decibels(slow), 0.7)
        assertEquals("too short to stretch", 500, SpokenAudio.slower(ShortArray(500), 0.7f).size)
    }

    @Test
    fun whatCannotBeTheSentenceIsRefused() {
        assertNotNull(SpokenAudio.ready(clip(1.5, 0.1f), said))
        assertNull("silence", SpokenAudio.ready(FloatArray(48_000), said))
        assertNull("nothing", SpokenAudio.ready(FloatArray(0), said))
        assertNull("cut off", SpokenAudio.ready(clip(0.3, 0.1f), said))
        assertNull("babbling on", SpokenAudio.ready(clip(15.0, 0.1f), said))
    }
}
