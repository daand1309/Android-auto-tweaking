package com.daand.drivemusic.obd

import com.daand.drivemusic.DriveLog
import com.daand.drivemusic.Prefs
import com.daand.drivemusic.quietly
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the car said, and what was taught about it: the newest engine reading ([live]) and the doors and lamps
 * ([body]) as flows, this drive's [trip], the steering angle and handbrake. [latest] / [bodyNow] are the raw
 * values; the 20 s / [Body.STALE_MS] freshness rules and the demo overlay are in [live] (function) / [body] (function).
 */
object CarState {
    private val _live = MutableStateFlow<CarSnapshot?>(null)
    val live: StateFlow<CarSnapshot?> = _live.asStateFlow()
    private val _body = MutableStateFlow<Body?>(null)
    val body: StateFlow<Body?> = _body.asStateFlow()

    /** Latest reading (null = none this drive). */
    var latest: CarSnapshot?
        get() = _live.value
        internal set(v) { _live.value = v }
    /** This drive's trip numbers (distance, fuel, idle...). */
    @Volatile var trip: Trip = Trip(); internal set

    fun live(): CarSnapshot? = com.daand.drivemusic.drive.DemoDrive.snapshot() ?: latest?.takeIf { System.currentTimeMillis() - it.at < 20_000 }

    /** The doors and lamps ([Body]), read while something wants them ([wantBody]); null when not known (or stale). */
    internal var bodyNow: Body?
        get() = body.value
        set(v) { _body.value = v }
    @Volatile internal var bodyWantedAt = 0L
    fun body(): Body? = com.daand.drivemusic.drive.DemoDrive.body() ?: bodyNow?.takeIf { System.currentTimeMillis() - it.at < Body.STALE_MS }
    /** A 3D car is on screen: keep reading the doors and lamps for the next [BODY_WANTED_MS]. */
    fun wantBody() {
        val now = System.currentTimeMillis()
        // The car just came on screen (nobody wanted the doors a moment ago): read them now, not after the wait.
        if (now - bodyWantedAt > BODY_WANTED_MS) ObdPoller.wake()
        bodyWantedAt = now; if (!learnedLoaded) reloadLearned()
    }
    internal const val BODY_WANTED_MS = 5_000L
    /** Only fill a wait this long or longer with body readings (one takes ~0.45 s plus the set-up). */
    internal const val BODY_BURST_MIN_MS = 700L
    /**
     * Called (on the poll thread) when the doors or lamps change: Drive Mode redraws the car straight away
     * instead of at its next once-a-second refresh.
     */
    @Volatile var onBodyChanged: (() -> Unit)? = null
    /** A new engine reading just came in (from the OBD thread): Drive Mode shows it at once, not on its next tick. */
    @Volatile var onLiveChanged: (() -> Unit)? = null
    internal const val BODY_EVERY_STILL_MS = 2_000L
    /** Driving: every 3 s, so an indicator reaches the predicted road (and the 3D car's lamps) soon enough. */
    internal const val BODY_EVERY_MOVING_MS = 3_000L
    internal const val BODY_MOVING_KMH = 5


    // --- Steering angle (obd/SteeringDecode) and handbrake (cluster, taught with Teach), read live ---------------------

    /** What "Teach the steering wheel" found; null = not taught yet (nothing is read from the steering sensor then). */
    @Volatile var steeringMapping: SteeringDecode.Mapping? = null; internal set
    @Volatile internal var steerDeg = 0f
    @Volatile internal var steerAt = 0L
    @Volatile internal var steerWantedAt = 0L
    @Volatile internal var steerOk = true
    @Volatile internal var learnedLoaded = false
    @Volatile internal var handbrakeIds: List<Int> = emptyList()
    /** Body blocks besides [Body.IDS] that taught bits sit in (the automatic lights). */
    @Volatile internal var learnedBodyIds: List<Int> = emptyList()

    /**
     * The bits taught on the body computer that [Body.decode] doesn't know by heart (the AUTO light switch and
     * the lamps it turns on). A reading without their block keeps what the last one said.
     */
    internal fun withLearned(b: Body, blocks: Map<Int, List<Int>>): Body = b.copy(
        autoLights = Teach.isOn(handbrakeMap, "lights_auto", blocks) ?: bodyNow?.autoLights,
        autoLamps = Teach.isOn(handbrakeMap, "auto_lamps", blocks) ?: bodyNow?.autoLamps)
    @Volatile internal var handbrakeMap: Map<String, Teach.Result> = emptyMap()
    @Volatile internal var handbrake: Boolean? = null
    @Volatile internal var handbrakeAt = 0L

    /** The steering wheel angle in degrees, left positive, 0 = straight; null when not taught or older than 2 s. */
    fun steeringDeg(): Float? =
        if (com.daand.drivemusic.drive.DemoDrive.active) null else if (steeringMapping != null && System.currentTimeMillis() - steerAt < STEER_STALE_MS) steerDeg else null
    /** Someone is showing the steering angle: keep reading it for the next [STEER_WANTED_MS]. */
    fun wantSteering() { steerWantedAt = System.currentTimeMillis(); if (!learnedLoaded) reloadLearned() }
    /** Fired (on the poll thread) when the steering angle moved by more than 1 degree. */
    @Volatile var onSteeringChanged: (() -> Unit)? = null
    internal const val STEER_STALE_MS = 2_000L
    internal const val STEER_WANTED_MS = 5_000L
    internal const val STEER_BURST_MIN_MS = 300L
    internal const val STEER_CHANGE_DEG = 1f

    /** Load what was taught (steering mapping, handbrake bits) from the saved settings; call again after teaching. */
    fun reloadLearned() {
        val c = ObdConnection.appCtx ?: return
        val p = Prefs(c)
        steeringMapping = SteeringDecode.fromJson(p.steeringMap)
        handbrakeMap = Teach.fromJson(p.teachMap)
        handbrakeIds = Teach.idsOf(handbrakeMap, "handbrake_cluster")
        learnedBodyIds = (Teach.idsOf(handbrakeMap, "lights_auto") + Teach.idsOf(handbrakeMap, "auto_lamps")).distinct() - Body.IDS.toSet()
        steerOk = true; steerAt = 0L; handbrake = null
        learnedLoaded = true
    }

    internal fun gotSteering(bytes: List<Int>) {
        val deg = steeringMapping?.angle(bytes) ?: return
        val moved = steerAt == 0L || abs(deg - steerDeg) > STEER_CHANGE_DEG
        steerAt = System.currentTimeMillis()
        if (moved) { steerDeg = deg; quietly("a steering update on screen") { onSteeringChanged?.invoke() } }
    }

    internal fun gotCluster(sample: Sample) {
        val v = Teach.isOn(handbrakeMap, "handbrake_cluster", sample) ?: return
        handbrakeAt = System.currentTimeMillis()
        if (v == handbrake) return
        handbrake = v
        bodyNow?.let { bodyNow = it.copy(handbrake = v) }
        quietly("a body update on screen") { onBodyChanged?.invoke() }
    }

    /** A body reading arrived (null = nothing answered): keep it, and tell the screen at once if anything changed. */
    internal fun gotBody(b0: Body?): Boolean {
        if (b0 == null) return false
        if (bodyNow == null) DriveLog.log("BODY: reading the doors and lamps from the body computer")
        val b = if (handbrake != null && System.currentTimeMillis() - handbrakeAt < Body.STALE_MS) b0.copy(handbrake = handbrake) else b0
        val changed = bodyNow?.copy(at = 0L) != b.copy(at = 0L)
        val before = bodyNow
        bodyNow = b
        // A door, the tailgate or the bonnet just opened (not merely found open on the first reading): chime.
        if (before != null && changed && com.daand.drivemusic.CarDoors.openParts(b).any { it !in com.daand.drivemusic.CarDoors.openParts(before) })
            ObdConnection.appCtx?.let { c -> quietly("the door chime") { if (com.daand.drivemusic.Prefs(c).doorChime) com.daand.drivemusic.DoorChime.play(c) } }
        if (changed) quietly("a body update on screen") { onBodyChanged?.invoke() }
        return true
    }
}
