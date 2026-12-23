package com.daand.drivemusic.obd

import android.content.Context
import com.daand.drivemusic.DriveLog
import com.daand.drivemusic.Prefs
import com.daand.drivemusic.RadioPlayer
import com.daand.drivemusic.RustEngine
import com.daand.drivemusic.obd.CarState.BODY_BURST_MIN_MS
import com.daand.drivemusic.obd.CarState.BODY_EVERY_MOVING_MS
import com.daand.drivemusic.obd.CarState.BODY_EVERY_STILL_MS
import com.daand.drivemusic.obd.CarState.BODY_MOVING_KMH
import com.daand.drivemusic.obd.CarState.BODY_WANTED_MS
import com.daand.drivemusic.obd.CarState.STEER_BURST_MIN_MS
import com.daand.drivemusic.obd.CarState.STEER_WANTED_MS
import com.daand.drivemusic.obd.CarState.bodyWantedAt
import com.daand.drivemusic.drive.Remarks
import com.daand.drivemusic.obd.CarState.gotBody
import com.daand.drivemusic.obd.CarState.gotCluster
import com.daand.drivemusic.obd.CarState.gotSteering
import com.daand.drivemusic.obd.CarState.handbrakeIds
import com.daand.drivemusic.obd.CarState.latest
import com.daand.drivemusic.obd.CarState.learnedBodyIds
import com.daand.drivemusic.obd.CarState.onLiveChanged
import com.daand.drivemusic.obd.CarState.steerAt
import com.daand.drivemusic.obd.CarState.steerOk
import com.daand.drivemusic.obd.CarState.steerWantedAt
import com.daand.drivemusic.obd.CarState.steeringMapping
import com.daand.drivemusic.obd.CarState.trip
import com.daand.drivemusic.obd.CarState.withLearned
import com.daand.drivemusic.obd.ObdConnection.SWITCH_OFF_GRACE_MS
import com.daand.drivemusic.obd.ObdConnection.alive
import com.daand.drivemusic.obd.ObdConnection.appCtx
import com.daand.drivemusic.obd.ObdConnection.carScreenLostAt
import com.daand.drivemusic.obd.ObdConnection.isConnected
import com.daand.drivemusic.obd.ObdConnection.lastEcuAnswerAt
import com.daand.drivemusic.obd.ObdConnection.movingAtLastAnswer
import com.daand.drivemusic.obd.ObdConnection.running
import com.daand.drivemusic.obd.ObdConnection.sleep
import com.daand.drivemusic.obd.ObdManager.CATALYST_CHECKS
import com.daand.drivemusic.obd.ObdManager.CATALYST_EVERY_MS
import com.daand.drivemusic.obd.ObdManager.CODES_EVERY_MS
import com.daand.drivemusic.quietly

/**
 * The rounds: asks the car every few seconds (the pace is [PollPace]), fills the wait with the quick lane and the body
 * reads, keeps what is kept for the drive (trip, alerts, fuel, gears) and saves it. One round loop per connection.
 */
object ObdPoller {
    /** Alert memory for the whole drive (survives the adapter reconnecting, e.g. after a stall). */
    @Volatile internal var alerts: CarAlerts? = null

    /** This drive's car reading in Rust, beside this one. */
    @Volatile internal var compared: CarCompared? = null

    /** Last time the half-minute draft was written. */
    internal var lastDraftAt = 0L
    /** Typical L/100 from trip history (for the range), loaded at the start of the drive. */
    @Volatile var typicalPer100: Double? = null; internal set
    @Volatile internal var tankLitres = 63.0
    /** This connection's first fuel level was compared with where the last drive ended (fill-up check). */
    @Volatile internal var fuelChecked = false
    @Volatile internal var gearCoach = GearCoach()
    /** Fuel per drive mode (loop thread; saved every minute and at the end). */
    internal var modeFuel = ModeFuel()
    internal var modeFuelAt = 0L
    internal var modeFuelSavedAt = 0L

    /** The car's gears as learned so far (km/h per 1000 rpm, lowest first; empty until clear): for the gear advice. */
    fun learnedGears(): List<Double> = runCatching { gearCoach.gears() }.getOrDefault(emptyList())
    /** Auto Stop & Go this drive: why it didn't stop, and the auto stops (log lines only). */
    @Volatile internal var stopGo = StopGo.Watch()
    /** The last reading the car answered, and when it was last written for the Car stats page ([LastReading]). */
    @Volatile internal var lastAnswered: CarSnapshot? = null
    @Volatile internal var lastReadingSavedAt = 0L
    /** The reading saved at the end of the drive before, loaded at this drive's first save (for the changes). */
    @Volatile internal var readingBefore: LastReading.Saved? = null
    /** The last few fuel levels - the median is saved at the end (one odd reading on a slope doesn't count). */
    internal val recentFuel = java.util.ArrayDeque<Int>()
    @Volatile internal var batteryLogged = false
    private var outside = OutsideTemp()
    private var outsideTold = false
    @Volatile internal var restingMax: Double? = null

    /** Once per connection: the fuel type (01-51) and the catalyst's self-test (mode 06). */
    internal fun afterConnect(ctx: Context, s: ObdSession) {
        val p = Prefs(ctx)
        s.fuel?.let { f ->
            if (!p.fuelTypeSetByUser && p.fuelType != f.code) {
                p.fuelType = f.code
                DriveLog.log("OBD: the car runs on ${f.en} - fuel type set to match (pick another in Car data to overrule)")
            }
        }
        s.catalyst?.let { c -> saveCatalyst(ctx, c, "") }
    }

    internal fun saveCatalyst(ctx: Context, c: OnBoardTests.Catalyst, `when`: String) {
        val p = Prefs(ctx)
        p.catalystLog = CatalystLog.add(p.catalystLog, System.currentTimeMillis(), c.closeness)
        DriveLog.log("OBD: catalytic converter self-test$`when` - %d%% of its limit (%s)".format(java.util.Locale.ROOT,
            Math.round(c.closeness * 100), if (c.passes) "passes" else "FAILS"))
    }

    /**
     * The first fuel level of a connection against where the last drive ended: a jump is a fill-up.
     * After that, the level is kept so the end of this drive can be saved.
     */
    internal fun trackFuel(ctx: Context, pct: Int) {
        synchronized(recentFuel) { recentFuel.addLast(pct); while (recentFuel.size > 3) recentFuel.removeFirst() }
        if (fuelChecked) return
        fuelChecked = true
        val p = Prefs(ctx)
        // Stamped with this drive's start (not now): the km between two fill-ups are the drives from the one
        // after the first fill-up up to the one before the next - by their start times.
        val fill = FuelLog.detect(p.lastFuelPct.takeIf { it >= 0 }, pct, tankLitres, p.fuelPriceQuoted, trip.startedAt) ?: return
        p.fuelLog = FuelLog.encode(FuelLog.decode(p.fuelLog) + fill)
        DriveLog.log("FUEL: fill-up seen - %d%% -> %d%%, about %.0f L".format(java.util.Locale.ROOT, fill.beforePct, fill.afterPct, fill.litres) +
            if (fill.price > 0) " (€%.3f/L ≈ €%.0f)".format(java.util.Locale.ROOT, fill.price, fill.cost) else "")
    }

    /** Winter (Nov-Mar), once a week, adapter connected before the start: say the check is ready. */
    internal fun promptCrankCheck(ctx: Context, onAlert: (CarAlerts.Alert) -> Unit) {
        val p = Prefs(ctx)
        val month = java.time.LocalDate.now().monthValue
        if (month in 4..10 || System.currentTimeMillis() - p.lastCrankPrompt < 7 * 86_400_000L) return
        p.lastCrankPrompt = System.currentTimeMillis()
        DriveLog.log("BATTERY: adapter connected before the start - battery check ready")
        onAlert(CarAlerts.Alert(CarAlerts.Kind.BATTERY_CHECK_READY, urgent = false, timely = true))
    }

    internal fun saveCrank(ctx: Context, r: CrankCheck.Result, onAlert: (CarAlerts.Alert) -> Unit) {
        val p = Prefs(ctx)
        p.crankLog = CrankCheck.add(p.crankLog, System.currentTimeMillis() / 86_400_000L, Math.round(r.minV * 100) / 100.0)
        val verdict = CrankCheck.verdict(r.minV)
        DriveLog.log("BATTERY: starting dipped from %.2f V to %.2f V (%s)".format(java.util.Locale.ROOT, r.restingV, r.minV, verdict))
        if (verdict != "good" || CrankCheck.gettingWeaker(CrankCheck.decode(p.crankLog)))
            onAlert(CarAlerts.Alert(CarAlerts.Kind.WEAK_CRANK, urgent = false, value = r.minV))
    }

    /**
     * Keeps the last answered reading on the phone (every 30 s while driving, and at the end of the drive).
     * Called from the poll thread and from [stop] on the main thread: synchronized, so two writes never mix.
     */
    @Synchronized internal fun saveLastReading(force: Boolean = false) {
        val s = lastAnswered ?: return
        val ctx = appCtx ?: return
        if (!force && s.at - lastReadingSavedAt < LastReading.SAVE_EVERY_MS) return
        if (lastReadingSavedAt == 0L) readingBefore = runCatching { LastReading.baselineFor(ctx, s.at) }.getOrNull()
        lastReadingSavedAt = s.at
        val before = readingBefore?.snapshot?.takeIf { it.at < s.at }
        val saved = LastReading.Saved(s, rangeKm(s), before?.let { LastReading.changes(it, s) } ?: emptyList(), before?.at)
        quietly("saving the last reading") { LastReading.save(ctx, saved) }
        if (force) LastReading.logLine(saved)?.let { DriveLog.log(it) }
    }

    /** Where this drive ended, for the next drive's fill-up check. */
    internal fun saveFuelLevel() {
        val ctx = appCtx ?: return
        val m = synchronized(recentFuel) { recentFuel.sorted() }.let { if (it.isEmpty()) null else it[it.size / 2] } ?: return
        Prefs(ctx).lastFuelPct = m
    }

    /** The freeze frame, kept so the pages can show it while you're parked (logged once per change). */
    internal fun saveFreeze(ctx: Context, f: FreezeFrame) {
        val p = Prefs(ctx)
        val enc = f.encode()
        if (p.freezeFrame == enc) return
        p.freezeFrame = enc
        DriveLog.log("OBD: freeze frame for ${f.code} - " + f.values.entries.joinToString(", ") { (pid, v) ->
            (Pids.ALL.firstOrNull { it.pid == pid }?.en ?: "%02X".format(pid)) + " " + Pids.format(pid, v)
        })
    }

    /** Stop & Go has the engine stopped right now (see [StopGo.Watch.resting]). */
    fun engineResting(): Boolean = CarState.live() != null && stopGo.resting

    @Volatile var readySeconds = 30

    /** The Drive Mode car tab is on screen: read the fast values more often so the numbers feel live. */
    @Volatile var liveView = false
        set(v) { val was = field; field = v; if (v && !was) wake() }

    /** A diagnostics run is on: every round reads every value, at the live pace. */
    @Volatile var diagnosing = false
    /** Read the fault codes in the next round (diagnostics), instead of waiting for their 10 minutes. */
    @Volatile internal var codesWanted = false
    fun requestCodes() { codesWanted = true }
    /** Work that needs the adapter (mode 06 for the diagnostics): run on the poll thread, between readings. */
    internal val jobs = java.util.concurrent.ConcurrentLinkedQueue<(ObdSession) -> Unit>()
    /** Queue [job] for the adapter; false when no adapter is connected (it would never run). */
    fun onAdapter(job: (ObdSession) -> Unit): Boolean { if (!isConnected()) return false; jobs += job; return true }

    /** The car's own catalyst test result this connection, if it has run. */
    val catalyst: OnBoardTests.Catalyst? get() = lastSession?.catalyst

    /** Codes already logged as "not in the app's list" this drive. */
    internal val unknownLogged = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    @Volatile internal var lastSession: ObdSession? = null

    internal suspend fun poll(session: ObdSession, myGen: Int, onAlert: (CarAlerts.Alert) -> Unit) {
        val alerts = this.alerts ?: CarAlerts(readySeconds).also { this.alerts = it }
        lastSession = session
        var n = 0
        var lastCodes = 0L
        var silent = 0          // rounds in a row with no answer at all
        var toldQuiet = false
        // Answer quality per 5 minutes: one line when many questions go unanswered, so a log shows *when*
        // the adapter struggles (17 Nov: 1366 of 3723 unanswered, cause unknown).
        var windowAt = System.currentTimeMillis(); var windowQ = 0; var windowMissed = 0
        var lastFullAt = 0L; var runningAtFull: Boolean? = null
        val crank = CrankCheck(); val pollStartedAt = System.currentTimeMillis(); var crankPrompted = false
        var minuteAt = System.currentTimeMillis(); var minuteQ = 0; var minuteMissed = 0; var slowUntil = 0L
        var catalystChecks = 0
        var lastReset = 0L
        var lastCatalystCheck = System.currentTimeMillis()
        var steerMisses = 0
        var bodyOk = true; var bodyMisses = 0; var lastBodyAt = 0L; var bodyCheck = false
        CarState.bodyNow = null; steerOk = true; steerAt = 0L
        quickCount = 0; quickMs = 0L
        var extrasAsked = false
        while (alive(myGen)) {
            val roundStart = System.currentTimeMillis()
            val full = n == 0 || diagnosing || codesWanted || PollPace.fullDue(roundStart - lastFullAt, runningAtFull, latest)
            if (full) lastFullAt = roundStart
            // Once a minute: is the adapter keeping up? If not, the slower pace for 5 minutes.
            if (roundStart - minuteAt >= 60_000L) {
                val q = session.questions - minuteQ; val missed = session.unansweredWhileOn - minuteMissed
                if (PollPace.fallingBehind(q, missed) && roundStart >= slowUntil) {
                    slowUntil = roundStart + PollPace.SLOW_FOR_MS
                    DriveLog.log("OBD: the adapter is falling behind ($missed of $q unanswered in the last minute) - asking every 5 s for 5 minutes")
                }
                minuteAt = roundStart; minuteQ = session.questions; minuteMissed = session.unansweredWhileOn
            }
            val codesDue = full && (codesWanted || System.currentTimeMillis() - lastCodes > CODES_EVERY_MS)
            val snap = session.read(latest, full, readCodes = codesDue).let { it.copy(ambientC = outsideNow(it)) }
            if (full && snap.rpm != null) runningAtFull = snap.engineRunning
            // Stopped (and maybe started again) during the read: don't write this round into the next drive.
            if (!alive(myGen)) break
            if (codesDue) { lastCodes = System.currentTimeMillis(); codesWanted = false }
            while (true) { val job = jobs.poll() ?: break; quietly("an OBD job") { job(session) } }
            if (System.currentTimeMillis() - windowAt >= 5 * 60_000L) {
                val q = session.questions - windowQ; val missed = session.unansweredWhileOn - windowMissed
                if (q >= 20 && missed * 10 > q) DriveLog.log("OBD: last 5 min $missed of $q questions unanswered (${missed * 100 / q}%)" +
                    (if (RadioPlayer.on) " - radio was on" else ""))
                windowAt = System.currentTimeMillis(); windowQ = session.questions; windowMissed = session.unansweredWhileOn
            }
            // The catalyst test only completes mid-drive (warm engine, steady cruise): ask again now and then.
            if (session.catalyst == null && catalystChecks < CATALYST_CHECKS && (snap.coolantC ?: 0) >= 70 &&
                System.currentTimeMillis() - lastCatalystCheck > CATALYST_EVERY_MS) {
                lastCatalystCheck = System.currentTimeMillis()
                catalystChecks++
                session.recheckCatalyst()?.let { c -> appCtx?.let { ctx -> quietly("saving the catalyst test") { saveCatalyst(ctx, c, " (completed during the drive)") } } }
            }
            latest = snap
            quietly("a live update on screen") { onLiveChanged?.invoke() }
            // The once-a-connection extras (fuel type, catalyst test, unknown values) after the first numbers
            // are on screen, not before them.
            if (!extrasAsked) {
                extrasAsked = true
                try { session.startExtras() } catch (e: InterruptedException) { Thread.currentThread().interrupt(); break } catch (e: Exception) {}
                appCtx?.let { c -> quietly("after connecting") { afterConnect(c, session) } }
                if (!alive(myGen)) break
            }
            if (LastReading.worthKeeping(snap)) { lastAnswered = snap; saveLastReading() }
            snap.fuelPct?.takeIf { it in 0..100 }?.let { pct -> appCtx?.let { c -> quietly("tracking fuel") { trackFuel(c, pct) } } }
            val answered = snap.coolantC != null || snap.rpm != null || snap.speedKmh != null
            // Doors and lamps (Body) while a 3D car is on screen: every 2 s standing, every 5 s moving.
            // Only on the move: standing still it is the ignition going off (all 21 times in the logs of 17-23 Dec 2026), and
            // after a stall the doors are read again.
            if (bodyCheck && !answered && movingAtLastAnswer) {
                bodyOk = false
                DriveLog.log("BODY: the engine computer went quiet right after reading the doors - not reading them again this connection")
            }
            bodyCheck = false
            val bodyNow = System.currentTimeMillis()
            if (bodyOk && answered && bodyNow - bodyWantedAt < BODY_WANTED_MS &&
                bodyNow - lastBodyAt >= bodyEveryMs(snap.speedKmh ?: 0)) {
                lastBodyAt = bodyNow
                val blocks = runCatching { session.readBody(learnedBodyIds) }.getOrDefault(emptyMap())
                val b = Body.decode(blocks, System.currentTimeMillis())?.let { withLearned(it, blocks) }
                if (gotBody(b)) { bodyMisses = 0 } else if (++bodyMisses >= 3) {
                    bodyOk = false
                    DriveLog.log("BODY: the body computer didn't answer 3 times - not asking again this connection")
                }
                bodyCheck = true
            }
            if (answered) {
                lastEcuAnswerAt = snap.at
                silent = 0
                toldQuiet = false
                // Speed only: idling counted too, so every normal switch-off (park, idle, key off) looked like a
                // stuck adapter "while driving" and got a pointless reset (20 Nov 10:02).
                movingAtLastAnswer = (snap.speedKmh ?: 0) > 5
                lightsOnAfterOff = false
            } else {
                silent++
                // Just switched off: are the lights still on? The body computer may stay awake a little longer (a read, as always).
                if (silent <= 2 && !movingAtLastAnswer && bodyOk && lastEcuAnswerAt > 0 && remarksOn()) {
                    val b = quietly("asking about the lights") { Body.decode(session.readBody(), System.currentTimeMillis()) }
                    // No answer (it is asleep by now) says nothing new: what it said the first time stands.
                    val on = if (b?.sideLights == null && b?.lowBeam == null) null else b.sideLights == true || b.lowBeam == true
                    if (on != null) lightsOnAfterOff = on
                    DriveLog.log("BODY: after switching off - " + when (on) { null -> "no answer"; true -> "the lights are on"; false -> "the lights are off" })
                }
                // Silent right after driving or a running engine: the ignition isn't off that fast - the
                // adapter is stuck (18 Nov 18:17: silent for a minute mid-drive). Reset it, at most every 2 min.
                val now = System.currentTimeMillis()
                // Not when the car screen has just gone: then the ignition went off (21 Nov 11:45 - parked
                // within 30 s of driving, which still looked like "silent while driving").
                var switchedOff = carScreenLostAt > 0 && now - carScreenLostAt < 60_000
                // Stuck while driving = the car's last answer had it moving. Not "moved in the last 30 s": a stuck
                // adapter makes every round slow (each question waits out its timeout), so by the second silent
                // round 30 s had passed and it was never reset (1 Dec 18:17: 268 unanswered). Again every 2 min
                // while it stays quiet.
                val stuckWhileDriving = PollPace.stuckWhileDriving(silent, movingAtLastAnswer, now - lastReset)
                if (stuckWhileDriving && !switchedOff) {
                    // The car can go quiet a moment before Android Auto notices the ignition is off (24 Nov
                    // 18:50: quiet first, screen gone ~1 s later). Give it a few seconds to say so first.
                    val waitUntil = System.currentTimeMillis() + SWITCH_OFF_GRACE_MS
                    while (alive(myGen) && carScreenLostAt == 0L && System.currentTimeMillis() < waitUntil) sleep(250L)
                    switchedOff = carScreenLostAt > 0 && System.currentTimeMillis() - carScreenLostAt < 60_000
                }
                if (stuckWhileDriving && !switchedOff) {
                    lastReset = now
                    val back = session.resetAdapter()
                    DriveLog.log("OBD: the adapter stopped answering while driving - reset it: " + if (back) "answering again" else "still quiet")
                    if (back) { silent = 0; continue }
                }
                // One line per quiet episode instead of twenty a minute: the car is off, not broken.
                if (silent == 3 && !toldQuiet) {
                    toldQuiet = true
                    DriveLog.log("OBD: the car has gone quiet - asking every 15 s until it answers again")
                }
            }
            trip.add(snap)
            if (answered && remarksOn()) remark(snap)
            stopGo.feed(snap)?.let { DriveLog.log(it) }
            // Fuel per drive mode (what does Eco really save?).
            if (answered) {
                val lph = snap.litresPerHour; val kmh = snap.speedKmh
                appCtx?.let { c ->
                    val prefs = Prefs(c)
                    if (lph != null && kmh != null && modeFuelAt > 0) modeFuel.add(prefs.driveStyle, kmh, lph, snap.at - modeFuelAt)
                    if (snap.at - modeFuelSavedAt > 60_000L) { modeFuelSavedAt = snap.at; quietly("saving mode fuel") { prefs.modeFuel = modeFuel.save() } }
                }
                modeFuelAt = snap.at
            }
            // Gears are learned from every drive (for the gear advice on screen). Never spoken: the owner doesn't want a
            // talking coach (8 Dec 2026) - the advice is on the Car tab only.
            gearCoach.add(snap, warm = (snap.coolantC ?: 0) >= 70)
            // Keep a copy on disk while driving, so a killed process doesn't take the drive with it.
            val draftNow = System.currentTimeMillis()
            if (draftNow - lastDraftAt > 30_000L && trip.km >= 0.3) {
                lastDraftAt = draftNow
                appCtx?.let { c -> quietly("saving the trip draft") { TripHistory.saveDraft(c, record(trip, draftNow), draftNow) } }
            }
            if (!alive(myGen)) break
            recordRestingBattery(snap, onAlert)
            val said = alerts.check(snap)
            compared?.reading(snap, said, alerts, trip, gearCoach)
            said.map { a ->
                // Low fuel: say how far it still goes.
                if (a.kind == CarAlerts.Kind.LOW_FUEL) a.copy(codes = listOfNotNull(rangeKm(snap)?.toString())) else a
            }.forEach { a ->
                DriveLog.log("OBD: alert ${a.kind}" + (a.value?.let { " ($it)" } ?: "") + (if (a.codes.isNotEmpty()) " ${a.codes}" else ""))
                // A code we can't explain properly yet goes to the log (only codes that passed the checks:
                // a garbled answer full of nonsense codes mustn't flood the log).
                a.codes.filter { it.length == 5 && !TroubleCodes.isKnown(it) && unknownLogged.add(it) }.forEach {
                    DriveLog.log("OBD: code $it isn't in the app's list yet - explained by its area: \"${TroubleCodes.explain(it, false)}\"")
                }
                onAlert(a)
            }
            // After the code was announced: what the car saved when it set it.
            if (session.readFreezeIfDue()) session.freeze?.let { f -> appCtx?.let { c -> quietly("saving the freeze frame") { saveFreeze(c, f) } } }
            if (codesDue) {
                // How often each code showed up is kept across drives (short drives add up).
                appCtx?.let { c ->
                    val p = Prefs(c)
                    p.storedCodeLog = alerts.storedTracker.save(); p.pendingCodeLog = alerts.pendingTracker.save()
                }
            }
            n++
            // A steady rhythm: the wait includes the time the reading took.
            val interval = PollPace.interval(liveView || diagnosing, alerts.countingDown(), silent, slowed = System.currentTimeMillis() < slowUntil)
            // Ignition on, engine not running yet (first 5 minutes): instead of waiting, watch the battery
            // voltage several times a second - the start shows as a dip then charging (the battery test).
            val waitingToStart = !crank.done && PollPace.waitingToStart(snap, silent, ranAlready = batteryLogged, sinceConnectMs = System.currentTimeMillis() - pollStartedAt)
            if (waitingToStart) {
                if (!crankPrompted) { crankPrompted = true; appCtx?.let { c -> quietly("the crank check prompt") { promptCrankCheck(c, onAlert) } } }
                val end = roundStart + maxOf(interval, 8_000L)
                var misses = 0
                while (alive(myGen) && System.currentTimeMillis() < end && !crank.done) {
                    val v = session.adapterVolts()
                    if (v == null) misses++ else misses = 0
                    v?.let { crank.add(System.currentTimeMillis(), it)?.let { r -> appCtx?.let { c -> quietly("saving the crank test") { saveCrank(c, r, onAlert) } } } }
                    // The starter pulls the OBD port's power down too: a cheap adapter can restart mid-crank
                    // and come back with its factory settings (echo on...). Set it up again, once.
                    if (crank.done || misses >= 3) {
                        val ok = session.resetAdapter()
                        DriveLog.log("OBD: adapter set up again after the start" + if (ok) "" else " - not answering yet")
                        if (!crank.done) crank.giveUp()
                        break
                    }
                    sleep(150L)
                }
            } else {
                // Parked with the car on screen: spend the wait reading the doors and lamps (set up once),
                // so opening a door shows within a second. Driving: the normal pace above (every 5 s).
                val waitUntil = roundStart + interval
                val bodyBurst = bodyOk && answered && System.currentTimeMillis() - bodyWantedAt < BODY_WANTED_MS &&
                    (snap.speedKmh ?: 0) < BODY_MOVING_KMH && waitUntil - System.currentTimeMillis() > BODY_BURST_MIN_MS
                // The steering angle (once taught), also while driving: fast, a few readings per round.
                val steerMap = steeringMapping
                val steerBurst = steerMap != null && steerOk && answered && System.currentTimeMillis() - steerWantedAt < STEER_WANTED_MS &&
                    waitUntil - System.currentTimeMillis() > STEER_BURST_MIN_MS
                val burst = bodyBurst || steerBurst
                if (burst) {
                    var any = false
                    var steerAny = false
                    val extras = ObdSession.Extras(
                        steeringBlock = steerMap?.field?.block?.takeIf { steerBurst },
                        clusterBlocks = if (bodyBurst) handbrakeIds else emptyList(), bodyIds = learnedBodyIds,
                        onSteering = { steerAny = true; gotSteering(it) }, onCluster = { gotCluster(it) })
                    runCatching {
                        session.readBurst(waitUntil, { !alive(myGen) }, withBody = bodyBurst, extras = extras) { blocks ->
                            if (gotBody(Body.decode(blocks, System.currentTimeMillis())?.let { withLearned(it, blocks) })) any = true
                        }
                    }
                    if (steerBurst) {
                        if (steerAny) steerMisses = 0 else if (++steerMisses >= 3) {
                            steerOk = false
                            DriveLog.log("STEERING: the steering sensor didn't answer 3 times - not asking again this connection")
                        }
                    }
                    if (bodyBurst) {
                        lastBodyAt = System.currentTimeMillis()
                        if (any) bodyMisses = 0 else if (++bodyMisses >= 3) {
                            bodyOk = false
                            DriveLog.log("BODY: the body computer didn't answer 3 times - not asking again this connection")
                        }
                        bodyCheck = true
                    }
                }
                // Driving with Drive Mode's car on screen: spend the wait on speed and rpm alone, several times a
                // second, so the big numbers follow the car instead of stepping every 1.5 s.
                val quick = !burst && liveView && answered && snap.engineRunning && System.currentTimeMillis() >= slowUntil &&
                    waitUntil - System.currentTimeMillis() > QUICK_MIN_MS
                if (quick) quickLane(session, waitUntil, myGen)
                // Woken early when Drive Mode's car comes on screen ([wake]): its numbers then start right away.
                nap((waitUntil - System.currentTimeMillis()).coerceAtLeast(if (burst || quick) 50L else 200L))
            }
        }
    }

    private val remarks = Remarks()
    @Volatile internal var lightsOnAfterOff = false
    private fun remarksOn() = appCtx?.let { Prefs(it).remarks } == true && !com.daand.drivemusic.drive.DemoDrive.active

    /** Is there something to mention? The doors and lamps are asked for when that takes them. */
    private fun remark(snap: CarSnapshot) {
        val dark = com.daand.drivemusic.drive.Daylight.at(snap.at).elevation < Remarks.DARK_BELOW
        val said = remarks.look(snap.at, snap.speedKmh, CarState.body(), dark, com.daand.drivemusic.drive.MapRoadFeed.jamNow)
        if (remarks.wantsBody(snap.at, dark)) CarState.wantBody()
        for (r in said) ObdManager.onRemark?.invoke(r)
    }

    @Volatile internal var quickCount = 0
    @Volatile internal var quickMs = 0L

    /** Room left in a round for at least one quick question. */
    internal const val QUICK_MIN_MS = 250L
    /** Quick questions at most this often (the adapter also has the full rounds to answer). */
    const val QUICK_EVERY_MS = 150L

    /**
     * Speed and rpm until [until] ([ObdSession.readQuick]), each answer straight into [latest] and the screen.
     * Only the live numbers: the trip, alerts and fuel use stay with the full rounds. Gives up for the round
     * after two unanswered questions in a row (the full round decides what that means).
     */
    internal suspend fun quickLane(session: ObdSession, until: Long, myGen: Int) =
        quickLaneLoop(until, System::currentTimeMillis, { alive(myGen) }, ObdConnection::sleep) {
            val asked = System.currentTimeMillis()
            val got = session.readQuick()
            val base = latest ?: return@quickLaneLoop null
            val rpm = got[Elm327.PID_RPM]?.let { Elm327.rpm(it) }?.takeIf { it in 0..9000 }
            val speed = got[Elm327.PID_SPEED]?.let { Elm327.speedKmh(it) }?.takeIf { it in 0..250 }
            if (rpm == null && speed == null) return@quickLaneLoop false
            // Once a connection, for the log: how quick a quick question is on this adapter.
            quickCount++; quickMs += System.currentTimeMillis() - asked
            if (quickCount == 20) DriveLog.log("OBD: live speed/rpm while Drive Mode shows the car - %d ms per question".format(java.util.Locale.ROOT, quickMs / 20))
            val extra = base.extra.toMutableMap()
            rpm?.let { extra[Elm327.PID_RPM] = it.toDouble() }; speed?.let { extra[Elm327.PID_SPEED] = it.toDouble() }
            latest = base.copy(at = System.currentTimeMillis(), rpm = rpm ?: base.rpm, speedKmh = speed ?: base.speedKmh, extra = extra)
            quietly("a live update on screen") { onLiveChanged?.invoke() }
            true
        }

    /**
     * The quick lane's pacing (a pure loop, so a test can run it on a virtual clock): [ask] puts one question and says
     * whether it was answered (true), missed (false) or can't go on (null). One question at most every [QUICK_EVERY_MS],
     * stop two misses in a row, stop when less than half a round's minimum is left before [until].
     */
    internal suspend fun quickLaneLoop(until: Long, now: () -> Long, alive: () -> Boolean, pause: suspend (Long) -> Unit, ask: suspend () -> Boolean?) {
        var misses = 0
        while (alive() && until - now() > QUICK_MIN_MS / 2) {
            val asked = now()
            when (ask()) {
                null -> return
                false -> { if (++misses >= 2) return; continue }
                true -> misses = 0
            }
            val rest = QUICK_EVERY_MS - (now() - asked)
            if (rest > 0) pause(rest)
        }
    }

    /**
     * The trip so far as a record. [at] is when the drive started, so the copy on disk can be matched
     * against a finished trip and the end-of-drive save can be recognised as the same drive.
     * The price is stamped here, so changing it later doesn't rewrite old drives.
     */
    internal fun record(t: Trip, now: Long): TripRecord {
        val price = appCtx?.let { c -> runCatching { Prefs(c).fuelPriceForCosts }.getOrDefault(0.0) } ?: 0.0
        return TripRecord(t.startedAt,
            ((t.drivingSeconds + t.idleSeconds) / 60).toInt(), t.km, t.litres,
            t.score(), t.maxCoolant, latest?.codes ?: emptyList(), t.health.sample(), price = price, speeds = t.speeds.toList())
    }

    /** The drive is over: keep it for the Trips page and tell the phone (a quiet notification). */
    internal fun saveTrip() {
        val ctx = appCtx ?: return
        val t = trip
        if (t.km < 0.3) return
        // Snapshot now (a new drive may start right away), write the file off the main thread.
        val rec = record(t, System.currentTimeMillis())
        Thread({
            runCatching { TripHistory.add(ctx, rec); TripHistory.clearDraft(ctx) }
                .onFailure { DriveLog.log("OBD: couldn't save the trip (${it.javaClass.simpleName})") }
            quietly("the trip notice") { TripNotice.post(ctx, rec, Prefs(ctx)) }
            runCatching { checkTrends(ctx, rec.health) }.onFailure { DriveLog.log("OBD: trend check failed (${it.javaClass.simpleName})") }
        }, "trip-save").start()
    }

    /**
     * After each drive: compare the latest drives with this car's normal. A new finding (not told in
     * the last 2 weeks) gets a quiet notification now and is said once in the next greeting.
     */
    internal fun checkTrends(ctx: Context, thisDrive: HealthSample?) {
        val trips = TripHistory.load(ctx)
        val history = trips.mapNotNull { it.health }
        // This drive's own sample - not the last drive that had one (a short cold hop has none), and
        // not whatever is last in the file if saving this drive failed.
        val h = thisDrive?.takeIf { !it.isEmpty }
        if (h == null) DriveLog.log("OBD: health this drive - not measured (too short, or the engine didn't get warm)")
        else DriveLog.log("OBD: health this drive - " + listOfNotNull(
            h.ltft?.let { "fuel trim $it%" }, h.chargeV?.let { "charging $it V" },
            h.idleSpread?.let { "idle ±$it rpm" }, h.warmupMin?.let { "warm-up $it min" }, h.cruiseCoolant?.let { "road temp $it °C" },
        ).joinToString(", ").ifEmpty { "not enough data" })
        val p = Prefs(ctx)
        val now = System.currentTimeMillis()
        val told = p.trendTold.toMutableMap()
        val fresh = CarTrends.findings(history).filter { now - (told[it.kind.name] ?: 0L) > CarTrends.REMIND_AFTER_MS }
        if (fresh.isEmpty()) return
        fresh.forEach { f ->
            told[f.kind.name] = now
            DriveLog.log("OBD: early warning ${f.kind} (now ${f.now}, usually ${f.usual})")
        }
        p.trendTold = told
        p.trendToSay = (p.trendToSay + fresh.map { it.kind.name }).distinct()
        TripNotice.postEarlyWarning(ctx, fresh.joinToString("\n") { CarTrends.message(it, p.greetingDutch, false) }, p.greetingDutch)
    }


    /** The outside temperature to use for this reading (see [OutsideTemp]); a big difference is logged once a drive. */
    private fun outsideNow(s: CarSnapshot): Int? {
        val raw = s.extra[0x46]?.toInt()
        val weather = com.daand.drivemusic.DriveUpdates.lastWeather?.tempNow
        val v = outside.value(raw, weather)
        if (!outsideTold && raw != null && weather != null && Math.abs(raw - weather) > 4) {
            outsideTold = true
            DriveLog.log("OUTSIDE: the car says $raw °C, the weather service ${Math.round(weather)} °C - using the weather service")
        }
        return v
    }

    /** km left on this tank (fuel level × tank ÷ typical consumption, else this trip's). */
    fun rangeKm(s: CarSnapshot? = latest): Int? = Range.km(s?.fuelPct, tankLitres, typicalPer100 ?: trip.avgPer100())

    /**
     * Resting battery voltage, logged once per day: the highest reading before the engine starts,
     * saved the moment it starts. (Not just the first reading - that can land in the starter's dip
     * and look like a dying battery.) If the adapter only connects once the engine runs: nothing.
     */
    internal fun recordRestingBattery(s: CarSnapshot, onAlert: (CarAlerts.Alert) -> Unit) {
        if (batteryLogged) return
        val ctx = appCtx ?: return
        if (!s.engineRunning) { restingMax = RestingBattery.track(restingMax, s); return }
        batteryLogged = true
        val v = RestingBattery.value(restingMax) ?: run {
            DriveLog.log("BATTERY: no reading before start this time - the engine was already running when the adapter connected")
            return
        }
        val day = System.currentTimeMillis() / 86_400_000L
        val p = Prefs(ctx)
        val log = p.batteryLog.filter { it.first != day } + (day to Math.round(v * 100) / 100.0)
        p.batteryLog = log
        // Every start: the reading with how long the car stood and whether the adapter stayed in.
        val nowMs = System.currentTimeMillis()
        val parkedMin = p.lastDriveEndAt.takeIf { it > 0 }?.let { ((nowMs - it) / 60_000L).toInt() }?.takeIf { it in 0..(60 * 24 * 60) }
        val entry = BatteryLog.Entry(nowMs, Math.round(v * 100) / 100.0, parkedMin, p.adapterWhileParked)
        p.batteryEvents = BatteryLog.add(p.batteryEvents, entry)
        DriveLog.log("BATTERY: before start %.2f V (ignition on, engine off) · %s · %s".format(java.util.Locale.ROOT, v,
            BatteryLog.parkedText(parkedMin, false), BatteryLog.adapterText(p.adapterWhileParked, false)))
        BatteryLog.compare(p.batteryEvents)?.let { c ->
            DriveLog.log("BATTERY: after 12 h+ parked - adapter left in %.2f V (%d×) vs taken out %.2f V (%d×)%s".format(java.util.Locale.ROOT,
                c.leftIn, c.leftInCount, c.out, c.outCount, if (c.drainSuspected) " - lower with it in: the adapter may be draining" else " - no sign of drain"))
        }
        // Weaker over the days: a heads-up (at most weekly) before it leaves you stranded on a cold morning.
        val now = System.currentTimeMillis()
        if (CarAlerts.batteryTrendWeak(log) && now - p.lastBatteryWarning > 7 * 86_400_000L) {
            p.lastBatteryWarning = now
            DriveLog.log("OBD: battery getting weaker over the last days")
            onAlert(CarAlerts.Alert(CarAlerts.Kind.LOW_BATTERY, urgent = false, value = log.takeLast(5).map { it.second }.average()))
        }
    }

    /** The wait between rounds: [wake] ends it early (a wake that came before it makes the next wait skip). */
    /** How often the doors and lamps are read between rounds: every 2 s standing, every 3 s moving. */
    internal fun bodyEveryMs(speedKmh: Int) = if (speedKmh < BODY_MOVING_KMH) BODY_EVERY_STILL_MS else BODY_EVERY_MOVING_MS

    internal val napper = Nap()
    internal suspend fun nap(ms: Long) = napper.nap(ms)

    /** Something on screen wants fresh numbers now: the poll starts its next round instead of waiting it out. */
    fun wake() = napper.wake()

    // --- per-drive set-up and tear-down, called by ObdConnection.start / stop -------------------------------------------

    /** A new drive: forget what the last one read. */
    @Synchronized internal fun resetReadings() {   // shares the lock with saveLastReading (end-of-drive save vs a new start)
        stopGo = StopGo.Watch(); lastAnswered = null; lastReadingSavedAt = 0L; readingBefore = null
        lastDraftAt = 0L
    }

    /** A new drive: what is loaded from the settings and the trip history (the alert memory carries across reconnects). */
    internal fun beginDrive(ctx: Context, p: Prefs) {
        tankLitres = p.tankLitres
        batteryLogged = false; restingMax = null; outside = OutsideTemp(); outsideTold = false
        fuelChecked = false; recentFuel.clear()
        gearCoach = GearCoach(p.gearLearned)
        modeFuel = ModeFuel(p.modeFuel); modeFuelAt = 0L
        typicalPer100 = runCatching { TripHistory.typicalPer100(TripHistory.load(ctx)) }.getOrNull()
        readySeconds = p.obdReadySeconds
        val now = System.currentTimeMillis()
        val recent = p.obdToldCodes.filter { now - it.value < CarAlerts.REMIND_AFTER_MS }.keys
        val a = CarAlerts(readySeconds, recent, CodeTracker(p.storedCodeLog), CodeTracker(p.pendingCodeLog))
        alerts = a
        compared?.close()
        compared = if (RustEngine.version == null) null else CarCompared(readySeconds, recent, a.storedTracker, a.pendingTracker, gearCoach)
    }

    /** Stop: work still queued for the adapter is dropped. */
    internal fun clearWork() { jobs.clear(); diagnosing = false; codesWanted = false }

    internal fun saveLearned() {
        quietly("saving the fuel level") { saveFuelLevel() }
        ObdConnection.appCtx?.let { c -> quietly("saving gears and mode fuel") { Prefs(c).gearLearned = gearCoach.save(); Prefs(c).modeFuel = modeFuel.save() } }
    }

    /** Stop: the end-of-drive log lines, the last reading and the trip. */
    internal fun logEnd() {
        lastSession?.let { ss ->
            // Questions after the ignition went off go unanswered by design - they don't count against the adapter.
            val missed = ss.unansweredWhileOn
            if (ss.questions > 0) DriveLog.log("OBD: ${ss.questions} questions, $missed unanswered while the car was on" +
                (if (ss.unanswered > missed) " (+${ss.unanswered - missed} after it switched off)" else "") +
                if (ss.questions >= 20 && missed * 4 > ss.questions) " - a lot: check the adapter is firmly in the port" else "")
        }
        lastSession = null
        compared?.let { c -> c.line()?.let { DriveLog.log(it) }; c.close() }
        compared = null
        unknownLogged.clear()
        latest?.volts?.let { v ->
            DriveLog.log("BATTERY: last reading this drive %.2f V (%s)".format(java.util.Locale.ROOT, v,
                LastReading.engineText(latest?.rpm, v, dutch = false)))
        }
        stopGo.summary()?.let { DriveLog.log(it) }
        saveLastReading(force = true)
        saveTrip()
        val summary = trip.summary(dutch = false)
        val codes = latest?.codes?.takeIf { it.isNotEmpty() }?.let { " · fault codes ${it.joinToString()}" } ?: ""
        if (summary.isNotEmpty() || codes.isNotEmpty()) DriveLog.log("OBD: trip - $summary$codes")
    }
}

/** The wait between rounds that [wake] can cut short. A wake that came while nobody waited makes the next wait return at once. */
class Nap {
    private val wakes = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    suspend fun nap(ms: Long) {
        // A stop (cancel) ends the wait; swallowed on purpose, the `while (alive)` checks exit the loops.
        try { kotlinx.coroutines.withTimeoutOrNull(ms.coerceAtLeast(1L)) { wakes.receive() } } catch (e: kotlinx.coroutines.CancellationException) {}
    }
    fun wake() { wakes.trySend(Unit) }
}
