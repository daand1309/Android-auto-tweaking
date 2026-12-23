package com.daand.drivemusic

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import com.daand.drivemusic.roads.MapPackStore
import com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The natural voices, on the phone itself (owner, 23 Dec 2026: "George is the best, Daan is also good"): George speaks English
 * (Kokoro-82M, Apache 2.0), Daan Dutch (Kyutai's Pocket TTS, CC BY 4.0), both run by Google's MediaPipe. Nothing leaves the
 * phone; each voice is one file, fetched once over Wi-Fi from Hugging Face at a fixed version ([VoiceStore]).
 *
 * A sentence is made once and kept as sound, so what is said often starts at once. Making one takes a second or more and up to
 * 1 GB of memory, so the voice is loaded when it is needed and let go [KEEP_MS] later. Anything that goes wrong is thrown at
 * [Greeter], which lets the phone's own voice say it.
 */
object LocalVoice {
    /** What makes the sound; the tests put their own in its place. */
    interface Engine : AutoCloseable { fun say(sentence: String): FloatArray; fun cancel() }

    private const val KEEP_MS = 20_000L
    private const val CACHE_BYTES = 40L * 1024 * 1024
    /** Killed this often in a row while making sound: leave it until it is switched on again or a new version comes. */
    private const val CRASHES = 2

    internal val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "local-voice") }
    @Volatile private var engine: Engine? = null
    private var engineKey = ""
    private var letGo: ScheduledFuture<*>? = null

    @androidx.annotation.VisibleForTesting
    internal var maker: (File, String, Float) -> Engine = { f, voice, rate -> Tts(f, voice, rate) }

    fun store(dutch: Boolean): VoiceStore = if (dutch) DaanStore else GeorgeStore

    /** Will the natural voice speak this language now? */
    fun ready(ctx: Context, p: Prefs, dutch: Boolean) = p.localVoice && store(dutch).installed(ctx) != null && !crashed(ctx)

    // ---- the phone killed the app while a voice was at work (too little memory, a fault in the engine)
    private fun trying(ctx: Context) = File(ctx.filesDir, "voice-trying-${ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode}")
    fun crashed(ctx: Context) = trying(ctx).length() >= CRASHES
    fun forgetCrashes(ctx: Context) { ctx.filesDir.listFiles { f -> f.name.startsWith("voice-trying-") }?.forEach { it.delete() } }

    private fun cacheFile(ctx: Context, sentence: String, key: String): File {
        val name = MessageDigest.getInstance("SHA-256").digest("$key|$sentence".toByteArray()).take(16).joinToString("") { "%02x".format(it) }
        return File(File(ctx.cacheDir, "spoken").apply { mkdirs() }, "$name.pcm")
    }

    private fun kept(ctx: Context, p: Prefs, st: VoiceStore, sentence: String) =
        cacheFile(ctx, sentence, "2|${st.voice}|${st.sha.take(8)}|%.2f".format(java.util.Locale.ROOT, p.speechRate))

    /** How long the last piece took to make for its [size]; a guess until this phone has made one. */
    @Volatile private var took = 0f
    private val perSize = floatArrayOf(3f, 0.1f)        // George, Daan

    /** What making it costs: George takes as long over one word as over a full piece (a longer line is cut in two), Daan longer over more. */
    private fun size(dutch: Boolean, sentence: String) = SpeechText.letters(sentence).coerceAtLeast(1).let { if (dutch) it else (it + SpeechText.PIECE - 1) / SpeechText.PIECE }

    /** About how many seconds making [sentence] will take, and how many it will last ([SpokenAudio.lasts]). */
    internal fun guess(ctx: Context, p: Prefs, dutch: Boolean, sentence: String): Pair<Float, Float> {
        // A fifth more than last time: a warm or busy phone is slower.
        val making = if (kept(ctx, p, store(dutch), sentence).exists()) 0f else 1.2f * perSize[if (dutch) 1 else 0] * size(dutch, sentence)
        return making to SpeechText.letters(sentence) / (16f * p.speechRate)
    }

    /** One [sentence] (from [SpeechText.forVoice]) as sound, kept from before or made now. On [worker] only; throws if it can't be made. */
    internal fun sound(ctx: Context, p: Prefs, dutch: Boolean, sentence: String): ShortArray {
        val st = store(dutch)
        val f = kept(ctx, p, st, sentence)
        if (f.exists()) runCatching {
            val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            f.setLastModified(System.currentTimeMillis())
            return ShortArray(b.remaining()).also(b::get)
        }
        val t0 = SystemClock.elapsedRealtime()
        var pcm = make(ctx, st, sentence, p.speechRate)
        SpokenAudio.rushed(pcm, sentence, p.speechRate)?.let { pcm = SpokenAudio.slower(pcm, it) }
        // How fast this phone is, never what was said.
        DriveLog.log("VOICE: ${st.voice} made %.1f s of speech in %.1f s (%.1f without loading)".format(java.util.Locale.ROOT, SpokenAudio.seconds(pcm), (SystemClock.elapsedRealtime() - t0) / 1000.0, took))
        val b = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN); b.asShortBuffer().put(pcm)
        val part = File(f.path + ".part")
        runCatching { part.writeBytes(b.array()); part.renameTo(f); trim(f.parentFile!!) }
        return pcm
    }

    private fun make(ctx: Context, st: VoiceStore, sentence: String, rate: Float): ShortArray {
        val mark = trying(ctx)
        mark.appendBytes(byteArrayOf(1))
        val made = try {
            letGo?.cancel(false)
            if (engine == null || engineKey != "${st.voice} $rate") {
                close()
                enoughMemory(ctx, st)
                engine = maker(st.file(ctx), st.voice, rate); engineKey = "${st.voice} $rate"
            }
            val t0 = SystemClock.elapsedRealtime()
            engine!!.say(sentence).also {
                took = (SystemClock.elapsedRealtime() - t0) / 1000f
                val dutch = st === DaanStore; perSize[if (dutch) 1 else 0] = took / size(dutch, sentence)
            }
        } finally {
            mark.delete()       // still alive: whatever went wrong was not a crash
            letGo = worker.schedule({ close() }, KEEP_MS, TimeUnit.MILLISECONDS)
        }
        return SpokenAudio.ready(made, sentence) ?: throw IOException("what came out is not the sentence")
    }

    private fun close() { runCatching { engine?.close() }; engine = null }

    /** Stops the sentence being made (from any thread): [sound] then throws. */
    internal fun cancel() { runCatching { engine?.cancel() } }

    /** Leave the music app its memory: better the phone's own voice than silence from both. */
    private fun enoughMemory(ctx: Context, st: VoiceStore) {
        val m = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val free = (m.availMem - m.threshold) / (1024 * 1024)
        if (m.totalMem > 0 && free < st.needsMb) throw IOException("$free MB of memory free, ${st.voice} needs ${st.needsMb}")
    }

    private fun trim(dir: File) {
        val all = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        var sum = 0L
        for (f in all) { sum += f.length(); if (sum > CACHE_BYTES) f.delete() }
    }

    /** Makes what is said at almost every drive ahead of time, so it starts at once. Not during a drive. */
    fun prepare(ctx: Context) {
        val app = ctx.applicationContext; val p = Prefs(app); val dutch = p.greetingDutch
        if (!ready(app, p, dutch)) return
        val said = listOf(GreetingText.oneLine(dutch, java.util.Calendar.getInstance()),
            com.daand.drivemusic.obd.CarAlerts.message(com.daand.drivemusic.obd.CarAlerts.Alert(com.daand.drivemusic.obd.CarAlerts.Kind.READY_TO_DRIVE, false), dutch, p.butler))
        // One task each: a line that has to be said now goes in between.
        for (s in said.flatMap { SpeechText.forVoice(it, dutch) }) worker.execute {
            if (DriveMonitorService.instance?.inDrive != true) try { sound(app, p, dutch, s) }
            catch (e: Throwable) { DriveLog.log("VOICE: not prepared (${e.message ?: e.javaClass.simpleName})") }
        }
    }

    private class Tts(file: File, voice: String, rate: Float) : Engine {
        private val tts = TextToSpeech.create(TextToSpeechOptions(
            baseOptions = BaseOptions.builder().setModelAssetPath(file.path).setDelegate(Delegate.CPU).build(), defaultVoiceId = voice, speakingRate = rate))
        private val how = SynthesisOptions(voiceId = voice)
        override fun say(sentence: String): FloatArray = tts.synthesize(sentence, how).let {
            check(it.sampleRateHz == SpokenAudio.HZ) { "made at ${it.sampleRateHz} Hz" }; it.samples
        }
        override fun cancel() = tts.cancel()
        override fun close() = tts.close()
    }
}

/** A voice's one file: which version of whose, and what it needs. */
abstract class VoiceStore(file: String, val who: String, private val dutch: Boolean, val voice: String, private val path: String, val sha: String,
                          private val bytes: Long, val needsMb: Int) : MapPackStore<File>(file, "$who's voice", "VOICE") {
    override val packUrl get() = "https://huggingface.co/litert-community/$path"
    override val pinned get() = sha
    override fun allowed(url: String) = runCatching { java.net.URL(url) }.getOrNull()?.let { u ->
        u.protocol == "https" && (u.host == "huggingface.co" || u.host.endsWith(".huggingface.co") || u.host.endsWith(".hf.co"))
    } == true
    @androidx.annotation.VisibleForTesting internal fun mayFetch(url: String) = allowed(url)
    override fun peek(f: File) = if (f.length() == bytes) 0 to bytes else null
    override fun openPack(f: File) = f.takeIf { peek(it) != null }
    /** Not before the app has greeted anyone: it is a big file for someone still looking round. */
    override fun wanted(p: Prefs) = p.localVoice && p.greetingDutch == dutch && p.lastGreetingAt > 0
    override fun checkedAt(p: Prefs) = p.voicesCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.voicesCheckedAt = at }
    override val autoInstall = true
    override fun arrived(ctx: Context) = LocalVoice.prepare(ctx)
}

object GeorgeStore : VoiceStore("voice-george.litertlm", "George", false, "bm_george",
    "Kokoro-82M/resolve/bdb0c6b9f81ad6622711236de0d1f1188b296fca/kokoro_int8_fp16.litertlm",
    "e7b931ee5d4b7104012a838c9eee240d19ea69cb3ca269041a3274f83dbb7fa1", 294_783_298L, 1000)

object DaanStore : VoiceStore("voice-daan.litertlm", "Daan", true, "daan",
    "pocket-tts/resolve/00c866f2397788f514ab6bbcb931be22afc3b58f/pocket_tts_nl_int8.litertlm",
    "e38af0d6b726c550548b0126c5563245d9ac563c6669b66af924a2b545b51387", 125_247_496L, 700)
