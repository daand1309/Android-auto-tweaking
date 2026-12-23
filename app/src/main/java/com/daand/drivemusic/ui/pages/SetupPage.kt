package com.daand.drivemusic.ui.pages

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationManagerCompat
import com.daand.drivemusic.*
import com.daand.drivemusic.ui.Morph
import com.daand.drivemusic.ui.Ring

/** What the app needs from the phone: the checklist (also counted on Home). */
@SuppressLint("SetTextI18n")
class SetupPage(host: PageHost) : SettingsPage(host) {

    class SetupItem(val label: String, val help: String, val ok: Boolean, val action: String, val onClick: () -> Unit)

    override fun render() {
        pageHeader()
        val items = setupItems()
        val left = items.count { !it.ok && !it.label.contains("optional") }
        val todo = items.count { !it.label.contains("optional") }
        addRow(LinearLayout(ctx).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(18), dp(16), dp(18), dp(16)); Morph.key(this, "progress")
            addView(Ring(ctx, (todo - left) / todo.toFloat()), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(18) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply { text = "${todo - left} of $todo done"; Ui.title(this, 20f) })
                addView(TextView(ctx).apply {
                    text = if (left == 0) "Everything the app needs is in place. The checks below are here if something stops working."
                        else "The app works best when all of these are done."
                    textSize = 14f; setTextColor(Style.QUIET); setPadding(0, dp(3), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        header("Checklist")
        items.forEach { check(it.label, it.help, it.ok, it.action, it.onClick) }
        if (!hasNotificationAccess()) {
            header("Switch greyed out?")
            text("Android hides 'Notification access' for sideloaded apps until you allow restricted settings for Bijrijder.")
            button("Open app info", icon = LineIcon.Kind.INFO) { host.openAppSettings(ctx.packageName) }
        }
    }

    // Looking for MicroG lists every app on the phone: once per visit, not on every redraw of the home screen
    // (which happens on each new song).
    /** Set false when the app comes back to the front: apps may have been installed or removed. */
    var microGLooked = false
    private var microGPkg: String? = null
    private fun microG(): String? {
        if (!microGLooked) { microGPkg = MusicApps.findMicroG(ctx); microGLooked = true }
        return microGPkg
    }

    /** Everything the app needs from the phone, used both for the home-screen badge and the Setup page. */
    fun setupItems(): List<SetupItem> {
        val pm = ctx.getSystemService(PowerManager::class.java)
        val music = prefs.musicPackage
        val items = mutableListOf(
            SetupItem("Notification access", "Required - lets the app control your music.",
                hasNotificationAccess(), "Open") { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            SetupItem("Bijrijder: battery Unrestricted",
                "Battery → Unrestricted. Samsung: also check Settings → Battery → Background usage limits - Bijrijder must not be under Sleeping apps.",
                pm.isIgnoringBatteryOptimizations(ctx.packageName), "Open") { host.openAppSettings(ctx.packageName) },
        )
        // The music app's own battery step (skipped if it is this app, so it isn't listed twice).
        if (music != ctx.packageName) items += SetupItem("${MusicApps.label(ctx, music)}: battery Unrestricted", "Battery → Unrestricted.",
            pm.isIgnoringBatteryOptimizations(music), "Open") { host.openAppSettings(music) }
        items += listOf(
            SetupItem("Android Auto: battery Unrestricted", "Battery → Unrestricted.",
                pm.isIgnoringBatteryOptimizations(DriveMonitorService.ANDROID_AUTO), "Open") { host.openAppSettings(DriveMonitorService.ANDROID_AUTO) },
        )
        microG()?.let { mg ->
            items += SetupItem("MicroG: battery Unrestricted", "Keeps patched YouTube Music signed in.",
                pm.isIgnoringBatteryOptimizations(mg), "Open") { host.openAppSettings(mg) }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            // The app mostly runs without being opened; Android would otherwise take its permissions
            // away after a few months "unused" (Drive Mode pop-up, parking spot would stop working).
            items += SetupItem("Keep permissions when unused", "Turn off \"Remove permissions if app is unused\" / \"Pause app activity if unused\".",
                // Newer Android exempts apps with notification access by itself (the switch is then
                // greyed out), so that counts as done too.
                ctx.packageManager.isAutoRevokeWhitelisted || (Build.VERSION.SDK_INT >= 33 && hasNotificationAccess()), "Open") {
                try {
                    ctx.startActivity(Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, android.net.Uri.parse("package:${ctx.packageName}")))
                } catch (e: Exception) { host.openAppSettings(ctx.packageName) }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            items += SetupItem("Notifications", "For Drive Mode pop-up and update alerts.",
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED, "Allow") {
                ctx.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            items += SetupItem("Nearby devices (optional)", "Shows your car's Bluetooth name in the log.",
                ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED, "Allow") {
                ctx.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
            }
        }
        return items
    }

    /** May Bijrijder take the whole screen when the car connects? (Denied by default on Android 14+.) */
    fun fullScreenAllowed(): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return true
        return runCatching { nm.canUseFullScreenIntent() }.getOrDefault(true)
    }

    fun fullScreenMissing(): Boolean =
        prefs.autoOpenDriveMode && !prefs.fullScreenNagDismissed && !fullScreenAllowed()

    fun openFullScreenSetting() {
        try { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${ctx.packageName}"))) }
        catch (e: Exception) { host.openAppSettings(ctx.packageName) }
    }

    fun hasNotificationAccess() =
        NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
}
