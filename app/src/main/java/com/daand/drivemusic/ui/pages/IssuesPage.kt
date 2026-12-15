package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*

@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class IssuesPage(host: PageHost) : SettingsPage(host) {

    /** "Possible issues": opened from the Fault box on Home. */
    override fun render() {
        val issues = watchIssues()
        val faults = issues.count { it.level == com.daand.drivemusic.obd.WatchList.Level.FAULT }
        pageHeader(icon = LineIcon.Kind.WARN, state = when {
            issues.isEmpty() -> "Nothing to report"
            faults > 0 -> "$faults ${if (faults == 1) "fault" else "faults"} · ${issues.size} tracked"
            else -> "${issues.size} being watched"
        })
        if (issues.isEmpty()) {
            text(if (!prefs.obdEnabled) "Switch on Car data (OBD adapter) and the app starts watching your car."
                else "Nothing to report. The app watches for fault codes (each one is checked on several reads before it " +
                    "counts), early codes the car isn't sure about yet, and slow changes over your drives - fuel mixture, " +
                    "charging, idle, warm-up and running temperature.")
        }
        val names = mapOf(
            com.daand.drivemusic.obd.WatchList.Level.FAULT to "Faults",
            com.daand.drivemusic.obd.WatchList.Level.CHECKING to "Being checked",
            com.daand.drivemusic.obd.WatchList.Level.EARLY to "Early warnings",
            com.daand.drivemusic.obd.WatchList.Level.TREND to "Slow changes",
        )
        issues.groupBy { it.level }.forEach { (level, list) ->
            header(names.getValue(level))
            list.forEach { i ->
                addRow(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(12), dp(14), dp(12)); minimumHeight = dp(56)
                    addView(TextView(ctx).apply {
                        text = i.title; textSize = 15f; typeface = Ui.MEDIUM
                        setTextColor(if (level == com.daand.drivemusic.obd.WatchList.Level.FAULT) Style.AMBER else Style.TEXT)
                    })
                    addView(TextView(ctx).apply {
                        text = i.detail; textSize = 13f; setTextColor(Style.TEXT2); setPadding(0, dp(3), 0, 0)
                    })
                })
            }
        }
        // What the car saved when the code was stored (mode 02), and its own catalyst test (mode 06).
        com.daand.drivemusic.obd.FreezeFrame.decode(prefs.freezeFrame)?.let { f ->
            header("When ${f.code} was stored")
            f.values.forEach { (pid, v) ->
                statRow(com.daand.drivemusic.obd.Pids.ALL.firstOrNull { it.pid == pid }?.let { if (prefs.greetingDutch) it.nl else it.en } ?: "%02X".format(pid),
                    com.daand.drivemusic.obd.Pids.format(pid, v))
            }
            text("The car saves this snapshot at the moment it stores a fault code - it helps a garage see what was going on.")
        }
        com.daand.drivemusic.obd.CatalystLog.decode(prefs.catalystLog).let { log ->
            if (log.isEmpty()) return@let
            header("Catalytic converter self-test")
            val now = log.last().second
            statRow("Latest", "%d%% of its limit · %s".format(java.util.Locale.ROOT, Math.round(now * 100), if (now <= 1.0) "within it" else "over it"))
            if (log.size >= 3) statRow("Over ${log.size} drives", "%d%% → %d%%".format(java.util.Locale.ROOT,
                Math.round(log.first().second * 100), Math.round(now * 100)))
            text("The car tests its own catalytic converter while driving; above 100% it stores P0420.")
        }
        if (issues.isNotEmpty()) text("Codes are only read, never cleared - clearing hides a problem instead of fixing it. " +
            "Live values and the full diagnostics are on Car data.")
        if (prefs.obdEnabled) button("Open Car data") { host.go(Page.OBD) }
    }

    /** Everything the app keeps an eye on: confirmed codes, codes being checked, early codes, trends. */
    fun watchIssues(): List<com.daand.drivemusic.obd.WatchList.Issue> {
        // One snapshot for both: the codes and the count that backs them must come from the same read.
        val live = if (prefs.obdEnabled) com.daand.drivemusic.obd.ObdManager.live() else null
        return com.daand.drivemusic.obd.WatchList.build(
        com.daand.drivemusic.obd.CodeTracker(prefs.storedCodeLog), com.daand.drivemusic.obd.CodeTracker(prefs.pendingCodeLog),
        live?.codes.orEmpty(), live?.codeCount,
        com.daand.drivemusic.obd.CarTrends.findings(com.daand.drivemusic.obd.TripHistory.load(ctx).mapNotNull { it.health }),
        prefs.greetingDutch,
        catalyst = latestCatalyst())
    }

    /** The catalyst self-test's latest result (saved per drive, see ObdManager). */
    fun latestCatalyst(): com.daand.drivemusic.obd.OnBoardTests.Catalyst? =
        com.daand.drivemusic.obd.CatalystLog.decode(prefs.catalystLog).lastOrNull()?.second
            ?.let { com.daand.drivemusic.obd.OnBoardTests.Catalyst(it, it <= 1.0) }


    fun faultBox(): String {
        val issues = watchIssues()
        issues.firstOrNull { it.level == com.daand.drivemusic.obd.WatchList.Level.FAULT }?.code?.let { return it }
        return when {
            issues.isNotEmpty() -> "${issues.size} to watch"
            !prefs.obdEnabled -> "–"
            else -> "None"
        }
    }
}
