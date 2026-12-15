package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import com.daand.drivemusic.*

/** Android Auto set-up, FM to the car, Home / Work, call favourites; also the car photo and contact pickers' results. */
@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class CarPage(host: PageHost) : SettingsPage(host) {

    override fun render() {
        pageHeader()
        text("Android Auto hides apps that aren't from the Play Store until you allow them once. " +
            "This takes a minute and survives updates.")
        button("Open Android Auto settings", accent = true) { openAndroidAutoSettings() }
        header("In Android Auto")
        stepRow(1, "Scroll down to Version (Versie) and tap it about 10 times → OK.")
        stepRow(2, "Tap ⋮ (top right) → Developer settings (Ontwikkelaarsinstellingen).")
        stepRow(3, "Tick Unknown sources (Onbekende bronnen).")
        stepRow(4, "Back in the Android Auto settings → Customise launcher (Launcher aanpassen) → tick Bijrijder.")
        stepRow(5, "Unplug the phone and reconnect it.")
        header("What you get")
        text("Bijrijder in the car's app grid, so the phone can stay in its holder: play / next, Find fuel " +
            "(Waze on the car screen), Navigate home or to work, Call a favourite, and under More: previous, " +
            "like / dislike, auto-resume and the weather. The Welcome button replays the greeting (or skips it).")

        header("FM to the car")
        text("No Bluetooth or AUX in the car: the screen sends the sound to the car radio over FM. A real station " +
            "on (or next to) that frequency means crackle. This finds a frequency nobody uses where you drive " +
            "(here, Home and Work) - set it on the screen and on the car radio.")
        val fm = prefs.fmFrequency
        stepperLike("Your FM frequency: " + (if (fm > 0) "%.1f MHz".format(java.util.Locale.ROOT, fm) else "not set"), if (fm > 0) "Change" else "Set") {
            host.askText("FM frequency", "87.5 - 108.0, e.g. 107.9", if (fm > 0) "%.1f".format(java.util.Locale.ROOT, fm) else "", numeric = true) { v ->
                val f = FmTip.parseMhz(v)
                if (f == null) host.toast("FM runs from 87.5 to 108.0 MHz - check the number on the screen") else { prefs.fmFrequency = f; host.refresh() }
            }
        }
        button("Find the best FM frequency here", accent = true) { findFmFrequency() }

        header("Navigate (Home / Work)")
        for ((label, enc) in listOf("Home" to prefs.placeHome, "Work" to prefs.placeWork)) {
            val place = Shortcuts.decodePlace(enc)
            stepperLike("$label: ${place?.name ?: "not set"}", if (place == null) "Set" else "Change") { askPlace(label) }
        }

        header("Call (up to ${Shortcuts.MAX_FAVOURITES} favourites)")
        val favs = Shortcuts.decodeFavourites(prefs.favourites)
        favs.forEachIndexed { i, f ->
            stepperLike(f.name, "Remove") {
                prefs.favourites = Shortcuts.encodeFavourites(favs.filterIndexed { j, _ -> j != i }); host.refresh()
            }
        }
        if (favs.size < Shortcuts.MAX_FAVOURITES) button("Pick a contact") {
            try {
                @Suppress("DEPRECATION")
                ctx.startActivityForResult(Intent(Intent.ACTION_PICK, android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI), MainActivity.REQ_CONTACT)
            } catch (e: Exception) { host.toast("No contacts app to pick from") }
        }
        text("Only the contact you pick is read (Android hands over just that one), and it stays on this phone. " +
            "Calls go through the car, hands-free - from the car screen or Drive Mode's Go tab. Allow phone calls " +
            "when asked, so one tap starts the call.")
    }

    /** Search radio-browser.info by name (only the words you type are sent) and pick one. */
    fun addRadioStation() = host.askText("Add a station", "e.g. Joe, Radio West, BBC Radio 2", "") { q ->
        if (q.isBlank()) return@askText
        host.toast("Searching...")
        Thread {
            val found = Radio.search(q)
            ctx.runOnUiThread {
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

    /** Checks your frequency and suggests the three quietest - everything worked out on the phone. */
    private fun findFmFrequency() {
        host.toast("Checking the FM band where you drive...")
        Thread {
            val here = Here.position(ctx)
            val where = listOfNotNull(here) + listOf(prefs.placeHome, prefs.placeWork).mapNotNull { Shortcuts.decodePlace(it) }.map { it.lat to it.lon }
            val txs = FmTip.transmitters(ctx)
            ctx.runOnUiThread {
                if (where.isEmpty()) { host.toast("Your position isn't known - allow location, or set Home on this page"); return@runOnUiThread }
                if (txs.isEmpty()) { host.toast("The FM list is missing from this version"); return@runOnUiThread }
                val mine = prefs.fmFrequency.takeIf { it > 0 }?.let { FmTip.verdict(it, where, txs) }
                val picks = FmTip.best(where, txs)
                DriveLog.log("FM: checked ${where.size} place(s) - yours ${mine?.let { FmTip.describe(it, false) } ?: "not set"}; best " +
                    picks.joinToString { "%.1f".format(java.util.Locale.ROOT, it.mhz) })
                val msg = (mine?.let { "Yours now: ${FmTip.describe(it, prefs.greetingDutch)}\n\n" } ?: "") +
                    "Quietest here" + (if (where.size > 1) ", Home and Work" else "") + ":\n" +
                    picks.joinToString("\n") { "•  " + FmTip.describe(it, prefs.greetingDutch) } +
                    "\n\nSet the same frequency on the screen and on the car radio, then save it here."
                fun use(v: FmTip.Verdict) {
                    prefs.fmFrequency = v.mhz
                    host.toast("Saved - now set %.1f on the screen and the car radio".format(java.util.Locale.ROOT, v.mhz)); host.refresh()
                }
                AlertDialog.Builder(ctx).setTitle("Best FM frequency").setMessage(msg)
                    .setPositiveButton("Use %.1f".format(java.util.Locale.ROOT, picks.first().mhz)) { _, _ -> use(picks.first()) }
                    .setNeutralButton("Pick another") { _, _ ->
                        AlertDialog.Builder(ctx).setTitle("Use which?")
                            .setItems(picks.map { "%.1f MHz  (%s)".format(java.util.Locale.ROOT, it.mhz, FmTip.word(it.score, prefs.greetingDutch)) }.toTypedArray()) { _, i -> use(picks[i]) }
                            .show()
                    }
                    .setNegativeButton("Close", null).show()
            }
        }.start()
    }

    /** Android's own "link this device" dialog; afterwards Drive Mode may open by itself. */
    fun linkCompanion() {
        val obd = prefs.obdDevice.takeIf { it.isNotBlank() }
        if (obd == null) host.toast("Pick the screen in the car (or another Bluetooth device that's always in the car)")
        CompanionLink.link(ctx, obd, show = { sender ->
            try {
                @Suppress("DEPRECATION")
                ctx.startIntentSenderForResult(sender, MainActivity.REQ_COMPANION, null, 0, 0, 0)
            } catch (e: Exception) { host.toast("Couldn't open Android's link dialog") }
        }) { ok, what -> ctx.runOnUiThread { host.toast(if (ok) "Linked to $what - Drive Mode will open by itself" else "Not linked: $what"); host.refresh() } }
    }

    /** Home / Work: where you are now, or an address (looked up by Android's own geocoder). */
    private fun askPlace(label: String) {
        val save = { name: String, lat: Double, lon: Double ->
            val enc = Shortcuts.Place(name.ifBlank { label }, lat, lon).encode()
            if (label == "Home") prefs.placeHome = enc else prefs.placeWork = enc
            DriveLog.log("Setting changed: $label set for the car screen")   // never where it is
            host.toast("$label saved"); host.refresh()
        }
        AlertDialog.Builder(ctx).setTitle(label)
            .setItems(arrayOf("Where I am now", "Type an address", "Clear")) { _, i ->
                when (i) {
                    0 -> { host.toast("Finding your location..."); Thread {
                        val here = Here.position(ctx)
                        ctx.runOnUiThread { if (here == null) host.toast("Couldn't get your location (allowed?)") else save(label, here.first, here.second) }
                    }.start() }
                    1 -> host.askText("$label address", "e.g. Kerkstraat 1, Noordwijk", "") { q ->
                        if (q.isBlank()) return@askText
                        Thread {
                            val a = try {
                                @Suppress("DEPRECATION")
                                android.location.Geocoder(ctx).getFromLocationName(q, 1)?.firstOrNull()
                            } catch (e: Exception) { null }
                            ctx.runOnUiThread { if (a == null) host.toast("Address not found") else save(q, a.latitude, a.longitude) }
                        }.start()
                    }
                    else -> { if (label == "Home") prefs.placeHome = "" else prefs.placeWork = ""; host.refresh() }
                }
            }.show()
    }

    private fun openAndroidAutoSettings() {
        val aa = DriveMonitorService.ANDROID_AUTO
        val launch = ctx.packageManager.getLaunchIntentForPackage(aa)
        try {
            if (launch != null) ctx.startActivity(launch) else host.openAppSettings(aa)
        } catch (e: Exception) {
            host.toast("Open Settings → Connected devices → Connection preferences → Android Auto")
        }
    }

    fun pickCarPhoto() {
        @Suppress("DEPRECATION")
        host.pickDocument(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "image/*"
        }, MainActivity.REQ_CAR_PHOTO)
    }

    /** Decoding/scaling a big photo can take a moment - don't freeze the screen while it does. */
    private fun saveImageInBackground(uri: android.net.Uri, name: String?, done: String) {
        host.toast("Processing image...")
        Thread {
            val error = try {
                if (name == null) IntroImage.save(ctx, uri) else IntroImage.save(ctx, uri, name)
                null
            } catch (e: Exception) { e.message ?: e.javaClass.simpleName
            } catch (e: OutOfMemoryError) { "image is too big" }
            ctx.runOnUiThread {
                if (ctx.isDestroyed) return@runOnUiThread
                host.toast(if (error == null) done else "Couldn't use that image: $error")
                host.refresh()
            }
        }.start()
    }

    /** The car photo and the favourite contact come back here (whichever page is showing when they do). */
    override fun onResult(req: Int, data: Intent?): Boolean {
        val uri = data?.data ?: return true
        when (req) {
            MainActivity.REQ_CAR_PHOTO -> { prefs.preferOwnPhoto = true; saveImageInBackground(uri, IntroImage.HERO, "Car photo set") }
            MainActivity.REQ_CONTACT -> {
                val p = android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER
                val n = android.provider.ContactsContract.Contacts.DISPLAY_NAME
                ctx.contentResolver.query(uri, arrayOf(n, p), null, null, null)?.use { c ->
                    if (!c.moveToFirst()) return true
                    val number = c.getString(1).orEmpty()
                    if (!Shortcuts.validNumber(number)) { host.toast("That contact has no usable number"); return true }
                    val fav = Shortcuts.Favourite(c.getString(0).orEmpty().ifBlank { number }, number)
                    prefs.favourites = Shortcuts.encodeFavourites(Shortcuts.addFavourite(Shortcuts.decodeFavourites(prefs.favourites), fav))
                    DriveLog.log("Setting changed: a favourite contact added for the car screen")   // no name, no number
                    host.toast("${fav.name} added"); host.refresh()
                    // One tap from Drive Mode starts the call (without it, the dialer opens and needs another tap).
                    if (ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED)
                        ctx.requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), MainActivity.REQ_CALL)
                }
            }
            else -> return false
        }
        return true
    }
}
