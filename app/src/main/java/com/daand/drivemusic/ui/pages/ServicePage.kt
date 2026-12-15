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
class ServicePage(host: PageHost) : SettingsPage(host) {

    /** Service has its own page: the reminder works by date without the adapter too. */
    override fun render() {
        pageHeader()
        serviceSection(heading = false)
        rdwSection()
        if (!prefs.obdEnabled) text("Counting down by km needs the OBD adapter (Car data); by date works without it.")
    }

    /** APK and recalls from the RDW's open data, by number plate. */
    fun rdwSection() {
        header("APK & recalls (RDW)")
        val plate = Rdw.plate(prefs.plate)
        stepperLike("Number plate: " + (plate?.let { "set" } ?: "not set"), if (plate == null) "Set" else "Change") {
            host.askText("Number plate", "e.g. AB-123-C", prefs.plate) { v ->
                if (v.isBlank()) { prefs.plate = ""; prefs.apkDate = ""; prefs.recalls = ""; host.refresh(); return@askText }
                val p = Rdw.plate(v)
                if (p == null) host.toast("A Dutch plate has 6 letters and digits") else {
                    prefs.plate = p; prefs.rdwCheckedAt = 0L
                    DriveLog.log("Setting changed: number plate set")   // never the plate itself
                    Rdw.checkIfDue(ctx, force = true) { host.refresh() }; host.refresh()
                }
            }
        }
        if (plate == null) {
            text("With your plate the app reads the APK expiry date and any open recall from the RDW's open data, " +
                "and reminds you in the greeting a month before the APK runs out. Only the plate is sent to the RDW.")
            return
        }
        val apk = Rdw.date(prefs.apkDate)
        val today = java.time.LocalDate.now()
        statRow("APK valid until", apk?.let {
            val days = java.time.temporal.ChronoUnit.DAYS.between(today, it)
            "%d %s %d".format(it.dayOfMonth, it.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault()), it.year) +
                if (days < 0) " - expired!" else " ($days days)"
        } ?: if (prefs.rdwCheckedAt == 0L) "checking…" else "unknown")
        val recalls = Rdw.decode(prefs.recalls)
        if (recalls.isEmpty()) statRow("Open recalls", if (prefs.rdwCheckedAt == 0L) "checking…" else "none")
        else recalls.forEach { warnCard("Open recall ${it.ref}: ${it.what}. The dealer fixes it free of charge.", action = "Details") {
            try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.rdw.nl/terugroepacties"))) } catch (e: Exception) { }
        } }
        if (prefs.rdwCheckedAt > 0) text("Checked " + java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(prefs.rdwCheckedAt)) +
            " - again weekly after a drive. Reminder in the greeting from 30 days before the APK date.")
        button("Check now") { Rdw.checkIfDue(ctx, force = true) { host.refresh(); host.toast("Checked with the RDW") } }
    }

    /** [heading]: on Car data it needs one; on its own page the page title already says "Service". */
    fun serviceSection(heading: Boolean = true) {
        if (heading) header("Service")
        switch("Remind me in the greeting when it's due", prefs.serviceReminderOn) { prefs.serviceReminderOn = it; host.refresh() }
        if (prefs.serviceReminderOn) {
            val trips = com.daand.drivemusic.obd.TripHistory.load(ctx)
            val synced = prefs.serviceSyncAt > 0 && prefs.serviceSyncAt >= prefs.serviceDate
            val left = if (synced) com.daand.drivemusic.obd.CarAlerts.serviceLeft(prefs.serviceSyncAt, prefs.serviceSyncKm, prefs.serviceSyncDays,
                com.daand.drivemusic.obd.TripHistory.kmSince(trips, prefs.serviceSyncAt), System.currentTimeMillis()) else null
            stepperLike("Same as the car's dashboard: " + when {
                left == null -> "not synced"
                left.first <= 0 || left.second <= 0 -> "service due now"
                else -> "≈ %,d km · %d days left".format(java.util.Locale.ROOT, left.first, left.second)
            }, "Sync") { syncServiceWithCar() }
            com.daand.drivemusic.obd.TripHistory.odometer(trips, prefs.odoKm, prefs.odoAt)?.let { odo ->
                statRow("Odometer now", "≈ %,d km".format(java.util.Locale.ROOT, odo))
                // Odometer now + km left now: right even when the two were typed in on different days.
                left?.let { statRow("Next service at", "≈ %,d km".format(java.util.Locale.ROOT, odo + maxOf(0, it.first))) }
            }
            text("The ASX keeps its own service reminder in the instrument cluster, which an OBD adapter can't read " +
                "(and the app never writes to the car). Type in what the dashboard shows and the app counts down " +
                "with your drives, so both remind you at the same time. After a service, sync again.")
            val svc = if (prefs.serviceDate > 0) java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(prefs.serviceDate)) else "not set"
            stepperLike("Or by date - last service: $svc", "Change") { pickServiceDate() }
            if (prefs.serviceDate > 0 && !synced) {
                val km = com.daand.drivemusic.obd.TripHistory.kmSince(trips, prefs.serviceDate)
                stepper("Service every", "%,d km".format(java.util.Locale.ROOT, prefs.serviceKm),
                    { prefs.serviceKm = (prefs.serviceKm - 1000).coerceAtLeast(1000) },
                    { prefs.serviceKm = (prefs.serviceKm + 1000).coerceAtMost(60000) })
                text("Driven since: %,d km (counted from your drives with the adapter).".format(java.util.Locale.ROOT, Math.round(km)))
            }
        }
    }

    /** Copy the car's own service reminder: km left, then time left (days, weeks or months). */
    fun syncServiceWithCar() = host.askText("Service: km left", "What the dashboard shows, e.g. 3200", "", numeric = true) { kmIn ->
        val km = kmIn.filter { it.isDigit() || it == '-' }.toIntOrNull()
        if (km == null) { host.toast("Type the km the dashboard shows"); return@askText }
        host.askText("Service: time left", "e.g. 45 days or 2 months", "") { timeIn ->
            val days = com.daand.drivemusic.obd.CarAlerts.parseDays(timeIn)
            if (days == null) { host.toast("Type e.g. 45 days or 2 months"); return@askText }
            prefs.serviceSyncKm = km.coerceIn(-60_000, 60_000); prefs.serviceSyncDays = days
            prefs.serviceSyncAt = System.currentTimeMillis(); prefs.lastServiceReminder = 0L
            DriveLog.log("Setting changed: service synced with the dashboard ($km km, $days days)")
            host.refresh()
            // The ODO line under it (optional): the app keeps it up to date with your drives.
            host.askText("Odometer (ODO) - optional", "e.g. 168815 (leave empty to skip)", "", numeric = true) { odoIn ->
                val odo = odoIn.filter { it.isDigit() }.toIntOrNull()?.takeIf { it in 1..2_000_000 } ?: return@askText
                prefs.odoKm = odo; prefs.odoAt = System.currentTimeMillis()
                DriveLog.log("Setting changed: odometer synced with the dashboard")   // the reading itself isn't logged
                host.refresh()
            }
        }
    }

    fun pickServiceDate() {
        val c = java.util.Calendar.getInstance().apply { if (prefs.serviceDate > 0) timeInMillis = prefs.serviceDate }
        android.app.DatePickerDialog(ctx, { _, y, m, d ->
            prefs.serviceDate = java.util.Calendar.getInstance().apply { set(y, m, d, 12, 0) }.timeInMillis
            prefs.lastServiceReminder = 0L
            host.refresh()
        }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).apply {
            datePicker.maxDate = System.currentTimeMillis()
        }.show()
    }

    // ---------------------------------------------------------------- trips & costs

}
