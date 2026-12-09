package com.daand.drivemusic.drive

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock

/**
 * GPS fixes at 1 Hz while started, plain LocationManager (works without Play services).
 * Feeds [CarMotion.onGps] and any listeners. Never logs or stores positions.
 */
class LocationFeed(context: Context, private val motion: CarMotion? = null) {
    fun interface Listener {
        /** Position in degrees; bearing/speed/accuracy null when the fix has none. Not to be logged. */
        fun onFix(lat: Double, lon: Double, bearingDeg: Float?, speedMs: Float?, accuracyM: Float?, atMs: Long)
    }

    private val ctx = context.applicationContext
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<Listener>()
    private var lm: LocationManager? = null
    private var started = false
    private var demo = false

    private val gps = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            val atMs = loc.elapsedRealtimeNanos / 1_000_000L
            val bearing = if (loc.hasBearing()) loc.bearing else null
            val speed = if (loc.hasSpeed()) loc.speed else null
            val bearingAcc = if (loc.hasBearingAccuracy()) loc.bearingAccuracyDegrees else null
            val acc = if (loc.hasAccuracy()) loc.accuracy else null
            motion?.onGps(bearing, speed, bearingAcc, if (atMs > 0) atMs else SystemClock.elapsedRealtime())
            for (l in listeners) l.onFix(loc.latitude, loc.longitude, bearing, speed, acc, atMs)
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    /** A fix from somewhere else than the GPS (the demo drive, [DemoDrive]): to the motion and every listener. */
    internal fun deliver(lat: Double, lon: Double, bearingDeg: Float?, speedMs: Float?, accuracyM: Float?, atMs: Long) {
        motion?.onGps(bearingDeg, speedMs, 5f, atMs)
        for (l in listeners) l.onFix(lat, lon, bearingDeg, speedMs, accuracyM, atMs)
    }

    fun addListener(l: Listener) { listeners.add(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }

    /** Start listening; null when it did, else why not (for the log). */
    fun start(): String? {
        if (started) return null
        // The demo drive: its fixes instead of the GPS's (no permission needed, nothing real is read).
        if (DemoDrive.active) { DemoDrive.attach(this); started = true; demo = true; return null }
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return "precise location isn't allowed for the app"
        val m = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return "no location service"
        return try {
            if (!m.allProviders.contains(LocationManager.GPS_PROVIDER)) return "the phone has no GPS"
            if (!m.isProviderEnabled(LocationManager.GPS_PROVIDER)) return "location is switched off on the phone"
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, gps, Looper.getMainLooper())
            lm = m
            started = true
            null
        } catch (e: SecurityException) { "location refused (${e.javaClass.simpleName})"
        } catch (e: RuntimeException) { "location failed (${e.javaClass.simpleName})" }
    }

    fun stop() {
        if (!started) return
        started = false
        if (demo) { demo = false; DemoDrive.detach(this); return }
        try { lm?.removeUpdates(gps) } catch (_: RuntimeException) {}
        lm = null
    }
}
