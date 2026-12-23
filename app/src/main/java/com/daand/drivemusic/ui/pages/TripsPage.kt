package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import com.daand.drivemusic.*
import com.daand.drivemusic.ui.Sheet

/** Trips: the history, costs, and the fuel price they use (looked up here, also when the app opens). */
@SuppressLint("SetTextI18n")
class TripsPage(host: PageHost) : SettingsPage(host) {

    override fun render() {
        pageHeader()
        val trips = com.daand.drivemusic.obd.TripHistory.load(ctx)
        if (trips.isEmpty()) {
            text("Your drives appear here once the OBD adapter is connected: distance, fuel, costs and a driving score.")
            if (!prefs.obdEnabled) {
                warnCard("Trips need the adapter: the car reports distance and fuel, and the app can't guess them.",
                    action = "Set up the adapter") { host.go(Page.OBD) }
            } else if (prefs.obdDevice.isBlank()) {
                warnCard("No adapter chosen yet, so no trips are being recorded.",
                    action = "Choose the adapter") { host.go(Page.OBD) }
            }
            return
        }
        val price = prefs.fuelPriceForCosts   // fetched for your area while it's fresh, else what you typed
        val now = System.currentTimeMillis()
        host.statsPage.tripStatsHeader(trips, now)
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.DAY_OF_WEEK, cal.firstDayOfWeek)
        val weekStart = cal.timeInMillis
        val monthStart = java.util.Calendar.getInstance().apply { set(java.util.Calendar.DAY_OF_MONTH, 1); set(java.util.Calendar.HOUR_OF_DAY, 0) }.timeInMillis
        fun line(label: String, since: Long) {
            val t = com.daand.drivemusic.obd.TripHistory.totals(trips, since)
            if (t.trips == 0) return
            // Two deliberate lines: a narrow card can't fit five values, and wrapped at the separators
            // the break lands on a "·", which then dangles at the start of the next line.
            val distance = listOfNotNull(
                "%.0f km".format(java.util.Locale.ROOT, t.km),
                t.per100?.let { "%.1f L/100".format(java.util.Locale.ROOT, it) },
            ).joinToString(" · ")
            // Each drive is priced with the price from its own day, so the totals don't move when you
            // update the fuel price. Drives from before this was kept fall back to today's price.
            val cost = trips.filter { it.at >= since }.sumOf { it.cost(price) }
            val fuel = listOfNotNull(
                if (t.litres > 0) "%.1f L".format(java.util.Locale.ROOT, t.litres) else null,
                if (price > 0 && cost > 0) "€%.2f".format(java.util.Locale.ROOT, cost) else null,
                if (t.trips == 1) "1 trip" else "${t.trips} trips",
            ).joinToString(" · ")
            statRow(label, if (fuel.isEmpty()) distance else "$distance\n$fuel", LineIcon.Kind.CALENDAR)
        }
        // Last month in a sentence (also said once in the first greeting of the month).
        run {
            val last = java.time.YearMonth.now().minusMonths(1)
            MonthlySummary.text(MonthlySummary.month(trips, last, price), MonthlySummary.month(trips, last.minusMonths(1), price), prefs.greetingDutch, false)
                ?.let { header("Last month"); text(it) }
        }
        header("Totals")
        com.daand.drivemusic.obd.TripStats.recentScore(trips, now)?.let { statRow("Driving score, 30 days", "$it / 100", LineIcon.Kind.GAUGE) }
        line("This week", weekStart)
        line("This month", monthStart)
        line("All time", 0)
        if (price <= 0) text("Set the fuel price under Car data (OBD) → Your car to see costs.")

        // Fill-ups the adapter saw (the fuel level jumped between two drives).
        header("Fill-ups")
        val fills = com.daand.drivemusic.obd.FuelLog.decode(prefs.fuelLog)
        if (fills.isEmpty()) text("Seen by the adapter: when the fuel level is 10+ points higher at the start of a drive than " +
            "where the last one ended. After two fill-ups you'll see what the car really uses.")
        else {
            val real = com.daand.drivemusic.obd.FuelLog.consumption(fills, prefs.tankLitres, { a, b -> trips.filter { it.at in a until b }.sumOf { it.km } })
            real?.let { c ->
                statRow("Real consumption", "%.1f L/100 over %.0f km".format(java.util.Locale.ROOT, c.per100, c.km))
                com.daand.drivemusic.obd.FuelLog.costPerKm(c, price.takeIf { it > 0 } ?: fills.last().price)?.let {
                    statRow("Fuel per km", "€%.3f".format(java.util.Locale.ROOT, it))
                }
            } ?: text("After the next fill-up (and 100+ km in between) you'll see what the car really uses.")
            val fmt = java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault())
            fills.takeLast(5).reversed().forEach { f ->
                statRow(fmt.format(java.util.Date(f.at)), "%d%% → %d%% · ≈ %.0f L".format(java.util.Locale.ROOT, f.beforePct, f.afterPct, f.litres) +
                    if (f.price > 0) " · ≈ €%.0f".format(java.util.Locale.ROOT, f.cost) else "")
            }
        }
        header("Recent drives")
        val fmt = java.text.SimpleDateFormat("EEE d MMM, HH:mm", java.util.Locale.getDefault())
        for (t in trips.sortedBy { it.at }.takeLast(30).reversed()) {  // newest first
            statRow(fmt.format(java.util.Date(t.at)), com.daand.drivemusic.obd.TripNotice.text(t, price, prefs.greetingDutch, multiline = true) +
                if (t.codes.isNotEmpty()) "\n${t.codes.joinToString()}" else "")
        }
        header("History")
        button("Clear trip history", danger = true, icon = LineIcon.Kind.TRASH) {
            Sheet(ctx, "Clear all trips?").text("Distance, fuel and costs for every drive - this can't be undone.")
                .button("Clear", danger = true) { com.daand.drivemusic.obd.TripHistory.clear(ctx); host.refresh() }.button("Cancel").show()
        }
    }

    /**
     * Fuel price for the cost per trip: looked up for the area you're in (ANWB's station database,
     * every Dutch fuel station, no account), with the price you type in as the fallback.
     */
    fun fuelPriceSection() {
        val fuel = FuelPrices.Fuel.of(prefs.fuelType)
        switch("Look up the fuel price for my area", prefs.fuelPriceAuto, LineIcon.Kind.SEARCH,
            help = "Needs your location (approximate is enough) and internet. The position is rounded to about a kilometre before it is sent.") { on ->
            prefs.fuelPriceAuto = on
            DriveLog.log("Setting changed: automatic fuel price = $on")
            if (on) refreshFuelPrice("you turned automatic lookup on")
            host.refresh()
        }
        if (prefs.fuelPriceAuto) {
            val quoted = prefs.fuelPriceQuoted
            val at = prefs.fuelPriceQuoteAt
            when {
                quoted > 0 && System.currentTimeMillis() - at <= FuelPrices.USABLE_MS -> {
                    setting(fuel.en, "€%.3f per litre".format(java.util.Locale.ROOT, quoted), "Refresh", LineIcon.Kind.FUEL) {
                        refreshFuelPrice("you tapped refresh")
                    }
                    if (prefs.fuelPriceQuoteSource.isNotEmpty()) text(prefs.fuelPriceQuoteSource + " · " + ageText(at))
                }
                fuelPriceFetching -> button("Looking up the price around you...", enabled = false, icon = LineIcon.Kind.FUEL) { }
                quoted > 0 -> {
                    setting(fuel.en, "€%.3f (out of date)".format(java.util.Locale.ROOT, quoted), "Refresh", LineIcon.Kind.FUEL) {
                        refreshFuelPrice("you tapped refresh")
                    }
                    text("Older than a week: costs use the price you typed in until this is refreshed.")
                }
                else -> setting(fuel.en, "not looked up yet", "Look up", LineIcon.Kind.FUEL) { refreshFuelPrice("you tapped look up") }
            }
            setting("Fuel", fuel.en, icon = LineIcon.Kind.FUEL) {
                Sheet(ctx, "Which fuel does the car take?").apply {
                    FuelPrices.Fuel.values().forEach { f ->
                        item(f.en, chosen = f == fuel) {
                            prefs.fuelType = f.code
                            prefs.fuelTypeSetByUser = true
                            refreshFuelPrice("you changed the fuel type"); host.refresh()
                        }
                    }
                }.show()
            }
        }
        setting(if (prefs.fuelPriceAuto) "Price if the lookup fails" else "Fuel price",
            if (prefs.fuelPrice > 0) "€%.2f per litre".format(java.util.Locale.ROOT, prefs.fuelPrice) else "not set", icon = LineIcon.Kind.FUEL) {
            host.askNumber("Fuel price per litre (€)", "e.g. 2.05 - leave empty to hide costs", prefs.fuelPrice) {
                // Say so when the number is out of range instead of quietly storing something else (tank
                // size already works that way) - a typo like "20" used to become €10 without a word.
                if (it < 0.0 || it > 10.0) host.toast("Enter a price between €0 and €10 per litre")
                else { prefs.fuelPrice = it; host.refresh() }
            }
        }
    }

    private fun ageText(at: Long): String {
        val mins = ((System.currentTimeMillis() - at) / 60_000L).coerceAtLeast(0)
        return when {
            mins < 2 -> if (prefs.greetingDutch) "net opgehaald" else "just fetched"
            mins < 60 -> if (prefs.greetingDutch) "$mins min geleden" else "$mins min ago"
            mins < 48 * 60 -> if (prefs.greetingDutch) "${mins / 60} u geleden" else "${mins / 60} h ago"
            else -> if (prefs.greetingDutch) "${mins / (24 * 60)} dagen geleden" else "${mins / (24 * 60)} days ago"
        }
    }

    /**
     * One request for the stations in a box around you, off the main thread. Called when the app opens
     * (at most every few hours) and when you tap Look up / Refresh.
     */
    fun refreshFuelPrice(reason: String) {
        if (!prefs.fuelPriceAuto || fuelPriceFetching) return
        val fuel = FuelPrices.Fuel.of(prefs.fuelType)
        fuelPriceFetching = true
        // Why it happened: three lookups in half a minute in your log looked like a bug until the cause
        // (you tapping "refresh") was in the line as well.
        DriveLog.log("FUEL: looking up the price ($reason)")
        Thread({
            val here = com.daand.drivemusic.DriveUpdates.whereAreWe(ctx)
                ?: prefs.weatherLat.takeIf { !it.isNaN() }?.let { lat -> prefs.weatherLon.takeIf { !it.isNaN() }?.let { lon -> lat to lon } }
            val quote: FuelPrices.Quote? = if (here == null) {
                // Nothing was asked of the network, so this must not start the "don't try again" timer:
                // granting location (or one drive, which sets weatherLat) has to be enough on its own.
                DriveLog.log("FUEL: no position yet - keeping the manual price")
                null
            } else {
                // A real attempt: remembered even when it fails, so opening the app a minute later
                // doesn't hammer a server that just said no.
                prefs.fuelPriceTriedAt = System.currentTimeMillis()
                try {
                    FuelPrices.fetch(here.first, here.second, fuel)
                } catch (e: Throwable) {
                    // Throwable, not Exception: a huge answer can fail with an Error, and then the flag
                    // below would stay set and the page would say "looking up..." for the whole session.
                    DriveLog.log("FUEL: lookup failed (${e.javaClass.simpleName}: ${e.message})")
                    null
                }
            }
            ctx.runOnUiThread {
                fuelPriceFetching = false
                if (quote != null) {
                    prefs.fuelPriceQuoted = quote.euro
                    prefs.fuelPriceQuoteAt = System.currentTimeMillis()
                    prefs.fuelPriceQuoteSource = if (quote.national) {
                        // The station service had nothing, so this is the official country-wide figure:
                        // say so, or it looks like the price at the pump around the corner.
                        val month = FuelPrices.periodLabel(quote.nationalMonth ?: "", prefs.greetingDutch)
                        if (prefs.greetingDutch) "landelijk gemiddelde ($month)" else "national average ($month)"
                    } else {
                        listOfNotNull(
                            listOf(quote.nearestName, quote.nearestPlace).filter { it.isNotBlank() }.joinToString(", ").takeIf { it.isNotEmpty() },
                            "%.1f km".format(java.util.Locale.ROOT, quote.nearestKm),
                            if (prefs.greetingDutch) "mediaan van ${quote.stations} stations" else "median of ${quote.stations} stations",
                        ).joinToString("\u00A0· ")
                    }
                }
                if (!ctx.isDestroyed && host.page == Page.OBD) host.refresh()
            }
        }, "fuel-price").start()
    }

    /** A fuel-price lookup is running (one at a time). */
    private var fuelPriceFetching = false
}
