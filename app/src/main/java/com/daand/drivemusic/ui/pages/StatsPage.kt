package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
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
     * The top of the Trips page: the last drive's score large on the sky, its speed as a line, this month in three numbers,
     * then this week's drive days (and the streak) and km per month as bars.
     */
    fun tripStatsHeader(trips: List<com.daand.drivemusic.obd.TripRecord>, now: Long) {
        val stats = com.daand.drivemusic.obd.TripStats
        val dutch = prefs.greetingDutch
        val loc = if (dutch) java.util.Locale("nl") else java.util.Locale.ENGLISH
        val last = trips.maxBy { it.at }
        fun words(t: String, sp: Float, c: Int = Style.TEXT) = TextView(ctx).apply { text = t; textSize = sp; typeface = Ui.MEDIUM; setTextColor(c); fontFeatureSettings = Style.TABULAR }
        addCard(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.BOTTOM; setPadding(dp(8), 0, dp(8), dp(8))
            last.score?.let { score ->
                addView(TextView(ctx).apply {
                    text = "$score"; setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 104f); typeface = Ui.LIGHT; letterSpacing = -0.05f
                    setTextColor(Style.TEXT); includeFontPadding = false; contentDescription = (if (dutch) "Rijstijl " else "Driving score ") + score
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(16) })
            }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(16))
                addView(words(stats.style(last.score, dutch), 20f))
                addView(words("%.1f km ".format(loc, last.km) + if (dutch) "in ${last.minutes} minuten" else "in ${last.minutes} minutes", 15f, Style.SOFT))
            }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        if (last.speeds.size > 5) addBleed(SpeedLineView(ctx).apply { speeds = last.speeds; this.dutch = dutch }, dp(190))
        val monthStart = java.time.LocalDate.now().withDayOfMonth(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val month = com.daand.drivemusic.obd.TripHistory.totals(trips, monthStart)
        val price = prefs.fuelPriceForCosts
        val cost = trips.filter { it.at >= monthStart }.sumOf { it.cost(price) }
        val per100 = month.per100 ?: com.daand.drivemusic.obd.TripHistory.typicalPer100(trips)
        addCard(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(18), dp(8), dp(4))
            fun value(label: String, number: String, unit: String, w: Float) = addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(words(label, 14f, Style.SOFT))
                addView(LinearLayout(ctx).apply { addView(words(number, 24f)); addView(words(" $unit", 15f, Style.SOFT)) })
            }, LinearLayout.LayoutParams(if (w > 0) 0 else -2, -2, w))
            value(java.time.LocalDate.now().month.getDisplayName(java.time.format.TextStyle.FULL_STANDALONE, loc).replaceFirstChar { it.uppercase() }, "%.0f".format(loc, month.km), "km", 1f)
            value(if (dutch) "Verbruik" else "Consumption", per100?.let { "%.1f".format(loc, it) } ?: "–", "L/100", 1f)
            if (cost > 0) value(if (dutch) "Brandstof" else "Fuel", "€ %.0f".format(loc, cost), "", 0f)
            else value(if (dutch) "Ritten" else "Drives", "${month.trips}", "", 0f)
        })
        val streak = stats.streak(trips, now)
        addCard(TextView(ctx).apply {
            text = when {
                streak >= 2 -> if (dutch) "$streak dagen op rij gereden" else "$streak-day streak"
                else -> if (dutch) "Deze week" else "This week"
            }
            textSize = 17f; setTextColor(Style.TEXT); typeface = Ui.MEDIUM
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
