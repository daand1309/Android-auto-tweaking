package com.daand.drivemusic.ui.pages

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*
import com.daand.drivemusic.ui.Morph
import com.daand.drivemusic.ui.Sheet

/** Car data: the adapter, live numbers, drive mode, service, battery. */
@SuppressLint("SetTextI18n")
class ObdPage(host: PageHost) : SettingsPage(host) {

    override fun render() {
        pageHeader()
        // Asked by the notification after a drive with the adapter: answerable here too.
        if (prefs.adapterPromptPending) adapterPromptCard()
        val carOffMs = com.daand.drivemusic.obd.ObdManager.carOffForMs()
        if (carOffMs > 0) text(com.daand.drivemusic.obd.Ignition.text(carOffMs, prefs.greetingDutch) +
            if (prefs.greetingDutch) " · de auto antwoordt niet meer (contact uit)" else " · the car's computer has stopped answering (ignition off)")
        switch("Read the car through an OBD adapter", prefs.obdEnabled, LineIcon.Kind.CAR) {
            prefs.obdEnabled = it
            DriveLog.log("Setting changed: OBD = $it")
            if (!it) com.daand.drivemusic.obd.ObdManager.stop()
            else if (!com.daand.drivemusic.obd.ObdManager.hasPermission(ctx)) requestBtForObd()
            else if (prefs.obdDevice.isNotBlank()) DriveMonitorService.instance?.startObdIfDriving()
            host.refresh()
        }
        if (!prefs.obdEnabled) {
            text("Plug a Bluetooth OBD adapter (e.g. Vgate iCar Pro 2S) into the port under the dashboard. " +
                "During drives Bijrijder reads the engine temperature, battery voltage, fuel and warning lights, " +
                "and the voice tells you when something needs attention.")
            return
        }
        carScreen()
        button("Diagnostics - quick check or full test", icon = LineIcon.Kind.PULSE) { ctx.startActivity(Intent(ctx, DiagnosticsActivity::class.java)) }
        // The live block first: this page is opened while driving, so the numbers are what you came for.
        header("Right now")
        val obd = com.daand.drivemusic.obd.ObdManager
        val live = obd.live()
        if (live != null) {
            liveReport(com.daand.drivemusic.obd.CarStatusText.report(live, prefs.greetingDutch, obd.trip))
            text((obd.vin?.let { "VIN: $it · " } ?: "") + "${obd.supportedCount} values shared by your car")
        } else text("Status: ${obd.status}. Values appear here while you drive.")

        header("Adapter")
        setting("Adapter", prefs.obdDeviceName.ifBlank { "not chosen" }, "Choose", LineIcon.Kind.BOLT) { chooseObdDevice() }
        text("First time: plug it in, ignition on, then in your phone's Bluetooth settings pair \"Android-Vlink\" " +
            "(PIN 1234). Then choose it above.")
        button("Open Bluetooth settings", icon = LineIcon.Kind.GEAR) {
            try { ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (e: Exception) { host.toast("Settings → Connections → Bluetooth") }
        }
        if (prefs.obdDevice.isNotBlank()) {
            button(if (obdTestRunning) "Connecting to the adapter…" else "Test connection (ignition on)", accent = true, enabled = !obdTestRunning, busy = obdTestRunning) { testObd() }
        }

        header("Your car")
        setting("Engine size", "%.1f L".format(java.util.Locale.ROOT, prefs.obdEngineLitres), icon = LineIcon.Kind.GAUGE) {
            Sheet(ctx, "Engine size (for fuel use)").apply {
                listOf(1.6, 1.8, 2.0, 2.2, 1.0, 1.2, 1.4, 1.5, 2.4, 3.0).forEach { l ->
                    item("%.1f L".format(java.util.Locale.ROOT, l), if (l == 1.6 || l == 1.8) "ASX %.1f MIVEC".format(java.util.Locale.ROOT, l) else null, chosen = Math.abs(l - prefs.obdEngineLitres) < 0.05) {
                        prefs.obdEngineLitres = l; host.refresh()
                    }
                }
            }.show()
        }
        setting("Fuel tank", "${Math.round(prefs.tankLitres)} L", icon = LineIcon.Kind.FUEL) {
            host.askNumber("Fuel tank size (litres)", "The 2011 ASX 1.6 has 63 L", prefs.tankLitres) {
                // Empty or a typo: keep the old size rather than silently jumping to the minimum.
                if (it >= 20 && it <= 150) prefs.tankLitres = it else host.toast("Enter a size between 20 and 150 litres")
            }
        }
        host.tripsPage.fuelPriceSection()
        host.servicePage.serviceSection()
        batterySection()

        header("Early warnings")
        run {
            val history = com.daand.drivemusic.obd.TripHistory.load(ctx).mapNotNull { it.health }
            val dutch = prefs.greetingDutch
            val findings = com.daand.drivemusic.obd.CarTrends.findings(history)
            findings.forEach { f -> warnCard(com.daand.drivemusic.obd.CarTrends.message(f, dutch, false), "What can it be?") { host.go(Page.ISSUES) } }
            val rows = com.daand.drivemusic.obd.CarTrends.overview(history, dutch)
            if (rows.isEmpty()) text("After a few drives with the adapter, the app learns what's normal for your car and " +
                "warns you when something slowly changes - before a fault code or warning light appears.")
            else {
                if (findings.isEmpty()) text("Nothing unusual. Compared with your car's normal from earlier drives:")
                rows.forEach { (k, v) -> statRow(k, v) }
                text("Tracks fuel mixture (air leaks, sensors), charging (alternator, belt), idle steadiness (plugs, coils), " +
                    "warm-up time (thermostat) and road temperature (cooling). A pending fault code (seen before the warning light comes on) is told once a second read confirms it.")
            }
        }

        driveModesBlock()

        header("What the voice tells you")
        switch("Remind me to take the adapter out after each drive", prefs.obdUnplugReminder, LineIcon.Kind.BELL) {
            prefs.obdUnplugReminder = it
            // Turning the reminder off also drops a question that's still open (it's in the app too).
            if (!it) com.daand.drivemusic.obd.AdapterReminder.clear(ctx)
            DriveLog.log("Setting changed: adapter reminder = $it"); host.refresh()
        }
        switch("When the engine is ready to drive (after a cold start)", prefs.obdReadySeconds > 0, LineIcon.Kind.CLOCK,
            help = "Longer automatically in the cold: at least 45 s near freezing, 60 s below -5 °C. " +
                "Skipped after a short stop (warm engine) or if you're already driving.") {
            prefs.obdReadySeconds = if (it) 30 else 0; host.refresh()
        }
        if (prefs.obdReadySeconds > 0) {
            stepper("Idle first for", "${prefs.obdReadySeconds} s",
                { prefs.obdReadySeconds = (prefs.obdReadySeconds - 5).coerceAtLeast(10) },
                { prefs.obdReadySeconds = (prefs.obdReadySeconds + 5).coerceAtMost(120) }, LineIcon.Kind.CLOCK)
        }
        switch("When the engine has warmed up", prefs.obdWarmup, LineIcon.Kind.THERMO) { prefs.obdWarmup = it }
        switch("When fuel gets low", prefs.obdFuel, LineIcon.Kind.FUEL) { prefs.obdFuel = it }
        text("Always: overheating, the check-engine light (with the fault code explained), a weak battery or charging.")
        text("Fault codes are only read, never cleared - clearing hides a problem instead of fixing it.")
    }

    private fun requestBtForObd() {
        if (Build.VERSION.SDK_INT >= 31) ctx.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), MainActivity.REQ_BT_OBD)
    }

    @android.annotation.SuppressLint("MissingPermission")  // checked right above the call
    private fun chooseObdDevice() {
        if (!com.daand.drivemusic.obd.ObdManager.hasPermission(ctx)) { requestBtForObd(); return }
        val adapter = ctx.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        val bonded = try { adapter?.bondedDevices?.toList().orEmpty() } catch (e: SecurityException) { emptyList() }
        if (bonded.isEmpty()) { host.toast("No paired devices - pair \"Android-Vlink\" (PIN 1234) in Bluetooth settings first"); return }
        // Likely OBD adapters first.
        val sorted = bonded.sortedByDescending { com.daand.drivemusic.obd.BluetoothObd.looksLikeObd(it.name) }
        val sheet = Sheet(ctx, "Which device is the OBD adapter?")
        sorted.forEach { d ->
            val name = (try { d.name } catch (e: SecurityException) { null }) ?: d.address
            sheet.item(name, icon = if (com.daand.drivemusic.obd.BluetoothObd.looksLikeObd(name)) LineIcon.Kind.WRENCH else LineIcon.Kind.PHONE, chosen = d.address == prefs.obdDevice) {
                if (prefs.obdDevice != d.address) com.daand.drivemusic.obd.ObdManager.stop()   // or it keeps trying the old one
                prefs.obdDevice = d.address
                prefs.obdDeviceName = name
                DriveLog.log("Setting changed: OBD adapter = ${prefs.obdDeviceName}")
                // Chosen while driving (as on the first drive with the adapter): connect now, not next drive.
                if (prefs.obdEnabled) DriveMonitorService.instance?.startObdIfDriving()
                host.refresh()
            }
        }
        sheet.show()
    }

    private fun testObd() {
        if (obdTestRunning) return
        obdTestRunning = true
        host.refresh()  // the button turns into "Connecting…" so you can see it's busy
        val address = prefs.obdDevice
        val dutch = prefs.greetingDutch
        Thread {
            val result = com.daand.drivemusic.obd.ObdManager.testOnce(ctx, address, dutch)
            // The VIN stays on screen but out of the log (logs get shared).
            // DriveLog takes the VIN out of every line (LogPrivacy), so this can pass it straight on.
            DriveLog.log("OBD test: ${result.replace('\n', ' ')}")
            ctx.runOnUiThread {
                obdTestRunning = false
                // Worked during a drive: keep it connected for the rest of the drive.
                if (result.startsWith("Adapter ✓  Car ✓")) DriveMonitorService.instance?.startObdIfDriving()
                if (!ctx.isDestroyed && host.page == Page.OBD) host.refresh()
                if (!ctx.isDestroyed) Sheet(ctx, "OBD test").text(result).button("OK").show()
            }
        }.start()
    }

    private var obdTestRunning = false

    /** Battery before each start: how long the car stood, adapter in or out, and the drain check. */
    private fun batterySection() {
        val events = prefs.batteryEvents
        header("Battery")
        val dutch = prefs.greetingDutch
        // The test that tells most: how far it dips while the starter turns.
        val cranks = com.daand.drivemusic.obd.CrankCheck.decode(prefs.crankLog)
        val dayFmt = java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault())
        cranks.takeLast(4).reversed().forEach { (day, v) ->
            statRow("Start " + dayFmt.format(java.util.Date(day * 86_400_000L)), "dipped to %.2f V · %s".format(java.util.Locale.ROOT, v, com.daand.drivemusic.obd.CrankCheck.verdict(v)))
        }
        text("Starting test: with the adapter connected before you start (ignition on, wait ~20-30 s; in winter the " +
            "voice says when it's ready, once a week), the app watches the voltage while the starter turns. " +
            "10.0 V or higher is good, 9.6-10.0 V tired, below 9.6 V replace it soon.")
        if (events.isEmpty()) return
        val fmt = java.text.SimpleDateFormat("EEE d MMM HH:mm", java.util.Locale.getDefault())
        events.takeLast(8).reversed().forEach { e ->
            statRow(fmt.format(java.util.Date(e.at)), "%.2f V · %s · %s".format(java.util.Locale.ROOT, e.volts,
                com.daand.drivemusic.obd.BatteryLog.parkedText(e.parkedMin, dutch), com.daand.drivemusic.obd.BatteryLog.adapterText(e.adapter, dutch)))
        }
        val c = com.daand.drivemusic.obd.BatteryLog.compare(events)
        text(when {
            c == null -> "Read with the ignition on before starting (lights and radio draw on it, so ~11.5-12.3 V is normal). " +
                "Answer the 'take the adapter out' reminder and after a few nights parked with it in and out, this shows whether it drains the battery."
            c.drainSuspected -> "After 12 h+ parked: %.2f V with the adapter left in vs %.2f V taken out - it looks like the adapter drains the battery. Take it out when parking for longer."
                .format(java.util.Locale.ROOT, c.leftIn, c.out)
            else -> "After 12 h+ parked: %.2f V with the adapter left in vs %.2f V taken out - no sign that it drains the battery."
                .format(java.util.Locale.ROOT, c.leftIn, c.out)
        })
        if (com.daand.drivemusic.obd.CarAlerts.batteryTrendWeak(prefs.batteryLog)) warnCard("The battery is getting weaker over the last days.")
    }

    /**
     * The car screen (Tesla-app style): the car to turn around, and what the app knows about it - live while
     * driving, the last values while parked. Tiles open the page behind them.
     */
    private fun carScreen() {
        val car = com.daand.drivemusic.obd.ObdManager.live()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.glass(dp(Style.R_GLASS).toFloat()); Morph.key(this, "the car")
            setPadding(0, dp(6), 0, dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
        }
        card.addView(CarStage.create(ctx).apply { onTap = { nudge() } })
        val spot = Parking.spot(ctx)
        val fuel = car?.fuelPct ?: prefs.lastFuelPct.takeIf { it in 0..100 }
        val tiles: List<Triple<String, String, (() -> Unit)?>> = listOf(
            Triple("Battery", CarScreen.volts(car?.volts), null),
            Triple("Fuel", fuel?.let { "$it%" } ?: "–") { host.go(Page.TRIPS) },
            Triple("Engine", car?.coolantC?.let { "$it °C" } ?: "–", null),
            Triple("Parked", spot?.let { CarScreen.since(it.time, System.currentTimeMillis()) } ?: "–",
                spot?.let { s -> { runCatching { ctx.startActivity(Parking.mapsIntent(s)) } } }),
            Triple("Faults", host.issuesPage.faultBox()) { host.go(Page.ISSUES) },
            Triple("APK", CarScreen.apk(prefs.apkDate)) { host.go(Page.SERVICE) },
        )
        tiles.chunked(3).forEach { row ->
            card.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(4), dp(8), 0)
                row.forEach { (label, value, action) ->
                    addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER
                        background = Style.button(0x1CFFFFFF, dp(16).toFloat())
                        setPadding(dp(6), dp(8), dp(6), dp(8)); minimumHeight = dp(56)
                        contentDescription = "$label: $value"
                        addView(TextView(ctx).apply {
                            text = value; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; gravity = android.view.Gravity.CENTER; maxLines = 1
                            // Shrinks to fit ("2 to watch" was cut off at a fixed size), never below 11 sp.
                            setAutoSizeTextTypeUniformWithConfiguration(11, 17, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(26)))
                        addView(TextView(ctx).apply { text = label; textSize = 13f; setTextColor(Style.QUIET); gravity = android.view.Gravity.CENTER; maxLines = 1 })
                        if (action != null) { setOnClickListener { action() }; Feel.press(this, 0.97f) }
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
                }
            })
        }
        addCard(card)
    }

    /**
     * The same question the notification asks ("take the adapter out?"), so it can also be answered
     * when you open the app later - e.g. the notification was swiped away in the car.
     */
    private fun adapterPromptCard() {
        val mins = ((System.currentTimeMillis() - prefs.lastDriveEndAt) / 60_000L).toInt()
        val parked = if (prefs.lastDriveEndAt > 0 && mins in 0..(7 * 24 * 60))
            com.daand.drivemusic.obd.BatteryLog.parkedText(mins, prefs.greetingDutch) else null
        warnCard(if (prefs.greetingDutch)
            "OBD-adapter zit er nog in" + (parked?.let { " ($it)" } ?: "") + ". Haal hem eruit zodat hij geen stroom gebruikt."
        else
            "OBD adapter is still in the car" + (parked?.let { " ($it)" } ?: "") + ". Unplug it so it doesn't draw power while parked.")
        row(
            quickBtn(if (prefs.greetingDutch) "Eruit gehaald" else "Taken out") {
                com.daand.drivemusic.obd.AdapterReminder.answered(ctx, true); host.refresh()
            },
            quickBtn(if (prefs.greetingDutch) "Laat zitten" else "Leave it in") {
                com.daand.drivemusic.obd.AdapterReminder.answered(ctx, false); host.refresh()
            },
        )
    }

    /**
     * Drive modes (Eco / Normal / Performance): how the gear advice in Drive Mode coaches. Not an engine setting -
     * the app only reads the car. With the fuel each mode has used so far.
     */
    private fun driveModesBlock() {
        val dutch = prefs.greetingDutch
        val styles = com.daand.drivemusic.obd.DriveStyle.values()
        header(if (dutch) "Rijmodus" else "Drive mode")
        choices("drive mode", 3, prefs.driveStyle.ordinal, styles.map { st ->
            tile(st.label(dutch), null, st == prefs.driveStyle) {
                prefs.driveStyle = st
                DriveLog.log("Setting changed: drive mode = ${prefs.driveStyle.key}"); host.refresh()
            }
        })
        text(when (prefs.driveStyle) {
            com.daand.drivemusic.obd.DriveStyle.ECO -> if (dutch) "Vroeg opschakelen (rond 2.500 tpm), maar nooit zo laag dat de motor zwoegt. " +
                "Gas los zodra er iets langzamers aankomt: een lagere snelheid, bocht, rotonde of stoplicht - in de versnelling, dan verbruikt hij niets."
                else "Shift up early (around 2,500 rpm), but never so low the engine labours. Lift off as soon as something slower is " +
                "coming - a lower limit, a bend, a roundabout or lights - in gear, so it uses no fuel at all."
            com.daand.drivemusic.obd.DriveStyle.NORMAL -> if (dutch) "Opschakelen rond 3.000 tpm, gas los voor wat er aankomt, nooit te lage toeren onder belasting."
                else "Shift up around 3,000 rpm, lift off for what's coming, never too few revs under load."
            com.daand.drivemusic.obd.DriveStyle.PERFORMANCE -> if (dutch) "De motor in zijn sterke toerengebied: schakelen bij 6.000 tpm (de balk licht op), " +
                "terugschakelen onder ~3.000 tpm als je gas geeft. Geen gas-los-tips."
                else "Keeps the engine where it pulls: shift at 6,000 rpm (the bar lights up), down when under ~3,000 rpm with your " +
                "foot down. No lift-off hints."
        })
        val learned = com.daand.drivemusic.obd.GearCoach(prefs.gearLearned).gears()
        val advice = (if (dutch) "Alleen op het scherm, nooit gesproken. " else "On screen only, never spoken. ") +
            (if (learned.size == 5) (if (dutch) "Je versnellingen zijn geleerd." else "Your gears are learned.")
            else (if (dutch) "Tot je eigen versnellingen geleerd zijn (een paar ritten) gebruikt hij die van de ASX 1.6."
                  else "Until your own gears are learned (a few drives) it uses the ASX 1.6's.")) + "\n" +
            if (dutch) "Kijkt vooruit op de echte weg (als die aan staat): lagere maximumsnelheid, bochten, rotondes. " +
                "De motor zelf blijft hetzelfde - de app leest de auto alleen."
            else "Looks ahead on the real road (when that's on): lower limits, bends, roundabouts. The engine itself stays " +
                "the same - the app only reads the car."
        switch(if (dutch) "Schakeladvies in Drive Mode" else "Gear advice in Drive Mode", prefs.gearAdvice, LineIcon.Kind.GAUGE, help = advice) { prefs.gearAdvice = it; host.refresh() }
        val fuel = com.daand.drivemusic.obd.ModeFuel(prefs.modeFuel)
        val rows = styles.mapNotNull { st -> fuel.per100(st)?.let { st to it } }
        if (rows.isNotEmpty()) {
            for ((st, l) in rows) statRow(st.label(dutch), "%.1f l/100 km · %.0f km".format(if (dutch) java.util.Locale("nl") else java.util.Locale.ROOT, l, fuel.km(st)))
        } else text(if (dutch) "Verbruik per modus verschijnt hier na een paar ritten (5 km per modus)." else "Fuel use per mode shows here after a few drives (5 km in a mode).")
    }

    /** Bluetooth permission for the adapter: pick the adapter next, or say why not. */
    override fun onPermission(req: Int, granted: Boolean): Boolean {
        if (req != MainActivity.REQ_BT_OBD) return false
        if (granted) { if (host.page == Page.OBD) chooseObdDevice() }
        else host.toast("Needed to talk to the OBD adapter")
        host.refresh()
        return true
    }
}
