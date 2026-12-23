package com.daand.drivemusic.obd

import android.content.Context

/**
 * Reads the car through the OBD adapter while you drive: connects when Android Auto connects,
 * retries while the adapter wakes up, polls every few seconds, and hands alerts to the voice.
 * Stops (and lets the adapter sleep) when you leave the car.
 *
 * This is the one door the rest of the app uses; the work is split three ways: [ObdConnection] (connect, retry,
 * stop), [ObdPoller] (the rounds, the quick lane, what is kept per drive), [CarState] (what was read, as flows),
 * and [TeachSession] (teach / explore). The read-only gate ([ObdLink], [ObdSession]) is untouched.
 */
object ObdManager {
    /** Speed, rpm, temperature: every 3.5 s - a little headroom for the ELM327 clone (5 s while it falls behind, see [PollPace]). */
    const val POLL_MS = 3_500L
    /** Fuel / voltage / warning light: every 30 s by the clock, whatever the pace of the fast values. */
    const val FULL_EVERY_MS = 30_000L
    const val CODES_EVERY_MS = 10 * 60_000L
    const val CONNECT_TRIES = 6
    /** Re-ask for the catalyst test every 4 minutes once warm, at most 6 times a drive. */
    const val CATALYST_EVERY_MS = 4 * 60_000L
    const val CATALYST_CHECKS = 6
    const val RETRY_MS = 20_000L
    /** After [CONNECT_TRIES] quick tries: look for the adapter this often for the rest of the drive. */
    const val SLOW_RETRY_MS = 60_000L
    /** Poll faster while counting down to "ready to drive", so it's said on time. */
    const val FAST_POLL_MS = 2_000L
    const val LIVE_POLL_MS = 1_500L
    /** Engine off / ignition off: the ECU is silent, so stop burning questions on it. */
    const val QUIET_POLL_MS = 15_000L

    // --- Forwarders: callers keep using ObdManager.x --------------------------------------------------------------

    /** Latest reading (null = none this drive). */
    val latest: CarSnapshot? get() = CarState.latest
    /** Short status for the settings page / log. */
    val status: String get() = ObdConnection.status
    val connectedThisDrive get() = ObdConnection.connectedThisDrive
    val adapterReachedThisDrive get() = ObdConnection.adapterReachedThisDrive
    var carScreenLostAt: Long
        get() = ObdConnection.carScreenLostAt
        set(v) { ObdConnection.carScreenLostAt = v }
    /** Something the co-driver mentions by itself (see drive/Remarks), from the reading thread. */
    @Volatile var onRemark: ((com.daand.drivemusic.drive.Remark) -> Unit)? = null
    /** The car said, just after the ignition went off, that its lights are still on. */
    val lightsOnAfterOff: Boolean get() = ObdPoller.lightsOnAfterOff
    var onLinked: (() -> Unit)?
        get() = ObdConnection.onLinked
        set(v) { ObdConnection.onLinked = v }
    val movingAtLastAnswer get() = ObdConnection.movingAtLastAnswer
    val vin get() = ObdConnection.vin
    val supportedCount get() = ObdConnection.supportedCount
    fun isConnected() = ObdConnection.isConnected()
    fun ecuSilentMs() = ObdConnection.ecuSilentMs()
    fun carOffForMs() = ObdConnection.carOffForMs()
    fun hasPermission(ctx: Context) = ObdConnection.hasPermission(ctx)
    fun start(ctx: Context, onAlert: (CarAlerts.Alert) -> Unit) = ObdConnection.start(ctx, onAlert)
    fun stop() = ObdConnection.stop()
    fun testOnce(ctx: Context, address: String, dutch: Boolean) = ObdConnection.testOnce(ctx, address, dutch)

    val trip: Trip get() = CarState.trip
    fun live(): CarSnapshot? = CarState.live()
    fun body(): Body? = CarState.body()
    fun wantBody() = CarState.wantBody()
    /** "How are we doing?", answered from what is known now. */
    fun howAreWe(p: com.daand.drivemusic.Prefs) = CarStatusText.spoken(live(), p.greetingDutch, p.butler, rangeKm(live()),
        com.daand.drivemusic.drive.MapRoadFeed.let { if (it.looking) it.jamNow != null else null })
    fun wantSteering() = CarState.wantSteering()
    fun steeringDeg(): Float? = CarState.steeringDeg()
    fun reloadLearned() = CarState.reloadLearned()
    val steeringMapping get() = CarState.steeringMapping
    var onBodyChanged: (() -> Unit)?
        get() = CarState.onBodyChanged
        set(v) { CarState.onBodyChanged = v }
    var onLiveChanged: (() -> Unit)?
        get() = CarState.onLiveChanged
        set(v) { CarState.onLiveChanged = v }
    var onSteeringChanged: (() -> Unit)?
        get() = CarState.onSteeringChanged
        set(v) { CarState.onSteeringChanged = v }

    /** Test hook: pretend the car sent this (and this trip). */
    @androidx.annotation.VisibleForTesting
    fun setLiveForTest(snapshot: CarSnapshot?, testTrip: Trip = Trip()) { CarState.latest = snapshot; CarState.trip = testTrip }

    /** Stop & Go has the engine stopped right now (see [StopGo.Watch.resting]). */
    fun engineResting(): Boolean = ObdPoller.engineResting()
    fun learnedGears(): List<Double> = ObdPoller.learnedGears()
    val typicalPer100 get() = ObdPoller.typicalPer100
    val catalyst: OnBoardTests.Catalyst? get() = ObdPoller.catalyst
    fun rangeKm(s: CarSnapshot? = latest): Int? = ObdPoller.rangeKm(s)
    var readySeconds: Int
        get() = ObdPoller.readySeconds
        set(v) { ObdPoller.readySeconds = v }
    var liveView: Boolean
        get() = ObdPoller.liveView
        set(v) { ObdPoller.liveView = v }
    var diagnosing: Boolean
        get() = ObdPoller.diagnosing
        set(v) { ObdPoller.diagnosing = v }
    fun requestCodes() = ObdPoller.requestCodes()
    fun onAdapter(job: (ObdSession) -> Unit): Boolean = ObdPoller.onAdapter(job)
    fun wake() = ObdPoller.wake()

    val exploring get() = TeachSession.exploring
    val exploreProgress get() = TeachSession.exploreProgress
    fun explore(done: (Explorer.Report) -> Unit): Boolean = TeachSession.explore(done)
    fun cancelExplore() = TeachSession.cancelExplore()
    val teaching get() = TeachSession.teaching
    val teachBlocks get() = TeachSession.teachBlocks
    val teachProgress get() = TeachSession.teachProgress
    fun teach(computer: Teach.Computer = Teach.BODY, ended: (String?) -> Unit): Boolean = TeachSession.teach(computer, ended)
    fun teachRead(done: (Sample) -> Unit) = TeachSession.teachRead(done)
    fun endTeach() = TeachSession.endTeach()
    fun teachRecord(onSample: (Sample) -> Unit) = TeachSession.teachRecord(onSample)
    fun teachRecordStop() = TeachSession.teachRecordStop()
}

/** Car values in words - for the voice, the car menu and the test result. Pure, unit tested. */
object CarStatusText {
    fun describe(s: CarSnapshot, dutch: Boolean): String = listOfNotNull(
        s.coolantC?.let { if (dutch) "Motor: $it °C" else "Engine: $it °C" },
        s.volts?.let { (if (dutch) "Accu: " else "Battery: ") + "%.1f V".format(java.util.Locale.ROOT, it) },
        s.fuelPct?.let { (if (dutch) "Brandstof: " else "Fuel: ") + "$it%" },
        s.rpm?.let { (if (dutch) "Toerental: " else "RPM: ") + it },
        s.speedKmh?.let { (if (dutch) "Snelheid: " else "Speed: ") + "$it km/h" },
        when {
            s.codes.isNotEmpty() -> (if (dutch) "Storingscodes: " else "Fault codes: ") + s.codes.joinToString()
            s.checkEngine == true -> if (dutch) "Motorstoringslampje AAN" else "Check-engine light ON"
            s.checkEngine == false -> if (dutch) "Geen storingen ✓" else "No faults ✓"
            else -> null
        },
    ).joinToString("\n")

    /** Everything the car shared, grouped, plus faults explained - for the settings page and the test. */
    fun report(s: CarSnapshot, dutch: Boolean, trip: Trip? = null): String {
        val sb = StringBuilder()
        for (g in Pids.Group.values()) {
            val rows = Pids.ALL.filter { it.group == g && s.extra.containsKey(it.pid) }
                .map { "  ${if (dutch) it.nl else it.en}: ${Pids.format(it.pid, s.extra.getValue(it.pid))}" }
                .toMutableList()
            if (g == Pids.Group.ELECTRICAL && s.volts != null && 0x42 !in s.extra)
                rows += "  ${if (dutch) "Accuspanning" else "Battery voltage"}: ${"%.1f".format(java.util.Locale.ROOT, s.volts)} V"
            if (g == Pids.Group.AIR_FUEL) s.litresPerHour?.let { lph ->
                val per100 = FuelMath.per100km(lph, s.speedKmh?.toDouble())
                rows += "  ${if (dutch) "Verbruik nu" else "Fuel use now"}: " +
                    (per100?.let { "%.1f L/100km".format(java.util.Locale.ROOT, it) } ?: "%.1f L/h".format(java.util.Locale.ROOT, lph))
            }
            if (rows.isNotEmpty()) sb.append(if (dutch) g.nl else g.en).append('\n').append(rows.joinToString("\n")).append("\n\n")
        }
        trip?.summary(dutch)?.takeIf { it.isNotEmpty() }?.let { sb.append(if (dutch) "Deze rit\n  " else "This trip\n  ").append(it).append("\n\n") }
        sb.append(diagnostics(s, dutch))
        return sb.toString().trim()
    }

    /** Fault codes with what they mean and what to do, plus the emissions self-tests. */
    fun diagnostics(s: CarSnapshot, dutch: Boolean): String {
        val sb = StringBuilder(if (dutch) "Diagnose\n" else "Diagnostics\n")
        sb.append("  ").append(when (s.checkEngine) {
            true -> if (dutch) "Motorstoringslampje: AAN" else "Check-engine light: ON"
            false -> if (dutch) "Motorstoringslampje: uit ✓" else "Check-engine light: off ✓"
            null -> if (dutch) "Motorstoringslampje: onbekend" else "Check-engine light: unknown"
        }).append('\n')
        fun list(title: String, codes: List<String>, note: String) {
            if (codes.isEmpty()) return
            sb.append("\n").append(title).append(" - ").append(note).append('\n')
            codes.forEach { c ->
                val e = TroubleCodes.explanation(c, dutch)
                sb.append("  $c: ${e.what}\n    → ${e.advice}\n")
            }
        }
        list(if (dutch) "Storingscodes" else "Fault codes", s.codes, if (dutch) "bevestigde storingen" else "confirmed faults")
        list(if (dutch) "Mogelijke storingen" else "Pending codes", s.pendingCodes,
            if (dutch) "gezien, nog niet bevestigd (vroege waarschuwing)" else "noticed, not confirmed yet (an early warning)")
        list(if (dutch) "Permanente codes" else "Permanent codes", s.permanentCodes,
            if (dutch) "blijven tot de auto de reparatie zelf heeft gecontroleerd" else "stay until the car has verified the repair itself")
        if (s.codes.isEmpty() && s.pendingCodes.isEmpty() && s.permanentCodes.isEmpty())
            sb.append(if (dutch) "  Geen storingscodes ✓\n" else "  No fault codes ✓\n")
        s.readiness?.let { (done, all) ->
            sb.append("  ").append(if (dutch) "Uitstoot-zelftests: $done van $all klaar" else "Emissions self-tests: $done of $all complete")
            if (done < all) sb.append(if (dutch) " (rij nog wat; nodig voor de APK)" else " (drive a bit more - the APK/MOT needs these)")
            sb.append('\n')
        }
        return sb.toString().trimEnd()
    }

    /**
     * "How are we doing?" (Drive Mode's Go tab, the car screen's media menu): what is wrong first, else that all is well, then the
     * engine, how far the fuel goes and whether a jam is known ahead ([jamAhead]: null = nobody is looking).
     */
    fun spoken(s: CarSnapshot?, dutch: Boolean, butler: Boolean, rangeKm: Int? = null, jamAhead: Boolean? = null): String {
        if (s == null) return when {
            dutch -> "Ik heb nog geen gegevens van de auto. Is de OBD-adapter aangesloten?"
            butler -> "I have no word from the car yet, sir. Is the adapter plugged in?"
            else -> "No car data yet. Is the OBD adapter plugged in?"
        }
        val sir = if (!butler) "" else if (dutch) ", meneer" else ", sir"
        val codes = s.codes.joinToString(", ") { TroubleCodes.spoken(it) }
        val hot = (s.coolantC ?: 0) >= CarAlerts.OVERHEAT_C
        // One reading, so only what it says: the warnings (CarAlerts) wait to be sure.
        val low = s.volts?.takeIf { it < (if (!s.engineRunning) CarAlerts.LOW_BATTERY_V else if (CarAlerts.chargingCounts(s)) CarAlerts.WEAK_CHARGE_V else 0.0) }
            ?.let { "%.1f".format(java.util.Locale.ROOT, it).replace(".", if (dutch) " komma " else " point ") }
        val head = when {
            hot -> if (dutch) "De motor is te heet$sir, ${s.coolantC} graden. Zet de auto aan de kant zodra het veilig kan." else "The engine is too hot$sir, ${s.coolantC} degrees. Pull over as soon as it is safe."
            codes.isNotEmpty() -> if (dutch) "Er staan storingscodes$sir: $codes." else "There are fault codes$sir: $codes."
            s.checkEngine == true -> if (dutch) "Het motorstoringslampje is aan$sir." else "The check-engine light is on$sir."
            s.pendingCodes.isNotEmpty() -> if (dutch) "De motorcomputer heeft iets gezien om in de gaten te houden$sir." else "The engine computer has noticed something worth keeping an eye on$sir."
            // Not known (yet) whether a lamp is on: only the facts.
            s.checkEngine == null || low != null -> null
            else -> if (dutch) "Alles gaat goed$sir." else "All is well$sir."
        }
        val rest = listOfNotNull(
            low?.let { if (dutch) "de accu staat laag, op $it volt" else "the battery is low, at $it volts" },
            s.coolantC?.takeIf { !hot }?.let {
                if (it >= WARM_C) (if (dutch) "de motor is warm" else "the engine is warm")
                else if (dutch) "de motor is nog aan het opwarmen, $it graden" else "the engine is still warming up, at $it degrees"
            },
            rangeKm?.let { if (dutch) "er is brandstof voor ${it / 10 * 10} kilometer" else "there is fuel for ${it / 10 * 10} kilometres" }
                ?: s.fuelPct?.let { if (dutch) "er is nog $it procent brandstof" else "there is $it percent of fuel left" },
            jamAhead?.let { if (it) (if (dutch) "er staat een file op je weg" else "there is a traffic jam ahead") else if (dutch) "er is geen file op je weg" else "there is no traffic jam ahead" },
        )
        // Short sentences: a voice takes a breath at each.
        return (listOfNotNull(head) + rest.map { it.replaceFirstChar(Char::uppercase) + "." }).joinToString(" ")
    }
    private const val WARM_C = 75
}

/** Resting battery voltage before a start. Pure, unit tested. */
object RestingBattery {
    /** Highest reading while the engine is off and not cranking (rpm 0 / unknown). */
    fun track(max: Double?, s: CarSnapshot): Double? {
        val v = s.volts ?: return max
        if (s.engineRunning || (s.rpm ?: 0) != 0) return max
        return maxOf(max ?: v, v)
    }
    /** What to log once the engine starts: null if there was no believable reading. */
    fun value(max: Double?): Double? = max?.takeIf { it in 9.0..16.0 }
}

/**
 * The outside temperature that can be believed. The ASX's own answer (PID 46) sits in the engine's warmth: 26-31 °C in
 * December with 7-10 °C outside (18 and 19 Dec 2026), which also kept the ice warning quiet. So the weather service
 * first; without it the lowest the car said this drive (heat only makes it read too high), twice in a row to count.
 * The car's raw answer stays in [CarSnapshot.extra]. Pure, unit tested.
 */
class OutsideTemp {
    private var lowest: Int? = null
    private var before: Int? = null

    fun value(carC: Int?, weatherC: Double?): Int? {
        if (carC != null) {
            val b = before
            if (b != null && Math.abs(b - carC) <= 3) lowest = minOf(lowest ?: carC, carC)
            before = carC
        }
        return weatherC?.let { Math.round(it).toInt() } ?: lowest ?: carC
    }
}

/** How often to ask the car. Pure, unit tested. */
object PollPace {
    /**
     * Ignition on, engine not started yet (the battery test watches the start then). Only when the car says 0 revs: an
     * answer without revs is not "engine off", and an engine that ran already this drive was started already.
     */
    fun waitingToStart(s: CarSnapshot, silent: Int, ranAlready: Boolean, sinceConnectMs: Long): Boolean =
        silent == 0 && !ranAlready && s.rpm != null && !s.engineRunning &&
            (s.volts ?: 0.0) in 9.0..CrankCheck.RUNNING_V && sinceConnectMs < 5 * 60_000L

    const val SLOW_MS = 5_000L
    const val SLOW_FOR_MS = 5 * 60_000L

    /** More than 15% unanswered in a minute (with enough questions to tell): the adapter can't keep up. */
    fun fallingBehind(questions: Int, missed: Int) = questions >= 10 && missed * 100 > questions * 15

    /** The adapter is stuck (reset it): two silent rounds after the car last answered while moving; at most every 2 min. */
    const val RESET_EVERY_MS = 120_000L
    fun stuckWhileDriving(silentRounds: Int, movingAtLastAnswer: Boolean, sinceLastResetMs: Long): Boolean =
        silentRounds >= 2 && movingAtLastAnswer && sinceLastResetMs > RESET_EVERY_MS

    /**
     * Time to read everything again? Also when the engine started or stopped since the last time: the voltage is only read
     * then, and the one from before (11.6 V from a restart, 13.6 V from driving) says nothing about the engine as it is now.
     */
    fun fullDue(sinceFullMs: Long, runningAtFull: Boolean?, now: CarSnapshot?): Boolean = sinceFullMs >= ObdManager.FULL_EVERY_MS ||
        (runningAtFull != null && now?.rpm != null && now.engineRunning != runningAtFull)

    fun interval(liveView: Boolean, countingDown: Boolean, silent: Int, slowed: Boolean): Long = when {
        silent >= 3 -> ObdManager.QUIET_POLL_MS      // ignition off: don't hammer a car that isn't listening
        slowed -> SLOW_MS                            // the adapter is falling behind: give it room
        liveView -> ObdManager.LIVE_POLL_MS
        countingDown -> ObdManager.FAST_POLL_MS
        else -> ObdManager.POLL_MS
    }
}
