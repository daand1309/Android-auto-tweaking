package com.daand.drivemusic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import androidx.car.app.connection.CarConnection

/**
 * Lets adb try the app's sound while it is really in the background (an instrumented test never is): "drive" starts a drive without
 * Drive Mode, "end" ends it, "speak" asks for the sound and plays half a second. Debug builds only.
 */
@android.annotation.SuppressLint("VisibleForTests")
class SoundProbe : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val monitor = DriveMonitorService.instance
        when (intent.action) {
            "drive" -> { Prefs(ctx).autoOpenDriveMode = false; Prefs(ctx).greetingEnabled = false; monitor?.simulateCarStateForTest(CarConnection.CONNECTION_TYPE_PROJECTION) }
            "end" -> monitor?.simulateIgnitionOffForTest()
            "speak" -> {
                val how = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                val audio = ctx.getSystemService(AudioManager::class.java)
                val ask = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(how).build()
                val given = audio.requestAudioFocus(ask)
                val pcm = ShortArray(12_000) { (kotlin.math.sin(it * 0.1) * 8_000).toInt().toShort() }
                val track = AudioTrack.Builder().setAudioAttributes(how).setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(24_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).build()
                val wrote = track.write(pcm, 0, pcm.size); track.play()
                Log.i("SoundProbe", "focus given=${given == AudioManager.AUDIOFOCUS_REQUEST_GRANTED} wrote=$wrote service=${RoadService.running} monitor=${monitor != null} inDrive=${monitor?.inDrive}")
                android.os.Handler(ctx.mainLooper).postDelayed({ track.release(); audio.abandonAudioFocusRequest(ask) }, 1_500)
            }
        }
    }
}
