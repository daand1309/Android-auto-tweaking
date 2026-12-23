package com.daand.drivemusic

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import androidx.car.app.connection.CarConnection
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end tests on a real Android system: the real DriveMonitorService (bound by Android as a
 * notification listener) controls a fake "YouTube Music" media session. Android Auto can't run on
 * an emulator, so the car connection is fed in through the service's test hook, which uses the
 * same code path as the real Android Auto signal.
 */
@RunWith(AndroidJUnit4::class)
class DriveFlowTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instrumentation.targetContext
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var session: MediaSession

    @Volatile private var playCalls = 0
    @Volatile private var pauseCalls = 0
    @Volatile private var currentState = PlaybackState.STATE_PAUSED

    // ------------------------------------------------------------------ setup

    @Before
    fun setUp() {
        DriveLog.init(ctx)
        prefs = Prefs(ctx).apply {
            musicPackage = ctx.packageName  // our fake player lives in this package
            autoStart = true
            autoResume = true
            resumeDelaySec = 2
            startDelaySec = 0
            pauseOnDisconnect = true
            setVolumeOnConnect = false
            greetingEnabled = false
            autoOpenDriveMode = false  // each test starts clean (one test switches this on)
            greetingStyle = "sassy"
            obdEnabled = false
            animations = false   // steady timings: no launch/page animations in the way
        }
        com.daand.drivemusic.obd.ObdManager.setLiveForTest(null)
        // Old tests expect "left the car" right away; the stall test sets its own hold.
        DriveHold.holdWithoutObdMs = 0L
        DriveMonitorService.startBounceMs = 0L   // most tests pause right after starting on purpose
        DriveMonitorService.playBounceMs = 0L

        val component = ComponentName(ctx, DriveMonitorService::class.java)
        shell("cmd notification allow_listener ${component.flattenToString()}")
        NotificationListenerService.requestRebind(component)
        waitFor("monitor service to be bound", 20_000) { DriveMonitorService.instance != null }

        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
        DriveLog.clear()

        onMain {
            session = MediaSession(ctx, "FakeYouTubeMusic").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() { playCalls++; setState(PlaybackState.STATE_PLAYING) }
                    override fun onPlayFromSearch(query: String?, extras: Bundle?) { onPlay() }
                    override fun onPause() { pauseCalls++; setState(PlaybackState.STATE_PAUSED) }
                }, main)
                isActive = true
            }
            setState(PlaybackState.STATE_PAUSED)
        }
        waitFor("service to find the fake music app", 10_000) { log().contains("Watching YouTube Music") }
    }

    @After
    fun tearDown() {
        onMain {
            DriveMonitorService.instance?.simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED)
            session.release()
        }
        println("----- drive log -----\n" + log())
    }

    // ------------------------------------------------------------------ tests

    @Test
    fun monitorRunsWithoutAndroidAutoInstalled() {
        assertNotNull(DriveMonitorService.instance)
        assertEquals("not connected", prefs.lastCarState)
    }

    @Test
    fun testButtonStartsMusic() {
        onMain { service().startMusic("manual test button", requireCar = false) }
        waitFor("music to play", 10_000) { currentState == PlaybackState.STATE_PLAYING }
        assertTrue(playCalls >= 1)
        waitFor("success logged", 5_000) { log().contains("START: success") }
    }

    @Test
    fun connectingToCarStartsMusic() {
        connectCar()
        assertTrue(log().contains("=== CAR: Android Auto connected ==="))
        waitFor("success logged", 5_000) { log().contains("START: success") }
    }

    @Test
    fun autoStartOffDoesNothing() {
        prefs.autoStart = false
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_PROJECTION) }
        SystemClock.sleep(4_000)
        assertEquals(PlaybackState.STATE_PAUSED, currentState)
        assertTrue(log().contains("Auto-start is turned off"))
    }

    @Test
    fun pauseWhileDrivingIsLoggedAndAutoResumed() {
        connectCar()
        val playsBefore = playCalls
        onMain { setState(PlaybackState.STATE_STOPPED) }  // the music app stops by itself
        waitFor("pause to be logged", 5_000) { log().contains("!!! PAUSE #1 while driving") }
        waitFor("auto-resume", 15_000) { currentState == PlaybackState.STATE_PLAYING && playCalls > playsBefore }
        assertTrue(log().contains("RESUME: auto-resuming"))
    }

    @Test
    fun transientErrorBlipIsNotCountedAsPause() {
        connectCar()
        val pausesLogged = { log().split("!!! PAUSE").size - 1 }
        val before = pausesLogged()
        // Simulate the Morphe "Premium" blip: PLAYING -> ERROR -> PLAYING within the grace window.
        onMain { setState(PlaybackState.STATE_ERROR) }
        SystemClock.sleep(600)
        onMain { setState(PlaybackState.STATE_PLAYING) }
        waitFor("blip to be recognised", 4_000) { log().contains("Brief interruption") }
        SystemClock.sleep(4_000)  // past the grace period
        assertEquals("a self-recovering blip must not add a pause", before, pausesLogged())
        assertEquals(PlaybackState.STATE_PLAYING, currentState)
    }

    @Test
    fun longerErrorBlipIsStillNotAPause() {
        connectCar()
        val pausesLogged = { log().split("!!! PAUSE").size - 1 }
        val before = pausesLogged()
        // Same "Premium" blip, but recovering after ~5 s: slower than the short 3 s grace, still well
        // within the longer grace an ERROR stop gets (a user pause shows up as PAUSED, not ERROR).
        onMain { setState(PlaybackState.STATE_ERROR) }
        SystemClock.sleep(5_000)
        onMain { setState(PlaybackState.STATE_PLAYING) }
        waitFor("blip to be recognised", 4_000) { log().contains("Brief interruption") }
        SystemClock.sleep(9_000)  // well past the short grace and the recovery
        assertEquals("a self-recovering ERROR blip must not add a pause", before, pausesLogged())
        assertEquals(PlaybackState.STATE_PLAYING, currentState)
    }

    /** The same blip, but it starts as a plain PAUSED stop and only turns into ERROR a moment later:
     *  the longer grace must still apply, or it gets counted as a pause on the short one. */
    @Test
    fun aStopThatTurnsIntoErrorStillGetsTheLongerGrace() {
        connectCar()
        val pausesLogged = { log().split("!!! PAUSE").size - 1 }
        val before = pausesLogged()
        onMain { setState(PlaybackState.STATE_PAUSED) }
        SystemClock.sleep(1_200)   // still inside the short 3 s grace
        onMain { setState(PlaybackState.STATE_ERROR) }
        SystemClock.sleep(1_200)
        onMain { setState(PlaybackState.STATE_PLAYING) }
        waitFor("blip to be recognised", 4_000) { log().contains("Brief interruption") }
        SystemClock.sleep(9_000)   // well past the short grace and the recovery
        assertEquals("a blip that turned into an ERROR must not add a pause", before, pausesLogged())
        assertEquals(PlaybackState.STATE_PLAYING, currentState)
    }

    @Test
    fun autoResumeOffLeavesMusicPaused() {
        prefs.autoResume = false
        connectCar()
        onMain { setState(PlaybackState.STATE_PAUSED) }
        SystemClock.sleep(6_000)
        assertEquals(PlaybackState.STATE_PAUSED, currentState)
        assertTrue(log().contains("Auto-resume is off"))
    }

    /** The steering wheel or the music app's own pause button: the app hears no button, only that the music paused. */
    @Test
    fun aPauseOfYourOwnStaysPaused() {
        connectCar()
        onMain { setState(PlaybackState.STATE_PAUSED) }
        waitFor("taken for yours", 8_000) { log().contains("You paused the music - leaving it paused") }
        SystemClock.sleep(35_000)   // past the resume delay and the watchdog (~20 s of silence)
        assertEquals("nothing may press play over it:\n${log()}", PlaybackState.STATE_PAUSED, currentState)
    }

    /**
     * Foundations plan, Phase 0.3: one whole drive replayed - get in, music starts, the music app stops by itself,
     * it comes back, get out - and the milestones must appear in the drive log in this order. Pins what the drive
     * "brain" does before Phase 2 rebuilds it as a state machine. Made-up drive: no places, names or numbers.
     */
    @Test
    fun aWholeDriveReplaysInOrder() {
        connectCar()
        waitFor("start logged", 5_000) { log().contains("START: success") }
        onMain { setState(PlaybackState.STATE_STOPPED) }   // YouTube Music stops by itself mid-drive
        waitFor("pause logged", 5_000) { log().contains("!!! PAUSE #1 while driving") }
        waitFor("auto-resume", 15_000) { log().contains("RESUME: auto-resuming") && currentState == PlaybackState.STATE_PLAYING }
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
        waitFor("music paused on leaving", 5_000) { currentState == PlaybackState.STATE_PAUSED }
        val text = log()
        val milestones = listOf("=== CAR: Android Auto connected ===", "START: success", "!!! PAUSE #1 while driving",
            "RESUME: auto-resuming", "Paused music because you left the car")
        var from = 0
        for (m in milestones) {
            val at = text.indexOf(m, from)
            assertTrue("'$m' missing or out of order:\n$text", at >= 0)
            from = at + m.length
        }
        assertTrue(prefs.lastDrive.contains("1 pause(s)"))
    }

    @Test
    fun leavingTheCarPausesMusicAndSavesSummary() {
        connectCar()
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
        waitFor("music to pause", 5_000) { currentState == PlaybackState.STATE_PAUSED }
        assertTrue(pauseCalls >= 1)
        assertTrue(log().contains("Paused music because you left the car"))
        assertTrue(prefs.lastDrive.contains("pause(s)"))
    }

    /**
     * The greeting must stop with the car. It used to keep talking after Android Auto dropped: the
     * service stopped the radio and closed the briefing, but the active voice belonged to neither.
     * Its continuation still runs (that is where the welcome releases its busy flag) and it must not
     * start the music after the drive is gone.
     */
    /**
     * The ignition can go off while Android Auto stays connected. The radio is then playing into an
     * empty car - and its player holds a partial wake lock, so it also keeps the phone awake. Only the
     * Android-Auto-drop path used to stop it (Luna's finding 22).
     */
    @Test
    fun theIgnitionGoingOffStopsTheRadio() {
        connectCar()
        onMain { RadioPlayer.pretendPlayingForTest(Radio.Station("Test FM", "https://example.org/test.mp3")) }
        assertTrue("the radio is playing", RadioPlayer.on)
        onMain { service().simulateIgnitionOffForTest() }
        assertFalse("the radio must not keep playing to an empty car", RadioPlayer.on)
        assertTrue("and the log says so:\n" + log(),
            log().contains("off (the drive ended)") || log().contains("RADIO: Test FM off"))
        assertTrue("the radio is remembered for the next drive", prefs.radioWasOn)
    }

    /** The car screen, Home and the notification all press the monitor's buttons: with the radio on those are the radio's. */
    @Test
    fun theMusicButtonsWorkTheRadioWhileItIsOn() {
        connectCar()
        onMain { RadioPlayer.pretendPlayingForTest(Radio.Station("Test FM", "https://example.org/test.mp3")) }
        onMain { service().playPause() }
        assertFalse("pause stops the radio", RadioPlayer.on)
        assertTrue("and counts as yours: YouTube Music doesn't come on instead", service().pausedByYouForTest())
    }

    /** Android 17 silences an app without a screen in view or such a service (RoadService). */
    @Test
    fun theDrivesServiceRunsFromTheStartToTheEnd() {
        prefs.greetingEnabled = false
        connectCar()
        waitFor("the drive's service", 5_000) { RoadService.running }
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
        assertTrue("a drop may be a stall", RoadService.running)
        onMain { service().simulateIgnitionOffForTest() }
        waitFor("the service to stop after the drive", 5_000) { !RoadService.running }
        assertTrue(log(), !log().contains("SOUND: Android refused"))
    }

    @Test
    fun leavingTheCarSilencesTheVoice() {
        prefs.greetingEnabled = false       // this test brings the voice itself; the service must stop it
        connectCar()
        var continued = 0
        val g = Greeter(ctx)
        onMain {
            g.speak("Dit is een lange begroeting die anders nog even door zou praten in de auto.", dutch = true) {
                continued++
            }
        }
        var started = true
        try {
            waitFor("the voice to start talking", 3_000) { Voice.speaking }
        } catch (e: AssertionError) {
            started = false    // no text-to-speech on this emulator: the sentence ends at once
        }
        org.junit.Assume.assumeTrue("no text-to-speech on this device", started)
        val playsBefore = playCalls
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
        waitFor("the voice to be stopped", 5_000) { !Voice.speaking }
        waitFor("its owner to be released", 5_000) { continued == 1 }
        assertTrue("and the log says why:\n" + log(), log().contains("cut short (the car disconnected)"))
        SystemClock.sleep(1_000)   // a late start would show up here
        assertEquals("the car going away must not start the music", playsBefore, playCalls)
    }

    @Test
    fun greetingPlaysThenMusicStarts() {
        prefs.greetingEnabled = true
        prefs.greetingOneLine = false
        prefs.weatherEnabled = false
        prefs.greetingName = "Mr. Test"
        prefs.announceSong = true
        prefs.lastGreetingAt = 0L
        // The song is named so it cannot collide with the greeting name: the log has to keep the song
        // and must not keep the name, so the two must be distinguishable.
        highwaySong()
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_PROJECTION) }
        // Whether or not the emulator has a voice installed, music must start after the greeting.
        waitFor("music to start after the greeting", 60_000) { currentState == PlaybackState.STATE_PLAYING }
        val log = log()
        assertTrue(log, log.contains("GREETING: \"Good"))
        // The name is what the voice said, but the log is a file you share: it must not be in there.
        assertFalse("the greeting name must not reach the log:\n$log", log.contains("Mister Test"))
        assertTrue("the redacted greeting is still readable:\n$log", log.contains("Mister (name)"))
        assertTrue(log, log.contains("Up first: Highway Song by Some Artist."))
        assertTrue(log, Regex("GREETING: (spoken|no text-to-speech|speech|timed out)").containsMatchIn(log))
    }

    private fun highwaySong() {
        onMain {
            session.setMetadata(
                android.media.MediaMetadata.Builder()
                    .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, "Highway Song")
                    .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, "Some Artist")
                    .build()
            )
        }
        waitFor("song info to reach the service", 5_000) { service().currentSong()?.title == "Highway Song" }
    }

    /** The greeting as it is by default: one line, then the music, and no "now playing" over it. */
    @Test
    fun theGreetingIsOneLine() {
        prefs.greetingEnabled = true
        prefs.greetingOneLine = true
        prefs.weatherEnabled = false
        prefs.birthday = ""
        prefs.announceSong = true
        prefs.lastGreetingAt = 0L
        highwaySong()
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_PROJECTION) }
        waitFor("music to start after the greeting", 60_000) { currentState == PlaybackState.STATE_PLAYING }
        SystemClock.sleep(4_000)   // the song would be announced 2.5 s after the start
        val log = log()
        assertTrue(log, log.contains("GREETING: \"Co-driver loaded."))
        assertFalse(log, log.contains("Now playing:") || log.contains("Up first:"))
    }

    @Test
    fun noSecondGreetingOnQuickReconnect() {
        prefs.greetingEnabled = true
        prefs.weatherEnabled = false
        prefs.lastGreetingAt = System.currentTimeMillis()  // greeted a minute ago
        connectCar()
        assertTrue(log().contains("GREETING: skipped"))
    }

    /** The real-world case: phone locked with the screen off in the holder, then the car connects. */
    @Test
    fun driveModePopsUpOverTheLockScreenWhenTheCarConnects() {
        prefs.autoOpenDriveMode = true
        prefs.autoStart = false
        shell("pm grant ${ctx.packageName} android.permission.POST_NOTIFICATIONS")
        if (android.os.Build.VERSION.SDK_INT >= 34) shell("appops set ${ctx.packageName} USE_FULL_SCREEN_INTENT allow")
        val power = ctx.getSystemService(android.os.PowerManager::class.java)
        val keyguard = ctx.getSystemService(android.app.KeyguardManager::class.java)
        try {
            // Twice: the second time a banner from the first drive may still exist (the stale-banner bug).
            for (drive in 1..2) {
                onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
                closeDriveMode()
                shell("input keyevent KEYCODE_SLEEP")
                waitFor("screen to switch off (drive $drive)", 10_000) { !power.isInteractive }
                SystemClock.sleep(1_500)
                val lockedBefore = keyguard.isKeyguardLocked
                DriveLog.clear()

                onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_PROJECTION) }

                waitFor("Drive Mode to appear over the lock screen (drive $drive)", 20_000) { driveModeResumed() }
                assertTrue("screen should be woken by Drive Mode", power.isInteractive)
                val log = log()
                assertTrue(log, log.contains("Drive Mode: opening on connect"))
                if (lockedBefore) assertTrue(log, log.contains("Drive Mode: opened over the lock screen"))
            }
        } finally {
            closeDriveMode()
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
        }
    }

    /** Mid-drive service restart: Android re-delivers the same connected state on rebind -
     *  Drive Mode was already offered when the connection started, so it must not pop again. */
    @Test
    fun driveModeDoesNotPopUpAgainWhenTheServiceRestartsMidDrive() {
        prefs.autoOpenDriveMode = true
        // Start clean, then pretend the app was killed and rebound while the car stayed connected:
        // the same state arrives again, as the new instance's very first car event.
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
        onMain { service().simulateMonitorRestartForTest() }
        DriveLog.clear()
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_PROJECTION) }
        SystemClock.sleep(3_000)
        assertTrue(log().contains("Drive Mode: monitor started mid-drive"))
        assertFalse("Drive Mode must not pop up on a mid-drive rebind", driveModeResumed())
        assertFalse(log().contains("Drive Mode: opening on connect"))
    }

    /**
     * A new drive gets its own pop-up: the "already opened" mark must reset when the drive ends, or
     * Drive Mode would only ever work on the first drive after a restart.
     */
    @Test
    fun driveModeOpensAgainOnTheNextDrive() {
        prefs.autoOpenDriveMode = true
        prefs.autoStart = false
        shell("pm grant ${ctx.packageName} android.permission.POST_NOTIFICATIONS")
        if (android.os.Build.VERSION.SDK_INT >= 34) shell("appops set ${ctx.packageName} USE_FULL_SCREEN_INTENT allow")
        try {
            for (drive in 1..2) {
                // End whatever the previous iteration left behind (a disconnect ends the drive in these tests).
                if (drive > 1) {
                    onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
                    SystemClock.sleep(1_000)
                }
                closeDriveMode()
                DriveLog.clear()
                onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_PROJECTION) }
                waitFor("Drive Mode to be offered on drive $drive", 20_000) {
                    log().contains("Drive Mode: opening (")
                }
                val offers = log().split("Drive Mode: opening (").size - 1
                assertEquals("offered exactly once on drive $drive\n${log()}", 1, offers)
            }
        } finally {
            closeDriveMode()
        }
    }

    private fun driveModeResumed(): Boolean {
        var found = false
        onMain {
            found = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                .any { it is DriveModeActivity }
        }
        return found
    }

    private fun closeDriveMode() {
        onMain {
            androidx.test.runner.lifecycle.Stage.values().forEach { stage ->
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(stage).filterIsInstance<DriveModeActivity>().forEach { it.finish() }
            }
        }
        SystemClock.sleep(500)
    }

    @Test
    fun everyPageOpensWithoutCrashingIncludingTheVoicePage() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            var pages = emptyList<String>()
            sc.onActivity { pages = it.pageNamesForTest() }
            for (p in pages) {
                sc.onActivity { it.openPageForTest(p) }
                SystemClock.sleep(if (p == "VOICE") 4_000 else 300)  // voice page loads the speech engine
                sc.onActivity { a -> assertTrue("page $p", !a.isFinishing) }
            }
            // Butler style on and off again, with the voice page open.
            prefs.greetingStyle = "butler"
            sc.onActivity { it.openPageForTest("VOICE") }
            SystemClock.sleep(1_000)
            sc.onActivity { it.openPageForTest("HOME") }
            prefs.greetingStyle = "sassy"
        }
    }

    @Test
    fun screensOpenWithoutCrashing() {
        ActivityScenario.launch(MainActivity::class.java).use { it.onActivity { a -> assertTrue(!a.isFinishing) } }
        DriveLog.log("!!! PAUSE #1 while driving. Clues: test")
        ActivityScenario.launch(LogActivity::class.java).use { it.onActivity { a -> assertTrue(!a.isFinishing) } }
        // Drive Mode: skip the intro overlay and verify the control buttons actually have size
        // (a weighted-layout bug once made them collapse to zero height).
        ActivityScenario.launch(DriveModeActivity::class.java).use { scenario ->
            SystemClock.sleep(600)  // let it lay out
            scenario.onActivity { a ->
                assertTrue(!a.isFinishing)
                val buttons = mutableListOf<android.view.View>()
                fun walk(v: android.view.View) {
                    if (v is android.widget.Button || v is android.widget.ImageButton) buttons += v
                    if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
                }
                walk(a.window.decorView)
                assertTrue("expected control buttons", buttons.size >= 4)
                assertTrue("buttons must have a visible size", buttons.any { it.width > 0 && it.height > 0 })
            }
        }
    }

    @Test
    fun driveModeClosesWhenYouLeaveTheCarButNotWhenOpenedWhileParked() {
        prefs.autoStart = false
        fun openDriveMode() = ctx.startActivity(
            android.content.Intent(ctx, DriveModeActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))

        // Opened by hand while parked: stays open.
        openDriveMode()
        waitFor("Drive Mode to open", 10_000) { driveModeResumed() }
        SystemClock.sleep(4_000)
        assertTrue("Drive Mode opened while parked must stay open", driveModeResumed())
        closeDriveMode()

        // Open during a drive, then leave the car: closes by itself (no screen left on in your pocket).
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_PROJECTION) }
        openDriveMode()
        waitFor("Drive Mode to open", 10_000) { driveModeResumed() }
        SystemClock.sleep(3_500)  // let it see the car connected
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
        waitFor("Drive Mode to close after leaving the car", 10_000) { !driveModeResumed() }
        assertTrue(log().contains("Drive Mode: closed - you left the car"))
    }

    @Test
    fun briefingPopsUpOnTheCarScreenAndIsRemovedWhenDone() {
        shell("pm grant ${ctx.packageName} android.permission.POST_NOTIFICATIONS")
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        fun shown() = nm.activeNotifications.firstOrNull { it.id == 8 }

        // Not in the car (e.g. the test button at home): nothing on a car screen.
        assertEquals(0, Briefing.start(ctx, "Welcome.", "Parked test"))
        SystemClock.sleep(500)
        assertTrue(shown() == null)

        prefs.autoStart = false
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_PROJECTION) }
        var t = 0
        onMain { t = Briefing.start(ctx, "Good morning Mr. Smith.", "It's 4 degrees.") }
        waitFor("the briefing pop-up", 5_000) { shown() != null }
        // The access is for the music only: Android hands the monitor no notification, not even this one (the manifest's filter).
        assertEquals("notifications the monitor can see", 0, service().activeNotifications.size)
        val car = androidx.car.app.notification.CarAppExtender(shown()!!.notification)
        assertEquals("Good morning Mr. Smith.", car.contentTitle.toString())
        assertEquals(androidx.core.app.NotificationManagerCompat.IMPORTANCE_HIGH, car.importance)

        onMain { Briefing.end(ctx, t - 1) }  // an older greeting finishing must NOT remove this one
        SystemClock.sleep(500)
        assertTrue("newer briefing must stay", shown() != null)
        onMain { Briefing.end(ctx, t) }
        waitFor("the briefing pop-up to be removed", 5_000) { shown() == null }
        assertTrue(Briefing.text == null)
    }

    @Test
    fun driveModeShowsBigRedAndGreenButtonsForAnUpdate() {
        ctx.startActivity(android.content.Intent(ctx, DriveModeActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor("Drive Mode to open", 10_000) { driveModeResumed() }
        var answer: Boolean? = null
        onMain {
            UpdatePrompt.open(ctx, "News", "I do apologise, sir, but there is an update. Shall I go ahead?")
            UpdatePrompt.awaitAnswer(ctx) { answer = it }
        }
        var red: android.widget.Button? = null
        waitFor("the red button", 5_000) {
            onMain {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<DriveModeActivity>()
                    .firstOrNull()?.let { a ->
                        fun find(v: android.view.View) {
                            if (v is android.widget.Button && v.contentDescription == "Not interested" && v.width > 0 && v.height > 0) red = v
                            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
                        }
                        find(a.window.decorView)
                    }
            }
            red != null
        }
        onMain { red!!.performClick() }
        waitFor("the answer", 3_000) { answer != null }
        assertEquals(false, answer)
        assertTrue(UpdatePrompt.question == null)
        closeDriveMode()
    }

    @Test
    fun carMediaAppShowsTheMenuControlsMusicAndDoesNotBlockAutoResume() {
        prefs.autoResume = true
        var browser: android.media.browse.MediaBrowser? = null
        var children: List<String> = emptyList()
        onMain {
            browser = android.media.browse.MediaBrowser(ctx,
                ComponentName(ctx, com.daand.drivemusic.car.DriveMediaService::class.java),
                object : android.media.browse.MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        browser!!.subscribe(browser!!.root, object : android.media.browse.MediaBrowser.SubscriptionCallback() {
                            override fun onChildrenLoaded(parentId: String, items: MutableList<android.media.browse.MediaBrowser.MediaItem>) {
                                children = items.map { it.mediaId!! }
                            }
                        })
                    }
                }, null)
            browser!!.connect()
        }
        try {
            waitFor("the car media menu", 10_000) { children.isNotEmpty() }
            assertTrue(children.toString(), children.containsAll(listOf(com.daand.drivemusic.car.MediaMenu.WELCOME, com.daand.drivemusic.car.MediaMenu.RESUME)))

            // Menu item toggles auto-resume (and back).
            val controller = android.media.session.MediaController(ctx, browser!!.sessionToken)
            onMain { controller.transportControls.playFromMediaId(com.daand.drivemusic.car.MediaMenu.RESUME, null) }
            waitFor("auto-resume off", 5_000) { !prefs.autoResume }
            onMain { controller.transportControls.playFromMediaId(com.daand.drivemusic.car.MediaMenu.RESUME, null) }
            waitFor("auto-resume on", 5_000) { prefs.autoResume }

            // Drive with the media app open: its mirror must NOT count as "another app playing".
            connectCar()
            SystemClock.sleep(3_500)  // let the mirror pick up "playing"
            val playsBefore = playCalls
            onMain { setState(PlaybackState.STATE_STOPPED) }
            waitFor("auto-resume with the car media app open", 15_000) { currentState == PlaybackState.STATE_PLAYING && playCalls > playsBefore }
            assertTrue(!log().contains("another app is playing (${ctx.packageName})"))

            // Its pause button reaches the music - and it STAYS paused (no auto-resume over your own pause).
            onMain { controller.transportControls.pause() }
            waitFor("pause from the car media app", 5_000) { currentState == PlaybackState.STATE_PAUSED }
            SystemClock.sleep(6_000)  // longer than the 2 s resume delay used in tests
            assertEquals("auto-resume must respect a pause from the car", PlaybackState.STATE_PAUSED, currentState)
            assertTrue(log().contains("Car media: pause (you asked - won't auto-resume)"))
        } finally {
            onMain { browser?.disconnect() }
        }
    }

    @Test
    fun musicStoppingRightAfterItStartedIsStartedAgainQuickly() {
        // As seen on the real ASX: ~1 s after the app starts the music, it stops by itself.
        DriveMonitorService.startBounceMs = 6_000L
        prefs.resumeDelaySec = 30   // so a normal auto-resume couldn't be what brings it back in time
        connectCar()
        onMain { setState(PlaybackState.STATE_PAUSED) }
        waitFor("music started again", 9_000) { currentState == PlaybackState.STATE_PLAYING }
        assertTrue(log().contains("pressing play again"))
        assertTrue("not counted as a pause", !log().contains("PAUSE #"))
        // While it settles (17 Nov drive: four stops in 30 s): up to 3 quick restarts, then a normal pause.
        val maxRestarts = StartRules.MAX_QUICK_RESTARTS
        for (n in 2..maxRestarts) {
            SystemClock.sleep(500)
            onMain { setState(PlaybackState.STATE_PAUSED) }
            waitFor("quick restart $n", 9_000) {
                currentState == PlaybackState.STATE_PLAYING && log().contains("$n of $maxRestarts")
            }
        }
        assertTrue("still not counted", !log().contains("PAUSE #"))
        SystemClock.sleep(500)
        onMain { setState(PlaybackState.STATE_PAUSED) }
        waitFor("the fourth stop counted as a pause", 8_000) { log().contains("PAUSE #1") }
    }

    @Test
    fun aStopRightAfterAnyPlayIsPlayedAgainAndNeverTakenForYours() {
        // 26 Nov: YouTube Music paused ~1.1 s after almost every play, and the app took the second one as
        // "you paused again - deliberate" and switched auto-resume off for the drive.
        DriveMonitorService.playBounceMs = StartRules.BOUNCE_MS
        connectCar()
        SystemClock.sleep(StartRules.BOUNCE_MS + 1_000)   // well after the start: these are plays mid-drive
        repeat(2) { n ->
            // A short blip first, so there is a fresh "started playing" to measure from (the state was already PLAYING).
            onMain { setState(PlaybackState.STATE_PAUSED) }
            SystemClock.sleep(200)
            onMain { setState(PlaybackState.STATE_PLAYING) }
            SystemClock.sleep(1_100)
            onMain { setState(PlaybackState.STATE_PAUSED) }
            waitFor("played again after bounce ${n + 1}", 9_000) {
                currentState == PlaybackState.STATE_PLAYING && log().contains("${n + 1} of ${StartRules.MAX_BOUNCES}")
            }
        }
        assertTrue("not counted as pauses", !log().contains("PAUSE #"))
        assertTrue("not taken for yours", !log().contains("You paused the music"))
    }

    @Test
    fun stallAndRestartRebootingTheRadioKeepsTheSameDrive() {
        DriveHold.holdWithoutObdMs = 60_000L
        prefs.rememberParking = false
        connectCar()
        val newDrives = { log().split("=== CAR: Android Auto connected ===").size - 1 }
        val drivesBefore = newDrives()

        // Stall + restart: the starter's voltage dip reboots the head unit, Android Auto drops.
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
        waitFor("music paused on the drop", 5_000) { currentState == PlaybackState.STATE_PAUSED }
        assertEquals(DriveHold.STATE, prefs.lastCarState)
        assertTrue(log().contains("holding the drive"))

        // The radio is back ~20 s later (shortened here): same drive, no new greeting, music back on.
        SystemClock.sleep(2_000)
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_PROJECTION) }
        waitFor("music back after the radio rebooted", 10_000) { currentState == PlaybackState.STATE_PLAYING }
        assertTrue(log().contains("same drive continues"))
        assertEquals("no new drive started", drivesBefore, newDrives())
        assertTrue(!log().contains("drive ended"))
        assertEquals("Android Auto connected", prefs.lastCarState)

        // As seen on the real ASX: Android Auto pauses the music once more while it settles. That's
        // put back within a few seconds and not counted as a pause.
        val pausesBefore = Regex("""PAUSE #""").findAll(log()).count()
        onMain { setState(PlaybackState.STATE_PAUSED) }
        waitFor("music back after Android Auto settled", 8_000) { currentState == PlaybackState.STATE_PLAYING }
        assertTrue(log().contains("settles after reconnecting"))
        assertEquals("not counted as a pause", pausesBefore, Regex("""PAUSE #""").findAll(log()).count())

        // Really leaving: the drive ends once the hold runs out.
        DriveHold.holdWithoutObdMs = 0L
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_NOT_CONNECTED) }
        // The summary line, not any "drive ended": "GREETING: cancelled (the drive ended)" is logged first.
        waitFor("drive to end", 10_000) { log().contains("=== CAR: drive ended") }
        assertEquals("not connected", prefs.lastCarState)
    }

    /** Drive Mode is full screen: no status bar, no navigation bar - and they go away again after showing. */
    @Test
    fun driveModeIsFullScreen() {
        ctx.startActivity(android.content.Intent(ctx, DriveModeActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor("Drive Mode to open", 10_000) { driveModeResumed() }
        var a: DriveModeActivity? = null
        onMain { a = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<DriveModeActivity>().first() }
        fun barsShowing(): Boolean { var shown = true
            onMain { val i = androidx.core.view.ViewCompat.getRootWindowInsets(a!!.window.decorView)
                shown = i == null || i.isVisible(androidx.core.view.WindowInsetsCompat.Type.statusBars()) ||
                    i.isVisible(androidx.core.view.WindowInsetsCompat.Type.navigationBars()) }
            return shown }
        waitFor("the system bars to hide", 5_000) { !barsShowing() }
        // Something brings them back (a pop-up, a swipe): within a few seconds they're gone again.
        onMain { androidx.core.view.WindowInsetsControllerCompat(a!!.window, a!!.window.decorView).show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
        // (Whether they visibly appear in between depends on timing and the legacy full-screen flag - it
        // made this flaky on 20 Nov. What matters: a few seconds later they're hidden.)
        SystemClock.sleep(500)
        waitFor("the bars to hide again", 8_000) { !barsShowing() }
        assertTrue(log().contains("Drive Mode: full screen"))
        onMain { a!!.finish() }
    }

    @Test
    fun driveModeTabsSwipeBetweenMusicAndCar() {
        ctx.startActivity(android.content.Intent(ctx, DriveModeActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        waitFor("Drive Mode to open", 10_000) { driveModeResumed() }
        var activity: DriveModeActivity? = null
        onMain {
            activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<DriveModeActivity>().first()
        }
        val a = activity!!
        // Drive Mode opens on the Car tab, the first one (3 Dec).
        val CAR = DriveModeActivity.TAB_CAR; val MUSIC = DriveModeActivity.TAB_MUSIC; val GO = DriveModeActivity.TAB_GO
        assertEquals(CAR, a.currentTab())
        // The tab buttons are big enough to find and hit at a glance, and tapping one switches tabs.
        var carTab: android.widget.TextView? = null
        onMain {
            fun find(v: android.view.View) {
                if (v is android.widget.TextView && v.text.toString().trim() == "Music" && v.isShown) carTab = v
                if (v is android.view.ViewGroup) for (k in 0 until v.childCount) find(v.getChildAt(k))
            }
            find(a.window.decorView)
        }
        val minPx = (56 * ctx.resources.displayMetrics.density).toInt()
        assertTrue("Music tab is ${carTab?.height}px tall, want >= $minPx", (carTab?.height ?: 0) >= minPx)
        onMain { carTab!!.performClick() }
        SystemClock.sleep(500)
        assertEquals("tapping the Music tab opens it", MUSIC, a.currentTab())
        onMain { a.pagerForTest().goTo(MUSIC, animate = false) }
        SystemClock.sleep(300)
        val instr = InstrumentationRegistry.getInstrumentation()

        /** A real finger swipe across the screen, starting at (startX, y). */
        fun swipe(fromX: Float, toX: Float, y: Float) {
            val t0 = SystemClock.uptimeMillis()
            instr.sendPointerSync(android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, fromX, y, 0))
            for (i in 1..10) {
                val x = fromX + (toX - fromX) * i / 10
                instr.sendPointerSync(android.view.MotionEvent.obtain(t0, t0 + i * 15L, android.view.MotionEvent.ACTION_MOVE, x, y, 0))
            }
            instr.sendPointerSync(android.view.MotionEvent.obtain(t0, t0 + 180, android.view.MotionEvent.ACTION_UP, toX, y, 0))
            instr.waitForIdleSync()
            SystemClock.sleep(400)
        }
        val pager = a.pagerForTest()
        val loc = IntArray(2)
        onMain { pager.getLocationOnScreen(loc) }
        val w = pager.width.toFloat()
        val midY = loc[1] + pager.height * 0.5f

        // Swipe left -> the Go tab (Car · Music · Go · Radio).
        swipe(loc[0] + w * 0.85f, loc[0] + w * 0.1f, midY)
        assertEquals("swipe left opens the Go tab", GO, a.currentTab())
        // The Go tab: fuel, Home / Work and calls, each a big button.
        var goRows = 0
        onMain {
            fun find(v: android.view.View) {
                if (v is android.widget.TextView && v.isShown && v.text.toString() in setOf("Fuel", "Home", "Work", "Call")) goRows++
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
            }
            find(a.window.decorView)
        }
        assertEquals("Go tab shows the Fuel, Home, Work and Call tiles", 4, goRows)
        // Swipe right -> back to music.
        swipe(loc[0] + w * 0.1f, loc[0] + w * 0.85f, midY)
        assertEquals(MUSIC, a.currentTab())

        // A swipe that STARTS on a big button still switches tabs (and doesn't press it).
        var play: android.view.View? = null
        onMain {
            fun find(v: android.view.View) {
                if (v is android.widget.ImageButton && (v.contentDescription == "Play" || v.contentDescription == "Pause") && v.isShown) play = v
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
            }
            find(a.window.decorView)
        }
        val b = IntArray(2)
        onMain { play!!.getLocationOnScreen(b) }
        val playCallsBefore = playCalls
        swipe(b[0] + play!!.width * 0.9f, b[0] - w * 0.6f, b[1] + play!!.height / 2f)
        assertEquals("swipe from a button switches tabs", GO, a.currentTab())
        assertEquals("...without pressing the button", playCallsBefore, playCalls)

        // Tapping a tab name switches too; the car tab shows its guidance without OBD.
        onMain { pager.goTo(MUSIC) }
        SystemClock.sleep(400)
        assertEquals(MUSIC, a.currentTab())
        onMain { pager.goTo(CAR) }
        SystemClock.sleep(1_500)
        var guidance = ""
        onMain {
            fun find(v: android.view.View) {
                if (v is android.widget.TextView && v.text.contains("Car data (OBD)")) guidance = v.text.toString()
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
            }
            find(a.window.decorView)
        }
        assertTrue("car tab explains how to get data: '$guidance'", guidance.isNotEmpty())

        // With (long) live values, every number must fit its tile on this screen - nothing cut off.
        prefs.obdEnabled = true
        val trip = com.daand.drivemusic.obd.Trip()
        for (i in 0..200) trip.add(com.daand.drivemusic.obd.CarSnapshot(i * 5_000L, rpm = 2500, speedKmh = 88, litresPerHour = 5.6))
        com.daand.drivemusic.obd.ObdManager.setLiveForTest(com.daand.drivemusic.obd.CarSnapshot(System.currentTimeMillis(),
            coolantC = 104, rpm = 6750, speedKmh = 188, volts = 14.35, ambientC = -12, litresPerHour = 12.4,
            codes = listOf("P0420", "P0171"), checkEngine = true, extra = mapOf(0x11 to 100.0, 0x04 to 100.0, 0x0F to -8.0)), trip)
        // The tiles are hidden while OBD is off and come back on the next refresh (every 3 s without
        // live data): give that refresh plus a layout pass time before measuring.
        SystemClock.sleep(5_000)
        val problems = mutableListOf<String>()
        var tiles = 0
        // Twice: the second time with the other numbers, which a tap brings up.
        for (round in 1..2) onMain {
            var numbers: android.view.View? = null
            fun check(v: android.view.View) {
                if (v is android.widget.TextView && v.isShown && v.maxLines == 1 && v.text.isNotEmpty() && v.text != "—" && v.text.length >= 2) {
                    tiles++
                    val fits = v.paint.measureText(v.text.toString()) <= v.width - v.compoundPaddingLeft - v.compoundPaddingRight + 1
                    val layout = v.layout
                    if (!fits || (layout != null && layout.getEllipsisCount(0) > 0)) problems += "'${v.text}' (${v.width}px)"
                }
                if (v.contentDescription == "Tap for the other numbers") numbers = v
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) check(v.getChildAt(i))
            }
            check(a.window.decorView)
            assertTrue("the numbers can be tapped", numbers!!.performClick())
        }
        assertTrue("expected the live numbers to show, saw $tiles", tiles >= 12)
        assertTrue("values cut off: $problems", problems.isEmpty())
        com.daand.drivemusic.obd.ObdManager.setLiveForTest(null)
        prefs.obdEnabled = false
        closeDriveMode()
    }

    @Test
    fun parkedSpotIsDeletedWhenTheCarDrivesAgain() {
        prefs.parkedSpot = Parking.Spot(52.09, 5.12, 8f, System.currentTimeMillis()).encode()
        assertTrue(Parking.spot(ctx) != null)
        connectCar()
        assertEquals("", prefs.parkedSpot)
        assertTrue(log().contains("old spot removed"))
    }

    // ------------------------------------------------------------------ helpers

    private fun connectCar() {
        onMain { service().simulateCarStateForTest(CarConnection.CONNECTION_TYPE_PROJECTION) }
        waitFor("music to start on connect", 10_000) { currentState == PlaybackState.STATE_PLAYING }
    }

    private fun setState(state: Int) {
        currentState = state
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(state, 0L, if (state == PlaybackState.STATE_PLAYING) 1f else 0f)
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY_FROM_SEARCH)
                .build()
        )
    }

    private fun service() = DriveMonitorService.instance!!

    private fun log() = DriveLog.readAll()

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun shell(cmd: String) {
        instrumentation.uiAutomation.executeShellCommand(cmd).use { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).readBytes()
        }
    }

    private fun waitFor(what: String, timeoutMs: Long, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (cond()) return
            SystemClock.sleep(200)
        }
        throw AssertionError("Timed out waiting for $what.\n----- drive log -----\n${log()}")
    }
}
