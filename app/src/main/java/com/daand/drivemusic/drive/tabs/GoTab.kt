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
    lateinit var rise: Rise; private set
    /** Find fuel's answer: a Choice, a message, or null while looking / not looked yet. */
    private var fuelResult: Any? = null
    private var fuelAt = 0L
    private var fuelLooking = false

    fun build(): View {
        // Four big tiles that fill the page: nothing to scroll.
        goList = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(kit.dp(14), a.topRoom, kit.dp(14), kit.dp(4)) }
        rise = Rise(goList)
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
        val how = if (dutch) "Hoe staan we ervoor?" else "How are we doing?"
        // Portrait: 2 x 2 and the question under it. Landscape: one row, so the tiles are tall enough for their text.
        val rows = if (kit.wide) listOf(four + kit.tile(LineIcon.Kind.SPEAKER, how, "") { tellHowWeAre(how) }) else four.chunked(2)
        for (row in rows) {
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            for (t in row) r.addView(t, kit.hLp(1f))
            goList.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        if (!kit.wide) goList.addView(LinearLayout(a).apply { addView(kit.goRow(LineIcon.Kind.SPEAKER, how, if (dutch) "Motor, brandstof en files" else "Engine, fuel and traffic") { tellHowWeAre(how) }, kit.hLp(1f).apply { height = -2 }) })
        rise.goOn()
    }

    /** Says it over the music, or just says it when there is no drive. */
    private fun tellHowWeAre(title: String) {
        if (Voice.speaking) { Voice.stop("tapped again"); return }
        val p = Prefs(a); val text = com.daand.drivemusic.obd.ObdManager.howAreWe(p)
        val s = DriveMonitorService.instance
        if (s?.inDrive == true) s.sayOverMusic(text, title, "how are we doing") else Greeter(a).speak(text, p.greetingDutch) {}
    }

    // ---------------------------------------------------------------- the pop-up panel (⋯, Call, Near you, All stations)

    var sheetView: View? = null

    /** It slides away; what is under it works again at once. */
    fun closeSheet() {
        val v = sheetView as? Panel ?: return
        sheetView = null
        val y = v.box.translationY; val dim = v.dim.alpha
        Motion.slot(v, R.id.motion_page, Motion.play(260, 0, Motion.OUT, { v.box.translationY = y + (v.box.height - y) * it; v.dim.alpha = dim * (1 - it) }) { a.rootFrame.removeView(v) })
    }

    /** The dark over Drive Mode and, from the bottom up, the panel itself ([box]). */
    private inner class Panel : android.widget.FrameLayout(a) {
        val dim = View(a).apply { setBackgroundColor(0x99000000.toInt()); setOnClickListener { closeSheet() } }
        val box = LinearLayout(a)
        /** On its way out it takes no taps. */
        override fun dispatchTouchEvent(e: android.view.MotionEvent) = sheetView === this && super.dispatchTouchEvent(e)
    }

    /** A panel with big rows, sliding up from below; a tap acts and closes it. One big Close at the bottom (thumb reach). */
    fun showSheet(title: String, items: List<SheetItem>) {
        closeSheet()
        val dutch = Prefs(a).greetingDutch
        val panel = Panel(); val foot = kit.dp(32)   // its round foot stays under the screen's edge
        val box = panel.box.apply {
            orientation = LinearLayout.VERTICAL; background = com.daand.drivemusic.ui.Sheet.paper(kit.dp(30).toFloat()); setPadding(kit.dp(14), kit.dp(20), kit.dp(14), kit.dp(12) + foot)
            isClickable = true   // taps don't fall through to Drive Mode underneath
        }
        box.addView(TextView(a).apply { text = title; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; textSize = 24f; setPadding(kit.dp(6), 0, kit.dp(6), kit.dp(12)) })
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        for (it in items) list.addView(kit.goRow(it.icon, it.title, it.sub, titleLines = 2, onClick = it.onClick?.let { act -> { closeSheet(); act() } }).apply {
                minimumHeight = kit.dp(if (kit.wide) 64 else 80) },
            LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = kit.dp(10) })
        box.addView(android.widget.ScrollView(a).apply { addView(list) }, LinearLayout.LayoutParams(-1, -2, 1f))
        box.addView(Button(a).apply {
            text = if (dutch) "Sluiten" else "Close"; isAllCaps = false; textSize = 20f; setTextColor(Style.TEXT); typeface = Ui.MEDIUM
            background = Style.button(Style.GLASS, kit.dp(Style.R_BIG).toFloat()); stateListAnimator = null
            setOnClickListener { closeSheet() }; Feel.press(this)
        }, LinearLayout.LayoutParams(-1, kit.dp(if (kit.wide) 56 else 68)).apply { topMargin = kit.dp(8) })
        panel.addView(panel.dim, -1, -1)
        panel.addView(box, android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM).apply { topMargin = kit.dp(if (kit.wide) 12 else 40); bottomMargin = -foot })
        sheetView = panel
        a.rootFrame.addView(panel, android.widget.FrameLayout.LayoutParams(-1, -1))
        if (!Motion.enabled) return
        panel.dim.alpha = 0f; box.visibility = View.INVISIBLE
        box.post {
            if (sheetView !== panel) return@post
            box.visibility = View.VISIBLE
            val from = box.height.toFloat(); box.translationY = from
            Motion.slot(panel, R.id.motion_page, Motion.play(460, 0, Motion.OUT, { box.translationY = from * (1 - it); panel.dim.alpha = minOf(1f, it * 1.4f) }))
            Motion.enter(list)
        }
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
