package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*

/** The voice: style, premium voice, phone voices with samples, delivery, engine. Owns the live speech engine. */
@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class VoicePage(host: PageHost) : SettingsPage(host) {

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val packageManager get() = ctx.packageManager

    override fun onPause() = releaseVoiceEngine()

    override fun onDestroy() = handler.removeCallbacks(sampleRunnable)

    override fun render() {
        pageHeader(back = Page.GREETING)
        ensureVoiceEngine()
        val dutch = prefs.greetingDutch

        header("Style")
        row(
            styleCard("Sassy", "Cheeky one-liners", LineIcon.Kind.SPARK, !prefs.butler) { setStyle(butler = false) },
            styleCard("Butler", if (dutch) "Refined, polite (u)" else "Refined, British", LineIcon.Kind.HAT, prefs.butler) { setStyle(butler = true) },
        )
        button(if (Voice.speaking) "Stop" else "Hear a full greeting", accent = true) { previewVoice() }

        premiumVoiceSection(dutch)

        header(if (prefs.cloudVoiceOn) "Phone voice (fallback)" else "Voice")
        if (!voiceTtsReady) {
            text("Loading voices…")
        } else if (voiceList.isEmpty()) {
            text("No ${if (dutch) "Dutch" else "English"} voices installed on this phone.")
        } else {
            val accents = voiceList.map { VoicePicker.accent(it) }.distinct().sortedBy { if (it == "GB") "" else it }
            if (accents.size > 1) accentChips(listOf("") + accents)
            val names = VoicePicker.friendlyNames(voiceList)
            voiceRow("Automatic", if (prefs.butler && !dutch) "Best British voice for the butler" else "Best voice on this phone",
                prefs.voiceName.isBlank(), playing = samplePlaying == AUTO_SAMPLE,
                onPlay = { playSample(null, automatic = true) }) {
                prefs.voiceName = ""
                DriveLog.log("Setting changed: voice = automatic")
                host.refresh(); playSample(null, automatic = true)
            }
            voiceList.filter { accentFilter.isEmpty() || VoicePicker.accent(it) == accentFilter }
                .sortedWith(compareBy<android.speech.tts.Voice> { if (VoicePicker.offline(it)) 0 else 1 }
                    .thenByDescending { it.quality }.thenBy { names[it.name]?.first })
                .forEach { v ->
                    val (title, details) = names[v.name] ?: (v.name to "")
                    voiceRow(title, details, prefs.voiceName == v.name, playing = samplePlaying == v.name,
                        onPlay = { playSample(v) }) {
                        prefs.voiceName = v.name
                        DriveLog.log("Setting changed: voice = ${v.name}")
                        host.refresh(); playSample(v)
                    }
                }
            if (!dutch && voiceList.none { VoicePicker.accent(it) == "GB" }) {
                // No second button here: "Download more voices" below opens the very same screen.
                text("No British voice on this phone yet - \"Download more voices\" below adds one " +
                    "(English (United Kingdom)).")
            }
        }

        header("Delivery")
        stepper("Speed", "%.2fx".format(prefs.speechRate),
            { prefs.speechRate = (prefs.speechRate - 0.05f).coerceAtLeast(0.6f); sampleSoon() },
            { prefs.speechRate = (prefs.speechRate + 0.05f).coerceAtMost(1.4f); sampleSoon() })
        stepper("Pitch", "%.2f".format(prefs.speechPitch),
            { prefs.speechPitch = (prefs.speechPitch - 0.05f).coerceAtLeast(0.6f); sampleSoon() },
            { prefs.speechPitch = (prefs.speechPitch + 0.05f).coerceAtMost(1.4f); sampleSoon() })
        stepperLike("Say my name as: ${prefs.namePronunciation.ifBlank { "as written" }}", "Change") { askPronunciation() }

        header("Engine & downloads")
        if (voiceEngines.size > 1) stepperLike("Voice engine: ${voiceEngines.firstOrNull { it.name == prefs.ttsEngine }?.label ?: "automatic"}", "Change") { pickEngine(voiceEngines) }
        if (!MusicApps.isInstalled(packageManager, VoicePicker.GOOGLE_TTS)) {
            button("Get a better voice (Google)") {
                try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${VoicePicker.GOOGLE_TTS}"))) }
                catch (e: Exception) { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${VoicePicker.GOOGLE_TTS}"))) }
            }
        }
        button("Download more voices") { openTtsSettings() }
        text("Tip: voices marked \"works offline\" keep working without signal.")
    }


    private fun openTtsSettings() {
        try { ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS")) } catch (e: Exception) { host.toast("Settings → General management → Text-to-speech") }
    }

    // ---------------------------------------------------------------- voice page: live engine + samples


    /** One speech engine while the Voice page is open, so ▶ plays instantly. Released when you leave. */
    private var voiceTts: android.speech.tts.TextToSpeech? = null
    private var voiceTtsReady = false
    private var voiceList: List<android.speech.tts.Voice> = emptyList()
    private var voiceEngines: List<android.speech.tts.TextToSpeech.EngineInfo> = emptyList()
    private var accentFilter = ""
    /** Which voice's sample is playing right now ("automatic" for the automatic row), so ▶ can become ⏹. */
    private var samplePlaying: String? = null
    private val sampleRunnable = Runnable { playSample(null, automatic = prefs.voiceName.isBlank()) }

    private fun ensureVoiceEngine() {
        if (voiceTts != null) return
        voiceTtsReady = false
        val onInit = android.speech.tts.TextToSpeech.OnInitListener { status ->
            ctx.runOnUiThread {
                val e = voiceTts ?: return@runOnUiThread
                if (status != android.speech.tts.TextToSpeech.SUCCESS) {
                    host.toast("No text-to-speech engine found"); releaseVoiceEngine(); return@runOnUiThread
                }
                voiceList = try { VoicePicker.usable(e.voices.orEmpty(), prefs.greetingDutch) } catch (_: Exception) { emptyList() }
                voiceEngines = try { e.engines } catch (_: Exception) { emptyList() }
                if (accentFilter.isNotEmpty() && voiceList.none { VoicePicker.accent(it) == accentFilter }) accentFilter = ""
                e.setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                e.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { if (id == SAMPLE_ID) ctx.runOnUiThread { samplePlaying = null; refreshIfOn(Page.VOICE) } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { if (id == SAMPLE_ID) ctx.runOnUiThread { samplePlaying = null; refreshIfOn(Page.VOICE) } }
                    override fun onError(id: String?, code: Int) { if (id == SAMPLE_ID) ctx.runOnUiThread { samplePlaying = null; refreshIfOn(Page.VOICE) } }
                })
                voiceTtsReady = true
                if (host.page == Page.VOICE) host.refresh()
            }
        }
        val engineName = VoicePicker.preferredEngine(ctx, prefs.ttsEngine)
        voiceTts = try {
            if (engineName != null) android.speech.tts.TextToSpeech(ctx, onInit, engineName)
            else android.speech.tts.TextToSpeech(ctx, onInit)
        } catch (e: Exception) { null }
    }

    fun releaseVoiceEngine() {
        handler.removeCallbacks(sampleRunnable)
        voiceTts?.let { runCatching { it.stop(); it.shutdown() } }
        voiceTts = null
        voiceTtsReady = false
        samplePlaying = null
    }

    /**
     * A short line in [voice] (or the automatic choice) with the current speed and pitch. Tapping the
     * one that's already playing stops it, so you're never stuck waiting for a sample to finish.
     */
    /** Silences a voice that is only being tried out (the rows on the Voice page). */
    fun stopVoiceSample() {
        runCatching { voiceTts?.stop() }
        samplePlaying = null
    }

    private fun playSample(voice: android.speech.tts.Voice?, automatic: Boolean = false) {
        val e = voiceTts ?: return
        if (!voiceTtsReady) return
        val dutch = prefs.greetingDutch
        val v = voice
            ?: (if (!automatic) voiceList.firstOrNull { it.name == prefs.voiceName } else null)
            ?: (if (prefs.butler && !dutch) VoicePicker.butlerVoice(voiceList) else null)
            ?: VoicePicker.best(voiceList, dutch)
        val id = if (automatic || v == null) AUTO_SAMPLE else v.name
        if (samplePlaying == id) {          // same one again: that's a stop
            runCatching { e.stop() }
            samplePlaying = null
            refreshIfOn(Page.VOICE)
            return
        }
        // Trying a voice while the full greeting is talking would play both at once.
        if (Voice.speaking) Voice.stop("you tried a different voice")
        try {
            if (v != null) e.voice = v else e.language = VoicePicker.localeFor(dutch)
            e.setSpeechRate(prefs.speechRate)
            e.setPitch(prefs.speechPitch)
            samplePlaying = id
            if (host.page == Page.VOICE) host.refresh()
            if (e.speak(shortSample(), android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, SAMPLE_ID) != android.speech.tts.TextToSpeech.SUCCESS) {
                samplePlaying = null
                refreshIfOn(Page.VOICE)
            }
        } catch (ex: Exception) {
            samplePlaying = null
            host.toast("Couldn't play that voice: ${ex.message}")
        }
    }

    /** Speed/pitch taps: play a sample once you stop tapping. */
    private fun sampleSoon() {
        handler.removeCallbacks(sampleRunnable)
        handler.postDelayed(sampleRunnable, 600)
    }

    private fun shortSample(): String {
        val dutch = prefs.greetingDutch
        val name = SpeechText.spokenName(prefs.namePronunciation.ifBlank { prefs.greetingName }, dutch)
        val hello = GreetingText.timeGreeting(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY), dutch)
        val who = if (name.isNotBlank()) ", $name" else ""
        return when {
            prefs.butler && dutch -> "$hello$who. Uw auto staat klaar, meneer, wanneer u maar wilt."
            prefs.butler -> "$hello$who. Your car is ready whenever you are, sir. Do take your time. I shan't."
            dutch -> "$hello$who. Zo klink ik in de auto."
            else -> "$hello$who. This is how I'll sound in the car."
        }
    }

    private fun setStyle(butler: Boolean) {
        val wasButler = prefs.butler
        prefs.greetingStyle = if (butler) "butler" else "sassy"
        if (butler && !wasButler) {
            if (!prefs.greetingDutch) {
                val v = if (voiceTtsReady) VoicePicker.butlerVoice(voiceList) else null
                when {
                    v != null -> {
                        prefs.voiceName = v.name
                        host.toast("Butler voice: ${VoicePicker.friendlyNames(voiceList)[v.name]?.first ?: v.name}")
                    }
                    voiceTtsReady -> host.toast("No British voice installed yet - see 'Get British voices' below")
                }
            }
            // A touch slower and lower: calm and composed.
            prefs.speechRate = 0.9f
            prefs.speechPitch = 0.9f
        } else if (!butler && wasButler) {
            prefs.speechRate = 0.95f
            prefs.speechPitch = 1.0f
        }
        DriveLog.log("Setting changed: greeting style = ${prefs.greetingStyle}")
        host.refresh()
        playSample(null, automatic = prefs.voiceName.isBlank())
    }

    private fun styleCard(title: String, subtitle: String, icon: LineIcon.Kind, selected: Boolean, onClick: () -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = Style.button(if (selected) Style.HIGHLIGHT else Style.SURFACE, dp(Style.R_CARD).toFloat())
        setPadding(dp(14), dp(14), dp(14), dp(14))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0, dp(6), dp(6), 0) }
        isClickable = true
        setOnClickListener { onClick() }
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(Ui.icon(ctx, icon, 24, Style.TEXT),
                LinearLayout.LayoutParams(dp(24), dp(24)).apply { setMargins(0, 0, dp(10), 0) })
            addView(TextView(ctx).apply {
                text = title; textSize = 17f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (selected) addView(Ui.icon(ctx, LineIcon.Kind.CHECK, 20, Style.PRIMARY),
                LinearLayout.LayoutParams(dp(20), dp(20)))
        })
        addView(TextView(ctx).apply { text = subtitle; textSize = 13f; setTextColor(Style.TEXT2) })
    }

    private fun accentChips(accents: List<String>) {
        val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        accents.forEach { acc ->
            val selected = accentFilter == acc
            bar.addView(TextView(ctx).apply {
                text = if (acc.isEmpty()) "All" else VoicePicker.accentName(acc)
                textSize = 14f; setTextColor(if (selected) Style.ON_PRIMARY else Style.TEXT)
                background = Style.button(if (selected) Style.PRIMARY else Style.SURFACE2, dp(18).toFloat())
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { setMargins(0, 0, dp(8), 0) }
                setOnClickListener { accentFilter = acc; host.refresh() }
            })
        }
        root.addView(android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(bar)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(6) }
        })
    }

    /** A voice: tap the row to choose it, ▶ to just listen. */
    private fun voiceRow(title: String, details: String, selected: Boolean, playing: Boolean, onPlay: () -> Unit, onSelect: () -> Unit) =
        root.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = Style.button(if (selected) Style.HIGHLIGHT else Style.SURFACE, dp(Style.R_CARD).toFloat())
            setPadding(dp(16), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
            isClickable = true
            setOnClickListener { onSelect() }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(TextView(ctx).apply {
                        text = title; textSize = 16f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT)
                    })
                    if (selected) addView(Ui.icon(ctx, LineIcon.Kind.CHECK, 20, Style.PRIMARY),
                        LinearLayout.LayoutParams(dp(20), dp(20)).apply { setMargins(dp(8), 0, 0, 0) })
                })
                if (details.isNotBlank()) addView(TextView(ctx).apply {
                    text = details; textSize = 13f; setTextColor(Style.TEXT2); setPadding(0, dp(2), 0, 0)
                })
            })
            // Play icon (not the ▶ character, which some phones draw as a coloured emoji). Its corners
            // follow the card's: inner radius = outer radius - padding.
            addView(android.widget.ImageButton(ctx).apply {
                setImageResource(if (playing) R.drawable.ic_answer_no else R.drawable.ic_play); imageTintList = Style.tint(Style.TEXT)
                contentDescription = if (playing) "Stop" else "Listen"
                background = Style.button(Style.SURFACE2, dp(Style.R_CARD - 10).toFloat())
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(48))
                setOnClickListener { onPlay() }
                Feel.press(this, 0.9f)
            })
        })

    fun askPronunciation() = host.askText(
        "How should the name sound?",
        "e.g. Mister Dik-hof (leave empty to use the name)",
        prefs.namePronunciation
    ) {
        prefs.namePronunciation = it
        host.refresh()
        playSample(null, automatic = prefs.voiceName.isBlank())
    }

    /** The optional premium butler voice (Microsoft Azure, free tier). */
    private fun premiumVoiceSection(dutch: Boolean) {
        header("Premium voice (free)")
        switch("Posh premium voice (Microsoft Azure)", prefs.cloudVoiceOn) {
            prefs.cloudVoiceOn = it
            DriveLog.log("Setting changed: premium voice = ${if (it) "on" else "off"}")
            host.refresh()
        }
        if (!prefs.cloudVoiceOn) {
            // The privacy point comes first: long texts fold to their first sentence.
            text("A much more natural voice from Microsoft - the spoken text (incl. your name and the weather) goes to " +
                "Microsoft. Free: Microsoft's free allowance is 500,000 characters a month; a greeting is ~300. Needs a " +
                "free Azure account and internet; without signal the phone voice speaks.")
            return
        }
        val key = prefs.azureKey
        stepperLike("Azure key: " + (if (key.isBlank()) "not set" else "••••" + key.takeLast(4)), if (key.isBlank()) "Paste" else "Change") {
            host.askText("Azure Speech key", "Key 1 from your Speech resource", "") { input ->
                val k = input.filter { it.isLetterOrDigit() }
                if (k.length < 20) { host.toast("That doesn't look like a key"); return@askText }
                prefs.azureKey = k
                DriveLog.log("Setting changed: premium voice key set")   // never the key itself
                host.refresh()
            }
        }
        stepperLike("Region: ${prefs.azureRegion}", "Change") {
            host.askText("Azure region", "As shown on your Speech resource, e.g. westeurope", prefs.azureRegion) { input ->
                val r = CloudVoice.region(input)
                if (r == null) host.toast("Type the region, e.g. westeurope") else { prefs.azureRegion = r; host.refresh() }
            }
        }
        stepperLike("Voice: " + (if (dutch) "Maarten (Dutch)" else CloudVoice.BRITISH_VOICES[CloudVoice.voiceFor(prefs, false)]), if (dutch) "" else "Choose") {
            if (dutch) return@stepperLike
            val ids = CloudVoice.BRITISH_VOICES.keys.toList()
            AlertDialog.Builder(ctx).setTitle("British voice")
                .setItems(ids.map { CloudVoice.BRITISH_VOICES[it] }.toTypedArray()) { _, i ->
                    prefs.azureVoice = ids[i]; host.refresh()
                    Greeter(ctx).speak(sampleButlerLine(), false) {}
                }.show()
        }
        button("Hear the premium voice") {
            host.toast("Speaking... turn up the media volume")
            Greeter(ctx).speak(if (dutch) "Goedemiddag, meneer. Alles staat voor u klaar." else sampleButlerLine(), dutch) {}
        }
        val used = CloudVoice.usedThisMonth(prefs)
        text("Free allowance this month: %,d of %,d characters used (about %d greetings left). At the limit the phone voice takes over until next month - it never costs anything."
            .format(java.util.Locale.ROOT, used, CloudVoice.MONTHLY_CAP, (CloudVoice.MONTHLY_CAP - used) / 400))
        if (key.isBlank()) text("Set up (5 minutes, free):\n" +
            "1. portal.azure.com → Create a resource → Speech (Azure AI services).\n" +
            "2. Pricing tier: Free F0 - the free tier can't be charged. Region: West Europe.\n" +
            "3. Open it → Keys and Endpoint → copy Key 1 → Paste above.")
    }

    private fun sampleButlerLine() = "Good afternoon, sir. The car is warm, the music is ready, and the weather is behaving itself. Shall we?"

    private fun previewVoice() {
        if (Voice.speaking) { Voice.stop("you pressed stop"); refreshIfOn(Page.VOICE); return }
        stopVoiceSample()
        host.toast("Speaking... turn up the media volume")
        WelcomeAnnouncer.run(ctx, DriveMonitorService.instance?.currentSong(), recordAsGreeted = false) {
            refreshIfOn(Page.VOICE)
        }
    }

    /** Re-draw one page if that's the one on screen (used by callbacks that arrive later). */
    private fun refreshIfOn(which: Page) {
        if (!ctx.isDestroyed && host.page == which) host.refresh()
    }

    private fun pickEngine(engines: List<android.speech.tts.TextToSpeech.EngineInfo>) {
        val labels = listOf("Automatic (Google if installed)") + engines.map { it.label }
        AlertDialog.Builder(ctx)
            .setTitle("Voice engine")
            .setItems(labels.toTypedArray()) { _, i ->
                prefs.ttsEngine = if (i == 0) "" else engines[i - 1].name
                prefs.voiceName = ""  // voices belong to an engine
                DriveLog.log("Setting changed: voice engine = ${prefs.ttsEngine.ifBlank { "automatic" }}")
                releaseVoiceEngine()  // reload the voice list from the new engine
                host.refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object {
        /** Utterance id for a voice sample on the Voice page. */
        private const val SAMPLE_ID = "sample"
        /** Key for the "Automatic" row (it has no voice name of its own). */
        private const val AUTO_SAMPLE = "auto"
    }
}
