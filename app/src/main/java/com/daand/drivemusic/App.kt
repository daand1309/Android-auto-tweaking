package com.daand.drivemusic

import android.app.Application
import android.util.Log

/** Writes any crash into the drive log (View / share logs) so it can be reported and fixed. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        DriveLog.init(this)
        val startPrefs = Prefs(this)
        startPrefs.hideInLog()
        Style.apply(startPrefs.theme)
        Ui.load(this)
        // One line per process start: a shared log then says which build wrote the lines around it
        // (reading a log without that means guessing the version from timestamps).
        runCatching {
            DriveLog.log("Bijrijder ${packageManager.getPackageInfo(packageName, 0).versionName} started")
        }
        DriveLog.log(RustEngine.state)
        // The process was restarted during a drive (an update, or Android needed the memory): the part driven so far is a trip.
        // Now, while nothing is writing one: the next drive's own copy would replace it.
        quietly("keeping the trip that was cut short") { com.daand.drivemusic.obd.TripHistory.recoverDraft(this, staleAfterMs = 0) }
            ?.let { DriveLog.log("OBD: the drive that was cut short is kept (%.1f km)".format(java.util.Locale.ROOT, it.km)) }
        // A daily update check that doesn't depend on the app being open or the car being used.
        // Armed at a process start if it isn't yet, so a reboot only delays it until the app runs again.
        runCatching { DailyUpdateCheck.schedule(this) }
        // The offline road map: at most once a month, on Wi-Fi, only if "Real road" is on (returns at once otherwise).
        runCatching { com.daand.drivemusic.roads.RoadPackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.BuildingPackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.SignalPackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.ParkingPackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.LandPackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.TreePackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.PlacePackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.GaragePackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.MarkingPackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.CyclePackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.SidewalkPackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.SignPackStore.maybeUpdate(this) }
        runCatching { com.daand.drivemusic.roads.SurfacePackStore.maybeUpdate(this) }
        runCatching { GeorgeStore.maybeUpdate(this) }
        runCatching { DaanStore.maybeUpdate(this) }
        runCatching { LocalVoice.prepare(this) }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // OBD poller is stopped with Thread.interrupt(); sleep() surfaces that as
            // InterruptedException. That is normal shutdown, not a crash.
            if (error is InterruptedException && thread.name == "obd") return@setDefaultUncaughtExceptionHandler
            try {
                val trace = Log.getStackTraceString(error).lines().take(12).joinToString(" | ") { it.trim() }
                DriveLog.log("CRASH in ${thread.name}: $trace")
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
