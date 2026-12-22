package com.daand.drivemusic.obd

import android.Manifest
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.daand.drivemusic.DriveLog
import com.daand.drivemusic.Prefs
import com.daand.drivemusic.obd.CarState.latest
import com.daand.drivemusic.obd.ObdManager.CONNECT_TRIES
import com.daand.drivemusic.obd.ObdManager.RETRY_MS
import com.daand.drivemusic.obd.ObdManager.SLOW_RETRY_MS
import com.daand.drivemusic.obd.ObdPoller.lastSession
import com.daand.drivemusic.obd.TeachSession.exploring
import com.daand.drivemusic.obd.TeachSession.teaching
import com.daand.drivemusic.quietly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Connects to the adapter, keeps trying (3 s after a working link drops, 20 s for the first tries, then once a minute),
 * and stops cleanly. The rounds themselves are [ObdPoller]'s.
 */
object ObdConnection {
    /** Short status for the settings page / log. */
    @Volatile var status: String = "Off"; internal set
    @Volatile internal var running = false
    /** Bumped on every start(): an old connection thread still unwinding can't keep going. */
    @Volatile internal var gen = 0

    /** The adapter worked at some point this drive (so a missing adapter during a stall is temporary). */
    @Volatile var connectedThisDrive = false; internal set
    /** The adapter itself answered over Bluetooth this drive (even if the car's computer didn't yet). */
    @Volatile var adapterReachedThisDrive = false; internal set

    /** Car's computer silent at connect (ignition still on ACC, or the engine being started): ask again this often. */
    const val ECU_WAIT_MS = 5_000L

    /**
     * When the car screen (Android Auto) last went away, 0 while it's connected. The Senzo screen loses power
     * with the ignition, so a quiet ECU right after that is the car switching off - not a stuck adapter.
     */
    @Volatile var carScreenLostAt = 0L

    /** How long a quiet car waits for "Android Auto dropped" before the adapter is called stuck. */
    internal const val SWITCH_OFF_GRACE_MS = 6_000L

    /** [onLinked] has fired for this drive (so a reconnect after a stall doesn't repeat it). */
    @Volatile internal var linkedTold = false
    @Volatile internal var socket: BluetoothSocket? = null
    @Volatile internal var link: ObdLink? = null
    internal var thread: Thread? = null
    private var job: Job? = null


    /** When the car's computer last answered (it only does with the ignition on). */
    @Volatile internal var lastEcuAnswerAt = 0L

    /** The adapter is connected and polling. */
    fun isConnected() = running && status == "Connected"

    /** Where the current poll's alerts go: replaced by [start] when a restarted monitor takes over. */
    @Volatile internal var alertSink: ((CarAlerts.Alert) -> Unit)? = null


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
    @Volatile var movingAtLastAnswer = false; internal set

    /** Chassis number, once read. */
    @Volatile var vin: String? = null; internal set
    @Volatile var supportedCount = 0; internal set
    @Volatile internal var engineLitres = 1.6
    @android.annotation.SuppressLint("StaticFieldLeak")   // only ever the application context
    @Volatile internal var appCtx: Context? = null

    fun hasPermission(ctx: Context) = Build.VERSION.SDK_INT < 31 ||
        ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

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
        CarState.latest = null; CarState.trip = Trip(); ObdPoller.resetReadings(); lastEcuAnswerAt = 0L; connectedThisDrive = false; adapterReachedThisDrive = false; movingAtLastAnswer = false
        // A new drive starts with a clean slate: the same fault happening again next drive is news,
        // and the log is what you read afterwards to see how often something goes wrong.
        lastProblem = null
        // A draft left from a drive that never finished (the process was killed) becomes a real trip.
        Thread({
            runCatching { TripHistory.recoverDraft(app) }.getOrNull()?.let { r ->
                DriveLog.log("OBD: the drive that was cut short is kept (%.1f km, from the copy written while driving)"
                    .format(java.util.Locale.ROOT, r.km))
            }
        }, "trip-recover").start()
        engineLitres = p.obdEngineLitres
        appCtx = app
        ObdPoller.beginDrive(ctx, p)
        // One scope per drive on its own thread (as the old "obd" thread was): stopping cancels it, closes the socket and
        // interrupts the thread, so nothing blocked in the adapter outlives the stop. The loop talks to whatever sink is
        // current, so a later start() takes over without a restart.
        val ex = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "obd").apply { isDaemon = true } }
        val j = CoroutineScope(SupervisorJob() + ex.asCoroutineDispatcher()).launch {
            thread = Thread.currentThread()
            loop(app, address, myGen) { a -> alertSink?.invoke(a) }
        }
        j.invokeOnCompletion { ex.shutdown() }
        job = j
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        ObdPoller.clearWork()
        // A "Teach the car" that was still queued is dropped above and will never clear its own flag.
        TeachSession.teaching = false
        ObdPoller.saveLearned()
        alertSink = null
        // Closing the socket also aborts a connect() that's still waiting.
        runCatching { link?.close() }
        runCatching { socket?.close() }
        job?.cancel(); job = null
        thread?.interrupt()
        thread = null
        status = "Off"
        ObdPoller.logEnd()
    }

    internal fun alive(myGen: Int) = running && gen == myGen

    internal suspend fun loop(ctx: Context, address: String, myGen: Int, onAlert: (CarAlerts.Alert) -> Unit) {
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
                val session = ObdSession(l, engineLitres, log = { DriveLog.log(it) }, rust = ObdPoller.compared)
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
                if (!linkedTold) { linkedTold = true; quietly("telling the screen it linked") { onLinked?.invoke() } }
                vin = session.vin ?: vin
                supportedCount = session.supported.size
                lastEcuAnswerAt = System.currentTimeMillis()  // it just answered "0100"
                pollingSince = System.currentTimeMillis()
                ObdPoller.poll(session, myGen, onAlert)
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
                sleep(retryDelayMs(wasWorking, tries))
            }
        }
    }

    /** When the current link started reading (0: not reading): a drop after a working spell retries quickly. */
    @Volatile internal var pollingSince = 0L
    /** The first try again after a working link dropped. */
    const val QUICK_RETRY_MS = 3_000L
    /** ...if it had worked this long (a link that drops straight away keeps the normal pace). */
    const val QUICK_RETRY_AFTER_MS = 30_000L

    /** The last "can't talk to the car" reason, so retries don't repeat it in the log (per drive). */
    @Volatile internal var lastProblem: String? = null

    /** Wait; a stop (cancel) ends it early and is swallowed on purpose: the `while (alive)` checks exit the loops cleanly. */
    internal suspend fun sleep(ms: Long) {
        try { delay(ms) } catch (e: CancellationException) { /* stopped: alive() is false now */ }
    }

    /** How long to wait before the next try: soon after a working link dropped, 20 s while the quick tries last, then once a minute. */
    internal fun retryDelayMs(wasWorking: Boolean, tries: Int): Long =
        if (wasWorking) QUICK_RETRY_MS else if (tries < CONNECT_TRIES) RETRY_MS else SLOW_RETRY_MS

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
