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
import com.daand.drivemusic.brain.BrainCompared
import com.daand.drivemusic.brain.DriveBrain
import com.daand.drivemusic.brain.DriveBrain.Command
import com.daand.drivemusic.brain.DriveBrain.Event
import com.daand.drivemusic.brain.DriveBrain.Tm
import com.daand.drivemusic.drive.Remark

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
        /** This long after the Assistant's last sound it may still be listening, or doing what you asked. */
        private const val ASSISTANT_QUIET_MS = 10_000L
        // AudioManager's newer call modes, by value (named constants need a newer compile SDK for some).
        private const val MODE_CALL_SCREENING = 4
        private const val MODE_CALL_REDIRECT = 5
        private const val MODE_COMMUNICATION_REDIRECT = 6
        /** A stop this soon after the app started the music is a start bounce, not a real pause (tests set 0). */
        @Volatile var startBounceMs = 6_000L
        /** A stop this soon after any play is YouTube Music undoing it (see StartRules.BOUNCE_MS); tests set 0. */
        @Volatile var playBounceMs = StartRules.BOUNCE_MS
        const val ANDROID_AUTO = "com.google.android.projection.gearhead"

        /** Set while the listener is connected, so the UI can trigger a manual test. */
        @Volatile var instance: DriveMonitorService? = null
            private set

        const val DRIVE_MODE_NOTIFICATION = 7
        private const val DRIVE_MODE_CHANNEL = "drive_mode_silent"

        private const val START_TICK_MS = 1500L
        private const val START_MAX_TICKS = 15
        /** Audio that never pauses music: the music itself, touch/keyboard clicks, and navigation
         *  voice (it only ducks the music, it never stops it - and it fires constantly). */
        private val NOT_INTERRUPTIONS = setOf(
            AudioAttributes.USAGE_MEDIA,
            AudioAttributes.USAGE_UNKNOWN,
            AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
            AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
            AudioAttributes.USAGE_NOTIFICATION,   // a ping dips the music, it never pauses it
            AudioAttributes.USAGE_NOTIFICATION_EVENT,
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
    private val world = object : DriveBrain.World {
        override val autoOpenDriveMode get() = prefs.autoOpenDriveMode
        override val autoStart get() = prefs.autoStart
        override val greetingEnabled get() = prefs.greetingEnabled
        override val startDelaySec get() = prefs.startDelaySec
        override val radioWasOn get() = prefs.radioWasOn
        override val radioResume get() = prefs.radioResume
        // One line is one line: no "now playing" after it.
        override val announceSong get() = prefs.announceSong && !(prefs.greetingEnabled && prefs.greetingOneLine)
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
        override val autoResume get() = prefs.autoResume
        override val resumeDelaySec get() = prefs.resumeDelaySec
        override val startBounceMs: Long get() = DriveMonitorService.startBounceMs
        override val playBounceMs: Long get() = DriveMonitorService.playBounceMs
        override fun resumeBlocker() = this@DriveMonitorService.resumeBlocker()
        override val askBeforeUpdates get() = prefs.askBeforeUpdates
        // An alert is something about the car (CarAlerts) or something the co-driver mentions (drive/Remarks).
        override fun alertGate(alert: Any) = if (alert is Remark) (if (alert.stale(System.currentTimeMillis())) DriveBrain.AlertGate.Skip else DriveBrain.AlertGate.Go)
            else this@DriveMonitorService.alertGate(alert as com.daand.drivemusic.obd.CarAlerts.Alert)
        override fun alertKind(alert: Any) = (alert as? com.daand.drivemusic.obd.CarAlerts.Alert)?.kind?.toString() ?: alert.javaClass.simpleName
        override fun alertTimely(alert: Any) = (alert as? com.daand.drivemusic.obd.CarAlerts.Alert)?.timely ?: false
        override fun alertUrgent(alert: Any) = (alert as? com.daand.drivemusic.obd.CarAlerts.Alert)?.urgent ?: true   // tried again soon, and shown
        override fun alertText(alert: Any) = (alert as? Remark)?.text(prefs.greetingDutch, prefs.butler)
            ?: com.daand.drivemusic.obd.CarAlerts.message(alert as com.daand.drivemusic.obd.CarAlerts.Alert, prefs.greetingDutch, prefs.butler)
        override fun obdSpeedKmh() = com.daand.drivemusic.obd.ObdManager.live()?.speedKmh ?: 0
        override fun otherSpeaking() = WelcomeAnnouncer.isBusy || UpdatePrompt.question != null
        override fun diagnose(suppressed: Boolean) = this@DriveMonitorService.diagnose(suppressed)
        override fun voiceSpeaking() = Voice.speaking
        override fun silenceUnexplained() = MusicStatus.unexplainedSilence(musicFacts())
    }
    /** The brain in Rust beside the one that is used; null without the library. */
    private val compared = if (RustEngine.version == null) null else BrainCompared(world)
    private val brain = compared?.brain ?: DriveBrain(world)

    // The drive's state lives in the brain (brain/DriveBrain.kt); these are the same fields, still read here by the
    // parts of the service that have not moved yet.
    private var carConnected by brain::carConnected
    private var carConnectedAt by brain::carConnectedAt
    private var lastStartedAt by brain::lastStartedAt
    private var firstStartAt by brain::firstStartAt
    private var quickRestarts by brain::quickRestarts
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
    /** When the Assistant last made a sound (its start or its end). */
    private var lastAssistantAt = 0L
    private var briefInterruptions by brain::briefInterruptions
    /** Set when you pause from the car screen, so auto-resume doesn't fight you. */
    private var userPausedViaUi by brain::userPausedViaUi
    private var lastPauseClue by brain::lastPauseClue
    /** When the last pause with no clues was counted (0: none pending) - see [StartRules.selfRecovered]. */
    private var unexplainedPauseAt by brain::unexplainedPauseAt
    /** This drive's own auto-resume choice (a button in the car): on, off, or null = follow the setting.
     *  Cleared when a drive starts. */
    var resumeThisDrive: Boolean? by brain::resumeThisDrive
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
        RoadService.stop(this)
        // The adapter belongs to the monitor. A rebind re-arms it with the new instance (ObdManager.start),
        // but a monitor that is really going away must not leave a polling thread behind - it would keep
        // waking the adapter with nobody listening.
        com.daand.drivemusic.obd.ObdManager.onLinked = null; com.daand.drivemusic.obd.ObdManager.onRemark = null
        com.daand.drivemusic.obd.ObdManager.stop()
        cancelStart()
        brain.startActive = false   // the brain's copy of "a start is running" (not via Command.CancelStart: that runs after BeginStart's flag is set)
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

    // Notification access is only used to get permission to control media sessions: the manifest asks Android to
    // hand this service no notification at all (disabled_filter_types).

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
        if (nowConnected) DriveModeActivity.endDemo()
        dispatch(Event.CarState(nowConnected, carStateName(type), firstOverride))
    }

    // ------------------------------------------------- the brain's adapter: events in, commands out

    /** Delayed work the brain asked for: key -> what is posted (several only for [Command.After] without replace). */
    private val timers = HashMap<Tm, ArrayList<Runnable>>()

    /** Hands an event to the brain and does what it says, in order. */
    private fun dispatch(event: Event) {
        val now = SystemClock.elapsedRealtime()
        for (c in compared?.on(event, now) ?: brain.on(event, now)) execute(c)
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
            Command.StartObd -> { RoadService.start(this); startObd() }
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
            Command.LogOtherSound -> logOtherSound()
            Command.PlayFreshAfterBounce -> findYtm()?.let { c -> quietly("pressing play after a bounce") { c.transportControls.play() } }
            is Command.AnnounceSong -> SongAnnouncer.announce(this, c.song as GreetingText.Song, prefs.greetingDutch) {
                handler.post { dispatch(Event.OwnSpeechDone("song announcement", c.gen)) }
            }
            Command.CheckDriveUpdates -> {
                val gen = connectGen
                if (prefs.updatesWeather || prefs.updatesNews || prefs.followActive) {
                    Thread {
                        val found = try { DriveUpdates.check(this@DriveMonitorService) } catch (e: Throwable) {
                            DriveLog.log("UPDATE CHECK: failed (${e.javaClass.simpleName}: ${e.message})"); null
                        }
                        if (found != null) handler.post { dispatch(Event.UpdateFound(found, gen)) }
                    }.start()
                }
            }
            is Command.SpeakAlert -> if (c.urgent) {
                val token = Briefing.start(this, if (prefs.greetingDutch) "Auto" else "Car", c.text)
                safeSpeak(c.text) { Briefing.end(this, token); dispatch(Event.OwnSpeechDone("car alert")) }
            } else safeSpeak(c.text) { dispatch(Event.OwnSpeechDone("car alert")) }
            is Command.SpeakUpdate -> speakFound(c.found as DriveUpdates.Found, c.withIntro)
            is Command.AskUpdate -> askFound(c.found as DriveUpdates.Found, c.gen)
            Command.DeclineUpdate -> safeSpeak(DriveUpdates.declinedLine(prefs.greetingDutch, prefs.butler)) { dispatch(Event.OwnSpeechDone("update")) }
            is Command.SpeakOverMusic -> speakOverMusic(c)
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
        goodbye { if (!inDrive) RoadService.stop(this) }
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
        compared?.line()?.let { DriveLog.log(it) }
        if (com.daand.drivemusic.obd.AdapterReminder.shouldRemind(prefs.obdUnplugReminder, adapterUsed))
            com.daand.drivemusic.obd.AdapterReminder.post(this)
    }

    /** Called by [DriveModeActivity] when it comes to the front: you've seen it, so stop pushing it. */
    fun noteDriveModeOnScreen() { dispatch(Event.DriveModeOnScreen); if (inDrive) RoadService.start(this) }

    /** Mobile/Wi-Fi bytes this app sent + received (Android's own count), or -1 if unavailable. */
    private var driveDataStart = -1L
    private fun appBytes(): Long {
        val uid = android.os.Process.myUid()
        val rx = android.net.TrafficStats.getUidRxBytes(uid)
        val tx = android.net.TrafficStats.getUidTxBytes(uid)
        return if (rx < 0 || tx < 0) -1 else rx + tx
    }

    // ---------------------------------------------------------------- car health (OBD)

    private fun alertGate(alert: com.daand.drivemusic.obd.CarAlerts.Alert): DriveBrain.AlertGate {
        if (alert.kind == com.daand.drivemusic.obd.CarAlerts.Kind.ENGINE_WARM && !prefs.obdWarmup) return DriveBrain.AlertGate.Skip
        // Waited behind the greeting and you've started meanwhile: "start the engine" would be nonsense.
        if (alert.kind == com.daand.drivemusic.obd.CarAlerts.Kind.BATTERY_CHECK_READY &&
            com.daand.drivemusic.obd.ObdManager.live()?.engineRunning == true)
            return DriveBrain.AlertGate.SkipWithLog("OBD: battery check prompt skipped - the engine is already running")
        if (alert.kind == com.daand.drivemusic.obd.CarAlerts.Kind.LOW_FUEL && !prefs.obdFuel) return DriveBrain.AlertGate.Skip
        if (alert.kind == com.daand.drivemusic.obd.CarAlerts.Kind.READY_TO_DRIVE && prefs.obdReadySeconds == 0) return DriveBrain.AlertGate.Skip
        return DriveBrain.AlertGate.Go
    }

    // ---------------------------------------------------------------- updates during the drive

    private fun musicFacts(): MusicStatus.Facts {
        val c = ytm?.takeIf { isMusic(it) } ?: findYtm()
        val now = SystemClock.elapsedRealtime()
        val recentResumes = resumeTimes.count { now - it <= DriveBrain.RESUME_WINDOW_MS }
        return MusicStatus.Facts(
            radio = RadioPlayer.station?.name?.takeIf { RadioPlayer.on },
            ytState = DriveBrain.stateName(c?.playbackState?.state ?: PlaybackState.STATE_NONE),
            song = currentSong()?.let { "${it.title} - ${it.artist}".trimEnd(' ', '-') },
            youPaused = userPausedViaUi,
            autoResumeSetting = prefs.autoResume,
            autoResumeThisDrive = resumeThisDrive,
            resumePending = brain.resumePending || brain.startActive || brain.bounceReplayPending,
            checkingStop = brain.pendingPause,
            resumeLimitReached = recentResumes >= DriveBrain.RESUME_MAX_IN_WINDOW,
            otherSound = activeUsages().takeIf { it.isNotEmpty() }?.joinToString { usageName(it) },
            carScreenGone = !carConnected && holdingSince > 0,
        )
    }

    /** What the brain decided for an update: say it, or ask first (see DriveBrain.deliverUpdate). */
    private fun speakFound(found: DriveUpdates.Found, withIntro: Boolean) {
        val dutch = prefs.greetingDutch
        val butler = prefs.butler
        speakUpdate(DriveUpdates.compose(found.weather, found.news, dutch, butler, prefs.greetingName,
            withIntro = withIntro, followed = found.followed, source = found.source)!!, found.title(dutch))
    }

    private fun askFound(found: DriveUpdates.Found, gen: Int) {
        val dutch = prefs.greetingDutch
        val butler = prefs.butler
        val question = DriveUpdates.askLine(dutch, butler, followedOnly = found.followed != null && found.news == null && found.weather.isEmpty())
        DriveLog.log("UPDATE: asking - \"$question\"")
        UpdatePrompt.open(this, found.title(dutch), question)
        safeSpeak(question) {
            UpdatePrompt.awaitAnswer(this) { yes -> dispatch(Event.UpdateAnswered(found, gen, yes)) }
        }
    }

    /** Public: the forecast you asked for, said over the music (see DriveBrain.sayOverMusic). */
    fun sayOverMusic(text: String, title: String, what: String, waited: Int = 0) =
        dispatch(Event.SayOverMusic(text, title, what))

    private fun speakOverMusic(c: Command.SpeakOverMusic) {
        val token = Briefing.start(this, c.title, c.text)
        safeSpeak(c.text) {
            Briefing.end(this, token)
            handler.post { dispatch(Event.OwnSpeechDone(c.what)) }
        }
    }

    private fun speakUpdate(text: String, title: String) {
        DriveLog.log("UPDATE: \"$text\"")
        val token = Briefing.start(this, title, text)
        safeSpeak(text) {
            Briefing.end(this, token)
            dispatch(Event.OwnSpeechDone("update"))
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
                if (requireCar && !carConnected) { startRunnable = null; dispatch(Event.StartLoopEnded); return }
                val c = ytm?.takeIf { isMusic(it) } ?: findYtm()?.also { attachYtm(it) }
                val state = c?.playbackState?.state
                when {
                    state == PlaybackState.STATE_PLAYING -> {
                        DriveLog.log("START: success - YouTube Music is playing (after ~${tick * START_TICK_MS / 1000}s)")
                        startRunnable = null
                        dispatch(Event.StartLoopSucceeded)
                        return
                    }
                    c != null && (state == PlaybackState.STATE_BUFFERING || state == PlaybackState.STATE_CONNECTING) &&
                        tick - playSentAtTick < 4 -> {
                        DriveLog.log("START: buffering... (waiting for network)")
                    }
                    c != null -> {
                        if (tick >= 6 && tick % 3 == 0) {
                            // Plain play() did nothing (empty queue?). Ask it to play "anything".
                            DriveLog.log("START: play() didn't work, sending playFromSearch(\"\") (state=${DriveBrain.stateName(state)})")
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
                            DriveLog.log("START: pressing play (state=${DriveBrain.stateName(state)})")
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
                    DriveLog.log("START: FAILED - YouTube Music not playing after ${START_MAX_TICKS * START_TICK_MS / 1000}s (state=${DriveBrain.stateName(ytm?.playbackState?.state)})")
                    if (System.currentTimeMillis() - prefs.lastMusicChangeAt < 7 * 24 * 3600_000L) {
                        DriveLog.log("START: the music app was updated/changed recently - that may have changed how it starts; send this log")
                    }
                    logStartDiagnosis()
                    startRunnable = null
                    dispatch(Event.StartLoopEnded)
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
        if (RadioPlayer.on) { RadioPlayer.step(this, 1); return }
        dispatch(Event.UserPlay)
        musicController()?.transportControls?.skipToNext()
        DriveLog.log("Car screen: next track")
    }

    fun skipPrevious() {
        Voice.stop("you pressed previous")
        if (RadioPlayer.on) { RadioPlayer.step(this, -1); return }
        dispatch(Event.UserPlay)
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
            handler.postDelayed({ if (!RadioPlayer.on && before != null && currentSong()?.title == before) skipNext() }, 1_500)
        }
        return ok
    }

    /** Toggle play/pause from the car screen. A pause here won't be auto-resumed. */
    /** Pause pressed on a car screen: you meant it, so auto-resume leaves it alone. */
    fun pauseByUser(where: String, stopVoice: Boolean = true) {
        if (stopVoice) Voice.stop("you pressed pause")
        dispatch(Event.UserPause)
        musicController()?.transportControls?.pause()
        DriveLog.log("$where: pause (you asked - won't auto-resume)")
    }

    fun radioPausedByYou() = dispatch(Event.UserPause)
    @androidx.annotation.VisibleForTesting fun pausedByYouForTest() = userPausedViaUi

    /** Play pressed on a car screen. */
    fun playByUser(where: String) {
        dispatch(Event.UserPlay)
        val c = musicController()
        // An empty player (state NONE: YouTube Music closed in the background) ignores a plain play - 26 Nov
        // 12:18, two taps and nothing. The full start opens it and retries until it really plays.
        if (c == null || StartRules.needsFullStart(c.playbackState?.state)) startMusic("$where play", requireCar = false)
        else c.transportControls.play()
        DriveLog.log("$where: play")
    }

    fun playPause() {
        Voice.stop("you pressed play")
        if (RadioPlayer.on) { RadioPlayer.stop("you pressed pause"); return }
        val c = musicController()
        if (c == null) { startMusic("car screen play", requireCar = false); return }
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) {
            dispatch(Event.UserPause)
            c.transportControls.pause()
            DriveLog.log("Car screen: pause (you asked - won't auto-resume)")
        } else {
            dispatch(Event.UserPlay)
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
            handler.post { DriveModeActivity.endDemo(); dispatch(Event.AdapterLinked) }
        }
        com.daand.drivemusic.obd.ObdManager.onRemark = { r -> handler.post { dispatch(Event.Alert(r, connectGen)) } }
        com.daand.drivemusic.obd.ObdManager.start(this) { alert ->
            val say = { a: com.daand.drivemusic.obd.CarAlerts.Alert -> handler.post { dispatch(Event.Alert(a, connectGen)) }; Unit }
            if (alert.kind != com.daand.drivemusic.obd.CarAlerts.Kind.LOW_FUEL || !prefs.obdFuel || !prefs.remarks) say(alert)
            else Thread({ say(alert.copy(more = cheapestNearby())) }, "cheapest-fuel").start()
        }
    }

    /** With the low-fuel warning: where it is cheapest around here ("" when that can't be found out). */
    private fun cheapestNearby(): String = quietly("finding the cheapest fuel nearby") {
        val here = Here.position(this) ?: return@quietly ""
        val stop = FuelStops.choose(FuelPrices.stationsAround(here.first, here.second), here.first, here.second, FuelPrices.Fuel.of(prefs.fuelType))?.cheapest
        stop?.let { " " + Remark.cheapest(it.price, it.km, prefs.greetingDutch) }
    } ?: ""

    /**
     * The drive in one line, and the lights if they are still on. Android Auto goes a few seconds after the ignition, so this
     * is the phone itself speaking: not when its sound is off, and only once the car really is switched off.
     */
    private fun goodbye(done: () -> Unit) {
        val obd = com.daand.drivemusic.obd.ObdManager; val trip = obd.trip
        val said = if (!prefs.remarks || resumeBlocker() != null || getSystemService(AudioManager::class.java).ringerMode != AudioManager.RINGER_MODE_NORMAL) emptyList()
            else Remark.goodbye(System.currentTimeMillis(), trip.km, trip.litres * prefs.fuelPriceForCosts, obd.ecuSilentMs(), obd.movingAtLastAnswer, obd.lightsOnAfterOff)
        if (said.isEmpty()) { done(); return }
        DriveLog.log("ARRIVED: saying it on the phone" + if (said.size > 1) ", with the lights left on" else "")
        safeSpeak(said.joinToString(" ") { it.text(prefs.greetingDutch, prefs.butler) }, done)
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
        DriveLog.log("Watching YouTube Music (state=${DriveBrain.stateName(lastYtmState)})")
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
            dispatch(Event.YtmState(prev, s, state.errorMessage?.toString()))
        }

        override fun onSessionDestroyed() {
            DriveLog.log("YouTube Music session destroyed (app closed or killed by the system?)")
            detachYtm()
        }
    }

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
    @Volatile private var stopVoiceAt = 0L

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
        // It listens in silence, and does what you asked about 3.4 s after its last sound (drive of 20 Dec 2026): pressing play
        // in between undid the request, three times in a row.
        if (lastAssistantAt > 0 && SystemClock.elapsedRealtime() - lastAssistantAt < ASSISTANT_QUIET_MS) return "you were just talking to the Google Assistant"
        if (AudioAttributes.USAGE_VOICE_COMMUNICATION in usages) return "voice call audio active"
        // Not in [activeUsages]: it dips the music all the time, which is no interruption. Our own voice sounds the same.
        if (!Voice.speaking && audio.activePlaybackConfigurations.any { it.audioAttributes.usage == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE })
            return "the navigation voice is talking"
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
    private fun diagnose(suppressed: Boolean): List<String> {
        val now = SystemClock.elapsedRealtime()
        val clues = mutableListOf<String>()
        if (suppressed) clues += "Bijrijder's own song announcement"
        when (audio.mode) {
            AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION, MODE_CALL_SCREENING, MODE_CALL_REDIRECT,
            MODE_COMMUNICATION_REDIRECT -> clues += "CALL in progress"
            AudioManager.MODE_RINGTONE -> clues += "PHONE RINGING"
        }
        val usages = activeUsages()
        if (usages.isNotEmpty()) clues += "other audio playing: " + usages.joinToString { usageName(it) }
        else if (stopVoice != null && now - stopVoiceAt < 15_000) clues += "$stopVoice${DriveBrain.VOICE_CLUE}"
        else if (lastInterruptionAt > 0 && now - lastInterruptionAt < 15_000) {
            clues += "$lastInterruption played ${(now - lastInterruptionAt) / 1000}s ago"
        }
        if (!isOnline()) clues += "NO INTERNET right now"
        if (lastNetworkLostAt > 0 && now - lastNetworkLostAt < 60_000) clues += "internet dropped ${(now - lastNetworkLostAt) / 1000}s ago"
        if (lastBtDisconnectAt > 0 && now - lastBtDisconnectAt < 30_000) clues += "Bluetooth device disconnected ${(now - lastBtDisconnectAt) / 1000}s ago"
        otherAppPlaying()?.let { clues += "$it started playing" }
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
            // [lastNotableAudio] is still what sounded until now, so this sees the end of its sound too.
            if (AudioAttributes.USAGE_ASSISTANT in usages || usageName(AudioAttributes.USAGE_ASSISTANT) in lastNotableAudio)
                lastAssistantAt = SystemClock.elapsedRealtime()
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
            val name = try { dev?.name ?: "a device" } catch (e: SecurityException) { "device" }
            if (intent.action == BluetoothDevice.ACTION_ACL_DISCONNECTED) {
                lastBtDisconnectAt = SystemClock.elapsedRealtime()
                DriveLog.log("Bluetooth: disconnected from $name")
            } else {
                DriveLog.log("Bluetooth: connected to $name")
            }
        }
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
