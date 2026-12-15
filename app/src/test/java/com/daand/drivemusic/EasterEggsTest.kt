package com.daand.drivemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** The easter eggs: which scene on which date, the 7 quick taps, the colours, snow and sparks staying in view. */
class EasterEggsTest {
    private fun at(month: Int, day: Int, hour: Int) = Calendar.getInstance().apply { set(2026, month - 1, day, hour, 0, 0) }

    @Test fun theSeasons() {
        assertEquals(EasterEggs.Scene.SNOW, EasterEggs.scene(at(12, 8, 14)))
        assertEquals(EasterEggs.Scene.SNOW, EasterEggs.scene(at(12, 31, 12)))
        assertEquals(EasterEggs.Scene.FIREWORKS, EasterEggs.scene(at(12, 31, 23)))
        assertEquals(EasterEggs.Scene.FIREWORKS, EasterEggs.scene(at(1, 1, 1)))
        assertEquals(EasterEggs.Scene.NONE, EasterEggs.scene(at(1, 1, 10)))
        assertEquals(EasterEggs.Scene.NONE, EasterEggs.scene(at(7, 14, 10)))
    }

    @Test fun sevenQuickTaps() {
        val t = EasterEggs.Taps()
        repeat(6) { assertFalse(t.tap(it * 300L)) }
        assertTrue(t.tap(1_800L))
        // Slow taps never add up.
        val slow = EasterEggs.Taps()
        repeat(20) { assertFalse(slow.tap(it * 600L)) }
    }

    @Test fun rainbowGoesRoundTheWheel() {
        assertEquals(0xFFFF0000.toInt(), EasterEggs.rainbow(0f))
        assertEquals(0xFF00FF00.toInt(), EasterEggs.rainbow(1f / 3))
        assertEquals(0xFF0000FF.toInt(), EasterEggs.rainbow(2f / 3))
        assertEquals(EasterEggs.rainbow(0.1f), EasterEggs.rainbow(1.1f))
    }

    @Test fun snowAndSparksStayInView() {
        val o = FloatArray(4)
        for (i in 0 until EasterEggs.FLAKES) for (t in 0L..60_000L step 977L) {
            EasterEggs.flake(i, t, o)
            assertTrue(o[0] in -0.05f..1.05f); assertTrue(o[1] in -0.06f..1.06f); assertTrue(o[3] in 0f..1f)
        }
        for (b in 0 until EasterEggs.BURSTS) for (s in 0 until EasterEggs.SPARKS) for (t in 0L..20_000L step 131L) {
            EasterEggs.spark(b, s, t, o)
            assertTrue(o[0] in -0.2f..1.2f); assertTrue(o[1] in -0.2f..0.7f); assertTrue(o[2] in 0f..1.001f)
        }
    }

    @Test fun aprilFoolsAndChristmasEveGreetings() {
        assertNotNull(GreetingText.occasionLine(at(4, 1, 8), "", dutch = false))
        assertTrue(GreetingText.occasionLine(at(4, 1, 8), "", dutch = true)!!.contains("V12"))
        assertNotNull(GreetingText.occasionLine(at(12, 24, 8), "", dutch = false))
    }

    @Test fun rainbowChimeIsSoftAndClean() {
        val s = DoorChime.samples(DoorChime.RAINBOW)
        assertTrue(Math.abs(s.first().toInt()) < 200); assertTrue(Math.abs(s.last().toInt()) < 200)
        assertTrue(s.maxOf { Math.abs(it.toInt()) } < 30_000)   // not clipping with four notes ringing together
    }

    @Test fun snowAndFireworksOnlyTheFirstMinuteAfterParking() {
        assertEquals(1f, EasterEggs.ambient(0), 0f)
        assertEquals(1f, EasterEggs.ambient(59_999), 0f)
        assertTrue(EasterEggs.ambient(60_750) in 0.1f..0.9f)   // fading, still drawing
        assertEquals(0f, EasterEggs.ambient(61_500), 0f)       // then nothing: no more frames
        assertEquals(0f, EasterEggs.ambient(10 * 60_000L), 0f)
    }

    @Test fun carFramesDecodedAtTheSizeShown() {
        assertEquals(1, Car3D.sampleSize(0f))      // before the first layout
        assertEquals(1, Car3D.sampleSize(1.7f))    // the A57: ~1000 px for a 600 px frame
        assertEquals(1, Car3D.sampleSize(0.75f))
        assertEquals(2, Car3D.sampleSize(0.5f))
        assertEquals(4, Car3D.sampleSize(0.2f))
    }
}
