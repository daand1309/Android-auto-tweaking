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
class StatsPage(host: PageHost) : SettingsPage(host) {

    /**
     * Car stats: the car's numbers - live while it answers, otherwise the last reading saved on the phone
     * ([com.daand.drivemusic.obd.LastReading]), with how old it is.
     */
    override fun render() {
        pageHeader()
        val dutch = prefs.greetingDutch
        val obd = com.daand.drivemusic.obd.ObdManager
        val lr = com.daand.drivemusic.obd.LastReading
        // Live only while the engine computer answers: the quiet rounds after the ignition went off are not a reading.
        val live = obd.live()?.takeIf { lr.worthKeeping(it) }
        val saved = live?.let { com.daand.drivemusic.obd.LastReading.Saved(it, obd.rangeKm(it)) } ?: lr.load(ctx)
        if (saved == null) {
            text(if (dutch) (if (prefs.obdEnabled) "Nog geen meting bewaard. Na je volgende rit met de adapter blijven de " +
                "laatste waarden van de auto (accu, brandstof, motortemperatuur en de rest) hier staan tussen ritten."
                else "Hiervoor is een Bluetooth OBD-adapter nodig. Zet hem aan onder Car data; na een rit staan de laatste waarden hier.")
            else if (prefs.obdEnabled) "No reading saved yet. After your next drive with the adapter, the car's last values " +
                "(battery, fuel, engine temperature and everything else it shares) stay here between drives."
                else "Needs a Bluetooth OBD adapter. Turn it on under Car data; after a drive the car's last values show here.")
            button("Open Car data") { host.go(Page.OBD) }
            return
        }
        val at = saved.snapshot.at
        text(if (live != null) (if (dutch) "Live - de auto antwoordt nu." else "Live - the car is answering right now.")
            else (if (dutch) "Laatst gelezen " else "Last read ") + lr.ago(System.currentTimeMillis() - at, dutch) + " · " +
                java.text.SimpleDateFormat("EEE d MMM, HH:mm", java.util.Locale.getDefault()).format(java.util.Date(at)))
        liveReport((if (dutch) "In één oogopslag" else "At a glance") + "\n" +
            lr.glance(saved, dutch).joinToString("\n") { (k, v) -> "  $k: $v" })
        // The changes are kept with the saved reading; while live, show the ones saved so far this drive.
        val changes = if (live != null) lr.load(ctx) else saved
        changes?.changesSince?.let { since ->
            liveReport((if (dutch) "Sinds de rit ervoor (" + lr.gap(changes.snapshot.at - since, true) + " eerder)"
                else "Since the drive before (" + lr.gap(changes.snapshot.at - since) + " earlier)") + "\n" +
                changes.changes.ifEmpty { listOf(if (dutch) "geen veranderingen" else "no changes") }.joinToString("\n") { "  $it" })
        }
        header(if (dutch) "Alles wat de auto deelde" else "Everything the car shared")
        liveReport(com.daand.drivemusic.obd.CarStatusText.report(saved.snapshot, dutch))
        text(if (dutch) "Elke 30 s tijdens het rijden en aan het eind van de rit op je telefoon bewaard: zo was de auto toen " +
            "hij voor het laatst antwoordde. Snelheid en toerental zijn van dat moment, niet van nu."
            else "Saved on your phone every 30 s while driving and when the drive ends, so this is how the car was when " +
            "it last answered. Speed and revs are from that moment, not now.")
    }

    /**
     * The top of the Trips page, like a car maker's stats screen: the driving score in a ring with this month's
     * km and consumption beside it, this week's drive days (and the streak), then km per month as bars.
     */
    fun tripStatsHeader(trips: List<com.daand.drivemusic.obd.TripRecord>, now: Long) {
        val stats = com.daand.drivemusic.obd.TripStats
        val dutch = prefs.greetingDutch
        val monthStart = java.time.LocalDate.now().withDayOfMonth(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val month = com.daand.drivemusic.obd.TripHistory.totals(trips, monthStart)
        fun big(label: String, value: String, color: Int) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(6))
            addView(TextView(ctx).apply { text = label; textSize = 14f; setTextColor(Style.TEXT2) })
            addView(TextView(ctx).apply {
                text = value; textSize = 26f; setTextColor(color); fontFeatureSettings = Style.TABULAR
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
        }
        addCard(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(12), dp(4), dp(4))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
                addView(ScoreRingView(ctx).apply { value = stats.recentScore(trips, now) },
                    LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
                addView(TextView(ctx).apply {
                    text = if (dutch) "Rijstijl · 30 dagen" else "Driving score · 30 days"; textSize = 12f; setTextColor(Style.TEXT2)
                    gravity = android.view.Gravity.CENTER; setPadding(0, dp(6), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(20) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(big(if (dutch) "Deze maand" else "This month", "%.0f km".format(java.util.Locale.ROOT, month.km), Style.GREEN))
                addView(big(if (dutch) "Verbruik" else "Consumption",
                    (month.per100 ?: com.daand.drivemusic.obd.TripHistory.typicalPer100(trips))?.let { "%.1f L/100".format(java.util.Locale.ROOT, it) } ?: "–",
                    Style.TEXT))
                addView(big(if (dutch) "Ritten" else "Drives", "${month.trips}", Style.TEXT))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        })
        val streak = stats.streak(trips, now)
        addCard(TextView(ctx).apply {
            text = when {
                streak >= 2 -> if (dutch) "$streak dagen op rij gereden" else "$streak-day streak"
                else -> if (dutch) "Deze week" else "This week"
            }
            textSize = 17f; setTextColor(Style.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(4), dp(22), dp(4), dp(10))
        })
        addCard(WeekDotsView(ctx).apply {
            days = stats.week(trips, now); today = java.time.LocalDate.now().dayOfWeek.value - 1; this.dutch = dutch
            contentDescription = (if (dutch) "Gereden deze week: " else "Driven this week: ") + days.count { it } + (if (dutch) " dagen" else " days")
        })
        val months = stats.months(trips, now)
        addCard(MonthBarsView(ctx).apply {
            scaleTop = stats.scaleTop(months.maxOf { it.second }); this.dutch = dutch; this.months = months
            setPadding(0, dp(12), 0, 0)
        })
    }

}
