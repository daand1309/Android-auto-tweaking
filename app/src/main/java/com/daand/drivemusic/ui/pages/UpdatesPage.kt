package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.net.Uri
import android.provider.Settings
import android.graphics.Typeface
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*

@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class UpdatesPage(host: PageHost) : SettingsPage(host) {

    var availableUpdate: Updater.Release? = null
    private var updateBusy = false
    private var updateMessage = ""

    override fun render() {
        pageHeader()
        val version = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
        val upd = availableUpdate

        header("This phone")
        statRow("Installed version", version)
        if (prefs.updateStatus.isNotEmpty() && updateMessage.isEmpty()) statRow("Last update", prefs.updateStatus)
        if (updateMessage.isNotEmpty()) text(updateMessage)

        header("Update")
        if (upd == null) {
            text("No update waiting to install." + if (prefs.autoUpdateCheck) " The app checks once a day by itself, or tap below to check now." else " Tap below to check now.")
        } else {
            statRow("Available", "${upd.versionName} - ready to install")
            // The detailed changelog - one line per commit since the installed version, from GitHub's
            // compare API - when we managed to fetch it; the release note is the fallback.
            val changes = prefs.updateChangelog.takeIf { prefs.updateChangelogFor == upd.versionName && it.isNotBlank() }
            if (changes != null) {
                header("What's new in ${upd.versionName}")
                text(changes.lines().filter { it.isNotBlank() }.joinToString("\n") { "•  $it" }.take(4000))
            } else if (upd.notes.isNotBlank()) {
                text(upd.notes.take(400))
            }
            button(if (updateBusy) "Downloading..." else "Install ${upd.versionName}", accent = true,
                enabled = !updateBusy) { if (!updateBusy) installUpdate(upd) }
            text("Bijrijder checks the file's checksum and signature before handing it to Android, " +
                "and Android always asks you to confirm.")
        }
        button(if (updateBusy) "Working..." else "Check for updates now", enabled = !updateBusy) {
            if (!updateBusy) checkForUpdate(silent = false)
        }
        switch("Check automatically (daily)", prefs.autoUpdateCheck) { prefs.autoUpdateCheck = it }
    }

    fun checkForUpdate(silent: Boolean) {
        updateBusy = true
        if (!silent) { updateMessage = "Checking..."; host.refresh() }
        Thread {
            val (release, msg) = try {
                val r = Updater.checkForUpdate(ctx)
                r to (if (r == null) "You have the latest version" else "Version ${r.versionName} is available")
            } catch (e: Throwable) {
                // Throwable: an Error here would leave updateBusy set and the button saying "Checking..."
                // for the rest of the session.
                null to "Couldn't check for updates (${e.message ?: "no internet?"})"
            }
            ctx.runOnUiThread {
                updateBusy = false
                availableUpdate = release
                updateMessage = if (!silent || release != null) msg else ""
                if (!ctx.isFinishing && !ctx.isDestroyed) host.refresh()
            }
        }.start()
    }

    fun installUpdate(r: Updater.Release) {
        if (!Updater.canInstall(ctx)) {
            host.toast("Allow 'Install unknown apps' for Bijrijder, then tap Install again")
            try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))) }
            catch (e: android.content.ActivityNotFoundException) { host.openAppSettings(ctx.packageName) }
            return
        }
        updateBusy = true
        updateMessage = "Downloading version ${r.versionName}..."
        host.refresh()
        DriveLog.log("UPDATE: downloading version ${r.versionName}")
        Thread {
            try {
                var lastShown = -10
                val apk = Updater.downloadAndVerify(ctx, r) { pct ->
                    if (pct >= lastShown + 10) {
                        lastShown = pct
                        ctx.runOnUiThread {
                            updateMessage = "Downloading version ${r.versionName}... $pct%"
                            // Only the Updates page shows it: don't rebuild whatever other page is open.
                            if (host.page == Page.UPDATES && !ctx.isFinishing && !ctx.isDestroyed) host.refresh()
                        }
                    }
                }
                DriveLog.log("UPDATE: download verified (checksum + signature OK)")
                // Mid-drive the restart stops the music: the monitor puts it back on when it comes back.
                if (DriveMonitorService.instance?.inDrive == true) prefs.updateMidDriveAt = System.currentTimeMillis()
                Updater.install(ctx, apk)
                ctx.runOnUiThread {
                    updateBusy = false; updateMessage = "Verified - confirm the update on the next screen"
                    if (!ctx.isFinishing && !ctx.isDestroyed) host.refresh()
                }
            } catch (e: Throwable) {
                // Throwable, not Exception: an Error while unpacking a big file would leave updateBusy
                // set, and the Updates page would say "Downloading..." until the app was restarted.
                DriveLog.log("UPDATE: failed - ${e.javaClass.simpleName}: ${e.message}")
                ctx.runOnUiThread {
                    updateBusy = false; updateMessage = e.message ?: "something went wrong"
                    if (!ctx.isFinishing && !ctx.isDestroyed) host.refresh()
                }
            }
        }.start()
    }

    // ---------------------------------------------------------------- helpers

}
