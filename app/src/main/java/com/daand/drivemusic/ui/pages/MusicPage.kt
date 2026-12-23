package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.content.Intent
import android.provider.Settings
import com.daand.drivemusic.*
import com.daand.drivemusic.ui.Sheet

/** The music app, auto start and resume, radio stations, sound. */
@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class MusicPage(host: PageHost) : SettingsPage(host) {

    override fun render() {
        pageHeader()
        val music = prefs.musicPackage
        val installed = MusicApps.isInstalled(ctx.packageManager, music)

        header("Music app")
        setting("Playing from", MusicApps.label(ctx, music), icon = LineIcon.Kind.MUSIC) { pickMusicApp() }
        if (!installed) warnCard("That app isn't installed on this phone - pick the one that plays your music.",
            action = "Choose app") { pickMusicApp() }

        header("When the car connects")
        switch("Start music automatically", prefs.autoStart, LineIcon.Kind.PLAY) { prefs.autoStart = it; host.refresh() }
        if (prefs.autoStart) {
            stepper("Wait before pressing play", "${prefs.startDelaySec}s",
                { prefs.startDelaySec = (prefs.startDelaySec - 1).coerceAtLeast(0) },
                { prefs.startDelaySec = (prefs.startDelaySec + 1).coerceAtMost(30) }, LineIcon.Kind.CLOCK)
        }
        switch("Set the media volume", prefs.setVolumeOnConnect, LineIcon.Kind.SPEAKER) { prefs.setVolumeOnConnect = it; host.refresh() }
        if (prefs.setVolumeOnConnect) {
            stepper("Volume", "${prefs.connectVolumePct}%",
                { prefs.connectVolumePct = (prefs.connectVolumePct - 10).coerceAtLeast(10) },
                { prefs.connectVolumePct = (prefs.connectVolumePct + 10).coerceAtMost(100) }, LineIcon.Kind.SPEAKER)
        }

        header("When something interrupts it")
        switch("Put the music back on by itself", prefs.autoResume, LineIcon.Kind.REPEAT,
            help = "If you pause it yourself, it stays paused. Never during calls, the Assistant, or while another app is playing.") { prefs.autoResume = it; host.refresh() }
        if (prefs.autoResume) {
            stepper("Wait before resuming", "${prefs.resumeDelaySec}s",
                { prefs.resumeDelaySec = (prefs.resumeDelaySec - 2).coerceAtLeast(2) },
                { prefs.resumeDelaySec = (prefs.resumeDelaySec + 2).coerceAtMost(60) }, LineIcon.Kind.CLOCK)
        }
        switch("Pause when you leave the car", prefs.pauseOnDisconnect, LineIcon.Kind.PAUSE) { prefs.pauseOnDisconnect = it }

        // This used to be its own "Sound" page, whose only advice was to come here.
        header("Radio")
        val stations = Radio.decode(prefs.radioStations)
        text("Internet radio for Drive Mode's Radio tab. Starting a station pauses YouTube Music; pressing play " +
            "there brings it back. About 60 MB of data an hour.")
        stations.forEachIndexed { i, st ->
            setting(st.name, "", "Remove", LineIcon.Kind.RADIO) {
                if (stations.size == 1) { host.toast("The last station stays - add another one first"); return@setting }
                prefs.radioStations = Radio.encode(stations.filterIndexed { j, _ -> j != i })
                host.refresh()
            }
        }
        if (stations.size < Radio.MAX_STATIONS) button("Add a station", icon = LineIcon.Kind.PLUS) { addRadioStation() }
        if (prefs.radioStations.isNotBlank()) button("Back to the Dutch stations", icon = LineIcon.Kind.REFRESH) {
            // Wipes every station you added or removed: ask first.
            Sheet(ctx, "Back to the Dutch stations?").text("Your own list of stations is replaced by the standard Dutch ones.")
                .button("Reset", danger = true) { prefs.radioStations = ""; host.refresh() }.button("Cancel").show()
        }
        switch("Radio on when I parked: start it again next drive", prefs.radioResume, LineIcon.Kind.REPEAT) { prefs.radioResume = it }
        switch("YouTube Music won't start: play the radio instead", prefs.radioFallback, LineIcon.Kind.SHIELD) { prefs.radioFallback = it }

        header("Sound")
        button("Open the equalizer", icon = LineIcon.Kind.CHART) { openEqualizer() }
        button("Phone sound settings", icon = LineIcon.Kind.PHONE) {
            try { ctx.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) } catch (e: Exception) { host.toast("Open Settings → Sounds") }
        }
        text("Music too quiet? Set the media volume above.\n" +
            "Quiet calls? Turn on VoLTE (Settings → Connections → Mobile networks) and raise the volume during the call.")
    }

    fun pickMusicApp() {
        val candidates = MusicApps.youtubeMusicCandidates(ctx)
        val others = MusicApps.launchableApps(ctx).filter { a -> candidates.none { it.pkg == a.pkg } }
        val all = candidates + others
        val sheet = Sheet(ctx, "Which app plays your music?")
        all.forEach { app ->
            sheet.item(app.label, app.pkg, if (app in candidates) LineIcon.Kind.MUSIC else LineIcon.Kind.SCREEN, app.pkg == prefs.musicPackage) {
                prefs.musicPackage = app.pkg
                DriveLog.log("Setting changed: music app = ${app.pkg}")
                host.refresh()
            }
        }
        sheet.show()
    }

    private fun openEqualizer() {
        val i = Intent(android.media.audiofx.AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
            putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, 0)
            putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
            putExtra(android.media.audiofx.AudioEffect.EXTRA_CONTENT_TYPE, android.media.audiofx.AudioEffect.CONTENT_TYPE_MUSIC)
        }
        if (i.resolveActivity(ctx.packageManager) != null) ctx.startActivity(i)
        else {
            host.toast("No system equalizer found - opening sound settings")
            try { ctx.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) } catch (e: Exception) {}
        }
    }

    /** Search radio-browser.info by name (only the words you type are sent) and pick one. */
    private fun addRadioStation() = host.askText("Add a station", "e.g. Joe, Radio West, BBC Radio 2", "") { q ->
        if (q.isBlank()) return@askText
        host.toast("Searching...")
        Thread {
            val found = Radio.search(q)
            ctx.runOnUiThread {
                if (ctx.isDestroyed) return@runOnUiThread
                if (found.isEmpty()) { host.toast("No station found for \"$q\" (or no signal)"); return@runOnUiThread }
                Sheet(ctx, "Pick a station").apply { found.forEach { st -> item(st.name, icon = LineIcon.Kind.RADIO) { addCheckedStation(st) } } }.show()
            }
        }.start()
    }

    /**
     * Android only plays encrypted (https) streams. Many stations list an http address but answer on
     * https too: try that; a station that really only streams unencrypted can't be added.
     */
    private fun addCheckedStation(found: Radio.Station) {
        host.toast("Checking ${found.name}...")
        Thread {
            // The same filter as "near you": it must answer, in a format Android plays (MP3 / plain AAC);
            // an AAC+ stream is swapped for the station's MP3 stream if it has one.
            val first = Radio.Station(found.name, Radio.httpsVariant(found.url))
            val st = when (Radio.probe(first.url)) {
                Radio.Probe.PLAYS -> first
                Radio.Probe.AAC_PLUS -> Radio.findMp3(first)?.takeIf { Radio.probe(it.url) == Radio.Probe.PLAYS }?.copy(name = found.name)
                Radio.Probe.NO -> null
            }
            ctx.runOnUiThread {
                if (st == null) { host.toast("${found.name} doesn't answer, or streams in a format Android can't play - try another."); return@runOnUiThread }
                prefs.radioStations = Radio.encode(Radio.add(Radio.decode(prefs.radioStations), st))
                DriveLog.log("Setting changed: radio station '${st.name}' added")
                host.toast("${st.name} added"); host.refresh()
            }
        }.start()
    }
}
