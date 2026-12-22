package com.daand.drivemusic.drive.tabs

import android.annotation.SuppressLint
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*

/** The Go tab: fuel, home, work, calls - four big tiles - and the pop-up panel the other tabs use too. */
@SuppressLint("SetTextI18n")
internal class GoTab(private val a: DriveModeActivity) {
    private val kit get() = a.kit

    private lateinit var goList: LinearLayout
    /** Find fuel's answer: a Choice, a message, or null while looking / not looked yet. */
    private var fuelResult: Any? = null
    private var fuelAt = 0L
    private var fuelLooking = false

    fun build(): View {
        // Four big tiles that fill the page: nothing to scroll.
        goList = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(kit.dp(14), a.topRoom, kit.dp(14), kit.dp(4)) }
        return goList
    }


    /** Fills the Go tab; the fuel search starts by itself the first time (and again after 10 minutes). */
    fun refresh() {
        if (!::goList.isInitialized) return
        val p = Prefs(a)
        val dutch = p.greetingDutch
        if (!fuelLooking && (fuelResult == null || System.currentTimeMillis() - fuelAt > 10 * 60_000L)) lookForFuel()
        goList.removeAllViews()

        val fuelTile = when (val r = fuelResult) {
            is FuelStops.Choice -> {
                val good = if (dutch) "Dichtbij, goede prijs" else "Nearest good price"
                val cheap = if (dutch) "Goedkoopste" else "Cheapest"
                fun line(st: FuelStops.Stop) = "%s · €%.3f · %.1f km".format(java.util.Locale.ROOT, st.station.name, st.price, st.km)
                kit.tile(LineIcon.Kind.FUEL, if (dutch) "Tanken" else "Fuel", "%s €%.3f\n%.1f km".format(java.util.Locale.ROOT, r.nearestGood.station.name, r.nearestGood.price, r.nearestGood.km)) {
                    if (r.nearestGood == r.cheapest) navigate(r.cheapest, "$good · $cheap")
                    else showSheet(if (dutch) "Tanken" else "Fuel", listOf(
                        SheetItem(LineIcon.Kind.FUEL, good, line(r.nearestGood)) { navigate(r.nearestGood, good) },
                        SheetItem(null, cheap, line(r.cheapest)) { navigate(r.cheapest, cheap) }))
                }
            }
            is String -> kit.tile(LineIcon.Kind.FUEL, if (dutch) "Tanken" else "Fuel", if (dutch) "Lukt nu niet - tik opnieuw" else "Not now - tap to retry") { fuelResult = null; refresh() }
            else -> kit.tile(LineIcon.Kind.FUEL, if (dutch) "Tanken" else "Fuel", if (dutch) "Zoeken…" else "Looking…", onClick = null)
        }
        fun placeTile(icon: LineIcon.Kind, label: String, enc: String) = Shortcuts.decodePlace(enc).let { place ->
            if (place == null) kit.tile(icon, label, if (dutch) "Nog niet ingesteld (app → Car screen)" else "Not set (app → Car screen)", onClick = null)
            else kit.tile(icon, label, if (dutch) "Waze, autoscherm" else "Waze, car screen") { navigate(place.lat, place.lon, "NAVIGATE: to $label") }
        }
        val favs = Shortcuts.decodeFavourites(p.favourites)
        val callTile = kit.tile(LineIcon.Kind.PHONE, if (dutch) "Bellen" else "Call",
            favs.joinToString(" · ") { it.name }.ifEmpty { if (dutch) "Kies favorieten in de app" else "Pick favourites in the app" }) {
            if (favs.isEmpty()) showSheet(if (dutch) "Bellen" else "Call", listOf(SheetItem(LineIcon.Kind.PHONE,
                if (dutch) "Nog geen favorieten" else "No favourites yet", if (dutch) "Kies er tot 3 in de app → Car screen" else "Pick up to 3 in the app → Car screen", null)))
            else showSheet(if (dutch) "Bellen" else "Call", favs.mapIndexed { i, fav ->
                SheetItem(LineIcon.Kind.PHONE, fav.name, if (dutch) "Handsfree via de auto" else "Hands-free through the car") { call(fav, i) } })
        }
        val four = listOf(fuelTile, placeTile(LineIcon.Kind.HOME, if (dutch) "Naar huis" else "Home", p.placeHome),
            placeTile(LineIcon.Kind.WORK, if (dutch) "Naar werk" else "Work", p.placeWork), callTile)
        // Portrait: 2 x 2. Landscape: one row of four, so the tiles are tall enough for their text.
        val rows = four.chunked(if (kit.wide) 4 else 2)
        for (row in rows) {
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            for (t in row) r.addView(t, kit.hLp(1f))
            goList.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    // ---------------------------------------------------------------- the pop-up panel (⋯, Call, Near you, All stations)

    var sheetView: View? = null

    fun closeSheet() { sheetView?.let { a.rootFrame.removeView(it) }; sheetView = null }

    /** Full-screen panel with big rows; a tap acts and closes it. One big Close at the bottom (thumb reach). */
    fun showSheet(title: String, items: List<SheetItem>) {
        closeSheet()
        val dutch = Prefs(a).greetingDutch
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; background = com.daand.drivemusic.drive.SkyDrawable(); setPadding(kit.dp(14), kit.dp(18), kit.dp(14), kit.dp(12))
            isClickable = true   // taps don't fall through to Drive Mode underneath
        }
        box.addView(TextView(a).apply { text = title; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; textSize = 24f; setPadding(kit.dp(6), 0, kit.dp(6), kit.dp(12)) })
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        for (it in items) list.addView(kit.goRow(it.icon, it.title, it.sub, titleLines = 2, onClick = it.onClick?.let { act -> { closeSheet(); act() } }).apply {
                minimumHeight = kit.dp(if (kit.wide) 64 else 80) },
            LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = kit.dp(10) })
        box.addView(android.widget.ScrollView(a).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        box.addView(Button(a).apply {
            text = if (dutch) "Sluiten" else "Close"; isAllCaps = false; textSize = 20f; setTextColor(Style.TEXT); typeface = Ui.MEDIUM
            setCompoundDrawablesRelative(LineIcon(LineIcon.Kind.CLOSE, Style.TEXT).apply { setBounds(0, 0, kit.dp(24), kit.dp(24)) }, null, null, null)
            compoundDrawablePadding = kit.dp(12)
            background = Style.button(Style.GLASS, kit.dp(Style.R_BIG).toFloat()); stateListAnimator = null
            setOnClickListener { closeSheet() }; Feel.press(this)
        }, LinearLayout.LayoutParams(-1, kit.dp(if (kit.wide) 56 else 68)).apply { topMargin = kit.dp(8) })
        sheetView = box
        a.rootFrame.addView(box, android.widget.FrameLayout.LayoutParams(-1, -1))
    }

    private fun lookForFuel() {
        fuelLooking = true
        val dutch = Prefs(a).greetingDutch
        val fuel = FuelPrices.Fuel.of(Prefs(a).fuelType)
        Thread({
            val here = currentPosition()
            val result: Any = when {
                here == null -> if (dutch) "Je locatie is niet bekend. Sta locatie toe voor Bijrijder." else "Your position isn't known. Allow location for Bijrijder."
                else -> try {
                    FuelStops.choose(FuelPrices.stationsAround(here.first, here.second), here.first, here.second, fuel)
                        ?: (if (dutch) "Geen tankstation met ${fuel.nl} binnen 15 km." else "No station selling ${fuel.en} within 15 km.")
                } catch (e: Exception) {
                    DriveLog.log("FUEL: station lookup failed (${e.javaClass.simpleName}: ${e.message})")
                    if (dutch) "De prijzen zijn nu niet op te halen (geen bereik?)." else "Couldn't get the prices right now (no signal?)."
                }
            }
            a.runOnUiThread {
                fuelLooking = false
                fuelResult = result; fuelAt = System.currentTimeMillis()
                if (!a.isDestroyed) refresh()
            }
        }, "find-fuel").start()
    }

    /** Your position for the fuel search, on the phone only: a recent fix, else a fresh one (≤ 10 s). */
    private fun currentPosition(): Pair<Double, Double>? = Here.position(a)

    private fun navigate(stop: FuelStops.Stop, why: String) = navigate(stop.station.lat, stop.station.lon,
        "FUEL: navigating to a station", " ($why, €%.3f, %.1f km)".format(java.util.Locale.ROOT, stop.price, stop.km))

    /** Turn-by-turn in Waze (shows on the car screen too); Google Maps, then any maps app, if it isn't there. */
    private fun navigate(lat: Double, lon: Double, what: String, detail: String = "") {
        // Best: Android Auto opens your navigation app (Waze) on the car screen; the phone stays here.
        if (com.daand.drivemusic.car.CarLink.navigate(lat, lon)) {
            DriveLog.log("$what on the car screen$detail")
            return
        }
        val tries = listOf(
            "Waze" to android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(FuelStops.wazeUri(lat, lon))).setPackage("com.waze"),
            "Google Maps" to android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(FuelStops.navUri(lat, lon))).setPackage("com.google.android.apps.maps"),
            "a maps app" to android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("geo:$lat,$lon?q=$lat,$lon")),
        )
        for ((app, intent) in tries) {
            try {
                a.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                // The route reaches Waze (also on the car screen when it runs there); Drive Mode goes straight
                // back on top of the phone - same moment, while we're still in front (that's what allows it).
                a.startActivity(android.content.Intent(a, DriveModeActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                DriveLog.log("$what with $app, Drive Mode kept in front$detail")
                return
            } catch (e: android.content.ActivityNotFoundException) { /* next one */ }
        }
        DriveLog.log("$what: no maps app to navigate with")
    }

    /** A favourite: through the car's own phone screen when Bijrijder runs there, else straight from the phone (audio goes to the car). */
    private fun call(f: Shortcuts.Favourite, index: Int) {
        val where = when {
            com.daand.drivemusic.car.CarLink.call(f.number) -> "on the car screen"
            else -> {
                val direct = a.checkSelfPermission(android.Manifest.permission.CALL_PHONE) == android.content.pm.PackageManager.PERMISSION_GRANTED
                val uri = android.net.Uri.parse(Shortcuts.telUri(f.number))
                try {
                    a.startActivity(android.content.Intent(if (direct) android.content.Intent.ACTION_CALL else android.content.Intent.ACTION_DIAL, uri)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    if (direct) "from the phone" else "dialer opened (allow calls in the app for one tap)"
                } catch (e: Exception) { "failed (${e.javaClass.simpleName})" }
            }
        }
        DriveLog.log("CALL: favourite ${index + 1} from Drive Mode - $where")   // no name, no number
    }

    fun tick() {}
    fun room(top: Int) = goList.setPadding(goList.paddingLeft, top, goList.paddingRight, goList.paddingBottom)
    fun onResume() {}
    fun onPause() {}
    fun onDestroy() {}
}
