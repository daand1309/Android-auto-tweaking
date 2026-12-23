package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.provider.Settings
import com.daand.drivemusic.*

/** The music app, auto start and resume, radio stations, sound. */
@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class MusicPage(host: PageHost) : SettingsPage(host) {

    override fun render() {
        pageHeader()
        val music = prefs.musicPackage
        val installed = MusicApps.isInstalled(ctx.packageManager, music)

        header("Music app")
        stepperLike("Playing from: ${MusicApps.label(ctx, music)}", "Change") { pickMusicApp() }
        if (!installed) warnCard("That app isn't installed on this phone - pick the one that plays your music.",
            action = "Choose app") { pickMusicApp() }

        header("When the car connects")
        switch("Start music automatically", prefs.autoStart) { prefs.autoStart = it; host.refresh() }
        if (prefs.autoStart) {
            stepper("Wait before pressing play", "${prefs.startDelaySec}s",
                { prefs.startDelaySec = (prefs.startDelaySec - 1).coerceAtLeast(0) },
                { prefs.startDelaySec = (prefs.startDelaySec + 1).coerceAtMost(30) })
        }
        switch("Set the media volume", prefs.setVolumeOnConnect) { prefs.setVolumeOnConnect = it; host.refresh() }
        if (prefs.setVolumeOnConnect) {
            stepper("Volume", "${prefs.connectVolumePct}%",
                { prefs.connectVolumePct = (prefs.connectVolumePct - 10).coerceAtLeast(10) },
                { prefs.connectVolumePct = (prefs.connectVolumePct + 10).coerceAtMost(100) })
        }

        header("When something interrupts it")
        switch("Put the music back on by itself", prefs.autoResume) { prefs.autoResume = it; host.refresh() }
        if (prefs.autoResume) {
            stepper("Wait before resuming", "${prefs.resumeDelaySec}s",
                { prefs.resumeDelaySec = (prefs.resumeDelaySec - 2).coerceAtLeast(2) },
                { prefs.resumeDelaySec = (prefs.resumeDelaySec + 2).coerceAtMost(60) })
            text("If you pause it yourself, it stays paused. Never during calls, the Assistant, or while another app is playing.")
        }
        switch("Pause when you leave the car", prefs.pauseOnDisconnect) { prefs.pauseOnDisconnect = it }

        // This used to be its own "Sound" page, whose only advice was to come here.
        header("Radio")
        val stations = Radio.decode(prefs.radioStations)
        text("Internet radio for Drive Mode's Radio tab. Starting a station pauses YouTube Music; pressing play " +
            "there brings it back. About 60 MB of data an hour.")
        stations.forEachIndexed { i, st ->
            stepperLike(st.name, "Remove") {
                if (stations.size == 1) { host.toast("The last station stays - add another one first"); return@stepperLike }
                prefs.radioStations = Radio.encode(stations.filterIndexed { j, _ -> j != i })
                host.refresh()
            }
        }
        if (stations.size < Radio.MAX_STATIONS) button("Add a station") { addRadioStation() }
        if (prefs.radioStations.isNotBlank()) button("Back to the Dutch stations") {
            // Wipes every station you added or removed: ask first.
            AlertDialog.Builder(ctx).setTitle("Back to the Dutch stations?")
                .setMessage("Your own list of stations is replaced by the standard Dutch ones.")
                .setPositiveButton("Reset") { _, _ -> prefs.radioStations = ""; host.refresh() }
                .setNegativeButton("Cancel", null).show()
        }
        switch("Radio on when I parked: start it again next drive", prefs.radioResume) { prefs.radioResume = it }
        switch("YouTube Music won't start: play the radio instead", prefs.radioFallback) { prefs.radioFallback = it }

        header("Sound")
        button("Open the equalizer") { openEqualizer() }
        button("Phone sound settings") {
            try { ctx.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) } catch (e: Exception) { host.toast("Open Settings → Sounds") }
        }
        text("Music too quiet? Set the media volume above.\n" +
            "Quiet calls? Turn on VoLTE (Settings → Connections → Mobile networks) and raise the volume during the call.")
    }

    fun pickMusicApp() {
        val candidates = MusicApps.youtubeMusicCandidates(ctx)
        val others = MusicApps.launchableApps(ctx).filter { a -> candidates.none { it.pkg == a.pkg } }
        val all = candidates + others
        val labels = all.map { (if (it in candidates) "★ " else "") + "${it.label}\n${it.pkg}" }.toTypedArray()
        AlertDialog.Builder(ctx)
            .setTitle("Which app plays your music?")
            .setItems(labels) { _, i ->
                prefs.musicPackage = all[i].pkg
                DriveLog.log("Setting changed: music app = ${all[i].pkg}")
                host.refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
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
                AlertDialog.Builder(ctx).setTitle("Pick a station")
                    .setItems(found.map { it.name }.toTypedArray()) { _, i -> addCheckedStation(found[i]) }.show()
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
