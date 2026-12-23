package com.daand.drivemusic.ui.pages

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import com.daand.drivemusic.*
import com.daand.drivemusic.ui.Sheet

/** The welcome: switches, name, birthday, weather place, news and the follow-a-story question. */
@SuppressLint("SetTextI18n")
class GreetingPage(host: PageHost) : SettingsPage(host) {

    override fun render() {
        pageHeader()
        switch("Welcome me when the car connects", prefs.greetingEnabled, LineIcon.Kind.MIC) { prefs.greetingEnabled = it; host.refresh() }
        if (!prefs.greetingEnabled) {
            text("Off. When it's on, the car connecting is the cue: a short spoken welcome with the time of day, " +
                "the weather, and anything the car wants to tell you.")
            return
        }
        button(if (Voice.speaking) "Stop" else "Test greeting", accent = true) {
            if (Voice.speaking) Voice.stop("you pressed stop")
            else {
                host.stopVoiceSample()
                host.toast("Speaking...")
                WelcomeAnnouncer.run(ctx, DriveMonitorService.instance?.currentSong(), recordAsGreeted = false) {
                    refreshIfOn(Page.GREETING)
                }
            }
            refreshIfOn(Page.GREETING)
        }
        header("What it says")
        val oneLine = prefs.greetingOneLine
        switch("Just say \"${if (prefs.greetingDutch) "Je bijrijder is geladen" else "Co-driver loaded"}\"", oneLine, LineIcon.Kind.CLOCK,
            help = "Then the music. After a cold start you hear when the oil is ready, if you haven't driven off by then. " +
                "A birthday, a holiday or something the car needs (service, APK, an early warning) is still told.\n" +
                "Off: the welcome with your name, the weather and the first song.") { prefs.greetingOneLine = it; host.refresh() }
        setting("Your name", prefs.greetingName.ifBlank { "not set" }, icon = LineIcon.Kind.PERSON) { askName() }
        setting("Birthday", prefs.birthday.ifBlank { "none" }, icon = LineIcon.Kind.CALENDAR) { askBirthday() }
        if (!oneLine) {
            switch("Short greeting (about 20 seconds)", prefs.greetingShort, LineIcon.Kind.CLOCK) { prefs.greetingShort = it; host.refresh() }
            switch("Say which song plays first", prefs.announceSong, LineIcon.Kind.MUSIC) { prefs.announceSong = it }
        }

        header("Weather")
        switch(if (oneLine) "Look up the weather (Home, icy roads)" else "Weather in the greeting", prefs.weatherEnabled, LineIcon.Kind.CLOUD) { prefs.weatherEnabled = it; host.refresh() }
        if (prefs.weatherEnabled && !oneLine) switch("Ask before the forecast (green / red)", prefs.weatherAsk, LineIcon.Kind.HELP) { prefs.weatherAsk = it }
        if (prefs.weatherEnabled) {
            if (!oneLine) switch("Road conditions too", prefs.roadConditionsEnabled, LineIcon.Kind.WARN) { prefs.roadConditionsEnabled = it }
            val place = when {
                prefs.weatherPlace.isNotBlank() -> prefs.weatherPlace
                !prefs.weatherLat.isNaN() -> "your location"
                else -> "not set"
            }
            setting("Location", place, icon = LineIcon.Kind.PIN) {
                Sheet(ctx, "Weather location").item("Use my location", icon = LineIcon.Kind.PIN) { useMyLocation() }
                    .item("Type a city", icon = LineIcon.Kind.SEARCH) { askCity() }.show()
            }
            if (needsTown()) warnCard("No town set and no location permission, so the weather would be silent.",
                action = "Choose location") { useMyLocation() }
        }

        header("How it sounds")
        switch("Speak Dutch (Nederlands)", prefs.greetingDutch, LineIcon.Kind.SPEAKER) { prefs.greetingDutch = it; host.refresh() }
        navRow("Voice & style", (if (prefs.butler) "Butler" else "Sassy") + " · " +
            (if (LocalVoice.ready(ctx, prefs, prefs.greetingDutch)) LocalVoice.store(prefs.greetingDutch).who else if (prefs.voiceName.isBlank()) "automatic voice" else "your chosen voice"), LineIcon.Kind.HAT) { host.go(Page.VOICE) }

        header("During the drive")
        switch("Mention what matters on the way", prefs.remarks, LineIcon.Kind.MIC,
            help = "Said once, short, never during a call:\n" +
                "•  A traffic jam on your road (while Drive Mode shows the real road)\n" +
                "•  A door, the boot or the bonnet still open as you drive off\n" +
                "•  Dark and no lights on (needs the AUTO lights taught once: Diagnostics, Teach the car)\n" +
                "•  The cheapest fuel nearby, with the low fuel warning\n" +
                "•  A break after two hours at the wheel\n" +
                "•  Arriving: how far and what the fuel cost, and your lights if they are still on. That one comes from the phone " +
                "itself, as the car's sound is gone by then; not when the phone is on silent.") { prefs.remarks = it }
        switch("Tell me when the weather or roads change", prefs.updatesWeather, LineIcon.Kind.CLOUD) { prefs.updatesWeather = it }
        switch("Breaking news (only what matters)", prefs.updatesNews, LineIcon.Kind.BELL,
            help = "Checks every 10 minutes (first after ~8) and stays quiet unless something matters.\n" +
                "•  Weather: rain on its way (minutes ahead) or easing off, snow, ice, fog, strong gusts\n" +
                "•  News: alerts, disasters, closed motorways, big political news\n" +
                "•  Never: animals, sport, celebs - max 3 per drive, never during a call") { prefs.updatesNews = it }
        switch("Ask first, with 🟢 / 🔴 buttons", prefs.askBeforeUpdates, LineIcon.Kind.HELP) { prefs.askBeforeUpdates = it; host.refresh() }
        if (prefs.followActive) {
            val until = java.text.SimpleDateFormat("EEE d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(prefs.followUntil))
            setting("Following", "${prefs.followTopic} (until $until)", icon = LineIcon.Kind.STAR) { askFollowTopic() }
            button("Stop following", icon = LineIcon.Kind.CLOSE) {
                prefs.followTopic = ""; prefs.followUntil = 0L
                DriveLog.log("Setting changed: stopped following a story"); host.refresh()
            }
        } else {
            navRow("Follow a story", "New headlines about it from NU.nl and NOS during your drives (stops after 3 days)", LineIcon.Kind.STAR) { askFollowTopic() }
        }
        button(if (prefs.followActive) "Check for news now (incl. your story)" else "Check for news now", icon = LineIcon.Kind.REFRESH) { testDriveUpdate() }
        if (prefs.askBeforeUpdates) button("Try the question (🟢 / 🔴)", icon = LineIcon.Kind.PLAY) { tryUpdateQuestion() }
    }

    private fun askFollowTopic() = host.askText(
        "Follow a story",
        "Keywords, separated by commas - e.g. kabinet, coalitie, Jetten",
        prefs.followTopic.ifBlank { "kabinet, coalitie, Jetten" }
    ) { input ->
        val kws = News.keywords(input)
        if (kws.isEmpty()) {
            prefs.followTopic = ""; prefs.followUntil = 0L
        } else {
            prefs.followTopic = kws.joinToString(", ")
            prefs.followUntil = System.currentTimeMillis() + 3L * 24 * 60 * 60 * 1000
            host.toast("Following: ${prefs.followTopic}")
        }
        DriveLog.log("Setting changed: follow a story = '${prefs.followTopic}'")
        host.refresh()
    }

    /** Plays the "there is an update" question with a sample update, so you can try the buttons. */
    private fun tryUpdateQuestion() {
        // Never replace a real question from the drive (its update would silently never be read).
        if (UpdatePrompt.question != null || WelcomeAnnouncer.isBusy) { host.toast("Busy speaking - try again in a moment"); return }
        val dutch = prefs.greetingDutch
        val butler = prefs.butler
        val sample = DriveUpdates.compose(
            listOf(if (dutch) "Het is gaan regenen, dus de weg wordt nat." else "It has started to rain, so the roads will be wet."),
            null, dutch, butler, prefs.greetingName, withIntro = false)!!
        val question = DriveUpdates.askLine(dutch, butler)
        UpdatePrompt.open(ctx, if (dutch) "Test" else "Test", question)
        host.toast("Tap 🟢 or 🔴 in the notification (or open Drive Mode)")
        Greeter(ctx).speak(question, dutch) {
            UpdatePrompt.awaitAnswer(ctx) { yes ->
                Greeter(ctx).speak(if (yes) sample else DriveUpdates.declinedLine(dutch, butler), dutch) {}
            }
        }
    }

    /** Runs the news check now and reads out whatever passes the filter (or says nothing passed). */
    private var newsCheckRunning = false

    private fun testDriveUpdate() {
        if (newsCheckRunning) { host.toast("Already checking..."); return }
        newsCheckRunning = true
        host.toast("Checking the news...")
        Thread {
            val p = prefs
            val items = mutableListOf<News.Item>()
            var failed = 0
            items += News.fetchAll(p.greetingDutch, p.weatherPlace) { failed++ }
            val story = News.pick(items, System.currentTimeMillis(), emptyList())
            var followed: News.Item? = null
            var source = ""
            if (p.followActive) {
                val all = News.fetchFollow(p.greetingDutch) { failed++ }
                followed = News.pickFollowed(all, News.keywords(p.followTopic), System.currentTimeMillis(), emptyList())
                source = followed?.source ?: ""
                items += all
            }
            ctx.runOnUiThread {
                newsCheckRunning = false
                if (ctx.isDestroyed) return@runOnUiThread
                when {
                    items.isEmpty() && failed > 0 -> host.toast("Couldn't reach the news - no internet?")
                    story == null && followed == null -> host.toast("Checked ${items.size} headlines - nothing urgent enough to interrupt your music. 👍")
                    else -> {
                        val text = DriveUpdates.compose(emptyList(), story, p.greetingDutch, p.butler, p.greetingName,
                            followed = followed, source = source)!!
                        DriveLog.log("UPDATE (test): \"$text\"")
                        Greeter(ctx).speak(text, p.greetingDutch) {}
                    }
                }
            }
        }.start()
    }

    private fun askName() = host.askText("How should the voice call you?", "e.g. Mr. Smith", prefs.greetingName) {
        prefs.greetingName = it
        host.refresh()
    }

    private fun askBirthday() = host.askText("Your birthday (MM-DD)", "e.g. 04-27 - leave empty for none", prefs.birthday) { input ->
        val v = input.trim()
        if (v.isEmpty() || Regex("""^\d{2}-\d{2}$""").matches(v)) {
            prefs.birthday = v
            if (v.isNotEmpty()) host.toast("A birthday greeting will play on $v")
            host.refresh()
        } else host.toast("Please use MM-DD, e.g. 04-27")
    }

    private fun askCity() = host.askText("Weather for which city?", "e.g. Utrecht", prefs.weatherPlace) { city ->
        if (city.isBlank()) return@askText
        Thread {
            val place = try { Weather.findPlace(city, prefs.greetingDutch) } catch (e: Exception) { null }
            ctx.runOnUiThread {
                if (place == null) host.toast("Couldn't find '$city'") else {
                    saveWeatherLocation(place.lat, place.lon, place.name)
                    host.toast("Weather location: ${place.name}")
                }
            }
        }.start()
    }

    private fun saveWeatherLocation(lat: Double, lon: Double, name: String) {
        prefs.weatherLat = Weather.round(lat)
        prefs.weatherLon = Weather.round(lon)
        prefs.weatherPlace = name
        DriveLog.log("Setting changed: weather location = ${if (name.isBlank()) "current location" else "a place you chose"}")
        host.refresh()
    }

    private fun useMyLocation() {
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ctx.requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), MainActivity.REQ_LOCATION)
            return
        }
        val lm = ctx.getSystemService(android.location.LocationManager::class.java)
        val provider = if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(android.location.LocationManager.FUSED_PROVIDER))
            android.location.LocationManager.FUSED_PROVIDER else android.location.LocationManager.NETWORK_PROVIDER
        host.toast("Finding your location...")
        val onLocation = { loc: android.location.Location? ->
            val l = loc ?: lm.getLastKnownLocation(android.location.LocationManager.PASSIVE_PROVIDER)
            if (l == null) host.toast("Couldn't get your location - try 'Type a city'") else Thread {
                val name = try {
                    fun about(v: Double) = Math.round(v * 100) / 100.0   // (~1 km: enough to name the town)
                    @Suppress("DEPRECATION")
                    android.location.Geocoder(ctx).getFromLocation(about(l.latitude), about(l.longitude), 1)?.firstOrNull()?.locality ?: ""
                } catch (e: Exception) { "" }
                ctx.runOnUiThread { saveWeatherLocation(l.latitude, l.longitude, name); host.toast("Weather location saved") }
            }.start()
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) lm.getCurrentLocation(provider, null, ctx.mainExecutor) { onLocation(it) }
            else onLocation(null)  // Android 10: last known location
        } catch (e: Exception) {
            host.toast("Location unavailable: ${e.message}")
        }
    }

    private fun refreshIfOn(which: Page) {
        if (!ctx.isDestroyed && host.page == which) host.refresh()
    }

    /** The "my location" permission came back. */
    override fun onPermission(req: Int, granted: Boolean): Boolean {
        if (req != MainActivity.REQ_LOCATION) return false
        if (granted) useMyLocation()
        else host.toast("No problem - use 'Type a city' instead")
        return true
    }

    /** Weather is switched on but has no place to look up: it would silently never be told. */
    private fun needsTown() = prefs.greetingEnabled && prefs.weatherEnabled && prefs.weatherLat.isNaN() &&
        ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
}
