package com.daand.drivemusic.drive

import android.content.Context
import android.graphics.PointF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Yaw rate of the car from a phone in an unknown holder orientation.
 *
 * Conventions: the gyroscope reports rad/s about the device axes, counter-clockwise positive
 * (right-hand rule). TYPE_GRAVITY reports gravity as the sensor feels it, i.e. the vector points
 * UP (a phone lying face up reads +9.81 on z). So the rotation about "up" is
 * dot(gyro, unit(gravity)): positive = counter-clockwise seen from above = turning LEFT.
 *
 * Pure maths, no Android types: fed (timestamp ns, gyro xyz, gravity xyz).
 */
class YawFilter {
    /** True while the car is known to be standing still (the filter also checks the gyro is quiet). */
    var still = false

    /** Low-passed yaw rate, rad/s, positive = left. */
    var yawRate = 0f
        private set

    /** Bias-corrected, unfiltered yaw rate, rad/s, positive = left. */
    var rawYaw = 0f
        private set

    /** Seconds elapsed in the last [update] (clamped to 0..0.2). */
    var lastDt = 0f
        private set

    private var lastNs = 0L
    private var haveGravity = false
    private var gx = 0f
    private var gy = 0f
    private var gz = 0f
    private var haveBias = false
    private var bx = 0f
    private var by = 0f
    private var bz = 0f

    fun update(tNs: Long, wx: Float, wy: Float, wz: Float, ax: Float, ay: Float, az: Float) {
        val dt = if (lastNs == 0L) 0f else ((tNs - lastNs) / 1e9f).coerceIn(0f, 0.2f)
        lastNs = tNs
        lastDt = dt

        if (!haveGravity) {
            gx = ax; gy = ay; gz = az; haveGravity = true
        } else {
            val a = dt / (GRAVITY_TAU + dt)
            gx += a * (ax - gx); gy += a * (ay - gy); gz += a * (az - gz)
        }

        if (still) {
            if (!haveBias) {
                if (sqrt(wx * wx + wy * wy + wz * wz) < QUIET) { bx = wx; by = wy; bz = wz; haveBias = true }
            } else {
                val dx = wx - bx; val dy = wy - by; val dz = wz - bz
                if (sqrt(dx * dx + dy * dy + dz * dz) < QUIET) {
                    val a = dt / (BIAS_TAU + dt)
                    bx += a * dx; by += a * dy; bz += a * dz
                }
            }
        }

        val n = sqrt(gx * gx + gy * gy + gz * gz)
        rawYaw = if (n < 1f) 0f else ((wx - bx) * gx + (wy - by) * gy + (wz - bz) * gz) / n
        val a = dt / (YAW_TAU + dt)
        yawRate += a * (rawYaw - yawRate)
    }

    companion object {
        const val GRAVITY_TAU = 2f
        const val YAW_TAU = 0.3f
        const val BIAS_TAU = 1f
        /** Gyro deviation from the bias estimate (rad/s) under which we call it quiet. */
        const val QUIET = 0.05f
    }
}

/**
 * The pure core of [CarMotion]: yaw filter, speed sources, fused heading, dead-reckoned trail.
 * All times are in one base (elapsed-realtime): sensor timestamps in ns, other times in ms.
 * Not thread-safe; [CarMotion] serialises access.
 */
class MotionCore {
    val yaw = YawFilter()

    private var obdKmh: Int? = null
    private var obdAtMs = 0L
    private var gpsMs: Float? = null
    private var gpsAtMs = 0L
    private var nowMs = 0L

    private var headingRad = 0.0
    private var haveHeading = false

    // Local metric frame: east, north.
    private var posE = 0.0
    private var posN = 0.0
    private var travelled = 0.0
    private var lastTrailTravelled = 0.0
    private val trailE = ArrayList<Double>()
    private val trailN = ArrayList<Double>()
    private val trailAt = ArrayList<Double>()

    fun setSpeedKmh(kmh: Int?, atMs: Long) {
        obdKmh = kmh
        obdAtMs = atMs
        if (atMs > nowMs) nowMs = atMs
    }

    /** Speed in m/s from a fresh OBD value, else a fresh GPS value, else null. */
    fun speedMs(): Float? {
        val o = obdKmh
        if (o != null && nowMs - obdAtMs <= FRESH_MS) return o / 3.6f
        val g = gpsMs
        if (g != null && nowMs - gpsAtMs <= FRESH_MS) return g
        return null
    }

    private fun knownStill(): Boolean {
        val o = obdKmh
        return o != null && nowMs - obdAtMs <= FRESH_MS && o == 0
    }

    /** Fuse a GPS fix: complementary filter towards the bearing when fast enough. */
    fun onGps(bearingDeg: Float?, speedMs: Float?, accuracyDeg: Float?, atMs: Long) {
        if (atMs > nowMs) nowMs = atMs
        if (speedMs != null) { gpsMs = speedMs; gpsAtMs = atMs }
        if (bearingDeg == null || speedMs == null || speedMs <= GPS_MIN_SPEED) return
        if (accuracyDeg != null && accuracyDeg > 45f) return
        val target = Math.toRadians(bearingDeg.toDouble())
        if (!haveHeading) {
            headingRad = wrap(target); haveHeading = true; return
        }
        val k = if (accuracyDeg == null) 0.25 else 0.25 * (10.0 / max(accuracyDeg, 1f)).coerceIn(0.2, 1.0)
        headingRad = wrap(headingRad + k * wrapPi(target - headingRad))
    }

    fun onSensors(tNs: Long, wx: Float, wy: Float, wz: Float, ax: Float, ay: Float, az: Float) {
        val tMs = tNs / 1_000_000L
        if (tMs > nowMs) nowMs = tMs
        yaw.still = knownStill()
        yaw.update(tNs, wx, wy, wz, ax, ay, az)
        val dt = yaw.lastDt.toDouble()
        if (dt <= 0.0) return
        val v = speedMs() ?: 0f
        if (v < MOVING) return
        val h0 = headingRad
        val h1 = h0 - yaw.rawYaw * dt // left turn (positive yaw) lowers the compass heading
        val hm = (h0 + h1) / 2
        headingRad = wrap(h1)
        val d = v * dt
        posE += d * sin(hm)
        posN += d * cos(hm)
        travelled += d
        if (travelled - lastTrailTravelled >= TRAIL_STEP - 1e-6 || trailAt.isEmpty()) {
            lastTrailTravelled = travelled
            trailE.add(posE); trailN.add(posN); trailAt.add(travelled)
            var drop = 0
            while (drop < trailAt.size - 2 && travelled - trailAt[drop] > TRAIL_LEN) drop++
            if (drop > 0) {
                trailE.subList(0, drop).clear(); trailN.subList(0, drop).clear(); trailAt.subList(0, drop).clear()
            }
        }
    }

    /** Heading in radians, from north clockwise, 0..2pi. Arbitrary until the first GPS fix. */
    fun heading(): Float = headingRad.toFloat()

    /** The dead-reckoned position (east, north metres from where it started; only differences mean anything). */
    fun position(): DoubleArray = doubleArrayOf(posE, posN)

    fun hasHeading(): Boolean = haveHeading

    /** Path curvature in 1/m, positive = turning left; null below ~2.5 m/s. Clamped to 1/8 m. */
    fun curvature(): Float? = curvatureOf(yaw.yawRate, speedMs())

    /**
     * The car's own recent path (oldest first, ending at the car itself, 0,0) in metres in the car frame:
     * x positive = car's left, y negative = ahead, y positive = behind.
     */
    fun trailInCarFrame(): List<PointF> {
        val h = headingRad
        val fx = sin(h); val fy = cos(h)       // forward (east, north)
        val lx = -cos(h); val ly = sin(h)      // left
        val out = ArrayList<PointF>(trailAt.size + 1)
        for (i in trailAt.indices) {
            val de = trailE[i] - posE; val dn = trailN[i] - posN
            val ahead = de * fx + dn * fy
            val left = de * lx + dn * ly
            out.add(PointF(left.toFloat(), (-ahead).toFloat()))
        }
        out.add(PointF(0f, 0f))
        return out
    }

    companion object {
        const val FRESH_MS = 3000L
        const val GPS_MIN_SPEED = 5f
        const val MOVING = 0.5f
        const val TRAIL_STEP = 1.0
        const val TRAIL_LEN = 150.0
        const val MIN_CURVATURE_SPEED = 2.5f
        const val MAX_CURVATURE = 1f / 8f

        fun curvatureOf(yawRate: Float, speedMs: Float?): Float? {
            if (speedMs == null || speedMs < MIN_CURVATURE_SPEED) return null
            return (yawRate / speedMs).coerceIn(-MAX_CURVATURE, MAX_CURVATURE)
        }

        fun wrap(a: Double): Double {
            val t = 2 * PI
            var r = a % t
            if (r < 0) r += t
            return r
        }

        fun wrapPi(a: Double): Double {
            var r = wrap(a)
            if (r > PI) r -= 2 * PI
            return r
        }
    }
}

/**
 * Where the car is going: yaw rate, curvature, heading and recent trail. Start/stop it with the
 * Drive Mode screen (onResume/onPause). Times passed in are SystemClock.elapsedRealtime() ms.
 */
class CarMotion {
    private val core = MotionCore()
    private val lock = Any()
    private var sm: SensorManager? = null
    private var started = false
    private var haveGrav = false
    private var grx = 0f
    private var gry = 0f
    private var grz = 0f

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val v = e.values
            if (v.size < 3) return
            synchronized(lock) {
                if (e.sensor.type == Sensor.TYPE_GRAVITY) {
                    grx = v[0]; gry = v[1]; grz = v[2]; haveGrav = true
                } else if (e.sensor.type == Sensor.TYPE_GYROSCOPE && haveGrav) {
                    core.onSensors(e.timestamp, v[0], v[1], v[2], grx, gry, grz)
                }
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun start(context: Context) {
        if (started) return
        val m = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val gyro = m.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val grav = m.getDefaultSensor(Sensor.TYPE_GRAVITY)
        if (gyro == null || grav == null) return
        sm = m
        started = true
        haveGrav = false
        m.registerListener(listener, grav, SensorManager.SENSOR_DELAY_GAME)
        m.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        if (!started) return
        started = false
        sm?.unregisterListener(listener)
        sm = null
    }

    fun setSpeedKmh(kmh: Int?, atMs: Long) = synchronized(lock) { core.setSpeedKmh(kmh, atMs) }

    fun onGps(bearingDeg: Float?, speedMs: Float?, accuracyDeg: Float?, atMs: Long) =
        synchronized(lock) { core.onGps(bearingDeg, speedMs, accuracyDeg, atMs) }

    /** Yaw rate rad/s, positive = turning left. */
    fun yawRate(): Float = DemoDrive.yawRate() ?: synchronized(lock) { core.yaw.yawRate }

    /** Curvature 1/m, positive = left; null when too slow or unknown. */
    fun curvature(): Float? = if (DemoDrive.active) DemoDrive.curvature() else synchronized(lock) { core.curvature() }

    /** Heading in radians from north clockwise. */
    fun heading(): Float = DemoDrive.headingRad() ?: synchronized(lock) { core.heading() }

    /** The dead-reckoned position (east, north metres; only differences mean anything); null in the demo. */
    fun position(): DoubleArray? = if (DemoDrive.active) null else synchronized(lock) { core.position() }

    /** Has a GPS fix given the heading a start yet? */
    fun hasHeading(): Boolean = DemoDrive.active || synchronized(lock) { core.hasHeading() }

    /** x positive = car's left, y negative = ahead, y positive = behind; metres; oldest first, last = car (0,0). */
    fun trailInCarFrame(): List<PointF> = DemoDrive.trail() ?: synchronized(lock) { core.trailInCarFrame() }
}
