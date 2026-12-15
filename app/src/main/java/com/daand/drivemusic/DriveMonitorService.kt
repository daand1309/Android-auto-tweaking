package com.daand.drivemusic

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.view.KeyEvent
import androidx.car.app.connection.CarConnection
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import com.daand.drivemusic.brain.DriveBrain
import com.daand.drivemusic.brain.DriveBrain.Command
import com.daand.drivemusic.brain.DriveBrain.Event
import com.daand.drivemusic.brain.DriveBrain.Tm

/**
 * Runs in the background as long as "Notification access" is granted.
 *
 * - Detects Android Auto connect/disconnect.
 * - On connect: opens YouTube Music and presses play, retrying until it is actually playing.
 * - While driving: watches YouTube Music's playback state, logs every pause together with
 *   what else was happening (navigation prompt, Assistant, call, network loss, Bluetooth),
 *   and optionally resumes playback automatically.
 */
class DriveMonitorService : NotificationListenerService() {

    companion object {
        /** An update installed mid-drive: the monitor coming back within this puts the music back on. */
        const val UPDATE_RESTART_MS = DriveBrain.UPDATE_RESTART_MS
        // AudioManager's newer call modes, by value (named constants need a newer compile SDK for some).
        private const val MODE_CALL_SCREENING = 4
        private const val MODE_CALL_REDIRECT = 5
        private const val MODE_COMMUNICATION_REDIRECT = 6
        /** After Android Auto comes back, a pause this soon is it settling, not a real pause. */
        private const val SETTLE_MS = 15_000L
        /** A stop this soon after the app started the music is a start bounce, not a real pause (tests set 0). */
        @Volatile var startBounceMs = 6_000L
        /** A stop this soon after any play is YouTube Music undoing it (see StartRules.BOUNCE_MS); tests set 0. */
        @Volatile var playBounceMs = StartRules.BOUNCE_MS
        /** See StartRules.DELIBERATE_AFTER_MS; the emulator tests pause on purpose within seconds. */
        @androidx.annotation.VisibleForTesting @Volatile var deliberateAfterMs = StartRules.DELIBERATE_AFTER_MS
        const val ANDROID_AUTO = "com.google.android.projection.gearhead"

        /** Set while the listener is connected, so the UI can trigger a manual test. */
        @Volatile var instance: DriveMonitorService? = null
            private set

        const val DRIVE_MODE_NOTIFICATION = 7
        private const val DRIVE_MODE_CHANNEL = "drive_mode_silent"

        private const val START_TICK_MS = 1500L
        private const val START_MAX_TICKS = 15
        private const val RESUME_WINDOW_MS = 10 * 60 * 1000L
        private const val RESUME_MAX_IN_WINDOW = 4

        /** Wait this long before calling a stop a "pause": patched builds briefly flip to ERROR
         *  (e.g. a "Premium" blip) and recover on their own within about a second. */
        private const val PAUSE_GRACE_MS = 3000L

        /** A stop into ERROR can be the same "Premium" blip recovering slower than a buffer hiccup
         *  (a few seconds, not one): wait longer before calling an ERROR stop a real pause. A user
         *  pause shows up as PAUSED, which still uses the short grace. */
        private const val ERROR_PAUSE_GRACE_MS = 12_000L

        /** Audio that never pauses music: the music itself, touch/keyboard clicks, and navigation
         *  voice (it only ducks the music, it never stops it - and it fires constantly). */
        private val NOT_INTERRUPTIONS = setOf(
            AudioAttributes.USAGE_MEDIA,
            AudioAttributes.USAGE_UNKNOWN,
            AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
            AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
        )

        /** Audio worth noting in the log (it can actually interrupt music). Navigation is excluded. */
        private val NOTABLE_AUDIO = setOf(
            AudioAttributes.USAGE_ASSISTANT,
            AudioAttributes.USAGE_VOICE_COMMUNICATION,
            AudioAttributes.USAGE_NOTIFICATION,
            AudioAttributes.USAGE_NOTIFICATION_EVENT,
            AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
            AudioAttributes.USAGE_ALARM,
        )
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var audio: AudioManager
    private lateinit var sessions: MediaSessionManager
    private lateinit var connectivity: ConnectivityManager
    private lateinit var listenerComponent: ComponentName

    private var carConnection: CarConnection? = null
    private val brain = DriveBrain(object : DriveBrain.World {
        override val autoOpenDriveMode get() = prefs.autoOpenDriveMode
        override val autoStart get() = prefs.autoStart
        override val greetingEnabled get() = prefs.greetingEnabled
        override val startDelaySec get() = prefs.startDelaySec
        override val radioWasOn get() = prefs.radioWasOn
        override val radioResume get() = prefs.radioResume
        override val announceSong get() = prefs.announceSong
        override val pauseOnDisconnect get() = prefs.pauseOnDisconnect
        override val lastGreetingAt get() = prefs.lastGreetingAt
        override val updateMidDriveAt get() = prefs.updateMidDriveAt
        override fun wallMs() = System.currentTimeMillis()
        override fun ytmState() = (ytm?.takeIf { isMusic(it) } ?: findYtm())?.playbackState?.state
        override fun freshYtmState() = findYtm()?.playbackState?.state
        override fun ytmFound() = findYtm() != null
        override fun otherAppPlaying() = this@DriveMonitorService.otherAppPlaying()
        override fun currentSong() = this@DriveMonitorService.currentSong()?.let { DriveBrain.SongRef("${it.title} - ${it.artist}", it) }
        override fun driveModeOnScreen() = DriveModeActivity.onScreen
        override fun obdConnected() = com.daand.drivemusic.obd.ObdManager.isConnected()
        override fun obdEcuSilentMs() = com.daand.drivemusic.obd.ObdManager.ecuSilentMs()
        override fun obdAdapterSeen() = com.daand.drivemusic.obd.ObdManager.let { it.connectedThisDrive || it.adapterReachedThisDrive }
        override fun obdCarOffForMs() = com.daand.drivemusic.obd.ObdManager.carOffForMs()
        override fun radioOn() = RadioPlayer.on
        override fun voiceSpeaking() = Voice.speaking
        override fun silenceUnexplained() = MusicStatus.unexplainedSilence(musicFacts())
    })

    // The drive's state lives in the brain (brain/DriveBrain.kt); these are the same fields, still read here by the
    // parts of the service that have not moved yet.
    private var carConnected by brain::carConnected
    private var carConnectedAt by brain::carConnectedAt
    private var lastStartedAt by brain::lastStartedAt
    private var bounceRetried by brain::bounceRetried
    private var firstStartAt by brain::firstStartAt
    private var quickRestarts by brain::quickRestarts
    private var bounceRetryPending by brain::bounceRetryPending
    private var reconnectedAt by brain::reconnectedAt

    /** Re-read each time so changing the app in settings takes effect immediately. */
    private var cachedMusicPkg = ""
    private var cachedMusicPkgAt = 0L
    /** The music app to control. Cached for 10s - it's read on every playback event. */
    private val musicPkg: String
        get() {
            val now = SystemClock.elapsedRealtime()
            if (cachedMusicPkg.isEmpty() || now - cachedMusicPkgAt > 10_000) {
                cachedMusicPkg = prefs.musicPackage
                cachedMusicPkgAt = now
            }
            return cachedMusicPkg
        }

    private var ytm: MediaController? = null
    private var lastYtmState = -1

    // Diagnostics for the current drive
    private var pausesThisDrive by brain::pausesThisDrive
    private var resumesThisDrive by brain::resumesThisDrive
    private var lastNetworkLostAt = 0L
    private var lastBtDisconnectAt = 0L
    private var lastNotableAudio = ""
    private var lastInterruption = ""
    private var lastInterruptionAt = 0L
    private var pendingPauseRunnable: Runnable? = null
    private var briefInterruptions by brain::briefInterruptions
    /** Set when you pause from the car screen, so auto-resume doesn't fight you. */
    private var userPausedViaUi by brain::userPausedViaUi
    private var lastPauseClue by brain::lastPauseClue
    /** When the last pause with no clues was counted (0: none pending) - see [StartRules.selfRecovered]. */
    private var unexplainedPauseAt by brain::unexplainedPauseAt
    private var lastAutoResumeAt by brain::lastAutoResumeAt
    /** This drive's own auto-resume choice (a button in the car, or the app when your pauses look
     *  deliberate): on, off, or null = follow the setting. Cleared when a drive starts. */
    var resumeThisDrive: Boolean? by brain::resumeThisDrive
    var resumeOffThisDrive: Boolean
        get() = resumeThisDrive == false
        set(v) { resumeThisDrive = if (v) false else null }
    /** Will a pause be resumed right now? This drive's choice first, else the setting. */
    private val autoResumeNow get() = ResumeToggle.isOn(prefs.autoResume, resumeThisDrive)
    /** In the car right now (connected, or holding the drive through an Android Auto restart). */
    val inDrive get() = brain.inDrive
    /** Announce "Now playing ..." once music starts (when the song wasn't known before the greeting). */
    private var announceSongAfterStart by brain::announceSongAfterStart
    /** Our own speech can briefly pause the music; pauses before this time are attributed to it. */
    private var suppressPauseUntil by brain::suppressPauseUntil  // ignore stops we/the greeting cause until this time
    private val resumeTimes get() = brain.resumeTimes

    /** Bumped on every connect/disconnect so delayed greeting/start tasks from an old connection are ignored. */
    private val connectGen get() = brain.connectGen
    private var startRunnable: Runnable? = null
    private var resumeRunnable: Runnable? = null
    private var holdingSince by brain::holdingSince
    private var driveEnded by brain::driveEnded
    private var pausedAtDrop by brain::pausedAtDrop
    private var musicStartedThisDrive by brain::musicStartedThisDrive
    private var selfRecoveredAt by brain::selfRecoveredAt
    private var premiumHintGiven by brain::premiumHintGiven
    private var premiumResetTried by brain::premiumResetTried
    private var lastPlayingAt by brain::lastPlayingAt
    private var lastStopAt by brain::lastStopAt
    private val bounceTimes get() = brain.bounceTimes

    // ---------------------------------------------------------------- lifecycle

    override fun onListenerConnected() {
        super.onListenerConnected()
        DriveLog.init(this)
        prefs = Prefs(this)
        audio = getSystemService(AudioManager::class.java)
        sessions = getSystemService(MediaSessionManager::class.java)
        connectivity = getSystemService(ConnectivityManager::class.java)
        listenerComponent = ComponentName(this, DriveMonitorService::class.java)
        instance = this
        // The radio's song title is only fetched while a screen shows it (it costs a second connection).
        RadioPlayer.titleVisible = { DriveModeActivity.onScreen || com.daand.drivemusic.car.DriveMediaService.ownToken != null }

        DriveLog.log("Monitor started, controlling ${prefs.musicPackage} (Android ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.MODEL})")

        carConnection = CarConnection(this).also { it.type.observeForever(carObserver) }
        try {
            sessions.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, handler)
            onSessionsChanged(sessions.getActiveSessions(listenerComponent))
        } catch (e: SecurityException) {
            DriveLog.log("ERROR: no access to media sessions: ${e.message}")
        }
        audio.registerAudioPlaybackCallback(playbackConfigCallback, handler)
        connectivity.registerDefaultNetworkCallback(networkCallback, handler)
        handler.postDelayed(updateCheck, 60_000)
        ContextCompat.registerReceiver(
            this, btReceiver,
            IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            },
            // Not exported: only the system can deliver these, other apps can't send fake events.
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onListenerDisconnected() {
        DriveLog.log("Monitor stopped by the system - asking Android to restart it")
        cleanup()
        requestRebind(ComponentName(this, DriveMonitorService::class.java))
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        runCatching { musicBrowser?.disconnect() }
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        if (instance !== this) return
        // Stopped while a drive was on hold: wrap it up properly (else OBD keeps running and the app
        // keeps saying "reconnecting").
        if (holdingSince > 0) dispatch(Event.EndDrive("monitor stopped"))
        instance = null
        // The adapter belongs to the monitor. A rebind re-arms it with the new instance (ObdManager.start),
        // but a monitor that is really going away must not leave a polling thread behind - it would keep
        // waking the adapter with nobody listening.
        com.daand.drivemusic.obd.ObdManager.onLinked = null
        com.daand.drivemusic.obd.ObdManager.stop()
        cancelStart()
        cancelResume()
        cancelPendingPause()
        handler.removeCallbacksAndMessages(null)  // includes updateCheck and any delayed greeting/start
        timers.clear()
        carConnection?.type?.removeObserver(carObserver)
        carConnection = null
        runCatching { carCheckExecutor.shutdownNow() }
        runCatching { sessions.removeOnActiveSessionsChangedListener(sessionsListener) }
        runCatching { audio.unregisterAudioPlaybackCallback(playbackConfigCallback) }
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        runCatching { unregisterReceiver(btReceiver) }
        runCatching { unregisterReceiver(screenOffReceiver) }
        detachYtm()
    }

    // Notification access is only used to get permission to control media sessions.
    // We deliberately never read, store or log the content of any notification.
    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) {}
    override fun onNotificationRemoved(sbn: android.service.notification.StatusBarNotification?) {}

    /** Daily update check (the Updater skips it if checked recently, disabled, or driving). */
    private val updateCheck = object : Runnable {
        override fun run() {
            Updater.maybeCheckInBackground(this@DriveMonitorService, driving = carConnected)
            handler.postDelayed(this, 3 * 60 * 60 * 1000L)
        }
    }

    // ---------------------------------------------------------------- Android Auto

    private val carObserver = Observer<Int> { type -> onCarState(type) }

    /** Test hook: feeds a car connection state through exactly the same path as Android Auto does. */
    @androidx.annotation.VisibleForTesting
    fun simulateCarStateForTest(type: Int) {
        // A simulated monitor restart arms the flag; a normal simulated event is never a first event.
        val first = simulatedRestart
        simulatedRestart = false
        onCarState(type, firstOverride = first)
    }

    /**
     * Test hook: the ignition check decided the car is off (Android Auto still connected). Same path the
     * check takes, so the emulator can prove what happens to the radio.
     */
    @androidx.annotation.VisibleForTesting
    fun simulateIgnitionOffForTest() = dispatch(Event.IgnitionOff(DriveBrain.IGNITION_END_DRIVE_MS))

    /** Test hook: pretend the monitor just (re)started, so the next car state is its first event. */
    @androidx.annotation.VisibleForTesting
    fun simulateMonitorRestartForTest() {
        simulatedRestart = true
    }

    /** Set by [simulateMonitorRestartForTest], consumed by the next [simulateCarStateForTest]. */
    private var simulatedRestart = false

    /** Android Auto's own answer (androidx.car.app.connection, column CarConnectionState); null if it can't say. */
    private fun queryCarState(): Int? = runCatching {
        contentResolver.query(CarCheck.URI, arrayOf(CarCheck.COLUMN), null, null, null)?.use { c ->
            if (c.moveToNext()) c.getInt(c.getColumnIndexOrThrow(CarCheck.COLUMN)) else null
        }
    }.getOrNull()

    private val carCheckExecutor by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }

    private fun carStateName(type: Int) = when (type) {
        CarConnection.CONNECTION_TYPE_PROJECTION -> "Android Auto connected"
        CarConnection.CONNECTION_TYPE_NATIVE -> "Android Automotive"
        else -> "not connected"
    }

    private fun onCarState(type: Int, firstOverride: Boolean? = null) {
        val nowConnected = type == CarConnection.CONNECTION_TYPE_PROJECTION ||
            type == CarConnection.CONNECTION_TYPE_NATIVE
        dispatch(Event.CarState(nowConnected, carStateName(type), firstOverride))
    }

    // ------------------------------------------------- the brain's adapter: events in, commands out

    /** Delayed work the brain asked for: key -> what is posted (several only for [Command.After] without replace). */
    private val timers = HashMap<Tm, ArrayList<Runnable>>()

    /** Hands an event to the brain and does what it says, in order. */
    private fun dispatch(event: Event) {
        for (c in brain.on(event, SystemClock.elapsedRealtime())) execute(c)
    }

    private fun execute(c: Command) {
        when (c) {
            is Command.Log -> DriveLog.log(c.text)
            is Command.After -> {
                val list = timers.getOrPut(c.timer) { ArrayList() }
                if (c.replace) { list.forEach { handler.removeCallbacks(it) }; list.clear() }
                val r = object : Runnable {
                    override fun run() { timers[c.timer]?.remove(this); dispatch(Event.Timer(c.timer)) }
                }
                list.add(r)
                handler.postDelayed(r, c.ms)
            }
            is Command.Cancel -> timers.remove(c.timer)?.forEach { handler.removeCallbacks(it) }
            is Command.SetLastCarState -> prefs.lastCarState = c.value
            is Command.ObdCarScreen -> com.daand.drivemusic.obd.ObdManager.carScreenLostAt = if (c.connected) 0L else System.currentTimeMillis()
            Command.ClearUpdateMidDrive -> prefs.updateMidDriveAt = 0L
            Command.RadioWasOnOff -> prefs.radioWasOn = false
            Command.RadioWasOnFromPlayer -> prefs.radioWasOn = RadioPlayer.onOrJustLost()
            Command.RadioWasOnIfPlaying -> if (RadioPlayer.onOrJustLost()) prefs.radioWasOn = true
            is Command.RadioStop -> RadioPlayer.stop(c.why)
            Command.RadioPlayLast -> RadioPlayer.play(this, RadioPlayer.lastStation(this))
            Command.ResetDiagnostics -> { lastNotableAudio = ""; stopVoice = null }
            Command.LogEnvironment -> logEnvironment()
            Command.ParkingClear -> Parking.clear(this)
            Command.ParkingRememberDropSpot -> Parking.rememberDropSpot(this)
            Command.ParkingForgetDropSpot -> Parking.forgetDropSpot()
            Command.NewDriveUpdates -> DriveUpdates.newDrive()
            Command.MarkDataStart -> driveDataStart = appBytes()
            Command.ClearAdapterReminder -> com.daand.drivemusic.obd.AdapterReminder.clear(this)
            Command.StartObd -> startObd()
            Command.ApplyConnectVolume -> applyConnectVolume()
            Command.AskCarState -> carCheckExecutor.execute {
                val type = queryCarState()
                handler.post {
                    if (type != null && CarCheck.isConnected(type)) dispatch(Event.CarCheckAnswer(true, carStateName(type)))
                }
            }
            is Command.OpenDriveMode -> openDriveModeScreen(c.afterScreenOff, c.gen)
            Command.PostDriveModeNotification -> postDriveModeNotification()
            Command.CancelDriveModeNotification -> getSystemService(NotificationManager::class.java).cancel(DRIVE_MODE_NOTIFICATION)
            Command.CloseDriveMode -> DriveModeActivity.closeBecauseDriveEnded()
            Command.BriefingEnd -> Briefing.endNow(this)
            Command.UpdatePromptCancel -> UpdatePrompt.cancel(this)
            Command.DisconnectMusicBrowser -> { runCatching { musicBrowser?.disconnect() }; musicBrowser = null }
            Command.CancelOwnSpeechCheck -> handler.removeCallbacks(ownSpeechCheck)
            is Command.WrapUp -> wrapUp(c)
            is Command.VoiceStop -> Voice.stop(c.why)
            is Command.WelcomeCancel -> WelcomeAnnouncer.cancel(c.why)
            is Command.Welcome -> WelcomeAnnouncer.run(this, c.song?.handle as GreetingText.Song?) {
                dispatch(Event.WelcomeDone(c.gen, c.pausedForWelcome, c.other))
            }
            Command.PauseMusic -> (ytm?.takeIf { isMusic(it) } ?: findYtm())?.transportControls?.pause()
            Command.PauseMusicFresh -> findYtm()?.transportControls?.pause()
            Command.PlayMusicController -> musicController()?.transportControls?.play()
            is Command.BeginStart -> beginStart(c.reason, c.delayMs, c.requireCar)
            Command.CancelStart -> cancelStart()
            Command.CancelResume -> cancelResume()
            Command.CancelPendingPause -> cancelPendingPause()
            Command.CheckDriveUpdates -> {
                val gen = connectGen
                if (prefs.updatesWeather || prefs.updatesNews || prefs.followActive) {
                    Thread {
                        val found = try { DriveUpdates.check(this@DriveMonitorService) } catch (e: Throwable) {
                            DriveLog.log("UPDATE CHECK: failed (${e.javaClass.simpleName}: ${e.message})"); null
                        }
                        if (found != null) handler.post { deliverUpdate(found, gen, attempt = 0) }
                    }.start()
                }
            }
            Command.LogMusicStatus -> quietly("the music status line") { DriveLog.log(MusicStatus.line(musicFacts())) }
        }
    }

    /** What `endDrive` does after its log line: the parts that are all Android. */
    private fun wrapUp(c: Command.WrapUp) {
        Rdw.checkIfDue(this)   // APK date / recalls, at most once a week (only the plate is sent)
        val tripLine = com.daand.drivemusic.obd.ObdManager.trip.summary(dutch = false).takeIf { it.isNotEmpty() }?.let { "\nCar: $it" } ?: ""
        prefs.lastDrive = java.text.SimpleDateFormat("EEE d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date()) +
            " - ${c.mins} min, ${c.pauses} pause(s), ${c.resumes} auto-resume(s)" +
            (if (c.lastPauseClue.isNotEmpty()) "\nLast pause: ${c.lastPauseClue}" else "") + tripLine
        Parking.captureAtDrop(this)
        if (driveDataStart >= 0) {
            val used = appBytes() - driveDataStart
            if (used >= 0) DriveLog.log("Data used by Bijrijder this drive: ${used / 1024} KB")
            driveDataStart = -1
        }
        News.clearCache()  // free the memory until the next drive
        val adapterUsed = com.daand.drivemusic.obd.ObdManager.connectedThisDrive
        // For the battery log: when the car was parked, and (until you answer) the adapter state is unknown.
        prefs.lastDriveEndAt = System.currentTimeMillis()
        prefs.adapterWhileParked = com.daand.drivemusic.obd.BatteryLog.ADAPTER_UNKNOWN
        com.daand.drivemusic.obd.ObdManager.stop()
        if (com.daand.drivemusic.obd.AdapterReminder.shouldRemind(prefs.obdUnplugReminder, adapterUsed))
            com.daand.drivemusic.obd.AdapterReminder.post(this)
    }

    /** Called by [DriveModeActivity] when it comes to the front: you've seen it, so stop pushing it. */
    fun noteDriveModeOnScreen() { dispatch(Event.DriveModeOnScreen) }

    /** Mobile/Wi-Fi bytes this app sent + received (Android's own count), or -1 if unavailable. */
    private var driveDataStart = -1L
    private fun appBytes(): Long {
        val uid = android.os.Process.myUid()
        val rx = android.net.TrafficStats.getUidRxBytes(uid)
        val tx = android.net.TrafficStats.getUidTxBytes(uid)
        return if (rx < 0 || tx < 0) -1 else rx + tx
    }

    // ---------------------------------------------------------------- car health (OBD)

    /**
     * Something about the car worth saying. Never over a call or the Assistant; urgent ones
     * (overheating, check-engine light) retry every 15 s, others every 2 min, for a while.
     */
    private fun onCarAlert(alert: com.daand.drivemusic.obd.CarAlerts.Alert, gen: Int, attempt: Int) {
        if (gen != connectGen) return
        if (!carConnected) {
            // Android Auto dropped out for a moment (restart / radio reboot): keep it until it's back.
            if (holdingSince > 0 && attempt < 40) handler.postDelayed({ onCarAlert(alert, gen, attempt + 1) }, 3_000L)
            else DriveLog.log("OBD: '${alert.kind}' not said - the drive ended")
            return
        }
        if (alert.kind == com.daand.drivemusic.obd.CarAlerts.Kind.ENGINE_WARM && !prefs.obdWarmup) return
        // Waited behind the greeting and you've started meanwhile: "start the engine" would be nonsense.
        if (alert.kind == com.daand.drivemusic.obd.CarAlerts.Kind.BATTERY_CHECK_READY &&
            com.daand.drivemusic.obd.ObdManager.live()?.engineRunning == true) { DriveLog.log("OBD: battery check prompt skipped - the engine is already running"); return }
        if (alert.kind == com.daand.drivemusic.obd.CarAlerts.Kind.LOW_FUEL && !prefs.obdFuel) return
        if (alert.kind == com.daand.drivemusic.obd.CarAlerts.Kind.READY_TO_DRIVE && prefs.obdReadySeconds == 0) return
        val blocker = resumeBlocker() ?: if (WelcomeAnnouncer.isBusy || UpdatePrompt.question != null) "something else is speaking" else null
        // "Ready to drive" waits for the greeting to finish (a few seconds), then says it - or, if the
        // moment has passed (~45 s of waiting), not at all.
        if (blocker != null) {
            // "Ready to drive" stays useful until you drive off - even after a long greeting (the butler's
            // can take ~50 s): say it right after, unless the car is already moving.
            val moving = (com.daand.drivemusic.obd.ObdManager.live()?.speedKmh ?: 0) > 5
            when {
                alert.timely && moving -> DriveLog.log("OBD: '${alert.kind}' skipped - you're already driving")
                alert.timely && attempt < 60 -> handler.postDelayed({ onCarAlert(alert, gen, attempt + 1) }, 3_000L)
                alert.timely -> DriveLog.log("OBD: '${alert.kind}' no longer useful - skipped")
                attempt < 20 -> handler.postDelayed({ onCarAlert(alert, gen, attempt + 1) }, if (alert.urgent) 15_000L else 120_000L)
            }
            return
        }
        val text = com.daand.drivemusic.obd.CarAlerts.message(alert, prefs.greetingDutch, prefs.butler)
        DriveLog.log("OBD: \"$text\"")
        ownSpeechStarts()
        suppressPauseUntil = SystemClock.elapsedRealtime() + 60_000L
        if (alert.urgent) {
            val token = Briefing.start(this, if (prefs.greetingDutch) "Auto" else "Car", text)
            safeSpeak(text) { Briefing.end(this, token); ownSpeechDone("car alert") }
        } else safeSpeak(text) { ownSpeechDone("car alert") }
    }

    // ---------------------------------------------------------------- updates during the drive

    private fun musicFacts(): MusicStatus.Facts {
        val c = ytm?.takeIf { isMusic(it) } ?: findYtm()
        val now = SystemClock.elapsedRealtime()
        val recentResumes = resumeTimes.count { now - it <= RESUME_WINDOW_MS }
        return MusicStatus.Facts(
            radio = RadioPlayer.station?.name?.takeIf { RadioPlayer.on },
            ytState = stateName(c?.playbackState?.state ?: PlaybackState.STATE_NONE),
            song = currentSong()?.let { "${it.title} - ${it.artist}".trimEnd(' ', '-') },
            youPaused = userPausedViaUi,
            autoResumeSetting = prefs.autoResume,
            autoResumeThisDrive = resumeThisDrive,
            resumePending = resumeRunnable != null || startRunnable != null || bounceReplayPending,
            checkingStop = pendingPauseRunnable != null,
            resumeLimitReached = recentResumes >= RESUME_MAX_IN_WINDOW,
            otherSound = activeUsages().takeIf { it.isNotEmpty() }?.joinToString { usageName(it) },
            carScreenGone = !carConnected && holdingSince > 0,
        )
    }

    /**
     * Delivers an update over the (ducked) music - never over a call, the Assistant or the greeting.
     * Butler-polite: asks first ("I do apologise, sir, but there is an update"), with green / red
     * buttons; red = skip it, green or no answer = read it.
     */
    private fun deliverUpdate(found: DriveUpdates.Found, gen: Int, attempt: Int) {
        if (!carConnected || gen != connectGen) return
        val blocker = resumeBlocker() ?: if (WelcomeAnnouncer.isBusy || UpdatePrompt.question != null) "something else is speaking" else null
        if (blocker != null) {
            if (attempt < 5) {
                DriveLog.log("UPDATE: waiting - $blocker")
                handler.postDelayed({ deliverUpdate(found, gen, attempt + 1) }, 2 * 60 * 1000L)
            } else DriveLog.log("UPDATE: dropped - $blocker for too long")
            return
        }
        val dutch = prefs.greetingDutch
        val butler = prefs.butler
        ownSpeechStarts()
        suppressPauseUntil = SystemClock.elapsedRealtime() + 90_000L  // a brief duck/pause isn't "a pause"
        if (!prefs.askBeforeUpdates) {
            speakUpdate(DriveUpdates.compose(found.weather, found.news, dutch, butler, prefs.greetingName,
                followed = found.followed, source = found.source)!!, found.title(dutch))
            return
        }
        val question = DriveUpdates.askLine(dutch, butler, followedOnly = found.followed != null && found.news == null && found.weather.isEmpty())
        DriveLog.log("UPDATE: asking - \"$question\"")
        UpdatePrompt.open(this, found.title(dutch), question)
        safeSpeak(question) {
            UpdatePrompt.awaitAnswer(this) { yes ->
                if (!carConnected || gen != connectGen) return@awaitAnswer
                if (yes) speakUpdate(DriveUpdates.compose(found.weather, found.news, dutch, butler, prefs.greetingName, withIntro = false,
                    followed = found.followed, source = found.source)!!, found.title(dutch))
                else safeSpeak(DriveUpdates.declinedLine(dutch, butler)) { ownSpeechDone("update") }
            }
        }
    }

    /**
     * Something you asked for after the music started (the weather forecast): said over the music,
     * which dips while it talks - not counted as a pause, and put back if the music app stopped for it.
     * Waits its turn if the voice is busy (e.g. "Now playing").
     */
    fun sayOverMusic(text: String, title: String, what: String, waited: Int = 0) {
        if (!carConnected) return
        if (Voice.speaking && waited < 40) { handler.postDelayed({ sayOverMusic(text, title, what, waited + 1) }, 500); return }
        ownSpeechStarts()
        // Just after the start YouTube Music may be in one of its own brief stops: it was meant to be
        // playing, so put it back after the forecast all the same.
        if (firstStartAt > 0 && SystemClock.elapsedRealtime() - firstStartAt < StartRules.SETTLE_WINDOW_MS) playingBeforeOwnSpeech = true
        suppressPauseUntil = SystemClock.elapsedRealtime() + 90_000L
        val token = Briefing.start(this, title, text)
        safeSpeak(text) {
            Briefing.end(this, token)
            handler.post { ownSpeechDone(what) }
        }
    }

    private fun speakUpdate(text: String, title: String) {
        DriveLog.log("UPDATE: \"$text\"")
        val token = Briefing.start(this, title, text)
        safeSpeak(text) {
            Briefing.end(this, token)
            ownSpeechDone("update")
        }
    }

    /**
     * Our own speech is over. While it ran, stops were ignored (a duck or a short pause is ours, not an
     * interruption) - but the music app sometimes stays stopped afterwards (seen on real drives right
     * after "Now playing" and "Ready to drive"). So look once more: if the music the app started is
     * still not playing, treat that like any other stop (grace, then auto-resume).
     */
    /** The music was playing when we started talking - only then may [checkAfterOwnSpeech] put it back. */
    private var playingBeforeOwnSpeech = false
    private fun ownSpeechStarts() { playingBeforeOwnSpeech = isPlaying() }

    /** When our own voice last finished while the music had been playing (0 = not since): see [onConfirmedPause]. */
    private var ownSpeechEndedAt = 0L

    private fun ownSpeechDone(what: String) {
        suppressPauseUntil = 0L
        ownSpeechEndedAt = if (playingBeforeOwnSpeech) SystemClock.elapsedRealtime() else 0L
        postOwnSpeechCheck(what, 1_500L)
    }

    /**
     * One pending check at a time, and it can be cancelled: three speeches in a drive used to leave
     * three timers behind, and nothing could take them away when the drive ended.
     */
    @Volatile private var ownSpeechWhat = ""
    @Volatile private var ownSpeechGen = 0
    private val ownSpeechCheck = Runnable { checkAfterOwnSpeech(ownSpeechWhat, ownSpeechGen) }

    private fun postOwnSpeechCheck(what: String, delayMs: Long) {
        ownSpeechWhat = what
        ownSpeechGen = connectGen
        handler.removeCallbacks(ownSpeechCheck)
        handler.postDelayed(ownSpeechCheck, delayMs)
    }

    private fun checkAfterOwnSpeech(what: String, gen: Int) {
        if (!carConnected || gen != connectGen || !musicStartedThisDrive || userPausedViaUi) return
        // Paused (by you, or never playing) before we started talking: not ours to restart.
        if (!playingBeforeOwnSpeech) return
        if (SystemClock.elapsedRealtime() < suppressPauseUntil) return   // something else is speaking now
        if (pendingPauseRunnable != null || resumeRunnable != null || startRunnable != null) return
        val state = (ytm?.takeIf { isMusic(it) } ?: findYtm())?.playbackState?.state ?: return
        if (state == PlaybackState.STATE_PAUSED || state == PlaybackState.STATE_STOPPED || state == PlaybackState.STATE_ERROR) {
            // It stopped while the app itself was talking - almost always the stop YouTube Music makes
            // ~1 s after every start (normally caught by the start bounce, but stops are ignored while
            // we speak). That is never you pausing: back on in 1.5 s, not counted. Real drive (11:17):
            // counted as "PAUSE #1, no clues" and 28 s of silence before it came back.
            DriveLog.log("Music stopped while we were speaking ($what) - putting it back on (not counted)")
            scheduleResume(1_500L)
        }
    }

    /** Speaks over ducked music; [then] always runs, even if speech fails. */
    private fun safeSpeak(text: String, then: () -> Unit) {
        try {
            Greeter(this).speak(text, prefs.greetingDutch, pauseOthers = false) { then() }
        } catch (e: Exception) {
            DriveLog.log("UPDATE: couldn't speak (${e.message})")
            then()
        }
    }

    // ---------------------------------------------------------------- start music

    /** Opens YouTube Music and presses play, retrying until it is really playing. */
    fun startMusic(reason: String, delayMs: Long = 0L, requireCar: Boolean = true) =
        dispatch(Event.StartMusic(reason, delayMs, requireCar))

    /** The start loop itself (the brain decided to start: see [DriveBrain] startMusic). */
    private fun beginStart(reason: String, delayMs: Long, requireCar: Boolean) {
        var tick = 0
        var playSentAtTick = -10
        val r = object : Runnable {
            override fun run() {
                if (requireCar && !carConnected) { startRunnable = null; return }
                val c = ytm?.takeIf { isMusic(it) } ?: findYtm()?.also { attachYtm(it) }
                val state = c?.playbackState?.state
                when {
                    state == PlaybackState.STATE_PLAYING -> {
                        DriveLog.log("START: success - YouTube Music is playing (after ~${tick * START_TICK_MS / 1000}s)")
                        startRunnable = null
                        onMusicStarted()
                        return
                    }
                    c != null && (state == PlaybackState.STATE_BUFFERING || state == PlaybackState.STATE_CONNECTING) &&
                        tick - playSentAtTick < 4 -> {
                        DriveLog.log("START: buffering... (waiting for network)")
                    }
                    c != null -> {
                        if (tick >= 6 && tick % 3 == 0) {
                            // Plain play() did nothing (empty queue?). Ask it to play "anything".
                            DriveLog.log("START: play() didn't work, sending playFromSearch(\"\") (state=${stateName(state)})")
                            c.transportControls.playFromSearch("", null)
                        } else if (StartRules.premiumReset(state == PlaybackState.STATE_ERROR, premiumResetTried,
                                c.playbackState?.errorMessage?.toString())) {
                            // Drives that started from YouTube Music's "needs Premium" error stopped every few
                            // seconds (24 Nov 12:15, 18:15, 20:28); drives that started from STOPPED played on
                            // (20:47: 35 min, no stops). So from that error: stop first, then play - logged, to compare.
                            premiumResetTried = true
                            DriveLog.log("START: YouTube Music is in its 'needs Premium' error - stopping it first, then play (test)")
                            c.transportControls.stop()
                            // Only if this start is still the one running: the car may have gone, or you
                            // may have pressed pause or picked the radio in these 0.7 s.
                            val self = this
                            handler.postDelayed({
                                if (startRunnable === self && (!requireCar || carConnected)) quietly("pressing play after stop") { c.transportControls.play() }
                            }, 700L)
                        } else {
                            DriveLog.log("START: pressing play (state=${stateName(state)})")
                            c.transportControls.play()
                        }
                        playSentAtTick = tick
                    }
                    // No player yet. Wake it without its screen first; only open the app if that fails.
                    tick == 0 -> { if (!wakeMusicQuietly()) { DriveLog.log("START: no YouTube Music session yet - sending media PLAY key"); sendPlayKey() } }
                    tick == 2 || tick == 6 -> {
                        // A PLAY key wakes YouTube Music without its screen (sent to it directly, see sendPlayKey).
                        DriveLog.log("START: no YouTube Music session yet - sending media PLAY key")
                        sendPlayKey()
                    }
                    tick == 4 || tick == 9 -> launchYtm()
                    else -> DriveLog.log("START: waiting for YouTube Music to be ready...")
                }
                tick++
                if (tick >= START_MAX_TICKS) {
                    DriveLog.log("START: FAILED - YouTube Music not playing after ${START_MAX_TICKS * START_TICK_MS / 1000}s (state=${stateName(ytm?.playbackState?.state)})")
                    if (System.currentTimeMillis() - prefs.lastMusicChangeAt < 7 * 24 * 3600_000L) {
                        DriveLog.log("START: the music app was updated/changed recently - that may have changed how it starts; send this log")
                    }
                    logStartDiagnosis()
                    startRunnable = null
                    // Started by the app (not your play button): rather the radio than silence.
                    if (prefs.radioFallback && !RadioPlayer.on && carConnected && "play" !in reason && "manual" !in reason) {
                        val st = RadioPlayer.lastStation(this@DriveMonitorService)
                        DriveLog.log("START: YouTube Music won't start - playing the radio instead (${st.name})")
                        RadioPlayer.play(this@DriveMonitorService, st)
                    }
                } else {
                    handler.postDelayed(this, START_TICK_MS)
                }
            }
        }
        startRunnable = r
        handler.postDelayed(r, delayMs)
    }

    /** Called once when a start attempt succeeds: announces the song if the greeting couldn't. */
    private fun onMusicStarted() {
        if (!announceSongAfterStart) return
        announceSongAfterStart = false
        val gen = connectGen
        // Give the player a moment to publish the track info, then announce it.
        var waits = 0
        handler.postDelayed(object : Runnable { override fun run() {
            // The forecast you just said yes to may be talking: announce the song after it.
            if (Voice.speaking && waits++ < 40) { handler.postDelayed(this, 500); return }
            val song = currentSong()
            if (song != null && carConnected && gen == connectGen) {
                suppressPauseUntil = SystemClock.elapsedRealtime() + 15_000
                playingBeforeOwnSpeech = true   // the music has just started: this is what we announce
                postOwnSpeechCheck("song announcement", 16_000L)   // fallback, if "done" never comes
                SongAnnouncer.announce(this@DriveMonitorService, song, prefs.greetingDutch) {
                    handler.post { if (gen == connectGen) ownSpeechDone("song announcement") }
                }
            }
        } }, 2_500)
    }

    private fun cancelStart() {
        startRunnable?.let { handler.removeCallbacks(it) }
        startRunnable = null
    }

    /**
     * Wakes the music app without showing it, the way Android Auto does: connecting to its media
     * browser service starts the app in the background and makes it publish its player, which we then
     * press play on. Its screen doesn't come up, so Drive Mode stays where it is.
     */
    private var musicBrowser: android.media.browse.MediaBrowser? = null
    private fun wakeMusicQuietly(): Boolean {
        val svc = packageManager.queryIntentServices(
            Intent("android.media.browse.MediaBrowserService").setPackage(musicPkg), 0
        ).firstOrNull()?.serviceInfo ?: return false
        runCatching { musicBrowser?.disconnect() }
        return try {
            val b = android.media.browse.MediaBrowser(this, ComponentName(svc.packageName, svc.name),
                object : android.media.browse.MediaBrowser.ConnectionCallback() {
                    override fun onConnected() { DriveLog.log("START: music app woken in the background") }
                    override fun onConnectionFailed() { DriveLog.log("START: music app didn't let us connect (it may still have started)") }
                }, null)
            musicBrowser = b
            b.connect()
            DriveLog.log("START: waking the music app in the background (no screen)")
            true
        } catch (e: Exception) {
            DriveLog.log("START: couldn't wake the music app in the background (${e.javaClass.simpleName})")
            false
        }
    }

    /** Last resort: open the music app's screen. Drive Mode, if it was up, is put straight back on top. */
    private fun launchYtm() {
        val intent = packageManager.getLaunchIntentForPackage(musicPkg)
        if (intent == null) {
            DriveLog.log("START: music app $musicPkg is not installed! Pick the right app in Bijrijder settings.")
            return
        }
        try {
            val driveModeUp = DriveModeActivity.onScreen
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            DriveLog.log("START: asked Android to open YouTube Music")
            if (driveModeUp) {
                // Same moment, while we're still on screen (which is what allows it): Drive Mode back on top.
                startActivity(Intent(this, DriveModeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                DriveLog.log("START: Drive Mode kept in front of YouTube Music")
            }
        } catch (e: Exception) {
            DriveLog.log("START: could not open YouTube Music: ${e.message}")
        }
    }

    /**
     * PLAY for YouTube Music while it has no player yet. Sent to YouTube Music's own media-button
     * receiver: Android's general media key goes to whichever app played last - and since the radio
     * that's Bijrijder itself, so YouTube Music never woke (18 Nov 16:09, 18:07, 18:21). Android's
     * route is only the last resort, when the music app has no such receiver.
     */
    private fun sendPlayKey(viaAndroid: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        val receivers = try {
            packageManager.queryBroadcastReceivers(Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(musicPkg), 0)
        } catch (e: Exception) { emptyList() }
        if (receivers.isNotEmpty() && !viaAndroid) {
            val r = receivers.first().activityInfo
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                sendBroadcast(Intent(Intent.ACTION_MEDIA_BUTTON).setClassName(r.packageName, r.name)
                    .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(now, now, action, KeyEvent.KEYCODE_MEDIA_PLAY, 0)))
            }
            DriveLog.log("START: PLAY sent to YouTube Music itself")
            return
        }
        if (receivers.isEmpty()) DriveLog.log("START: YouTube Music has no media button receiver - using Android's media key")
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
    }

    // ---------------------------------------------------------------- media sessions

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        onSessionsChanged(list ?: emptyList())
    }

    private fun onSessionsChanged(list: List<MediaController>) {
        if (carConnected) {
            // Only note other apps that are actually playing (ignore idle sessions like VLC sitting at NONE).
            val others = list.filter { it.packageName != musicPkg && it.packageName != packageName && it.playbackState?.state == PlaybackState.STATE_PLAYING }
            if (others.isNotEmpty()) DriveLog.log("Other media playing: " + others.joinToString { it.packageName })
        }
        val found = list.firstOrNull { isMusic(it) }
        if (found == null) {
            if (ytm != null) {
                DriveLog.log("YouTube Music media session closed")
                detachYtm()
            }
        } else if (ytm?.sessionToken != found.sessionToken) {
            attachYtm(found)
        }
    }

    // ---- media controls (used by the car screen) ----
    /** Is this YouTube Music's session? (Never Bijrijder's own car-media mirror.) */
    private fun isMusic(c: MediaController) =
        c.packageName == musicPkg && c.sessionToken != com.daand.drivemusic.car.DriveMediaService.ownToken

    /** YouTube Music's controller (also used by the car media screen to mirror and control it). */
    internal fun musicController(): MediaController? =
        ytm?.takeIf { isMusic(it) } ?: findYtm()

    fun isPlaying(): Boolean = musicController()?.playbackState?.state == PlaybackState.STATE_PLAYING

    fun skipNext() {
        Voice.stop("you pressed next")
        userPausedViaUi = false
        musicController()?.transportControls?.skipToNext()
        DriveLog.log("Car screen: next track")
    }

    fun skipPrevious() {
        Voice.stop("you pressed previous")
        userPausedViaUi = false
        musicController()?.transportControls?.skipToPrevious()
        DriveLog.log("Car screen: previous track")
    }

    /**
     * Thumbs up / down for the song playing, the way YouTube Music offers it in Android Auto (its own
     * custom actions); else a thumb rating. Down also skips it. False when the music app offers neither.
     */
    fun rate(up: Boolean, where: String): Boolean {
        val c = musicController() ?: return false
        val actions = c.playbackState?.customActions.orEmpty()
        fun matches(a: android.media.session.PlaybackState.CustomAction): Boolean {
            val k = (a.action + " " + a.name).lowercase()
            val down = "down" in k || "dislike" in k
            return if (up) !down && ("thumb" in k || "like" in k) else down
        }
        val custom = actions.firstOrNull { matches(it) }
        val ok = when {
            custom != null -> runCatching { c.transportControls.sendCustomAction(custom, null) }.isSuccess
            c.ratingType == android.media.Rating.RATING_THUMB_UP_DOWN ->
                runCatching { c.transportControls.setRating(android.media.Rating.newThumbRating(up)) }.isSuccess
            else -> false
        }
        DriveLog.log("$where: ${if (up) "like" else "dislike"} - " + when {
            custom != null -> "sent '${custom.name}'"
            ok -> "sent as a rating"
            else -> "the music app offers no like button (it offers: ${actions.joinToString { it.name.toString() }.ifEmpty { "nothing" }})"
        })
        if (!up && ok) {
            // YouTube Music usually skips a disliked song itself; only skip if it's still on.
            val before = currentSong()?.title
            handler.postDelayed({ if (before != null && currentSong()?.title == before) skipNext() }, 1_500)
        }
        return ok
    }

    /** Toggle play/pause from the car screen. A pause here won't be auto-resumed. */
    /** Pause pressed on a car screen: you meant it, so auto-resume leaves it alone. */
    fun pauseByUser(where: String, stopVoice: Boolean = true) {
        if (stopVoice) Voice.stop("you pressed pause")
        userPausedViaUi = true
        musicController()?.transportControls?.pause()
        DriveLog.log("$where: pause (you asked - won't auto-resume)")
    }

    /** Play pressed on a car screen. */
    fun playByUser(where: String) {
        userPausedViaUi = false
        val c = musicController()
        // An empty player (state NONE: YouTube Music closed in the background) ignores a plain play - 26 Nov
        // 12:18, two taps and nothing. The full start opens it and retries until it really plays.
        if (c == null || StartRules.needsFullStart(c.playbackState?.state)) startMusic("$where play", requireCar = false)
        else c.transportControls.play()
        DriveLog.log("$where: play")
    }

    fun playPause() {
        Voice.stop("you pressed play")
        val c = musicController()
        if (c == null) { startMusic("car screen play", requireCar = false); return }
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) {
            userPausedViaUi = true
            c.transportControls.pause()
            DriveLog.log("Car screen: pause (you asked - won't auto-resume)")
        } else {
            userPausedViaUi = false
            c.transportControls.play()
            DriveLog.log("Car screen: play")
        }
    }

    /** Fires a full-screen-intent notification that opens Drive Mode on the phone when the car
     *  connects. No overlay permission needed - the system launches it (or shows a heads-up to tap). */
    private fun openDriveModeScreen(afterScreenOff: Boolean, gen: Int) {
        // One line per attempt, and it says which attempt it is. The connect line used to be written by
        // the notification path only, so going straight to the screen first left the log without it.
        DriveLog.log((if (afterScreenOff) "Drive Mode: opening after the screen went off" else "Drive Mode: opening on connect") +
            if (CompanionLink.supported(this)) (if (CompanionLink.linked(this)) " (linked device: may open by itself)" else " (not linked: a banner if the phone is in use)") else "")
        // Straight onto the screen where Android allows it; Android doesn't say when it refuses, so look
        // a moment later and fall back to the full-screen notification (which it always allows to try).
        val opened = runCatching {
            startActivity(Intent(this, DriveModeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }.isSuccess
        execute(Command.After(Tm.DriveModeCheck(gen, opened), if (opened) 1_200L else 0L, replace = false))
    }

    private fun postDriveModeNotification() {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            // Silent: it still pops up (high importance is what allows that), but no ding in the car -
            // which also used to show up in the log as a "notification sound" pause clue.
            // Channel sound can't be changed once created, hence the new channel id.
            nm.deleteNotificationChannel("drivemode")
            nm.createNotificationChannel(
                NotificationChannel(DRIVE_MODE_CHANNEL, "Drive Mode", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
            )
            val intent = Intent(this, DriveModeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pi = PendingIntent.getActivity(
                this, 7, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val n = Notification.Builder(this, DRIVE_MODE_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_note)
                .setContentTitle("Drive Mode")
                .setContentText("Tap to open the big controls")
                .setCategory(Notification.CATEGORY_NAVIGATION)
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true)
                .setAutoCancel(true)
                .build()
            if (!nm.areNotificationsEnabled()) {
                DriveLog.log("Drive Mode: can't open - notifications are off for Bijrijder (allow them in the app checklist)")
                return
            }
            // Android only fires a full-screen pop-up for a NEW notification, never for an update.
            // If last drive's banner is still in the shade, remove it first so this one is new.
            nm.cancel(DRIVE_MODE_NOTIFICATION)
            nm.notify(DRIVE_MODE_NOTIFICATION, n)
            // No "opening on connect" here any more: openDriveMode() already said it, once per attempt.
            val fullScreenOk = android.os.Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()
            if (!fullScreenOk) DriveLog.log(
                "Drive Mode: shown as a tap notification - allow 'full-screen notifications' to make it pop up by itself")
        } catch (e: Exception) {
            DriveLog.log("Drive Mode: could not open (${e.message})")
        }
    }

    /**
     * The phone is in your hand or on with the screen lit when the car connects: Android shows a banner
     * instead of letting the app take the screen. When the screen goes off (phone back in the holder,
     * which is moments later) that restriction lifts - so try once more then, and then leave it alone.
     */
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF) return
            dispatch(Event.ScreenOff)
        }
    }

    /** Connects the OBD adapter for this drive (if set up). Safe to call again: a running one is left alone. */
    fun startObd() {
        // The adapter powers on with the ignition, usually before Android Auto announces itself. Either
        // one is enough to bring Drive Mode up - offerDriveMode() makes sure it only happens once.
        com.daand.drivemusic.obd.ObdManager.onLinked = {
            handler.post { dispatch(Event.AdapterLinked) }
        }
        com.daand.drivemusic.obd.ObdManager.start(this) { alert -> handler.post { onCarAlert(alert, connectGen, 0) } }
    }

    /** The adapter was chosen / OBD switched on while driving: connect now instead of next drive. */
    fun startObdIfDriving() {
        if (carConnected || holdingSince > 0) { DriveLog.log("OBD: set up during a drive - connecting now"); startObd() }
    }

    /** The song YouTube Music has loaded (playing or queued), if it tells us. */
    fun currentSong(): GreetingText.Song? {
        val md = (ytm?.takeIf { isMusic(it) } ?: findYtm())?.metadata ?: return null
        val title = md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
            ?: md.getString(android.media.MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: return null
        val artist = md.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(android.media.MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
        val t = GreetingText.cleanMeta(title)
        if (t.isBlank()) return null
        return GreetingText.songFromMeta(t, GreetingText.cleanMeta(artist).removeSuffix(" - Topic"))
    }

    /** Where the current song is, if the music app says (see [SongProgress]). */
    fun songProgress(): SongProgress? = runCatching { SongProgress.of(ytm?.takeIf { isMusic(it) } ?: findYtm()) }.getOrNull()

    /** The current song's cover, if the music app gives one (see [CoverArt]). */
    fun currentArt(): android.graphics.Bitmap? {
        val md = (ytm?.takeIf { isMusic(it) } ?: findYtm())?.metadata
        val song = md?.let { (it.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) ?: "") + "|" + (it.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST) ?: "") }
        return coverCache.get(song?.takeIf { it != "|" }) { CoverArt.from(md) }
    }
    private val coverCache = CoverArt.Cache()

    /**
     * YouTube Music never showed up: which players Android does list, and the app's own state - so a
     * log tells "not running / stopped / switched off" apart from "running but we don't see it".
     */
    private fun logStartDiagnosis() {
        val seen = try { sessions.getActiveSessions(listenerComponent).map { it.packageName }.distinct() } catch (e: SecurityException) { null }
        val app = try { packageManager.getApplicationInfo(musicPkg, 0) } catch (e: Exception) { null }
        DriveLog.log("START: diagnosis - players Android lists: " + (seen?.joinToString().takeUnless { it.isNullOrEmpty() } ?: if (seen == null) "none visible (notification access off?)" else "none") +
            "; $musicPkg " + when {
                app == null -> "not installed"
                !app.enabled -> "switched off (disabled)"
                app.flags and android.content.pm.ApplicationInfo.FLAG_STOPPED != 0 -> "force-stopped (open it once by hand)"
                else -> "installed and allowed to run"
            })
    }

    private fun findYtm(): MediaController? = try {
        sessions.getActiveSessions(listenerComponent)
            .firstOrNull { isMusic(it) }
    } catch (e: SecurityException) {
        null
    }

    private fun attachYtm(c: MediaController) {
        detachYtm()
        ytm = c
        lastYtmState = c.playbackState?.state ?: -1
        c.registerCallback(ytmCallback, handler)
        DriveLog.log("Watching YouTube Music (state=${stateName(lastYtmState)})")
    }

    private fun detachYtm() {
        ytm?.unregisterCallback(ytmCallback)
        ytm = null
        lastYtmState = -1
    }

    private val ytmCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: android.media.MediaMetadata?) { DriveModeActivity.mediaChanged() }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            val s = state?.state ?: return
            val prev = lastYtmState
            if (s == prev) return
            DriveModeActivity.mediaChanged()
            lastYtmState = s
            if (s == PlaybackState.STATE_PLAYING && startRunnable != null) {
                // Finish the start routine the moment music plays, so it can never
                // "fight" a pause that happens right after (pause handling deals with that).
                DriveLog.log("START: success - YouTube Music is playing")
                // A fresh start gets one quick retry; the retry itself must not hand out another one,
                // or something that keeps stopping the music (or you) would be fought forever.
                lastStartedAt = SystemClock.elapsedRealtime()
                if (firstStartAt == 0L) firstStartAt = lastStartedAt
                if (bounceRetryPending) bounceRetryPending = false else bounceRetried = false
                cancelStart()
                onMusicStarted()
            }
            if (!carConnected) return
            if (s == PlaybackState.STATE_PLAYING) musicStartedThisDrive = true

            val extra = if (s == PlaybackState.STATE_ERROR) " error='${state.errorMessage}'" else ""
            DriveLog.log("YouTube Music: ${stateName(prev)} -> ${stateName(s)}$extra")
            if (s == PlaybackState.STATE_ERROR && !premiumHintGiven && StartRules.needsPremium(state.errorMessage?.toString())) {
                premiumHintGiven = true
                DriveLog.log("HINT: YouTube Music says this needs Premium - YouTube checking the patched app. It goes with " +
                    "the short stops while you drive; Bijrijder puts the music back on. If a newer Morphe patch " +
                    "comes out, updating may stop them.")
            }

            when (s) {
                PlaybackState.STATE_PLAYING -> {
                    lastPlayingAt = SystemClock.elapsedRealtime()
                    userPausedViaUi = false
                    if (pendingPauseRunnable != null) {
                        // It stopped and came right back (the Morphe "Premium" blip, a buffer hiccup):
                        // never counted as a pause.
                        cancelPendingPause()
                        briefInterruptions++
                        DriveLog.log("Brief interruption - playback recovered on its own (not counted)")
                    }
                    if (resumeRunnable != null) {
                        val since = SystemClock.elapsedRealtime() - unexplainedPauseAt
                        if (unexplainedPauseAt > 0 && StartRules.selfRecovered(since)) {
                            // Nobody pressed anything and it played on within seconds: the music app's own
                            // hiccup (buffering, the Morphe "Premium" check), not you - uncount it.
                            pausesThisDrive = maxOf(0, pausesThisDrive - 1)
                            briefInterruptions++
                            DriveLog.log("Music came back by itself after ${since / 1000}s - a music app hiccup, not counted as a pause after all")
                            selfRecoveredAt = SystemClock.elapsedRealtime()
                        } else DriveLog.log("Music came back by itself - auto-resume not needed")
                    }
                    unexplainedPauseAt = 0L
                    cancelResume()
                }
                PlaybackState.STATE_PAUSED, PlaybackState.STATE_STOPPED, PlaybackState.STATE_ERROR,
                PlaybackState.STATE_NONE -> {
                    if (userPausedViaUi) {
                        // You paused it from the car screen / Drive Mode: not an interruption at all.
                    } else if (pendingPauseRunnable != null) {
                        // Already waiting to see whether this stop recovers. An ERROR is the slower
                        // "Premium" blip, so it gets the full longer grace from here instead of the
                        // short one that is still running.
                        if (s == PlaybackState.STATE_ERROR) schedulePendingPause(s)
                    } else if ((prev == PlaybackState.STATE_PLAYING || prev == PlaybackState.STATE_BUFFERING) &&
                        resumeRunnable == null &&
                        SystemClock.elapsedRealtime() >= suppressPauseUntil
                    ) {
                        // Wait out a possible self-recovering blip before treating it as a real pause.
                        schedulePendingPause(s)
                    }
                }
            }
        }

        override fun onSessionDestroyed() {
            DriveLog.log("YouTube Music session destroyed (app closed or killed by the system?)")
            detachYtm()
        }
    }

    /** Waits out the grace for a stop before calling it a real pause (ERROR stops get longer). */
    /**
     * What else is making sound right now (its kind, not the app - Android doesn't say which): to learn what
     * pauses YouTube Music ~1 s after it starts (21 Nov 12:02: twice in a row).
     */
    private fun logOtherSound() = runCatching {
        val playing = getSystemService(android.media.AudioManager::class.java).activePlaybackConfigurations
            .map { c ->
                when (c.audioAttributes.usage) {
                    android.media.AudioAttributes.USAGE_MEDIA -> "music"
                    android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE -> "navigation voice"
                    android.media.AudioAttributes.USAGE_ASSISTANT -> "assistant"
                    android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION -> "call"
                    android.media.AudioAttributes.USAGE_NOTIFICATION, android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE -> "notification"
                    android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION -> "system sound"
                    else -> "other (${c.audioAttributes.usage})"
                }
            }
        DriveLog.log("SOUND: also playing now: " + (playing.takeIf { it.isNotEmpty() }?.joinToString() ?: "nothing"))
        // A voice at the moment of the stop (Waze, an assistant, a call) explains it, even when it has
        // finished by the time the stop counts (24 Nov 18:45: a Waze prompt ended as "you paused - deliberate").
        stopVoice = playing.firstOrNull { it in StartRules.VOICES }
        stopVoiceAt = SystemClock.elapsedRealtime()
    }
    @Volatile private var stopVoice: String? = null
    private val VOICE_CLUE = " was speaking when it stopped"
    @Volatile private var stopVoiceAt = 0L
    /** When the music last came back by itself after an unexplained stop (see [onConfirmedPause]). */
    /** "Needs Premium" from YouTube Music: explained once per drive. */
    /** The stop-then-play start from that error: once per drive. */

    private fun schedulePendingPause(stopState: Int) {
        cancelPendingPause()
        lastStopAt = SystemClock.elapsedRealtime()
        // What else is sounding at the moment of the stop (a Waze prompt? an assistant?): the clue for stops
        // that come back by themselves or stay unexplained.
        if (carConnected && SystemClock.elapsedRealtime() >= suppressPauseUntil) logOtherSound()
        val r = Runnable {
            pendingPauseRunnable = null
            val cur = (ytm?.takeIf { isMusic(it) } ?: findYtm())?.playbackState?.state
            if (cur != PlaybackState.STATE_PLAYING) onConfirmedPause()
        }
        pendingPauseRunnable = r
        handler.postDelayed(r, if (stopState == PlaybackState.STATE_ERROR) ERROR_PAUSE_GRACE_MS else PAUSE_GRACE_MS)
    }

    /** A stop that lasted past the grace period: a genuine pause. */
    private fun onConfirmedPause() {
        if (userPausedViaUi) {
            userPausedViaUi = false
            DriveLog.log("Paused from the car screen - leaving it paused")
            return
        }
        // Seen twice on the ASX: the music stops ~1 s after the app started it (YouTube Music / Android
        // Auto settling). Press play again quickly, once per start - not a real pause.
        val nowMs = SystemClock.elapsedRealtime()
        if (lastStartedAt > 0 && StartRules.quickRestart(nowMs - firstStartAt, nowMs - lastStartedAt, quickRestarts, startBounceMs)) {
            quickRestarts++; bounceRetried = true; bounceRetryPending = true
            DriveLog.log("Music stopped right after starting - pressing play again in 1.5s (not counted, $quickRestarts of ${StartRules.MAX_QUICK_RESTARTS})")
            scheduleResume(1_500L)
            return
        }
        // YouTube Music stops ~1.1 s after almost every play - ours, auto-resume's and yours (26 Nov 18:19:08
        // car-screen play -> paused 18:19:09.97). That is it undoing the play, not you: press play again in
        // 1.5 s, not counted, never "deliberate", even with auto-resume off (the music was meant to be on).
        // At most [StartRules.MAX_BOUNCES] per [StartRules.BOUNCE_WINDOW_MS], so it can't fight forever.
        while (bounceTimes.isNotEmpty() && nowMs - bounceTimes.first() > StartRules.BOUNCE_WINDOW_MS) bounceTimes.removeFirst()
        if (StartRules.isBounce(lastStopAt - lastPlayingAt, lastPlayingAt > 0, playBounceMs) && bounceTimes.size < StartRules.MAX_BOUNCES) {
            bounceTimes.addLast(nowMs)
            DriveLog.log("Music stopped ${(lastStopAt - lastPlayingAt) / 100 / 10.0}s after it started - pressing play again in 1.5s " +
                "(not counted, ${bounceTimes.size} of ${StartRules.MAX_BOUNCES})")
            replayAfterBounce()
            return
        }
        // YouTube Music (Morphe) often stops once more ~1 s after it came back by itself (24 Nov 18:19, 18:38,
        // 18:41, 18:45): that used to wait the full 8 s. Same settling stop - back on in 1.5 s, not counted.
        if (StartRules.afterSelfRecovery(nowMs - selfRecoveredAt, selfRecoveredAt > 0)) {
            selfRecoveredAt = 0L
            DriveLog.log("Music stopped again right after coming back by itself - pressing play in 1.5s (not counted)")
            scheduleResume(1_500L)
            return
        }
        // The same ~1 s stop after YouTube Music comes back by itself when our voice is done (24 Nov 12:16:
        // back at :18.0, stopped at :19.1, counted as "PAUSE #1, no clues" and 11 s of silence).
        if (StartRules.afterOwnVoice(nowMs - ownSpeechEndedAt, ownSpeechEndedAt > 0)) {
            ownSpeechEndedAt = 0L   // once per speech: a second stop is a normal pause
            DriveLog.log("Music stopped right after our voice finished - pressing play again in 1.5s (not counted)")
            scheduleResume(1_500L)
            return
        }
        // Android Auto pauses the music once more while it settles after coming back (seen on the ASX
        // after a restart): not a real pause - put it back quickly and don't count it.
        if (reconnectedAt > 0 && SystemClock.elapsedRealtime() - reconnectedAt < SETTLE_MS) {
            reconnectedAt = 0L   // once per reconnect: a second stop is a normal pause
            DriveLog.log("Pause while Android Auto settles after reconnecting - resuming in 2s (not counted)")
            scheduleResume(2_000L)
            return
        }
        pausesThisDrive++
        val clues = diagnose()
        lastPauseClue = clues.joinToString("; ").ifEmpty { "no clues (pause button / steering wheel / Hey Google?)" }
        DriveLog.log("!!! PAUSE #$pausesThisDrive while driving. Clues: $lastPauseClue")
        // A voice heard at the stop (Waze) still lets a self-recovery uncount it - it's not you pausing.
        unexplainedPauseAt = if (clues.isEmpty() || clues.all { it.endsWith(VOICE_CLUE) }) SystemClock.elapsedRealtime() else 0L
        val sinceResume = SystemClock.elapsedRealtime() - lastAutoResumeAt
        val sinceFirstStart = if (firstStartAt > 0) SystemClock.elapsedRealtime() - firstStartAt else Long.MAX_VALUE
        // Never "deliberate" when it stopped right after starting (that's YouTube Music, see the bounce above).
        if (lastAutoResumeAt > 0 && !StartRules.isBounce(lastStopAt - lastPlayingAt, lastPlayingAt > 0, playBounceMs) &&
            StartRules.looksDeliberate(sinceResume, clues.isEmpty(), sinceFirstStart, deliberateAfterMs) && !resumeOffThisDrive) {
            resumeOffThisDrive = true
            DriveLog.log("You paused again ${sinceResume / 1000}s after an auto-resume - looks deliberate. Auto-resume OFF until the next drive.")
        }
        scheduleResume()
    }

    private fun cancelPendingPause() {
        pendingPauseRunnable?.let { handler.removeCallbacks(it) }
        pendingPauseRunnable = null
    }

    // ---------------------------------------------------------------- auto resume

    /** See [onConfirmedPause]: when the music last started playing / last stopped, and recent bounce replays. */

    /** Play again after YouTube Music undid a play - not an auto-resume (no resume settings, not counted). */
    private var bounceReplayPending = false
    private fun replayAfterBounce() {
        cancelResume()
        val gen = connectGen
        bounceReplayPending = true
        handler.postDelayed({
            bounceReplayPending = false
            if (!carConnected || gen != connectGen || userPausedViaUi || RadioPlayer.on) return@postDelayed
            val c = findYtm() ?: return@postDelayed
            if (c.playbackState?.state != PlaybackState.STATE_PLAYING) quietly("pressing play after a bounce") { c.transportControls.play() }
        }, 1_500L)
    }

    private fun scheduleResume(delayOverrideMs: Long? = null) {
        if (RadioPlayer.on) { DriveLog.log("The radio is on - leaving YouTube Music paused"); return }
        if (!autoResumeNow) {
            DriveLog.log(if (resumeThisDrive == false) "Auto-resume paused for this drive - leaving it paused"
                else "Auto-resume is off - leaving it paused")
            return
        }
        cancelResume()
        val delay = delayOverrideMs ?: (prefs.resumeDelaySec.coerceIn(2, 120) * 1000L)
        var waits = 0
        val r = object : Runnable {
            override fun run() {
                if (!carConnected || !autoResumeNow) { resumeRunnable = null; return }
                val c = findYtm()
                if (c?.playbackState?.state == PlaybackState.STATE_PLAYING) { resumeRunnable = null; return }

                val blocker = resumeBlocker()
                if (blocker != null) {
                    // Never resume over a call / Assistant / another app. Wait up to ~15 min, then give up.
                    waits++
                    if (waits > 300) {
                        DriveLog.log("RESUME: gave up - $blocker for too long")
                        resumeRunnable = null
                        return
                    }
                    if (waits == 1 || waits % 20 == 0) DriveLog.log("RESUME: waiting - $blocker")
                    handler.postDelayed(this, 3000)
                    return
                }
                val now = SystemClock.elapsedRealtime()
                while (resumeTimes.isNotEmpty() && now - resumeTimes.first() > RESUME_WINDOW_MS) resumeTimes.removeFirst()
                if (resumeTimes.size >= RESUME_MAX_IN_WINDOW) {
                    DriveLog.log("RESUME: skipped - already auto-resumed $RESUME_MAX_IN_WINDOW times in 10 min (maybe you paused on purpose?)")
                    resumeRunnable = null
                    return
                }
                resumeTimes.addLast(now)
                lastAutoResumeAt = now
                resumesThisDrive++
                resumeRunnable = null
                DriveLog.log("RESUME: auto-resuming YouTube Music")
                startMusic("auto-resume after pause")
            }
        }
        resumeRunnable = r
        DriveLog.log("RESUME: will try to resume in ${if (delay % 1000 == 0L) "${delay / 1000}" else "%.1f".format(java.util.Locale.ROOT, delay / 1000.0)}s if still paused")
        handler.postDelayed(r, delay)
    }

    private fun cancelResume() {
        resumeRunnable?.let { handler.removeCallbacks(it) }
        resumeRunnable = null
    }

    /** Returns a reason we shouldn't resume right now, or null if it's fine. */
    private fun resumeBlocker(): String? {
        when (audio.mode) {
            // + call screening (4, Android 11+: the assistant answers for you) and redirected calls (5/6, 13+).
            AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION, MODE_CALL_SCREENING, MODE_CALL_REDIRECT,
            MODE_COMMUNICATION_REDIRECT -> return "phone/VoIP call in progress"
            AudioManager.MODE_RINGTONE -> return "phone is ringing"
        }
        val usages = activeUsages()
        if (AudioAttributes.USAGE_ASSISTANT in usages) return "Google Assistant is talking"
        if (AudioAttributes.USAGE_VOICE_COMMUNICATION in usages) return "voice call audio active"
        otherAppPlaying()?.let { return "another app is playing ($it)" }
        return null
    }

    /** Package of another media app that is currently playing, if any. */
    private fun otherAppPlaying(): String? = try {
        sessions.getActiveSessions(listenerComponent)
            // Not YouTube Music, and not our own car media screen (which only mirrors YouTube Music).
            .firstOrNull { it.packageName != musicPkg && it.packageName != packageName && it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?.packageName
    } catch (e: SecurityException) { null }

    private fun applyConnectVolume() {
        if (!prefs.setVolumeOnConnect) return
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val idx = Math.round(max * prefs.connectVolumePct / 100f).coerceIn(1, max)
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0)
            DriveLog.log("Set media volume to ${prefs.connectVolumePct}% ($idx/$max)")
        } catch (e: SecurityException) {
            DriveLog.log("Could not set volume (Do Not Disturb?): ${e.message}")
        }
    }

    // ---------------------------------------------------------------- diagnostics

    /** Collects clues about why music just paused. Empty = nothing suspicious found. */
    private fun diagnose(): List<String> {
        val now = SystemClock.elapsedRealtime()
        val clues = mutableListOf<String>()
        if (now < suppressPauseUntil) clues += "Bijrijder's own song announcement"
        when (audio.mode) {
            AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION, MODE_CALL_SCREENING, MODE_CALL_REDIRECT,
            MODE_COMMUNICATION_REDIRECT -> clues += "CALL in progress"
            AudioManager.MODE_RINGTONE -> clues += "PHONE RINGING"
        }
        val usages = activeUsages()
        if (usages.isNotEmpty()) clues += "other audio playing: " + usages.joinToString { usageName(it) }
        else if (stopVoice != null && now - stopVoiceAt < 15_000) clues += "$stopVoice$VOICE_CLUE"
        else if (lastInterruptionAt > 0 && now - lastInterruptionAt < 15_000) {
            clues += "$lastInterruption played ${(now - lastInterruptionAt) / 1000}s ago"
        }
        if (!isOnline()) clues += "NO INTERNET right now"
        if (lastNetworkLostAt > 0 && now - lastNetworkLostAt < 60_000) clues += "internet dropped ${(now - lastNetworkLostAt) / 1000}s ago"
        if (lastBtDisconnectAt > 0 && now - lastBtDisconnectAt < 30_000) clues += "Bluetooth device disconnected ${(now - lastBtDisconnectAt) / 1000}s ago"
        try {
            sessions.getActiveSessions(listenerComponent)
                .filter { it.packageName != musicPkg && it.playbackState?.state == PlaybackState.STATE_PLAYING }
                .forEach { clues += "${it.packageName} started playing" }
        } catch (_: SecurityException) {}
        return clues
    }

    /**
     * Notices when the music app was updated or replaced since the last drive (e.g. a Morphe update)
     * and says so in the log - if playback misbehaves right after, that's the first suspect.
     */
    private fun checkMusicAppChanged() {
        val pkg = musicPkg
        val now = "$pkg ${MusicApps.versionOf(this, pkg)}"
        val before = prefs.lastSeenMusicApp
        if (!MusicApps.isInstalled(packageManager, pkg)) {
            DriveLog.log("!!! MUSIC APP NOT FOUND: $pkg isn't installed - open Bijrijder → Music & driving and pick your music app")
        } else if (before.isNotEmpty() && before != now) {
            val (oldPkg, oldVer) = before.split(" ", limit = 2).let { it[0] to it.getOrElse(1) { "?" } }
            DriveLog.log(if (oldPkg != pkg) "Music app CHANGED: $oldPkg -> $pkg (the old one was removed or renamed)"
                else "Music app UPDATED: $oldVer -> ${now.substringAfter(' ')} (if anything misbehaves now, this update is the likely cause)")
            prefs.lastMusicChangeAt = System.currentTimeMillis()
        }
        prefs.lastSeenMusicApp = now
    }

    private fun logEnvironment() {
        checkMusicAppChanged()
        val pm = getSystemService(android.os.PowerManager::class.java)
        fun ver(pkg: String) = try { packageManager.getPackageInfo(pkg, 0).versionName } catch (e: Exception) { "not installed" }
        val microG = MusicApps.findMicroG(this)
        DriveLog.log("Info: music app $musicPkg ${ver(musicPkg)}, Android Auto ${ver(ANDROID_AUTO)}, MicroG ${microG ?: "not found"}")
        if (microG != null) DriveLog.log("Info: MicroG battery unrestricted? ${pm.isIgnoringBatteryOptimizations(microG)}")
        DriveLog.log("Info: battery unrestricted? music app=${pm.isIgnoringBatteryOptimizations(musicPkg)}, " +
            "AndroidAuto=${pm.isIgnoringBatteryOptimizations(ANDROID_AUTO)}, this app=${pm.isIgnoringBatteryOptimizations(packageName)}; " +
            "power saving=${pm.isPowerSaveMode}; internet=${isOnline()}")
    }

    private val playbackConfigCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            if (!carConnected) return  // this data is only used while driving - skip the work otherwise
            val usages = configs.map { it.audioAttributes.usage }.distinct()
            val interrupts = usages.filter { it !in NOT_INTERRUPTIONS }
            if (interrupts.isNotEmpty()) {
                lastInterruption = interrupts.joinToString { usageName(it) }
                lastInterruptionAt = SystemClock.elapsedRealtime()
            }
            // Only log audio that can actually interrupt music (Assistant, call, notification...).
            // Navigation-voice ducking fires constantly and never pauses music, so it's left out.
            val notable = usages.filter { it in NOTABLE_AUDIO }.map { usageName(it) }.sorted().joinToString()
            if (carConnected && notable != lastNotableAudio) {
                lastNotableAudio = notable
                if (notable.isNotEmpty()) DriveLog.log("Audio: $notable")
            }
        }
    }

    private fun activeUsages(): Set<Int> =
        audio.activePlaybackConfigurations.map { it.audioAttributes.usage }
            .filter { it !in NOT_INTERRUPTIONS }
            .toSet()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (carConnected) DriveLog.log("Network: internet back")
        }

        override fun onLost(network: Network) {
            lastNetworkLostAt = SystemClock.elapsedRealtime()
            if (carConnected) DriveLog.log("Network: internet LOST (no signal?)")
        }
    }

    private fun isOnline(): Boolean {
        val caps = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val dev: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            val name = try { dev?.name ?: dev?.address } catch (e: SecurityException) { "device" }
            if (intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED) {
                lastBtDisconnectAt = SystemClock.elapsedRealtime()
                DriveLog.log("Bluetooth: disconnected from $name")
            } else {
                DriveLog.log("Bluetooth: connected to $name")
            }
        }
    }

    private fun stateName(s: Int?) = when (s) {
        PlaybackState.STATE_PLAYING -> "PLAYING"
        PlaybackState.STATE_PAUSED -> "PAUSED"
        PlaybackState.STATE_STOPPED -> "STOPPED"
        PlaybackState.STATE_BUFFERING -> "BUFFERING"
        PlaybackState.STATE_CONNECTING -> "CONNECTING"
        PlaybackState.STATE_ERROR -> "ERROR"
        PlaybackState.STATE_NONE -> "NONE"
        PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> "SKIPPING"
        null, -1 -> "no session"
        else -> "state$s"
    }

    private fun usageName(u: Int) = when (u) {
        AudioAttributes.USAGE_MEDIA -> "music/media"
        AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE -> "NAVIGATION voice"
        AudioAttributes.USAGE_ASSISTANT -> "GOOGLE ASSISTANT"
        AudioAttributes.USAGE_VOICE_COMMUNICATION -> "CALL audio"
        AudioAttributes.USAGE_NOTIFICATION, AudioAttributes.USAGE_NOTIFICATION_EVENT -> "NOTIFICATION sound"
        AudioAttributes.USAGE_NOTIFICATION_RINGTONE -> "RINGTONE"
        AudioAttributes.USAGE_ASSISTANCE_SONIFICATION -> "system sound"
        AudioAttributes.USAGE_ALARM -> "ALARM"
        AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY -> "accessibility/TTS"
        else -> "other($u)"
    }
}
