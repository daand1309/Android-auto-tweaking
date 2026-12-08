package com.daand.drivemusic.obd

import com.daand.drivemusic.RadioPlayer

import android.Manifest
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlin.math.abs
import com.daand.drivemusic.DriveLog
import com.daand.drivemusic.Prefs

/**
 * Reads the car through the OBD adapter while you drive: connects when Android Auto connects,
 * retries while the adapter wakes up, polls every few seconds, and hands alerts to the voice.
 * Stops (and lets the adapter sleep) when you leave the car.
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

    /** Latest reading (null = none this drive). */
    @Volatile var latest: CarSnapshot? = null; private set
    /** Short status for the settings page / log. */
    @Volatile var status: String = "Off"; private set
    @Volatile private var running = false
    /** Bumped on every start(): an old connection thread still unwinding can't keep going. */
    @Volatile private var gen = 0
    /** Alert memory for the whole drive (survives the adapter reconnecting, e.g. after a stall). */
    @Volatile private var alerts: CarAlerts? = null
    /** The adapter worked at some point this drive (so a missing adapter during a stall is temporary). */
    @Volatile var connectedThisDrive = false; private set
    /** The adapter itself answered over Bluetooth this drive (even if the car's computer didn't yet). */
    @Volatile var adapterReachedThisDrive = false; private set
    /** Car's computer silent at connect (ignition still on ACC, or the engine being started): ask again this often. */
    const val ECU_WAIT_MS = 5_000L
    /**
     * When the car screen (Android Auto) last went away, 0 while it's connected. The Senzo screen loses power
     * with the ignition, so a quiet ECU right after that is the car switching off - not a stuck adapter.
     */
    @Volatile var carScreenLostAt = 0L
    /** How long a quiet car waits for "Android Auto dropped" before the adapter is called stuck. */
    private const val SWITCH_OFF_GRACE_MS = 6_000L
    /** [onLinked] has fired for this drive (so a reconnect after a stall doesn't repeat it). */
    @Volatile private var linkedTold = false
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var link: ObdLink? = null
    private var thread: Thread? = null

    /** When the car's computer last answered (it only does with the ignition on). */
    @Volatile private var lastEcuAnswerAt = 0L

    /** The adapter is connected and polling. */
    fun isConnected() = running && status == "Connected"

    /** Where the current poll's alerts go: replaced by [start] when a restarted monitor takes over. */
    @Volatile private var alertSink: ((CarAlerts.Alert) -> Unit)? = null

    /**
     * Called (on the adapter's own thread) each time the link comes up for a drive. The monitor uses it to
     * bring Drive Mode up when the ignition comes on, without waiting for Android Auto.
     */
    @Volatile var onLinked: (() -> Unit)? = null

    /** How long the car's computer has been silent (ignition off), or Long.MAX_VALUE if never heard. */
    fun ecuSilentMs(): Long {
        // The explorer has the adapter to itself for a few minutes: no readings, but the car is on.
        if (exploring || teaching) return 0L
        val last = maxOf(lastEcuAnswerAt, lastSession?.lastAnswerAt ?: 0L)
        return if (last == 0L) Long.MAX_VALUE else System.currentTimeMillis() - last
    }

    /** How long the car has been switched off: its computer is quiet while we still have the adapter.
     *  0 = the car is on (or we can't tell). */
    fun carOffForMs(): Long {
        val silent = ecuSilentMs()
        // A car doesn't go from driving to switched off without stopping first: if its last answer had it
        // moving, the silence is a stuck adapter (1 Dec 18:18: "switched off" logged mid-drive).
        if (movingAtLastAnswer) return 0L
        return if (Ignition.off(isConnected(), silent)) silent else 0L
    }

    /** The car's last answer had it moving (> 5 km/h): silence now is the adapter, not the ignition. */
    @Volatile var movingAtLastAnswer = false; private set

    /** This drive's trip numbers (distance, fuel, idle...). */
    @Volatile var trip: Trip = Trip(); private set
    /** Chassis number, once read. */
    @Volatile var vin: String? = null; private set
    @Volatile var supportedCount = 0; private set
    @Volatile private var engineLitres = 1.6
    @android.annotation.SuppressLint("StaticFieldLeak")   // only ever the application context
    @Volatile private var appCtx: Context? = null
    /** Last time the half-minute draft was written. */
    private var lastDraftAt = 0L
    /** Typical L/100 from trip history (for the range), loaded at the start of the drive. */
    @Volatile var typicalPer100: Double? = null; private set
    @Volatile private var tankLitres = 60.0
    /** This connection's first fuel level was compared with where the last drive ended (fill-up check). */
    @Volatile private var fuelChecked = false
    @Volatile private var gearCoach = GearCoach()
    /** Fuel per drive mode (loop thread; saved every minute and at the end). */
    private var modeFuel = ModeFuel()
    private var modeFuelAt = 0L
    private var modeFuelSavedAt = 0L

    /** The car's gears as learned so far (km/h per 1000 rpm, lowest first; empty until clear): for the gear advice. */
    fun learnedGears(): List<Double> = runCatching { gearCoach.gears() }.getOrDefault(emptyList())
    /** Auto Stop & Go this drive: why it didn't stop, and the auto stops (log lines only). */
    @Volatile private var stopGo = StopGo.Watch()
    /** The last reading the car answered, and when it was last written for the Car stats page ([LastReading]). */
    @Volatile private var lastAnswered: CarSnapshot? = null
    @Volatile private var lastReadingSavedAt = 0L
    /** The reading saved at the end of the drive before, loaded at this drive's first save (for the changes). */
    @Volatile private var readingBefore: LastReading.Saved? = null
    /** The last few fuel levels - the median is saved at the end (one odd reading on a slope doesn't count). */
    private val recentFuel = java.util.ArrayDeque<Int>()
    @Volatile private var batteryLogged = false
    @Volatile private var restingMax: Double? = null

    /** Once per connection: the fuel type (01-51) and the catalyst's self-test (mode 06). */
    private fun afterConnect(ctx: Context, s: ObdSession) {
        val p = Prefs(ctx)
        s.fuel?.let { f ->
            if (!p.fuelTypeSetByUser && p.fuelType != f.code) {
                p.fuelType = f.code
                DriveLog.log("OBD: the car runs on ${f.en} - fuel type set to match (pick another in Car data to overrule)")
            }
        }
        s.catalyst?.let { c -> saveCatalyst(ctx, c, "") }
    }

    private fun saveCatalyst(ctx: Context, c: OnBoardTests.Catalyst, `when`: String) {
        val p = Prefs(ctx)
        p.catalystLog = CatalystLog.add(p.catalystLog, System.currentTimeMillis(), c.closeness)
        DriveLog.log("OBD: catalytic converter self-test$`when` - %d%% of its limit (%s)".format(java.util.Locale.ROOT,
            Math.round(c.closeness * 100), if (c.passes) "passes" else "FAILS"))
    }

    /**
     * The first fuel level of a connection against where the last drive ended: a jump is a fill-up.
     * After that, the level is kept so the end of this drive can be saved.
     */
    private fun trackFuel(ctx: Context, pct: Int) {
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
    private fun promptCrankCheck(ctx: Context, onAlert: (CarAlerts.Alert) -> Unit) {
        val p = Prefs(ctx)
        val month = java.time.LocalDate.now().monthValue
        if (month in 4..10 || System.currentTimeMillis() - p.lastCrankPrompt < 7 * 86_400_000L) return
        p.lastCrankPrompt = System.currentTimeMillis()
        DriveLog.log("BATTERY: adapter connected before the start - battery check ready")
        onAlert(CarAlerts.Alert(CarAlerts.Kind.BATTERY_CHECK_READY, urgent = false, timely = true))
    }

    private fun saveCrank(ctx: Context, r: CrankCheck.Result, onAlert: (CarAlerts.Alert) -> Unit) {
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
    @Synchronized private fun saveLastReading(force: Boolean = false) {
        val s = lastAnswered ?: return
        val ctx = appCtx ?: return
        if (!force && s.at - lastReadingSavedAt < LastReading.SAVE_EVERY_MS) return
        if (lastReadingSavedAt == 0L) readingBefore = runCatching { LastReading.baselineFor(ctx, s.at) }.getOrNull()
        lastReadingSavedAt = s.at
        val before = readingBefore?.snapshot?.takeIf { it.at < s.at }
        val saved = LastReading.Saved(s, rangeKm(s), before?.let { LastReading.changes(it, s) } ?: emptyList(), before?.at)
        runCatching { LastReading.save(ctx, saved) }
        if (force) LastReading.logLine(saved)?.let { DriveLog.log(it) }
    }

    /** Where this drive ended, for the next drive's fill-up check. */
    private fun saveFuelLevel() {
        val ctx = appCtx ?: return
        val m = synchronized(recentFuel) { recentFuel.sorted() }.let { if (it.isEmpty()) null else it[it.size / 2] } ?: return
        Prefs(ctx).lastFuelPct = m
    }

    /** The freeze frame, kept so the pages can show it while you're parked (logged once per change). */
    private fun saveFreeze(ctx: Context, f: FreezeFrame) {
        val p = Prefs(ctx)
        val enc = f.encode()
        if (p.freezeFrame == enc) return
        p.freezeFrame = enc
        DriveLog.log("OBD: freeze frame for ${f.code} - " + f.values.entries.joinToString(", ") { (pid, v) ->
            (Pids.ALL.firstOrNull { it.pid == pid }?.en ?: "%02X".format(pid)) + " " + Pids.format(pid, v)
        })
    }

    fun hasPermission(ctx: Context) = Build.VERSION.SDK_INT < 31 ||
        ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Test hook: pretend the car sent this (and this trip). */
    @androidx.annotation.VisibleForTesting
    fun setLiveForTest(snapshot: CarSnapshot?, testTrip: Trip = Trip()) { latest = snapshot; trip = testTrip }

    /** Fresh reading (less than 20 s old) or null. */
    /** Stop & Go has the engine stopped right now (see [StopGo.Watch.resting]). */
    fun engineResting(): Boolean = live() != null && stopGo.resting

    fun live(): CarSnapshot? = latest?.takeIf { System.currentTimeMillis() - it.at < 20_000 }

    @Synchronized
    fun start(ctx: Context, onAlert: (CarAlerts.Alert) -> Unit) {
        val p = Prefs(ctx)
        if (!p.obdEnabled || p.obdDevice.isBlank()) return
        if (!hasPermission(ctx)) { status = "Needs the 'Nearby devices' permission"; DriveLog.log("OBD: no Bluetooth permission"); return }
        val app = ctx.applicationContext
        val address = p.obdDevice
        val remember: (CarAlerts.Alert) -> Unit = { a ->
            if (a.kind == CarAlerts.Kind.CHECK_ENGINE || a.kind == CarAlerts.Kind.EARLY_CODE) {
                val told = Prefs(app).obdToldCodes.toMutableMap()
                val keys = if (a.kind == CarAlerts.Kind.EARLY_CODE) a.codes.map(CarAlerts::pendingKey) else a.codes.ifEmpty { listOf(CarAlerts.MIL) }
                keys.forEach { told[it] = System.currentTimeMillis() }
                Prefs(app).obdToldCodes = told
            }
            onAlert(a)
        }
        // Where alerts go. Re-armed below if a monitor that is already polling asks for them again.
        alertSink = remember
        if (running) {
            // Android rebound the notification listener while we were polling: the new instance must take
            // over the alerts (and Drive Mode's adapter trigger), or every warning keeps going to the
            // instance that was cleaned up and the car can go quiet for the rest of the drive.
            DriveLog.log("OBD: monitor restarted - the running adapter now reports to the new instance")
            return
        }
        running = true
        val myGen = ++gen
        linkedTold = false
        latest = null; trip = Trip(); stopGo = StopGo.Watch(); lastAnswered = null; lastReadingSavedAt = 0L; readingBefore = null; lastEcuAnswerAt = 0L; connectedThisDrive = false; adapterReachedThisDrive = false; movingAtLastAnswer = false
        // A new drive starts with a clean slate: the same fault happening again next drive is news,
        // and the log is what you read afterwards to see how often something goes wrong.
        lastProblem = null
        lastDraftAt = 0L
        // A draft left from a drive that never finished (the process was killed) becomes a real trip.
        Thread({
            runCatching { TripHistory.recoverDraft(app) }.getOrNull()?.let { r ->
                DriveLog.log("OBD: the drive that was cut short is kept (%.1f km, from the copy written while driving)"
                    .format(java.util.Locale.ROOT, r.km))
            }
        }, "trip-recover").start()
        engineLitres = p.obdEngineLitres
        tankLitres = p.tankLitres
        appCtx = app
        batteryLogged = false; restingMax = null
        fuelChecked = false; recentFuel.clear()
        gearCoach = GearCoach(p.gearLearned)
        modeFuel = ModeFuel(p.modeFuel); modeFuelAt = 0L
        typicalPer100 = runCatching { TripHistory.typicalPer100(TripHistory.load(ctx)) }.getOrNull()
        readySeconds = p.obdReadySeconds
        val now = System.currentTimeMillis()
        val recent = p.obdToldCodes.filter { now - it.value < CarAlerts.REMIND_AFTER_MS }.keys
        alerts = CarAlerts(readySeconds, recent, CodeTracker(p.storedCodeLog), CodeTracker(p.pendingCodeLog))
        // The loop talks to whatever sink is current, so a later start() takes over without a restart.
        thread = Thread({ loop(app, address, myGen) { a -> alertSink?.invoke(a) } }, "obd").apply { isDaemon = true; start() }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        jobs.clear(); diagnosing = false; codesWanted = false
        // A "Teach the car" that was still queued is dropped above and will never clear its own flag.
        teaching = false
        runCatching { saveFuelLevel() }
        appCtx?.let { c -> runCatching { Prefs(c).gearLearned = gearCoach.save(); Prefs(c).modeFuel = modeFuel.save() } }
        alertSink = null
        // Closing the socket also aborts a connect() that's still waiting.
        runCatching { link?.close() }
        runCatching { socket?.close() }
        thread?.interrupt()
        thread = null
        status = "Off"
        lastSession?.let { ss ->
            // Questions after the ignition went off go unanswered by design - they don't count against the adapter.
            val missed = ss.unansweredWhileOn
            if (ss.questions > 0) DriveLog.log("OBD: ${ss.questions} questions, $missed unanswered while the car was on" +
                (if (ss.unanswered > missed) " (+${ss.unanswered - missed} after it switched off)" else "") +
                if (ss.questions >= 20 && missed * 4 > ss.questions) " - a lot: check the adapter is firmly in the port" else "")
        }
        lastSession = null
        unknownLogged.clear()
        latest?.volts?.let { v ->
            DriveLog.log("BATTERY: last reading this drive %.2f V (%s)".format(java.util.Locale.ROOT, v,
                if (latest?.engineRunning == true) "engine running - charging" else "engine off"))
        }
        stopGo.summary()?.let { DriveLog.log(it) }
        saveLastReading(force = true)
        saveTrip()
        val summary = trip.summary(dutch = false)
        val codes = latest?.codes?.takeIf { it.isNotEmpty() }?.let { " · fault codes ${it.joinToString()}" } ?: ""
        if (summary.isNotEmpty() || codes.isNotEmpty()) DriveLog.log("OBD: trip - $summary$codes")
    }

    private fun alive(myGen: Int) = running && gen == myGen

    private fun loop(ctx: Context, address: String, myGen: Int, onAlert: (CarAlerts.Alert) -> Unit) {
        var tries = 0
        while (alive(myGen)) {
            tries++
            // After the quick tries, keep looking once a minute for the rest of the drive: an adapter
            // that wakes late (ignition turned on long after the phone connected) still gets picked up.
            if (tries == CONNECT_TRIES + 1) DriveLog.log("OBD: adapter not reachable - trying again every ${SLOW_RETRY_MS / 1000} s this drive")
            status = if (tries <= CONNECT_TRIES) "Connecting (try $tries)..." else "Adapter not reachable - trying again every minute"
            try {
                val l = BluetoothObd.connect(ctx, address, cancelled = { !alive(myGen) }) { socket = it }
                link = l
                if (!alive(myGen)) { runCatching { l.close() }; break }  // stopped while connecting
                val session = ObdSession(l, engineLitres, log = { DriveLog.log(it) })
                adapterReachedThisDrive = true
                var problem = session.startCore()
                if (problem != null) {
                    // The adapter is there, the car's computer isn't answering yet: the key on ACC (the Senzo
                    // and Android Auto are already on), or the engine being started. 26 Nov 12:26 this used the
                    // 20 s reconnect tries (6, then "gave up for this drive") and logged it once - the adapter
                    // never got going. Keep this link and ask again every 5 s instead, as long as the drive lasts.
                    val waitFrom = System.currentTimeMillis()
                    status = "Adapter found - waiting for the car to answer"
                    DriveLog.log("OBD: adapter found, the car isn't answering yet (ignition on?) - asking again every ${ECU_WAIT_MS / 1000} s")
                    while (problem != null && alive(myGen)) {
                        sleep(ECU_WAIT_MS)
                        if (!alive(myGen)) break
                        problem = session.startCore()
                    }
                    if (problem == null) DriveLog.log("OBD: the car answered after ${(System.currentTimeMillis() - waitFrom) / 1000} s")
                }
                if (problem != null) {
                    status = "Adapter found, but $problem"
                    // Each retry gives the same sentence: say it once per episode, not three times a drive.
                    if (problem != lastProblem) { DriveLog.log("OBD: $problem"); lastProblem = problem }
                    session.close()
                    sleep(RETRY_MS); continue
                }
                lastProblem = null
                tries = 0  // connected: a later drop gets a fresh set of retries
                status = "Connected"
                connectedThisDrive = true
                // Only tell the monitor on the first link of this drive, not on every reconnect after a stall.
                if (!linkedTold) { linkedTold = true; runCatching { onLinked?.invoke() } }
                vin = session.vin ?: vin
                supportedCount = session.supported.size
                lastEcuAnswerAt = System.currentTimeMillis()  // it just answered "0100"
                pollingSince = System.currentTimeMillis()
                poll(session, myGen, onAlert)
                session.close()
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                // An adapter that stopped mid-answer throws out of poll(): close that link now, or every
                // stall-and-reconnect would leave its Bluetooth socket open.
                runCatching { link?.close() }
                if (!alive(myGen)) break
                if (tries <= CONNECT_TRIES) {
                    status = "Can't reach the adapter (${e.message})"
                    DriveLog.log("OBD: connection failed (${e.javaClass.simpleName}: ${e.message})")
                } else status = "Adapter not reachable - trying again every minute"
                // A link that was working and dropped mid-drive (a stall, a Bluetooth hiccup): the adapter is right
                // there, so the first try again is after a few seconds rather than the usual 20.
                val wasWorking = pollingSince > 0 && System.currentTimeMillis() - pollingSince > QUICK_RETRY_AFTER_MS
                pollingSince = 0L
                sleep(if (wasWorking) QUICK_RETRY_MS else if (tries < CONNECT_TRIES) RETRY_MS else SLOW_RETRY_MS)
            }
        }
    }

    /** When the current link started reading (0: not reading): a drop after a working spell retries quickly. */
    @Volatile private var pollingSince = 0L
    /** The first try again after a working link dropped. */
    const val QUICK_RETRY_MS = 3_000L
    /** ...if it had worked this long (a link that drops straight away keeps the normal pace). */
    const val QUICK_RETRY_AFTER_MS = 30_000L

    /** Poll faster while counting down to "ready to drive", so it's said on time. */
    const val FAST_POLL_MS = 2_000L

    @Volatile var readySeconds = 30

    /** The Drive Mode car tab is on screen: read the fast values more often so the numbers feel live. */
    @Volatile var liveView = false
        set(v) { val was = field; field = v; if (v && !was) wake() }
    const val LIVE_POLL_MS = 1_500L

    /** A diagnostics run is on: every round reads every value, at the live pace. */
    @Volatile var diagnosing = false
    /** Read the fault codes in the next round (diagnostics), instead of waiting for their 10 minutes. */
    @Volatile private var codesWanted = false
    fun requestCodes() { codesWanted = true }
    /** Work that needs the adapter (mode 06 for the diagnostics): run on the poll thread, between readings. */
    private val jobs = java.util.concurrent.ConcurrentLinkedQueue<(ObdSession) -> Unit>()
    /** Queue [job] for the adapter; false when no adapter is connected (it would never run). */
    fun onAdapter(job: (ObdSession) -> Unit): Boolean { if (!isConnected()) return false; jobs += job; return true }

    /** The car explorer is running (see [explore]). */
    @Volatile var exploring = false; private set
    /** What the explorer is doing now, for the screen. */
    @Volatile var exploreProgress = ""; private set
    @Volatile private var exploreCancel = false

    /**
     * Run the car explorer on the poll thread ([ObdSession.explore]); [done] gets the report (on that
     * thread). False when no adapter is connected or one is already running.
     */
    fun explore(done: (Explorer.Report) -> Unit): Boolean {
        if (exploring || teaching) return false
        exploreCancel = false
        val queued = onAdapter { s ->
            exploring = true
            try {
                val r = s.explore(progress = { exploreProgress = it }, cancelled = { exploreCancel || !running })
                lastEcuAnswerAt = System.currentTimeMillis()   // the car was on all along
                done(r)
            } finally { exploring = false; exploreProgress = "" }
        }
        return queued
    }

    fun cancelExplore() { exploreCancel = true }

    /** The doors and lamps ([Body]), read while something wants them ([wantBody]); null when not known (or stale). */
    @Volatile private var body: Body? = null
    @Volatile private var bodyWantedAt = 0L
    fun body(): Body? = body?.takeIf { System.currentTimeMillis() - it.at < Body.STALE_MS }
    /** A 3D car is on screen: keep reading the doors and lamps for the next [BODY_WANTED_MS]. */
    fun wantBody() {
        val now = System.currentTimeMillis()
        // The car just came on screen (nobody wanted the doors a moment ago): read them now, not after the wait.
        if (now - bodyWantedAt > BODY_WANTED_MS) wake()
        bodyWantedAt = now; if (!learnedLoaded) reloadLearned()
    }
    private const val BODY_WANTED_MS = 5_000L
    /** Only fill a wait this long or longer with body readings (one takes ~0.45 s plus the set-up). */
    private const val BODY_BURST_MIN_MS = 700L
    /**
     * Called (on the poll thread) when the doors or lamps change: Drive Mode redraws the car straight away
     * instead of at its next once-a-second refresh.
     */
    @Volatile var onBodyChanged: (() -> Unit)? = null
    /** A new engine reading just came in (from the OBD thread): Drive Mode shows it at once, not on its next tick. */
    @Volatile var onLiveChanged: (() -> Unit)? = null
    private const val BODY_EVERY_STILL_MS = 2_000L
    /** Driving: every 3 s, so an indicator reaches the predicted road (and the 3D car's lamps) soon enough. */
    private const val BODY_EVERY_MOVING_MS = 3_000L
    private const val BODY_MOVING_KMH = 5

    // --- Steering angle (obd/SteeringDecode) and handbrake (cluster, taught with Teach), read live ---------------------

    /** What "Teach the steering wheel" found; null = not taught yet (nothing is read from the steering sensor then). */
    @Volatile var steeringMapping: SteeringDecode.Mapping? = null; private set
    @Volatile private var steerDeg = 0f
    @Volatile private var steerAt = 0L
    @Volatile private var steerWantedAt = 0L
    @Volatile private var steerOk = true
    @Volatile private var learnedLoaded = false
    @Volatile private var handbrakeIds: List<Int> = emptyList()
    /** Body blocks besides [Body.IDS] that taught bits sit in (the automatic lights). */
    @Volatile private var learnedBodyIds: List<Int> = emptyList()

    /**
     * The bits taught on the body computer that [Body.decode] doesn't know by heart (the AUTO light switch and
     * the lamps it turns on). A reading without their block keeps what the last one said.
     */
    private fun withLearned(b: Body, blocks: Map<Int, List<Int>>): Body = b.copy(
        autoLights = Teach.isOn(handbrakeMap, "lights_auto", blocks) ?: body?.autoLights,
        autoLamps = Teach.isOn(handbrakeMap, "auto_lamps", blocks) ?: body?.autoLamps)
    @Volatile private var handbrakeMap: Map<String, Teach.Result> = emptyMap()
    @Volatile private var handbrake: Boolean? = null
    @Volatile private var handbrakeAt = 0L

    /** The steering wheel angle in degrees, left positive, 0 = straight; null when not taught or older than 2 s. */
    fun steeringDeg(): Float? =
        if (steeringMapping != null && System.currentTimeMillis() - steerAt < STEER_STALE_MS) steerDeg else null
    /** Someone is showing the steering angle: keep reading it for the next [STEER_WANTED_MS]. */
    fun wantSteering() { steerWantedAt = System.currentTimeMillis(); if (!learnedLoaded) reloadLearned() }
    /** Fired (on the poll thread) when the steering angle moved by more than 1 degree. */
    @Volatile var onSteeringChanged: (() -> Unit)? = null
    private const val STEER_STALE_MS = 2_000L
    private const val STEER_WANTED_MS = 5_000L
    private const val STEER_BURST_MIN_MS = 300L
    private const val STEER_CHANGE_DEG = 1f

    /** Load what was taught (steering mapping, handbrake bits) from the saved settings; call again after teaching. */
    fun reloadLearned() {
        val c = appCtx ?: return
        val p = Prefs(c)
        steeringMapping = SteeringDecode.fromJson(p.steeringMap)
        handbrakeMap = Teach.fromJson(p.teachMap)
        handbrakeIds = Teach.idsOf(handbrakeMap, "handbrake_cluster")
        learnedBodyIds = (Teach.idsOf(handbrakeMap, "lights_auto") + Teach.idsOf(handbrakeMap, "auto_lamps")).distinct() - Body.IDS.toSet()
        steerOk = true; steerAt = 0L; handbrake = null
        learnedLoaded = true
    }

    private fun gotSteering(bytes: List<Int>) {
        val deg = steeringMapping?.angle(bytes) ?: return
        val moved = steerAt == 0L || abs(deg - steerDeg) > STEER_CHANGE_DEG
        steerAt = System.currentTimeMillis()
        if (moved) { steerDeg = deg; runCatching { onSteeringChanged?.invoke() } }
    }

    private fun gotCluster(sample: Sample) {
        val v = Teach.isOn(handbrakeMap, "handbrake_cluster", sample) ?: return
        handbrakeAt = System.currentTimeMillis()
        if (v == handbrake) return
        handbrake = v
        body?.let { body = it.copy(handbrake = v) }
        runCatching { onBodyChanged?.invoke() }
    }

    /** "Teach the car" has the adapter (see [teach]). */
    @Volatile var teaching = false; private set
    @Volatile private var teachEnd = false
    private val teachAsks = java.util.concurrent.LinkedBlockingQueue<(Sample) -> Unit>()

    /**
     * Hold the adapter for "Teach the car" ([Teach]): each [teachRead] does one reading of the body computer.
     * Ends with [endTeach], when the monitor stops, after [TEACH_IDLE_MS] without a reading, or when the battery
     * runs low; [ended] is called then (on the poll thread). False when no adapter is connected or it's running.
     */
    fun teach(computer: Teach.Computer = Teach.BODY, ended: (String?) -> Unit): Boolean {
        if (teaching || exploring) return false
        teachEnd = false; teachAsks.clear(); teachRecorder = null; teachBlocks = emptyList(); teachProgress = ""
        teaching = true
        val queued = onAdapter { s ->
            var why: String? = null
            try {
                s.teachBegin(computer)
                // A computer whose blocks aren't known yet: find them first (read questions 21 00..21 FF, up to a minute).
                var ids = computer.ids
                if (ids.isEmpty()) {
                    teachProgress = "Looking for the blocks of the ${computer.name}…"
                    ids = s.discoverBlocks(computer, { teachEnd || !running }) { teachProgress = "Looking for the blocks of the ${computer.name}… $it%" }
                    teachProgress = ""
                    if (ids.isEmpty() && !teachEnd && running) why = "the ${computer.name} didn't answer. Is the ignition on?"
                }
                teachBlocks = ids
                var idleSince = System.currentTimeMillis()
                var sweeps = 0
                while (why == null && !teachEnd && running) {
                    val rec = teachRecorder
                    if (rec != null) {
                        // Continuous recording: sweep again and again, as fast as the adapter answers.
                        if (sweeps++ % 25 == 0 && Explorer.batteryTooLow(s.adapterVolts())) { why = "battery under ${Explorer.STOP_VOLTS} V - stopped to spare it"; break }
                        val sample = s.teachSweep(ids, { teachEnd || !running || teachRecorder == null }, computer)
                        lastEcuAnswerAt = System.currentTimeMillis()
                        idleSince = lastEcuAnswerAt
                        runCatching { rec(sample) }
                        continue
                    }
                    val ask = teachAsks.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (ask == null) {
                        if (System.currentTimeMillis() - idleSince > TEACH_IDLE_MS) { why = "stopped after 10 minutes without a reading"; break }
                        continue
                    }
                    if (Explorer.batteryTooLow(s.adapterVolts())) { why = "battery under ${Explorer.STOP_VOLTS} V - stopped to spare it"; break }
                    ask(s.teachSweep(ids, { teachEnd || !running }, computer))
                    lastEcuAnswerAt = System.currentTimeMillis()
                    idleSince = System.currentTimeMillis()
                }
                if (!running) why = "the adapter disconnected"
            } finally {
                teachRecorder = null
                runCatching { s.resetAdapter() }
                teaching = false
                ended(why)
            }
        }
        if (!queued) teaching = false
        return queued
    }

    /** One reading of the body computer while teaching; [done] gets it on the poll thread. */
    fun teachRead(done: (Sample) -> Unit) { if (teaching) teachAsks += done }
    fun endTeach() { teachEnd = true }

    /** The blocks the taught computer answers (given, or found), once teaching has started. */
    @Volatile var teachBlocks: List<Int> = emptyList(); private set
    /** While looking for a computer's blocks: what it's doing, for the screen. */
    @Volatile var teachProgress = ""; private set
    @Volatile private var teachRecorder: ((Sample) -> Unit)? = null

    /**
     * Record continuously while teaching: [onSample] gets every full reading of the taught computer (on the poll
     * thread, ~5-10 a second, an empty map when nothing answered) until [teachRecordStop]. Read questions only.
     */
    fun teachRecord(onSample: (Sample) -> Unit) { if (teaching) teachRecorder = onSample }
    fun teachRecordStop() { teachRecorder = null }
    private const val TEACH_IDLE_MS = 10 * 60_000L
    /** The car's own catalyst test result this connection, if it has run. */
    val catalyst: OnBoardTests.Catalyst? get() = lastSession?.catalyst

    /** Engine off / ignition off: the ECU is silent, so stop burning questions on it. */
    const val QUIET_POLL_MS = 15_000L

    /** Codes already logged as "not in the app's list" this drive. */
    private val unknownLogged = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    @Volatile private var lastSession: ObdSession? = null
    /** The last "can't talk to the car" reason, so retries don't repeat it in the log (per drive). */
    @Volatile private var lastProblem: String? = null

    private fun poll(session: ObdSession, myGen: Int, onAlert: (CarAlerts.Alert) -> Unit) {
        val alerts = this.alerts ?: CarAlerts(readySeconds).also { this.alerts = it }
        lastSession = session
        var n = 0
        var lastCodes = 0L
        var silent = 0          // rounds in a row with no answer at all
        var toldQuiet = false
        // Answer quality per 5 minutes: one line when many questions go unanswered, so a log shows *when*
        // the adapter struggles (17 Nov: 1366 of 3723 unanswered, cause unknown).
        var windowAt = System.currentTimeMillis(); var windowQ = 0; var windowMissed = 0
        var lastFullAt = 0L
        val crank = CrankCheck(); val pollStartedAt = System.currentTimeMillis(); var crankPrompted = false
        var minuteAt = System.currentTimeMillis(); var minuteQ = 0; var minuteMissed = 0; var slowUntil = 0L
        var catalystChecks = 0
        var lastReset = 0L
        var lastCatalystCheck = System.currentTimeMillis()
        var steerMisses = 0
        var bodyOk = true; var bodyMisses = 0; var lastBodyAt = 0L; var bodyCheck = false; var answeredBeforeBody = false
        body = null; steerOk = true; steerAt = 0L
        quickCount = 0; quickMs = 0L
        var extrasAsked = false
        while (alive(myGen)) {
            val roundStart = System.currentTimeMillis()
            val full = n == 0 || roundStart - lastFullAt >= FULL_EVERY_MS || diagnosing || codesWanted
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
            val snap = session.read(latest, full, readCodes = codesDue)
            // Stopped (and maybe started again) during the read: don't write this round into the next drive.
            if (!alive(myGen)) break
            if (codesDue) { lastCodes = System.currentTimeMillis(); codesWanted = false }
            while (true) { val job = jobs.poll() ?: break; runCatching { job(session) } }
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
                session.recheckCatalyst()?.let { c -> appCtx?.let { ctx -> runCatching { saveCatalyst(ctx, c, " (completed during the drive)") } } }
            }
            latest = snap
            runCatching { onLiveChanged?.invoke() }
            // The once-a-connection extras (fuel type, catalyst test, unknown values) after the first numbers
            // are on screen, not before them.
            if (!extrasAsked) {
                extrasAsked = true
                try { session.startExtras() } catch (e: InterruptedException) { Thread.currentThread().interrupt(); break } catch (e: Exception) {}
                appCtx?.let { c -> runCatching { afterConnect(c, session) } }
                if (!alive(myGen)) break
            }
            if (LastReading.worthKeeping(snap)) { lastAnswered = snap; saveLastReading() }
            snap.fuelPct?.takeIf { it in 0..100 }?.let { pct -> appCtx?.let { c -> runCatching { trackFuel(c, pct) } } }
            val answered = snap.coolantC != null || snap.rpm != null || snap.speedKmh != null
            // Doors and lamps (Body) while a 3D car is on screen: every 2 s standing, every 5 s moving.
            if (bodyCheck && !answered && answeredBeforeBody) {
                bodyOk = false
                DriveLog.log("BODY: the engine computer went quiet right after reading the doors - not reading them again this connection")
            }
            bodyCheck = false
            val bodyNow = System.currentTimeMillis()
            if (bodyOk && answered && bodyNow - bodyWantedAt < BODY_WANTED_MS &&
                bodyNow - lastBodyAt >= if ((snap.speedKmh ?: 0) < BODY_MOVING_KMH) BODY_EVERY_STILL_MS else BODY_EVERY_MOVING_MS) {
                lastBodyAt = bodyNow
                val blocks = runCatching { session.readBody(learnedBodyIds) }.getOrDefault(emptyMap())
                val b = Body.decode(blocks, System.currentTimeMillis())?.let { withLearned(it, blocks) }
                if (gotBody(b)) { bodyMisses = 0 } else if (++bodyMisses >= 3) {
                    bodyOk = false
                    DriveLog.log("BODY: the body computer didn't answer 3 times - not asking again this connection")
                }
                bodyCheck = true; answeredBeforeBody = true
            }
            if (answered) {
                lastEcuAnswerAt = snap.at
                silent = 0
                toldQuiet = false
                // Speed only: idling counted too, so every normal switch-off (park, idle, key off) looked like a
                // stuck adapter "while driving" and got a pointless reset (20 Nov 10:02).
                movingAtLastAnswer = (snap.speedKmh ?: 0) > 5
            } else {
                silent++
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
            stopGo.feed(snap)?.let { DriveLog.log(it) }
            // Fuel per drive mode (what does Eco really save?).
            if (answered) {
                val lph = snap.litresPerHour; val kmh = snap.speedKmh
                appCtx?.let { c ->
                    val prefs = Prefs(c)
                    if (lph != null && kmh != null && modeFuelAt > 0) modeFuel.add(prefs.driveStyle, kmh, lph, snap.at - modeFuelAt)
                    if (snap.at - modeFuelSavedAt > 60_000L) { modeFuelSavedAt = snap.at; runCatching { prefs.modeFuel = modeFuel.save() } }
                }
                modeFuelAt = snap.at
            }
            // Gears are learned from every drive; a hint only when it's on and the engine is warm (not in Performance:
            // there high revs are the point).
            // Spoken only where the screen's gear advice would agree: the mode's cruise point, and the next gear above
            // the mode's rev floor for the load now (+100, as the advice).
            val style = appCtx?.let { Prefs(it).driveStyle } ?: DriveStyle.NORMAL
            val load = snap.extra[0x04] ?: 30.0
            val level = when { load >= 80 -> 2; load >= 55 -> 1; else -> 0 }
            gearCoach.add(snap, warm = (snap.coolantC ?: 0) >= 70, cruiseRpm = maxOf(style.cruiseUp, GearCoach.CRUISE_RPM),
                minNextRpm = maxOf(style.floor[level] + 100, GearCoach.NEXT_GEAR_MIN_RPM))?.let { h ->
                if (appCtx?.let { Prefs(it).gearCoach && Prefs(it).driveStyle != DriveStyle.PERFORMANCE } == true) {
                    DriveLog.log("OBD: gear hint - cruising at ${h.rpm} rpm" + (h.nextGear?.let { ", gear $it would do" } ?: ""))
                    onAlert(CarAlerts.Alert(CarAlerts.Kind.GEAR_HINT, urgent = false, value = h.rpm.toDouble(),
                        codes = listOfNotNull(h.nextGear?.toString()), timely = true))
                }
            }
            // Keep a copy on disk while driving, so a killed process doesn't take the drive with it.
            val draftNow = System.currentTimeMillis()
            if (draftNow - lastDraftAt > 30_000L && trip.km >= 0.3) {
                lastDraftAt = draftNow
                appCtx?.let { c -> runCatching { TripHistory.saveDraft(c, record(trip, draftNow), draftNow) } }
            }
            if (!alive(myGen)) break
            recordRestingBattery(snap, onAlert)
            alerts.check(snap).map { a ->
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
            if (session.readFreezeIfDue()) session.freeze?.let { f -> appCtx?.let { c -> runCatching { saveFreeze(c, f) } } }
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
            val waitingToStart = !crank.done && silent == 0 && !snap.engineRunning && (snap.volts ?: 0.0) in 9.0..CrankCheck.RUNNING_V &&
                System.currentTimeMillis() - pollStartedAt < 5 * 60_000L
            if (waitingToStart) {
                if (!crankPrompted) { crankPrompted = true; appCtx?.let { c -> runCatching { promptCrankCheck(c, onAlert) } } }
                val end = roundStart + maxOf(interval, 8_000L)
                var misses = 0
                while (alive(myGen) && System.currentTimeMillis() < end && !crank.done) {
                    val v = session.adapterVolts()
                    if (v == null) misses++ else misses = 0
                    v?.let { crank.add(System.currentTimeMillis(), it)?.let { r -> appCtx?.let { c -> runCatching { saveCrank(c, r, onAlert) } } } }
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
                        bodyCheck = true; answeredBeforeBody = true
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

    @Volatile private var quickCount = 0
    @Volatile private var quickMs = 0L

    /** Room left in a round for at least one quick question. */
    private const val QUICK_MIN_MS = 250L
    /** Quick questions at most this often (the adapter also has the full rounds to answer). */
    const val QUICK_EVERY_MS = 150L

    /**
     * Speed and rpm until [until] ([ObdSession.readQuick]), each answer straight into [latest] and the screen.
     * Only the live numbers: the trip, alerts and fuel use stay with the full rounds. Gives up for the round
     * after two unanswered questions in a row (the full round decides what that means).
     */
    private fun quickLane(session: ObdSession, until: Long, myGen: Int) {
        var misses = 0
        while (alive(myGen) && until - System.currentTimeMillis() > QUICK_MIN_MS / 2) {
            val asked = System.currentTimeMillis()
            val got = session.readQuick()
            val base = latest ?: return
            val rpm = got[Elm327.PID_RPM]?.let { Elm327.rpm(it) }?.takeIf { it in 0..9000 }
            val speed = got[Elm327.PID_SPEED]?.let { Elm327.speedKmh(it) }?.takeIf { it in 0..250 }
            if (rpm == null && speed == null) { if (++misses >= 2) return; continue }
            misses = 0
            // Once a connection, for the log: how quick a quick question is on this adapter.
            quickCount++; quickMs += System.currentTimeMillis() - asked
            if (quickCount == 20) DriveLog.log("OBD: live speed/rpm while Drive Mode shows the car - %d ms per question".format(java.util.Locale.ROOT, quickMs / 20))
            val extra = base.extra.toMutableMap()
            rpm?.let { extra[Elm327.PID_RPM] = it.toDouble() }; speed?.let { extra[Elm327.PID_SPEED] = it.toDouble() }
            latest = base.copy(at = System.currentTimeMillis(), rpm = rpm ?: base.rpm, speedKmh = speed ?: base.speedKmh, extra = extra)
            runCatching { onLiveChanged?.invoke() }
            val rest = QUICK_EVERY_MS - (System.currentTimeMillis() - asked)
            if (rest > 0) sleep(rest)
        }
    }

    /** A body reading arrived (null = nothing answered): keep it, and tell the screen at once if anything changed. */
    private fun gotBody(b0: Body?): Boolean {
        if (b0 == null) return false
        if (body == null) DriveLog.log("BODY: reading the doors and lamps from the body computer")
        val b = if (handbrake != null && System.currentTimeMillis() - handbrakeAt < Body.STALE_MS) b0.copy(handbrake = handbrake) else b0
        val changed = body?.copy(at = 0L) != b.copy(at = 0L)
        val before = body
        body = b
        // A door, the tailgate or the bonnet just opened (not merely found open on the first reading): chime.
        if (before != null && changed && com.daand.drivemusic.CarDoors.openParts(b).any { it !in com.daand.drivemusic.CarDoors.openParts(before) })
            appCtx?.let { c -> runCatching { if (com.daand.drivemusic.Prefs(c).doorChime) com.daand.drivemusic.DoorChime.play(c) } }
        if (changed) runCatching { onBodyChanged?.invoke() }
        return true
    }

    /**
     * The trip so far as a record. [at] is when the drive started, so the copy on disk can be matched
     * against a finished trip and the end-of-drive save can be recognised as the same drive.
     * The price is stamped here, so changing it later doesn't rewrite old drives.
     */
    private fun record(t: Trip, now: Long): TripRecord {
        val price = appCtx?.let { c -> runCatching { Prefs(c).fuelPriceForCosts }.getOrDefault(0.0) } ?: 0.0
        return TripRecord(t.startedAt,
            ((t.drivingSeconds + t.idleSeconds) / 60).toInt(), t.km, t.litres,
            t.score(), t.maxCoolant, latest?.codes ?: emptyList(), t.health.sample(), price = price)
    }

    /** The drive is over: keep it for the Trips page and tell the phone (a quiet notification). */
    private fun saveTrip() {
        val ctx = appCtx ?: return
        val t = trip
        if (t.km < 0.3) return
        // Snapshot now (a new drive may start right away), write the file off the main thread.
        val rec = record(t, System.currentTimeMillis())
        Thread({
            runCatching { TripHistory.add(ctx, rec); TripHistory.clearDraft(ctx) }
                .onFailure { DriveLog.log("OBD: couldn't save the trip (${it.javaClass.simpleName})") }
            runCatching { TripNotice.post(ctx, rec, Prefs(ctx)) }
            runCatching { checkTrends(ctx, rec.health) }.onFailure { DriveLog.log("OBD: trend check failed (${it.javaClass.simpleName})") }
        }, "trip-save").start()
    }

    /**
     * After each drive: compare the latest drives with this car's normal. A new finding (not told in
     * the last 2 weeks) gets a quiet notification now and is said once in the next greeting.
     */
    private fun checkTrends(ctx: Context, thisDrive: HealthSample?) {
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

    /** km left on this tank (fuel level × tank ÷ typical consumption, else this trip's). */
    fun rangeKm(s: CarSnapshot? = latest): Int? = Range.km(s?.fuelPct, tankLitres, typicalPer100 ?: trip.avgPer100())

    /**
     * Resting battery voltage, logged once per day: the highest reading before the engine starts,
     * saved the moment it starts. (Not just the first reading - that can land in the starter's dip
     * and look like a dying battery.) If the adapter only connects once the engine runs: nothing.
     */
    private fun recordRestingBattery(s: CarSnapshot, onAlert: (CarAlerts.Alert) -> Unit) {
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

    /** Sleep that treats interrupt as a clean stop signal (stop() interrupts this thread). */
    private val napLock = Object()
    /** A [wake] came while the poll wasn't napping: the next nap is skipped. */
    private var wakeWanted = false

    /** The wait between rounds: like [sleep], but [wake] ends it early. */
    private fun nap(ms: Long) {
        synchronized(napLock) {
            if (!wakeWanted) try { napLock.wait(ms.coerceAtLeast(1L)) } catch (e: InterruptedException) { Thread.currentThread().interrupt() }
            wakeWanted = false
        }
    }

    /** Something on screen wants fresh numbers now: the poll starts its next round instead of waiting it out. */
    fun wake() { synchronized(napLock) { wakeWanted = true; napLock.notifyAll() } }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            // Do not rethrow: the while (alive) checks exit the poll/connect loops cleanly.
        }
    }

    /**
     * One-off test from the settings page (blocking - call from a background thread): connect, read
     * everything once, describe what was found.
     */
    fun testOnce(ctx: Context, address: String, dutch: Boolean): String {
        if (running) return "Already connected for this drive - see the live values."
        if (!hasPermission(ctx)) return "Allow 'Nearby devices' first."
        var s: BluetoothSocket? = null
        return try {
            val l = BluetoothObd.connect(ctx, address) { s = it }
            val session = ObdSession(l, Prefs(ctx).obdEngineLitres, log = { DriveLog.log(it) })
            try {
                session.start()?.let { return "Adapter found ✓, but $it" }
                val snap = session.read(null, full = true, readCodes = true)
                "Adapter ✓  Car ✓  (${session.protocol})\n" +
                    (session.vin?.let { "VIN: $it\n" } ?: "") +
                    "Your car shares ${session.supported.size} values.\n\n" + CarStatusText.report(snap, dutch)
            } finally { session.close() }
        } catch (e: Exception) {
            runCatching { s?.close() }
            "Couldn't connect: ${e.message}.\nIs the adapter plugged in, the ignition on, and 'Android-Vlink' paired (PIN 1234)?"
        }
    }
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

    /** Spoken summary ("Engine 90 degrees, battery 14.1 volts, ... no warning lights."). */
    fun spoken(s: CarSnapshot?, dutch: Boolean, butler: Boolean, trip: Trip? = null): String {
        if (s == null) return when {
            dutch -> "Ik heb nog geen gegevens van de auto. Is de OBD-adapter aangesloten?"
            butler -> "I have no word from the car yet, sir. Is the adapter plugged in?"
            else -> "No car data yet. Is the OBD adapter plugged in?"
        }
        fun v(x: Double) = "%.1f".format(java.util.Locale.ROOT, x).replace(".", if (dutch) " komma " else " point ")
        val parts = listOfNotNull(
            s.coolantC?.let { if (dutch) "motor $it graden" else "engine $it degrees" },
            s.volts?.let { if (dutch) "accu ${v(it)} volt" else "battery ${v(it)} volts" },
            s.fuelPct?.let { if (dutch) "brandstof $it procent" else "fuel $it percent" },
            trip?.avgPer100()?.let { if (dutch) "verbruik deze rit ${v(it)} liter per honderd kilometer" else "this trip ${v(it)} litres per hundred kilometres" },
        )
        val faults = when {
            s.codes.isNotEmpty() -> if (dutch) "Er staan storingscodes: ${s.codes.joinToString(", ") { TroubleCodes.spoken(it) }}." else "There are fault codes: ${s.codes.joinToString(", ") { TroubleCodes.spoken(it) }}."
            s.checkEngine == true -> if (dutch) "Het motorstoringslampje is aan." else "The check-engine light is on."
            s.checkEngine == false -> if (dutch) "Geen waarschuwingslampjes." else "No warning lights."
            else -> ""
        }
        val head = when { dutch -> "De auto: "; butler -> "The car, sir: "; else -> "Car status: " }
        return (head + parts.joinToString(", ") + ". " + faults).trim()
    }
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

/** How often to ask the car. Pure, unit tested. */
object PollPace {
    const val SLOW_MS = 5_000L
    const val SLOW_FOR_MS = 5 * 60_000L

    /** More than 15% unanswered in a minute (with enough questions to tell): the adapter can't keep up. */
    fun fallingBehind(questions: Int, missed: Int) = questions >= 10 && missed * 100 > questions * 15

    /** The adapter is stuck (reset it): two silent rounds after the car last answered while moving; at most every 2 min. */
    const val RESET_EVERY_MS = 120_000L
    fun stuckWhileDriving(silentRounds: Int, movingAtLastAnswer: Boolean, sinceLastResetMs: Long): Boolean =
        silentRounds >= 2 && movingAtLastAnswer && sinceLastResetMs > RESET_EVERY_MS

    fun interval(liveView: Boolean, countingDown: Boolean, silent: Int, slowed: Boolean): Long = when {
        silent >= 3 -> ObdManager.QUIET_POLL_MS      // ignition off: don't hammer a car that isn't listening
        slowed -> SLOW_MS                            // the adapter is falling behind: give it room
        liveView -> ObdManager.LIVE_POLL_MS
        countingDown -> ObdManager.FAST_POLL_MS
        else -> ObdManager.POLL_MS
    }
}
