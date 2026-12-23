package com.daand.drivemusic

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Runs from the start of a drive until its last word is said, with a quiet notification. Android 17 silences an app that makes sound
 * without a screen of its own in view or a service like this, whatever its target version, and tells nobody ("Background audio
 * hardening", developer.android.com): with Waze in front, or after Drive Mode has closed, the co-driver would speak and not be heard.
 */
class RoadService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val dutch = Prefs(this).greetingDutch
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "During a drive", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, DriveModeActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val note = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat_note).setOngoing(true).setSilent(true).setContentIntent(open)
            .setContentTitle(if (dutch) "Je bijrijder rijdt mee" else "Your co-driver is with you").build()
        try {
            ServiceCompat.startForeground(this, ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            running = true
        } catch (e: Exception) { refused(e) }
        if (!running || !wanted) stopSelf()     // refused, or the drive was over before this even started
        return START_NOT_STICKY
    }

    override fun onDestroy() { running = false }

    companion object {
        private const val CHANNEL = "on_the_road"
        private const val ID = 71
        @Volatile var running = false; private set
        private var wanted = false

        /** From the monitor as a drive starts (allowed in the background while the app's battery use is unrestricted), and once more from Drive Mode in view. */
        fun start(ctx: Context) {
            wanted = true
            if (!running) try { ContextCompat.startForegroundService(ctx, Intent(ctx, RoadService::class.java)) } catch (e: Exception) { refused(e) }
        }

        fun stop(ctx: Context) {
            wanted = false
            if (running) ctx.stopService(Intent(ctx, RoadService::class.java))
        }

        private fun refused(e: Exception) =
            DriveLog.log("SOUND: Android refused the drive's service (${e.javaClass.simpleName}) - on Android 17 only heard with Drive Mode in view")
    }
}
