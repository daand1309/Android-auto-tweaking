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
    fun whatCannotBeTheSentenceIsRefused() {
        assertNotNull(SpokenAudio.ready(clip(1.5, 0.1f), said))
        assertNull("silence", SpokenAudio.ready(FloatArray(48_000), said))
        assertNull("nothing", SpokenAudio.ready(FloatArray(0), said))
        assertNull("cut off", SpokenAudio.ready(clip(0.3, 0.1f), said))
        assertNull("babbling on", SpokenAudio.ready(clip(15.0, 0.1f), said))
    }
}
