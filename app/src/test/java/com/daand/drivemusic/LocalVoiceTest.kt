package com.daand.drivemusic

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.sin

/** George and Daan: what reaches them, and that the phone's own voice takes over whatever goes wrong. */
@RunWith(RobolectricTestRunner::class)
class LocalVoiceTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val real = LocalVoice.maker
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())
    private var made = 0
    private var seconds: (String) -> Double = { it.length / 14.0 }

    @Before
    fun aVoiceOnThePhone() {
        DriveLog.init(ctx); DriveLog.clear()
        for (s in listOf(GeorgeStore to 294_783_298L, DaanStore to 125_247_496L)) RandomAccessFile(s.first.file(ctx), "rw").use { it.setLength(s.second) }
        LocalVoice.maker = { _, voice, rate -> made++; asked += "$voice at $rate"; object : LocalVoice.Engine {
            override fun say(sentence: String): FloatArray { asked += sentence; return FloatArray((seconds(sentence) * SpokenAudio.HZ).toInt()) { 0.1f * sin(it * 0.05f) } }
            override fun cancel() {}
            override fun close() {}
        } }
    }

    @After
    fun tidy() { LocalVoice.worker.submit { }.get(); LocalVoice.maker = real; Prefs(ctx).speechRate = 0.95f; File(ctx.cacheDir, "spoken").deleteRecursively(); LocalVoice.forgetCrashes(ctx) }

    private fun say(text: String, dutch: Boolean): String {
        var ended = false
        Greeter(ctx).speak(text, dutch) { ended = true }
        val start = System.nanoTime()
        while (!ended && System.nanoTime() - start < 15e9) { Thread.sleep(10); shadowOf(Looper.getMainLooper()).idle(); if ("phone voice instead" in log()) break }
        assertTrue("neither voice finished", ended || "phone voice instead" in log())
        return log()
    }
    private fun log() = DriveLog.readAll()

    @Test
    fun theRightVoiceSaysEverySentenceAndKeepsIt() {
        // A speed of its own per test: the engine is kept between two speeches.
        Prefs(ctx).speechRate = 0.81f
        val log = say("Fuel for 60 kilometres. The oil is ready, sir.", dutch = false)
        assertEquals(listOf("bm_george at 0.81", "Fuel for 60 kilometres: The oil is ready, sir."), asked.toList())
        assertTrue(log, "voice George" in log && "spoken" in log)
        assertFalse("never what was said", "Fuel" in log || "oil" in log)
        say("Fuel for 60 kilometres. The oil is ready, sir.", dutch = false)
        assertEquals("kept from the first time", 2, asked.size)
        say("Nog 60 kilometer, voor € 2,40.", dutch = true)
        assertEquals(listOf("daan at 0.81", "Nog zestig kilometer, voor twee euro veertig."), asked.drop(2))
    }

    @Test
    fun aRushedLineIsSlowedDownWithoutMakingItTwice() {
        Prefs(ctx).speechRate = 0.8f
        seconds = { it.length / 24.0 }
        val log = say("Ik laat u weer verder genieten.", dutch = true)
        assertEquals(listOf("Ik laat u weer verder genieten."), asked.filter { "at" !in it.split(" ") })
        assertTrue(log, "spoken" in log)
    }

    @Test
    fun thePhoneVoiceTakesOverWhenItFails() {
        Prefs(ctx).speechRate = 0.82f
        seconds = { if ("second" in it) 30.0 else 1.5 }        // the voice lost the thread
        val log = say("The first line! The second line! The third line!", dutch = false)
        assertTrue(log, "George couldn't (what came out is not the sentence) - phone voice instead" in log)
        assertEquals("nothing is made after that", listOf("The first line!", "The second line!"), asked.drop(1))
        assertTrue("a voice that failed is not one that crashed", LocalVoice.ready(ctx, Prefs(ctx), false))
    }

    @Test
    fun offAfterTwoCrashesUntilYouAskAgain() {
        val p = Prefs(ctx)
        assertTrue(LocalVoice.ready(ctx, p, false))
        val mark = File(ctx.filesDir, "voice-trying-${ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode}")
        mark.writeBytes(ByteArray(1)); assertTrue(LocalVoice.ready(ctx, p, false))
        mark.writeBytes(ByteArray(2)); assertFalse(LocalVoice.ready(ctx, p, false))
        LocalVoice.forgetCrashes(ctx); assertTrue(LocalVoice.ready(ctx, p, false))
        p.localVoice = false; assertFalse(LocalVoice.ready(ctx, p, false))
    }

    /** George takes as long over one word as over 65 letters, so short sentences go together; ? and ! the library always cuts. */
    @Test
    fun shortSentencesGoToGeorgeTogether() {
        assertEquals(listOf("Good afternoon, sir: The car is warm: Shall we?", "Yes!", "Good."),
            SpeechText.forVoice("Good afternoon, sir. The car is warm. Shall we? Yes! Good.", dutch = false))
        val long = "The road is clear all the way back to your house tonight."
        assertEquals("not more than fits", listOf(long, long), SpeechText.forVoice("$long $long", dutch = false))
        assertEquals("a number is longer than it looks", 2, SpeechText.forVoice("The cheapest is 2.09, 12 kilometres on. Range 480 kilometres.", dutch = false).size)
        assertEquals("Daan takes longer over longer lines", listOf("Goedemiddag.", "De auto is warm."), SpeechText.forVoice("Goedemiddag. De auto is warm.", dutch = true))
    }

    /** The second sentence takes far longer to make than the first one lasts. */
    @Test
    fun heDoesNotFallSilentHalfway() {
        Prefs(ctx).speechRate = 0.84f
        LocalVoice.maker = { _, _, _ -> object : LocalVoice.Engine {
            override fun say(sentence: String): FloatArray { Thread.sleep(150); org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1_200)); return FloatArray((sentence.length / 14.0 * SpokenAudio.HZ).toInt()) { 0.1f * sin(it * 0.05f) } }
            override fun cancel() {}
            override fun close() {}
        } }
        val log = say("Good afternoon! The car is warm and the music is ready. Shall we?", dutch = false)
        val first = Regex("first sound after (\\d+) ms").find(log)!!.groupValues[1].toInt()
        assertTrue("waits for the second: $first ms", first >= 2_300)
    }

    @Test
    fun cuttingItShortEndsItOnce() {
        Prefs(ctx).speechRate = 0.83f
        var ended = 0
        val g = Greeter(ctx)
        g.speak("One line. Two lines. Three lines.", dutch = false) { ended++ }
        g.stop("test"); g.stop("again")
        repeat(30) { Thread.sleep(10); shadowOf(Looper.getMainLooper()).idle() }
        assertEquals(1, ended); assertFalse(Voice.speaking)
    }

    @Test
    fun onlyFromWhereTheVoicesLive() {
        for (ok in listOf("https://huggingface.co/x", "https://us.aws.cdn.hf.co/x")) assertTrue(ok, GeorgeStore.mayFetch(ok))
        for (no in listOf("http://huggingface.co/x", "https://evilhf.co/x", "https://github.com/x", "https://huggingface.co.evil.com/x", "nonsense")) assertFalse(no, GeorgeStore.mayFetch(no))
    }
}
