package com.daand.drivemusic.drive

import android.content.Context
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.daand.drivemusic.obd.Body
import com.daand.drivemusic.obd.CarSnapshot
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A scripted drive along [DemoRoute]: where the car is, how fast, which way it points and is turning, at any moment.
 * Pure (no Android): [DemoDrive] plays it into the app. Times are milliseconds from the start of the demo: parked with
 * the engine idling for [PARK_BEFORE_MS], the drive, then parked again ([PARK_AFTER_MS]) and the engine off.
 */
class DemoRoute(private val lat: IntArray, private val lon: IntArray, private val ms: FloatArray,
                private val ind: IntArray, val stepM: Float) {
    val size get() = lat.size
    val lengthM get() = (size - 1) * stepM
    /** When the car reaches each point, ms from the start of the drive (constant acceleration between points). */
    private val at = DoubleArray(size)
    private val lat0 = lat[0] / 1e6
    private val lon0 = lon[0] / 1e6
    private val kx = M_PER_DEG * cos(Math.toRadians(lat0))
    val driveMs: Long
    val totalMs: Long

    init {
        for (i in 1 until size) {
            val v = ms[i - 1] + ms[i]
            at[i] = at[i - 1] + if (v > 1e-3) 2.0 * stepM / v * 1000.0 else 0.0
        }
        driveMs = at[size - 1].toLong()
        totalMs = PARK_BEFORE_MS + driveMs + PARK_AFTER_MS
    }

    /** One moment of the demo. [headingDeg] clockwise from north; [curvature] 1/m, positive = turning left. */
    class State(val tMs: Long, val lat: Double, val lon: Double, val headingDeg: Double, val speedMs: Float,
                val accel: Float, val curvature: Float, val indicator: Int, val distanceM: Float,
                val engineOn: Boolean, val finished: Boolean)

    fun state(tMs: Long): State {
        val drive = (tMs - PARK_BEFORE_MS).toDouble()
        val (d, v, a) = when {
            drive <= 0 -> Triple(0.0, 0.0, 0.0)
            drive >= at[size - 1] -> Triple(lengthM.toDouble(), 0.0, 0.0)
            else -> {
                var lo = 0; var hi = size - 1
                while (hi - lo > 1) { val mid = (lo + hi) ushr 1; if (at[mid] <= drive) lo = mid else hi = mid }
                val tau = (drive - at[lo]) / 1000.0
                val v0 = ms[lo].toDouble(); val v1 = ms[lo + 1].toDouble()
                val acc = (v1 * v1 - v0 * v0) / (2.0 * stepM)
                val s = min(stepM.toDouble(), v0 * tau + acc * tau * tau / 2)
                Triple(lo * stepM + s, max(0.0, v0 + acc * tau), acc)
            }
        }
        val (e, n) = posAt(d)
        val h = headingAt(d)
        // Curvature from the heading change over 8 m (a compass heading grows turning right: left = minus).
        val dh = wrap180(headingAt(d + 4) - headingAt(d - 4))
        val k = (-Math.toRadians(dh) / 8.0).toFloat()
        val i = min(size - 1, (d / stepM).toInt())
        val finished = tMs >= totalMs - PARK_AFTER_MS / 2
        return State(tMs, lat0 + n / M_PER_DEG, lon0 + e / kx, h, v.toFloat(), a.toFloat(), k,
            if (drive > 0 && drive < at[size - 1]) ind[i] else 0, d.toFloat(), !finished, tMs >= totalMs)
    }

    /** Metres east, north of the first point, [d] metres along the route. */
    fun posAt(d: Double): Pair<Double, Double> {
        val x = (d / stepM).coerceIn(0.0, (size - 1).toDouble())
        val i = min(size - 2, x.toInt()); val f = x - i
        val la = lat[i] + (lat[i + 1] - lat[i]) * f; val lo = lon[i] + (lon[i + 1] - lon[i]) * f
        return Pair((lo / 1e6 - lon0) * kx, (la / 1e6 - lat0) * M_PER_DEG)
    }

    /** The route's direction [d] metres along it, degrees clockwise from north (over 6 m, so it turns smoothly). */
    fun headingAt(d: Double): Double {
        val a = max(0.0, min(lengthM - 6.0, d - 3.0))
        val (e0, n0) = posAt(a); val (e1, n1) = posAt(a + 6.0)
        return (Math.toDegrees(atan2(e1 - e0, n1 - n0)) + 360.0) % 360.0
    }

    /** The last [lenM] metres of the route behind the car, in the car frame (x left, y behind), oldest first. */
    fun trail(s: State, lenM: Float = 60f): List<PointF> {
        val (pe, pn) = posAt(s.distanceM.toDouble())
        val h = Math.toRadians(s.headingDeg)
        val fx = sin(h); val fy = cos(h); val lx = -cos(h); val ly = sin(h)
        val out = ArrayList<PointF>()
        var d = max(0f, s.distanceM - lenM)
        while (d <= s.distanceM) {
            val (e, n) = posAt(d.toDouble())
            val de = e - pe; val dn = n - pn
            out += PointF((de * lx + dn * ly).toFloat(), (-(de * fx + dn * fy)).toFloat())
            d += 2f
        }
        out += PointF(0f, 0f)
        return out
    }

    companion object {
        const val PARK_BEFORE_MS = 5_000L
        const val PARK_AFTER_MS = 6_000L
        private const val M_PER_DEG = 111_195.0
        fun wrap180(d: Double): Double { var x = (d + 180.0) % 360.0; if (x < 0) x += 360.0; return x - 180.0 }

        /** The route file (in assets/demo, made by tools/demo/plan_route.py); null if it isn't one. */
        fun parse(text: String): DemoRoute? = runCatching {
            val lines = text.split('\n').filter { it.isNotBlank() && !it.startsWith("#") }
            val head = lines.first().split('\t')
            require(head[0] == "DMDR" && head[1] == "1")
            val step = head[2].toInt() / 10f
            val rows = lines.drop(1).map { it.split('\t') }
            require(rows.size >= 10 && step > 0f)
            DemoRoute(IntArray(rows.size) { rows[it][0].toInt() }, IntArray(rows.size) { rows[it][1].toInt() },
                FloatArray(rows.size) { rows[it][2].toInt() / 36f }, IntArray(rows.size) { rows[it][3].toInt().coerceIn(-1, 1) }, step)
        }.getOrNull()
    }
}

/**
 * The car the demo drives: a manual ASX 1.6 driven calmly through [DemoRoute]'s states - gear, revs, engine load,
 * fuel use, lamps, indicators and brake lights, as the OBD adapter would read them. Feed it states in time order.
 */
class DemoCar {
    var gear = 1; private set

    fun snapshot(s: DemoRoute.State, nowWallMs: Long): CarSnapshot {
        val kmh = s.speedMs * 3.6f
        if (!s.engineOn) return CarSnapshot(at = nowWallMs, coolantC = 86, rpm = 0, speedKmh = 0, fuelPct = FUEL, volts = 12.6, ambientC = AMBIENT)
        // A calm driver, the way the gear advice likes it (Normal): pulling away, up at about 2600 rpm; cruising, up
        // once the next gear still turns 1700; down below 1300 (1600 pulling). Clutch down (idle) when nearly stopped.
        val gears = com.daand.drivemusic.obd.GearAdvisor.ASX_GEARS
        fun rpmIn(g: Int) = kmh / gears[g - 1] * 1000f
        val pulling = s.accel > 0.15f
        if (gear < 5 && (if (pulling) rpmIn(gear) > 2600f else rpmIn(gear + 1) >= 1700f)) gear++
        while (gear > 1 && rpmIn(gear) < (if (pulling) 1600f else 1300f)) gear--
        val clutch = kmh < 7f
        val rpm = if (clutch) IDLE else max(IDLE + 150, rpmIn(gear).toInt())
        val load = when {
            clutch -> 21.0
            s.accel > 0.15f -> (38.0 + s.accel * 30.0 + kmh * 0.2).coerceAtMost(92.0)
            s.accel < -0.3f -> if (rpm > 1300) 0.0 else 18.0          // lifting off: the engine cuts the fuel
            else -> 24.0 + kmh * 0.25
        }
        val lph = if (load <= 0.0) 0.0 else 0.6 + load / 100.0 * rpm / 1000.0 * 2.1
        return CarSnapshot(at = nowWallMs, coolantC = 88, rpm = rpm, speedKmh = Math.round(kmh), fuelPct = FUEL, volts = 14.1,
            ambientC = AMBIENT, runtimeS = 600 + (s.tMs / 1000).toInt(), litresPerHour = lph,
            extra = mapOf(0x04 to load, 0x11 to (if (load <= 0.0) 0.0 else 12.0 + load * 0.4)))
    }

    /** Dipped lights on, the indicator from the route, brake lights when slowing; doors shut, unlocked. */
    fun body(s: DemoRoute.State, nowWallMs: Long): Body = Body(
        driverOpen = false, passengerOpen = false, rearLeftOpen = false, rearRightOpen = false, tailgateOpen = false, bonnetOpen = false,
        sideLights = s.engineOn, lowBeam = s.engineOn, highBeam = false, frontFog = false, rearFog = false, wipers = false,
        indicatorLeft = s.indicator < 0, indicatorRight = s.indicator > 0, flasher = s.indicator != 0 && (nowWallMs / 400) % 2 == 0L,
        brake = s.engineOn && (s.accel < -0.6f || (s.speedMs < 0.2f && s.distanceM > 0f)), reverse = false, locked = false,
        handbrake = !s.engineOn || s.distanceM <= 0f, at = nowWallMs)

    companion object {
        const val IDLE = 820
        const val FUEL = 64
        const val AMBIENT = 9
    }
}

/**
 * The demo drive, played into the real app: while [active], GPS fixes come from the route (once a second, into every
 * started [LocationFeed]), the gyro's heading and turning from it ([CarMotion]), and the "OBD" values and the doors
 * and lamps from [DemoCar] ([com.daand.drivemusic.obd.ObdManager.live] / body). Drive Mode then draws, advises and
 * predicts exactly as on a real drive. Nothing is learned or kept from it ([com.daand.drivemusic.roads.RouteMemory]
 * is off, the trip and score are the adapter's own).
 */
object DemoDrive {
    const val ASSET = "demo/noordwijk.txt"
    /** The second one (owner, 22 Dec 2026): Leiden's north - five-lane junctions, slip roads and a stretch of A44. */
    const val LEIDEN = "demo/leiden-north.txt"
    const val FIX_EVERY_MS = 1_000L

    @Volatile var active = false; private set(v) { field = v; Outside.changed() }
    @Volatile private var route: DemoRoute? = null
    @Volatile private var startedAt = 0L
    @Volatile private var car = DemoCar()
    private val lock = Any()
    @Volatile private var last: DemoRoute.State? = null
    private val feeds = java.util.concurrent.CopyOnWriteArrayList<LocationFeed>()
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var benchRoute: DemoRoute? = null
    /** Where it drives, for the badge and the log. */
    @Volatile var town = "Noordwijk"; private set

    /** The test bench's own route: driven instead of the app's; null = the app's again. */
    fun useRoute(r: DemoRoute?) { benchRoute = r; route = null }

    /** Starts the demo on the route in [asset] (null = the same one again); false if it couldn't be read. */
    fun start(ctx: Context, asset: String? = null): Boolean {
        val from = asset ?: ASSET
        val r = benchRoute ?: route.takeIf { asset == null }
            ?: runCatching { ctx.assets.open(from).bufferedReader().use { DemoRoute.parse(it.readText()) } }.getOrNull()
            ?: return false
        if (asset != null) town = if (from == LEIDEN) "Leiden" else "Noordwijk"
        route = r
        synchronized(lock) { startedAt = SystemClock.elapsedRealtime(); last = null; car = DemoCar() }
        active = true
        main.removeCallbacks(fix); main.post(fix)
        main.removeCallbacks(reading); main.post(reading)
        return true
    }

    /**
     * Moves the running demo to [ms] after its start (the test bench photographs set moments of the drive: a
     * roundabout, a turn). The car's gearbox starts afresh; the map treats it like a GPS jump.
     */
    fun jumpTo(ms: Long) {
        synchronized(lock) { startedAt = SystemClock.elapsedRealtime() - ms; last = null; car = DemoCar() }
    }

    fun stop() {
        active = false
        main.removeCallbacks(fix); main.removeCallbacks(reading)
        feeds.clear()
    }

    /** The moment now (null when the demo isn't running). */
    fun now(): DemoRoute.State? {
        if (!active) return null
        val r = route ?: return null
        val s = r.state(SystemClock.elapsedRealtime() - startedAt)
        last = s
        return s
    }

    /** 0..1 through the demo, for the badge. */
    fun elapsedMs() = SystemClock.elapsedRealtime() - startedAt
    fun progress(): Float = route?.let { r -> ((SystemClock.elapsedRealtime() - startedAt).toFloat() / r.totalMs).coerceIn(0f, 1f) } ?: 0f
    fun finished(): Boolean = now()?.finished == true

    fun snapshot(): CarSnapshot? { val s = now() ?: return null; return synchronized(lock) { car.snapshot(s, System.currentTimeMillis()) } }
    fun body(): Body? { val s = now() ?: return null; return car.body(s, System.currentTimeMillis()) }
    fun headingRad(): Float? = now()?.let { Math.toRadians(it.headingDeg + gyroDriftDeg(it.tMs)).toFloat() }

    /**
     * Make the demo behave like a real phone (19 Dec 2026): until then the demo's fixes were exact, so it looked fine
     * while real drives jumped. GPS: 4 m of noise a second plus about 3 m of drift over 15 s; gyro heading: about 2
     * degrees of slow drift. Off only for tests that need the exact route.
     */
    @Volatile @JvmStatic var realisticPhone = true
    private val noise = java.util.Random(19)
    private var driftE = 0.0; private var driftN = 0.0

    private fun gyroDriftDeg(tMs: Long) = if (!realisticPhone) 0.0 else 1.3 * Math.sin(tMs / 9_000.0) + 0.9 * Math.sin(tMs / 23_000.0 + 1.0)

    /** The next GPS fix's offset (east, north) in metres: the noise, and the drift moved on by one second. */
    private fun gpsError(): Pair<Double, Double> {
        if (!realisticPhone) return 0.0 to 0.0
        val a = Math.exp(-1.0 / 15.0); val k = 3.0 * Math.sqrt(1 - a * a)
        driftE = driftE * a + k * noise.nextGaussian(); driftN = driftN * a + k * noise.nextGaussian()
        return (driftE + 4.0 * noise.nextGaussian()) to (driftN + 4.0 * noise.nextGaussian())
    }
    fun curvature(): Float? = now()?.takeIf { it.speedMs > 2.5f }?.curvature
    fun yawRate(): Float? = now()?.let { it.curvature * it.speedMs }
    fun trail(): List<PointF>? { val s = now() ?: return null; return route?.trail(s) }

    /** A started [LocationFeed] gets the demo's fixes instead of the GPS's. */
    fun attach(feed: LocationFeed) { feeds.addIfAbsent(feed) }
    fun detach(feed: LocationFeed) { feeds.remove(feed) }

    /** A new "reading" [READING_EVERY_MS], like the adapter's quick speed and revs on a real drive. */
    const val READING_EVERY_MS = 250L
    private var lastBody: Body? = null
    private val reading = object : Runnable {
        override fun run() {
            if (!active) return
            com.daand.drivemusic.obd.ObdManager.onLiveChanged?.invoke()
            val b = body()?.copy(at = 0L)
            if (b != lastBody) { lastBody = b; com.daand.drivemusic.obd.ObdManager.onBodyChanged?.invoke() }
            main.postDelayed(this, READING_EVERY_MS)
        }
    }

    private val fix = object : Runnable {
        override fun run() {
            if (!active) return
            val s = now()
            if (s != null) {
                val at = SystemClock.elapsedRealtime()
                val (e, n) = gpsError()
                val lat = s.lat + n / 111_195.0; val lon = s.lon + e / (111_195.0 * Math.cos(Math.toRadians(s.lat)))
                for (f in feeds) f.deliver(lat, lon, if (s.speedMs > 0.5f) s.headingDeg.toFloat() else null, s.speedMs, 4f, at)
            }
            main.postDelayed(this, FIX_EVERY_MS)
        }
    }
}
