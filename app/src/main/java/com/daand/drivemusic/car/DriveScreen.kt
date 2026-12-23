package com.daand.drivemusic.car

import android.os.Handler
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.daand.drivemusic.Briefing
import com.daand.drivemusic.DriveMonitorService
import com.daand.drivemusic.RadioPlayer
import com.daand.drivemusic.Prefs
import com.daand.drivemusic.ResumeToggle
import com.daand.drivemusic.WelcomeAnnouncer

/** The Bijrijder screen on the car display: now-playing, media controls and a few settings. */
class DriveScreen(carContext: CarContext) : Screen(carContext), DefaultLifecycleObserver {

    private val prefs = Prefs(carContext)
    private val handler = Handler(Looper.getMainLooper())
    private var lastSignature = ""
    private val refresh = object : Runnable {
        override fun run() {
            // Only redraw when something actually changed - no needless template rebuilds.
            val sig = signature()
            if (sig != lastSignature) {
                lastSignature = sig
                invalidate()
            }
            handler.postDelayed(this, 8000)
        }
    }

    /** True while this screen is showing the briefing - then it closes itself when the greeting ends. */
    private var showingBriefing = false

    private val briefingChanged: () -> Unit = {
        if (Briefing.text != null) invalidate()
        else if (showingBriefing) {
            showingBriefing = false
            // Done: get out of the way so the car screen goes back to YouTube Music.
            runCatching { carContext.finishCarApp() }.onFailure { invalidate() }
        }
    }

    init {
        lifecycle.addObserver(this)
        Briefing.addListener(briefingChanged)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        Briefing.removeListener(briefingChanged)
    }

    override fun onResume(owner: LifecycleOwner) {
        handler.postDelayed(refresh, 5000)
    }

    /** After a tap: the music app needs a moment, drawn at once the row still said what was before it. */
    private fun lookSoon() {
        handler.removeCallbacks(refresh)
        handler.postDelayed(refresh, 1_000)
    }

    override fun onPause(owner: LifecycleOwner) {
        handler.removeCallbacks(refresh)
    }

    private fun state(): CarTemplate.State {
        val svc = DriveMonitorService.instance
        val song = svc?.currentSong()
        val radio = if (RadioPlayer.on) RadioPlayer.station?.name else null
        val weatherFresh = System.currentTimeMillis() - prefs.lastWeatherAt < 3 * 60 * 60 * 1000L
        val showWeather = prefs.lastWeatherSummary.isNotBlank() && weatherFresh
        return CarTemplate.State(
            nowPlaying = radio ?: song?.let { "${it.title}${if (it.artist.isNotBlank()) " — ${it.artist}" else ""}" }
                ?: "Nothing playing yet",
            playing = radio != null || svc?.isPlaying() == true,
            autoResume = ResumeToggle.isOnNow(carContext),
            infoTitle = if (showWeather) "Weather" else "Status",
            infoText = when {
                showWeather -> prefs.lastWeatherSummary
                svc == null -> "Monitor not running — open the app on your phone"
                else -> prefs.lastCarState
            },
        )
    }

    private fun signature() = state().toString()

    override fun onGetTemplate(): Template {
        Briefing.text?.let { text ->
            showingBriefing = true
            return CarTemplate.briefing(Briefing.title, text) {
                showingBriefing = false
                runCatching { carContext.finishCarApp() }
            }
        }
        val s = state()
        lastSignature = s.toString()
        val favs = com.daand.drivemusic.Shortcuts.decodeFavourites(prefs.favourites)
        val places = listOf("Home" to prefs.placeHome, "Work" to prefs.placeWork)
            .filter { com.daand.drivemusic.Shortcuts.decodePlace(it.second) != null }.map { it.first }
        return CarTemplate.build(
            s,
            CarTemplate.Callbacks(
                onPlayPause = { DriveMonitorService.instance?.playPause(); lookSoon() },
                onNext = { DriveMonitorService.instance?.skipNext(); lookSoon() },
                onFuel = { screenManager.push(FuelScreen(carContext)) },
                onNavigate = { screenManager.push(PlacesScreen(carContext)) },
                onCall = { screenManager.push(CallScreen(carContext)) },
                onMore = { screenManager.push(MoreScreen(carContext) { state().let { it.infoTitle to it.infoText } }) },
                onWelcome = {
                    WelcomeAnnouncer.run(carContext, DriveMonitorService.instance?.currentSong(), recordAsGreeted = false)
                },
            ),
            callNames = favs.joinToString(" · ") { it.name }.ifEmpty { "Pick favourites on the phone" },
            placeNames = places.joinToString(" · ").ifEmpty { "Set Home / Work on the phone" },
        )
    }
}
