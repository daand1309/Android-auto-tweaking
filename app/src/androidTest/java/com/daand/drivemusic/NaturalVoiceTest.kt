package com.daand.drivemusic

import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.daand.drivemusic.roads.MapPackStore
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.SSLException

/** George and Daan for real: fetched, loaded and speaking on a device, with nothing reported to anyone. */
class NaturalVoiceTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).run { connectTimeout = 15_000; readTimeout = 15_000; try { responseCode } finally { disconnect() } }

    @Test
    fun theEngineCannotReportToGoogle() {
        assumeTrue("no internet here", runCatching { open("https://huggingface.co/robots.txt") }.getOrNull() == 200)
        try { fail("reached it: ${open("https://play.googleapis.com/log")}") } catch (e: SSLException) { /* nobody there is trusted */ }
    }

    @Test fun daanSpeaks() = speaks(true, "Er staat een file over 2 kilometer. Ongeveer 11 minuten.")
    @Test fun georgeSpeaks() = speaks(false, "The oil is ready, sir. Fuel for 60 kilometres.")

    private fun speaks(dutch: Boolean, text: String) {
        val store = LocalVoice.store(dutch); val p = Prefs(ctx)
        p.localVoice = true
        if (store.installed(ctx) == null) {
            store.download(ctx, allowMetered = true)
            val until = SystemClock.elapsedRealtime() + 180_000
            while (store.installed(ctx) == null && store.status(ctx) !is MapPackStore.Status.Failed && SystemClock.elapsedRealtime() < until) SystemClock.sleep(200)
        }
        assumeTrue("${store.who} couldn't be fetched: ${(store.status(ctx) as? MapPackStore.Status.Failed)?.why}", store.installed(ctx) != null)
        LocalVoice.worker.submit { }.get()
        DriveLog.clear()
        // Made without the time limit first: an emulator without a graphics chip shares its processors with two others.
        for (s in SpeechText.forVoice(text, dutch)) {
            val t0 = SystemClock.elapsedRealtime()
            val pcm = LocalVoice.worker.submit<ShortArray> { LocalVoice.sound(ctx, p, dutch, s) }.get(150, java.util.concurrent.TimeUnit.SECONDS)
            val pace = s.count { it.isLetterOrDigit() } / SpokenAudio.seconds(pcm)
            android.util.Log.i("NaturalVoiceTest", "${store.who}: %.1f s of speech in %d ms, %.0f letters a second".format(SpokenAudio.seconds(pcm), SystemClock.elapsedRealtime() - t0, pace))
            assertTrue("$pace letters a second is not that sentence", pace in 5.0..18.0)
            assertTrue("silence", pcm.maxOf { kotlin.math.abs(it.toInt()) } > 3_000)
        }
        var ended = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync { Greeter(ctx).speak(text, dutch) { ended = true } }
        val until = SystemClock.elapsedRealtime() + 70_000
        while (!ended && SystemClock.elapsedRealtime() < until) SystemClock.sleep(50)
        val log = DriveLog.readAll()
        android.util.Log.i("NaturalVoiceTest", log)
        assertTrue(log, "voice ${store.who}" in log && "GREETING: spoken" in log)
        assertTrue("not a crash", LocalVoice.ready(ctx, p, dutch))
    }
}
