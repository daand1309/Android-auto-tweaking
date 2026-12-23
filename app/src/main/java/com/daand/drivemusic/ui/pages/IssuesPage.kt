package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.content.Intent
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.net.toUri
import com.daand.drivemusic.*
import com.daand.drivemusic.obd.CarAlerts
import com.daand.drivemusic.obd.CarTrends
import com.daand.drivemusic.obd.CatalystLog
import com.daand.drivemusic.obd.CodeTracker
import com.daand.drivemusic.obd.CrankCheck
import com.daand.drivemusic.obd.FaultCauses
import com.daand.drivemusic.obd.FaultSearch
import com.daand.drivemusic.obd.Forecast
import com.daand.drivemusic.obd.FreezeFrame
import com.daand.drivemusic.obd.LastReading
import com.daand.drivemusic.obd.ObdManager
import com.daand.drivemusic.obd.OnBoardTests
import com.daand.drivemusic.obd.Pids
import com.daand.drivemusic.obd.TripHistory
import com.daand.drivemusic.obd.WatchList

@SuppressLint("SetTextI18n")
class IssuesPage(host: PageHost) : SettingsPage(host) {

    /** The issues folded open, by [key]. */
    private val open = HashSet<String>()
    /** What the web said, by code, while the app is open. */
    private val found = HashMap<String, List<FaultSearch.Hit>>()
    private val searching = HashSet<String>()

    private fun key(i: WatchList.Issue) = "${i.level} ${i.topic ?: i.title}"
    private fun say(en: String, nl: String) = if (prefs.greetingDutch) nl else en

    /** "Possible issues": opened from the Fault box on Home. */
    override fun render() {
        val issues = watchIssues()
        val current = issues.filter { it.level != WatchList.Level.GONE }
        val faults = issues.count { it.level == WatchList.Level.FAULT }
        pageHeader(icon = LineIcon.Kind.WARN, state = when {
            current.isEmpty() -> "Nothing to report"
            faults > 0 -> "$faults ${if (faults == 1) "fault" else "faults"} · ${current.size} tracked"
            else -> "${current.size} being watched"
        })
        if (current.isEmpty()) {
            text(if (!prefs.obdEnabled) "Switch on Car data (OBD adapter) and the app starts watching your car."
                else "Nothing to report. The app watches for fault codes (each one is checked on several reads before it " +
                    "counts), early codes the car isn't sure about yet, and slow changes over your drives - fuel mixture, " +
                    "charging, idle, warm-up, running temperature, battery and catalytic converter.")
        }
        FaultCauses.together(current.mapNotNull { it.topic }, prefs.greetingDutch).let { notes ->
            if (notes.isNotEmpty()) header("Taken together")
            notes.forEach { text(it) }
        }
        val names = mapOf(
            WatchList.Level.FAULT to "Faults",
            WatchList.Level.CHECKING to "Being checked",
            WatchList.Level.EARLY to "Early warnings",
            WatchList.Level.TREND to "Slow changes",
            WatchList.Level.GONE to "No longer there",
        )
        issues.groupBy { it.level }.forEach { (level, list) ->
            header(names.getValue(level))
            list.forEach { issueRow(it) }
        }
        CatalystLog.decode(prefs.catalystLog).let { log ->
            if (log.isEmpty()) return@let
            header("Catalytic converter self-test")
            val now = log.last().second
            statRow("Latest", "%d%% of its limit · %s".format(java.util.Locale.ROOT, Math.round(now * 100), if (now <= 1.0) "within it" else "over it"))
            if (log.size >= 3) statRow("Over ${log.size} drives", "%d%% → %d%%".format(java.util.Locale.ROOT,
                Math.round(log.first().second * 100), Math.round(now * 100)))
            text("The car tests its own catalytic converter while driving; above 100% it stores P0421.")
        }
        if (issues.isNotEmpty()) text("Codes are only read, never cleared - clearing hides a problem instead of fixing it. " +
            "Live values and the full diagnostics are on Car data.")
        if (prefs.obdEnabled) button("Open Car data") { host.go(Page.OBD) }
    }

    /** One issue; a tap folds open what may be behind it, what the car saved, and what the web says. */
    private fun issueRow(i: WatchList.Issue) {
        val isOpen = key(i) in open
        addRow(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.button(android.graphics.Color.TRANSPARENT, 0f)
            setPadding(dp(16), dp(12), dp(14), dp(12)); minimumHeight = dp(56)
            addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(ctx).apply {
                    text = i.title; textSize = 15f; typeface = Ui.MEDIUM
                    setTextColor(if (i.level == WatchList.Level.FAULT) Style.AMBER else Style.TEXT)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(Ui.icon(ctx, LineIcon.Kind.CHEVRON, 16).apply { alpha = 0.6f; rotation = if (isOpen) 270f else 90f },
                    LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(10) })
            })
            note(i.detail, 3)
            if (isOpen) opened(i)
            setOnClickListener { if (!open.add(key(i))) open.remove(key(i)); host.refresh() }
            Feel.press(this, 0.98f)
        })
    }

    private fun LinearLayout.note(s: String, top: Int = 6) = addView(TextView(ctx).apply {
        text = s; textSize = 13f; setTextColor(Style.TEXT2); setLineSpacing(dp(2).toFloat(), 1f); setPadding(0, dp(top), 0, 0)
    })

    private fun LinearLayout.heading(s: String) = addView(TextView(ctx).apply {
        text = s; textSize = 13f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT); setPadding(0, dp(14), 0, 0)
    })

    private fun LinearLayout.opened(i: WatchList.Issue) {
        val topic = i.topic ?: return
        FaultCauses.of(topic, prefs.greetingDutch)?.let { h ->
            heading(say("Look at first", "Kijk hier eerst naar")); note(h.first)
            heading(say("What may be behind it", "Wat erachter kan zitten"))
            h.causes.forEachIndexed { n, c -> note("${n + 1}.  $c", if (n == 0) 6 else 3) }
        } ?: note(say("This code isn't on Mitsubishi's list for this engine. It may be a garbled answer, so wait and see if it comes back.",
            "Deze code staat niet op Mitsubishi's lijst voor deze motor. Het kan een verminkt antwoord zijn: wacht af of hij terugkomt."), 14)
        // What the car saved when it stored the code (mode 02).
        FreezeFrame.decode(prefs.freezeFrame)?.takeIf { it.code == i.code }?.let { f ->
            heading(say("What the car saved at that moment", "Wat de auto op dat moment bewaarde"))
            note(f.values.map { (pid, v) ->
                (Pids.ALL.firstOrNull { it.pid == pid }?.let { say(it.en, it.nl) } ?: "%02X".format(pid)) + ": " + Pids.format(pid, v)
            }.joinToString("\n"))
        }
        found[topic]?.let { hits ->
            heading(say("From the web", "Van het web"))
            if (hits.isEmpty()) note(say("Nothing useful found for this code. Try it in the browser.", "Niets bruikbaars gevonden voor deze code. Probeer het in de browser."))
            hits.forEach { h -> link(h.title, h.site + if (h.text.isEmpty()) "" else " · ${h.text}") { browse(h.url) } }
        }
        when {
            topic in searching -> link(say("Searching…", "Zoeken…")) { }
            topic !in found -> link(say("Search the web", "Zoek op het web"), say("Sends only", "Verstuurt alleen") + " \"${FaultSearch.query(topic)}\"") { search(topic) }
            else -> link(say("Search in the browser", "Zoek in de browser")) { browse(FaultSearch.browserUrl(topic)) }
        }
    }

    private fun LinearLayout.link(title: String, about: String? = null, onClick: () -> Unit) = addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56)
        background = Style.button(Style.SURFACE2, dp(14).toFloat())
        setPadding(dp(14), dp(10), dp(14), dp(10))
        addView(TextView(ctx).apply { text = title; textSize = 14f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT) })
        about?.let { note(it, 2) }
        setOnClickListener { onClick() }
        Feel.press(this, 0.98f)
    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

    private fun browse(url: String) {
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
        catch (e: android.content.ActivityNotFoundException) { host.toast(say("No browser found", "Geen browser gevonden")) }
    }

    private fun search(topic: String) {
        searching += topic; host.refresh()
        Thread {
            val hits = runCatching { FaultSearch.search(topic) }
            ctx.runOnUiThread {
                searching -= topic
                hits.onSuccess { found[topic] = it }
                DriveLog.log("WEB: searched for $topic - " + hits.fold({ "${it.size} pages" }, { "failed (${it.javaClass.simpleName})" }))
                if (ctx.isDestroyed) return@runOnUiThread
                if (hits.isFailure) host.toast(say("The web can't be reached right now", "Het web is nu niet bereikbaar"))
                if (host.page == Page.ISSUES) host.refresh()
            }
        }.start()
    }

    /** Everything the app keeps an eye on: codes, early codes, trends, and what is over again. */
    fun watchIssues(): List<WatchList.Issue> {
        // One snapshot for both: the codes and the count that backs them must come from the same read. After a drive: the last one.
        val now = if (prefs.obdEnabled) ObdManager.live() ?: LastReading.load(ctx)?.snapshot else null
        val trips = TripHistory.load(ctx)
        return WatchList.build(CodeTracker(prefs.storedCodeLog), CodeTracker(prefs.pendingCodeLog), now?.codes.orEmpty(), now?.codeCount,
            CarTrends.findings(trips.mapNotNull { it.health }), prefs.greetingDutch, catalyst = latestCatalyst(),
            permanent = now?.permanentCodes.orEmpty(), lightOn = now?.checkEngine == true,
            batteryWeak = CarAlerts.batteryTrendWeak(prefs.batteryLog) || CrankCheck.gettingWeaker(CrankCheck.decode(prefs.crankLog)),
            trimWeeks = CarTrends.trimWeeks(trips), catalystWeeks = Forecast.weeks(CatalystLog.decode(prefs.catalystLog), 1.0))
    }

    /** The catalyst self-test's latest result (saved per drive, see ObdManager). */
    fun latestCatalyst(): OnBoardTests.Catalyst? =
        CatalystLog.decode(prefs.catalystLog).lastOrNull()?.second?.let { OnBoardTests.Catalyst(it, it <= 1.0) }

    fun faultBox(): String {
        val issues = watchIssues().filter { it.level != WatchList.Level.GONE }
        issues.firstOrNull { it.level == WatchList.Level.FAULT }?.code?.let { return it }
        return when {
            issues.isNotEmpty() -> "${issues.size} to watch"
            !prefs.obdEnabled -> "–"
            else -> "None"
        }
    }
}
