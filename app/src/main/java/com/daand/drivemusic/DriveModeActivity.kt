package com.daand.drivemusic

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.daand.drivemusic.drive.tabs.CarTab
import com.daand.drivemusic.drive.tabs.DriveKit
import com.daand.drivemusic.drive.tabs.GoTab
import com.daand.drivemusic.drive.tabs.MusicTab
import com.daand.drivemusic.drive.tabs.RadioTab
import com.daand.drivemusic.drive.tabs.SheetItem
import com.daand.drivemusic.drive.tabs.fitText
import com.daand.drivemusic.drive.tabs.obdOn

/**
 * Big-button, full-screen dashboard for the phone in its holder. Large touch targets, high
 * contrast, stays awake, hides the system bars. Controls the music via the running service.
 */
@SuppressLint("SetTextI18n")
class DriveModeActivity : Activity() {

    internal val handler = Handler(Looper.getMainLooper())
    internal lateinit var rootFrame: android.widget.FrameLayout
    /** Sizes and the shared tile builders for the tabs. */
    internal val kit = DriveKit(this)
    internal val go = GoTab(this)
    private val radio = RadioTab(this)
    private val carTab = CarTab(this)
    internal val music = MusicTab(this)
    private var promptView: View? = null
    /** The bottom-left button: plays the welcome - and cuts it short while it's talking. */

    /** Opened as the demo drive (see [EXTRA_DEMO]). */
    internal var demo = false

    /**
     * The demo's badge, top left: "Demo · Leiden" with a line that fills as the drive goes; at the end
     * "Demo finished · tap to drive again". A tap restarts it.
     */
    private fun addDemoBadge(frame: android.widget.FrameLayout) {
        val dutch = Prefs(this).greetingDutch
        val label = TextView(this).apply {
            setTextColor(Style.SOFT); textSize = 13f; typeface = Ui.MEDIUM; maxLines = 1; includeFontPadding = false
            contentDescription = if (dutch) "Demorit, tik om opnieuw te beginnen" else "Demo drive, tap to start again"
        }
        val bar = View(this).apply { background = Style.rounded(Style.PRIMARY, dp(2).toFloat()) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Its own width: left to itself the box was as wide as the empty bar, so nothing of the badge ever showed.
            addView(label, LinearLayout.LayoutParams(-2, -2))
            addView(bar, LinearLayout.LayoutParams(0, dp(2)).apply { topMargin = dp(3) })
            setPadding(dp(24), dp(if (wide) 4 else 12), dp(24), dp(16))
            Feel.press(this)
            setOnClickListener {
                com.daand.drivemusic.drive.DemoDrive.start(this@DriveModeActivity)
                DriveLog.log("DEMO: started again")
            }
        }
        // Above everything: in the corner upright (the camera hole is in the middle), in the middle on its side.
        frame.addView(box, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.TOP or if (wide) Gravity.CENTER_HORIZONTAL else Gravity.START))
        val tick = object : Runnable {
            override fun run() {
                val d = com.daand.drivemusic.drive.DemoDrive
                label.text = if (d.finished()) (if (dutch) "Demo klaar · tik om opnieuw te rijden" else "Demo finished · tap to drive again")
                    else ("Demo · " + d.town) + carTab.fps?.let {
                        " · ${it.fps(android.os.SystemClock.uptimeMillis()).toInt()} fps" + (if (carTab.car3d?.held == true) " (held)" else "") }.orEmpty()
                (bar.layoutParams as LinearLayout.LayoutParams).let { lp ->
                    val w = (label.width * d.progress()).toInt()
                    if (lp.width != w) { lp.width = w; bar.layoutParams = lp }
                }
                handler.postDelayed(this, 500)
            }
        }
        handler.post(tick)
    }

    /** "There is an update" -> big green / red buttons over the whole screen until you answer. */
    private val promptChanged: () -> Unit = {
        val q = UpdatePrompt.question
        if (q == null) {
            promptView?.let { rootFrame.removeView(it) }
            promptView = null
        } else if (promptView == null) {
            promptView = buildPrompt(q).also { rootFrame.addView(it, android.widget.FrameLayout.LayoutParams(-1, -1)) }
        }
    }

    override fun onDestroy() {
        if (open?.get() === this) open = null
        stopFrameWatch()
        if (demo) { if (!isChangingConfigurations) stopDemo() } else carTab.logScene()
        UpdatePrompt.removeListener(promptChanged)
        radio.onDestroy()
        handler.removeCallbacksAndMessages(null)   // nothing scheduled may run on a closed screen
        super.onDestroy()
    }

    private fun stopDemo() {
        if (!com.daand.drivemusic.drive.DemoDrive.active) return
        if (carTab.rustFps != null) carTab.logScene() else carTab.car3d?.fps?.let { DriveLog.log("DEMO: fps - ${it.summary()}") }
        com.daand.drivemusic.drive.DemoDrive.stop(); DriveLog.log("DEMO: ended")
    }

    /** Left with Home: Android can keep this screen for hours, and a demo still playing would be the car on the next real drive. */
    override fun onStop() {
        super.onStop()
        if (demo && !isChangingConfigurations) { stopDemo(); finish() }
    }

    private fun buildPrompt(question: String): View = LinearLayout(this).apply {
        orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = com.daand.drivemusic.drive.SkyDrawable()  // solid: nothing shows through behind the question
        isClickable = true  // don't let taps fall through to the music buttons
        val pad = if (wide) dp(14) else dp(24)
        setPadding(pad, pad, pad, pad)
        val q = TextView(this@DriveModeActivity).apply {
            text = question
            setTextColor(Style.TEXT); gravity = Gravity.CENTER
            // The butler's hat: a line icon above the question (when the butler is on).
            if (Prefs(this@DriveModeActivity).butler) {
                setCompoundDrawablesRelative(null, LineIcon(LineIcon.Kind.HAT, Style.TEXT).apply { setBounds(0, 0, dp(40), dp(40)) }, null, null)
                compoundDrawablePadding = dp(8)
            }
            typeface = Ui.MEDIUM; fitText(14, 26, 8)
        }
        val buttons = LinearLayout(this@DriveModeActivity).apply {
            orientation = if (wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        val no = answerButton(R.drawable.ic_answer_no, "No thanks", Style.DANGER) { UpdatePrompt.answer(this@DriveModeActivity, false) }
            .apply { contentDescription = "Not interested" }
        val yes = answerButton(R.drawable.ic_answer_yes, "Go ahead", 0xFF2E7D32.toInt()) { UpdatePrompt.answer(this@DriveModeActivity, true) }
        if (wide) {
            buttons.addView(yes, vLp(weight = 1f)); buttons.addView(no, vLp(weight = 1f))
            addView(q, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.2f).apply { marginEnd = dp(10) })
            addView(buttons, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        } else {
            buttons.addView(no, hLp(1f)); buttons.addView(yes, hLp(1f))
            addView(q, vLp(weight = 1.2f))
            addView(buttons, vLp(weight = 2f))
        }
    }
    private fun answerButton(icon: Int, label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; setTextColor(Color.WHITE)
        typeface = Ui.MEDIUM; fitText(14, 26, 1)
        val d = getDrawable(icon)!!.mutate().apply { setBounds(0, 0, dp(40), dp(40)) }
        setCompoundDrawablesRelative(null, d, null, null); compoundDrawableTintList = Style.tint(Color.WHITE)
        background = Style.button(color, dp(Style.R_BIG).toFloat()); stateListAnimator = null
        setOnClickListener { onClick() }
        Feel.press(this)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (closeIfLeftCar()) return
            val onCar = ::pager.isInitialized && pager.current == TAB_CAR
            if (pager.current <= TAB_MUSIC) carTab.tick()   // the car and its road stand behind both
            if (!onCar) music.tick()
            carTab.updateStrip()
            if (roomFor != carTab.stripShown) { roomFor = carTab.stripShown; go.room(topRoom); radio.room(topRoom) }
            backdrop.invalidate()   // the light outside moves on
            // On the Radio tab: the stations near you follow you (looked up again when 10 minutes are up).
            if (::pager.isInitialized && pager.current == TAB_RADIO) radio.tick()
            // Live car data (car tab, or the numbers above the tabs): every second. Otherwise every 3 s.
            val live = (onCar || carTab.stripShown) && Prefs(this@DriveModeActivity).obdOn && com.daand.drivemusic.obd.ObdManager.live() != null
            handler.postDelayed(this, if (live) 1000L else 3000L)
        }
    }

    // ---------------------------------------------------------------- tabs

    private lateinit var pager: SwipePager
    private val tabLabels = mutableListOf<TextView>()

    /** The sky behind the tabs without the road (Go, Radio, the car switched off). */
    private lateinit var backdrop: View
    /** Everything over the scene: the pages, the tab names and the small numbers. */
    private lateinit var content: View
    private var roomFor: Boolean? = null
    /** Above the tiles of Go and Radio: the small numbers' line, when there is one. */
    internal val topRoom get() = dp(if (carTab.stripShown) (if (wide) 64 else 104) else if (wide) 12 else 44)

    /** The scene (or the sky) fills the screen; the pages slide over it, the tab names stay at the bottom: that's where the thumb is. */
    private fun buildTabs(): View {
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), 0, dp(12), dp(if (wide) 4 else 14)) }
        val dutch = Prefs(this).greetingDutch
        // The car first: it's where Drive Mode opens (the car carries on from the home screen), then the rest.
        listOf(LineIcon.Kind.GAUGE to if (dutch) "Auto" else "Car", LineIcon.Kind.MUSIC to if (dutch) "Muziek" else "Music",
            LineIcon.Kind.NAV to "Go", LineIcon.Kind.RADIO to "Radio").forEachIndexed { i, (icon, label) ->
            val size = dp(if (wide) 22 else 25)
            val tv = TextView(this).apply {
                text = label; textSize = if (wide) 15f else 13f; gravity = Gravity.CENTER; maxLines = 1; typeface = Ui.MEDIUM; setTextColor(Style.TEXT)
                val d = LineIcon(icon, Style.TEXT).apply { setBounds(0, 0, size, size) }
                // Upright: icon above the word (four tabs fit side by side); on its side: before it.
                if (wide) setCompoundDrawablesRelative(d, null, null, null) else setCompoundDrawablesRelative(null, d, null, null)
                compoundDrawablePadding = dp(if (wide) 8 else 5)
                // (A start icon sits at the view's edge: the sides are filled up so icon and word stand together in the middle.)
                if (wide) { val side = ((resources.displayMetrics.widthPixels - dp(24)) / 4 - size - dp(8) - paint.measureText(label).toInt()) / 2 - dp(1); setPadding(side, 0, side, 0) }
                else setPadding(0, dp(9), 0, dp(6))
                setOnClickListener {
                    val new = i != pager.current
                    pager.goTo(i)
                    if (new) when (i) { TAB_GO -> go.rise.start(); TAB_RADIO -> radio.rise.start() }   // a swipe brings the page in by itself
                }
                Feel.press(this, 0.97f)
            }
            tabLabels += tv
            bar.addView(tv, LinearLayout.LayoutParams(0, dp(if (wide) 56 else 66), 1f))
        }
        pager = SwipePager(this)
        pager.addPage(carTab.build())
        pager.addPage(music.build())
        pager.addPage(go.build())
        pager.addPage(radio.build())
        pager.onPageChanged = { i ->
            highlightTab(i)
            // Only the Car tab asks the car fast: the numbers above the tabs are fine at the normal pace
            // (fast everywhere overloaded the ELM327 - 37% unanswered on 18 Nov).
            com.daand.drivemusic.obd.ObdManager.liveView = i == TAB_CAR
            if (i == TAB_GO) go.refresh()
            if (i == TAB_RADIO) radio.refresh()
            handler.removeCallbacks(tick); handler.post(tick)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(pager, LinearLayout.LayoutParams(-1, 0, 1f)); addView(bar, LinearLayout.LayoutParams(-1, -2))
        }
        highlightTab(0)
        return android.widget.FrameLayout(this).apply {
            addView(column, -1, -1)
            addView(carTab.buildStrip(), android.widget.FrameLayout.LayoutParams(-1, dp(if (wide) 52 else 56), Gravity.TOP).apply { topMargin = dp(if (wide) 10 else 44) })
            pager.onMoved = ::sceneBehind; sceneBehind(0f)
        }
    }

    /** What is behind the pages while they stand at [at] (0 = Car .. 3 = Radio): the road behind Car and Music, the sky behind the rest. */
    private fun sceneBehind(at: Float) {
        val gone = (at - TAB_MUSIC).coerceIn(0f, 1f)
        carTab.car3d?.behindMusic = at.coerceIn(0f, 1f)
        carTab.stage?.let { it.alpha = 1f - gone; it.visibility = if (gone < 1f) View.VISIBLE else View.INVISIBLE }
        backdrop.visibility = if (carTab.stage == null || gone > 0f) View.VISIBLE else View.INVISIBLE
        carTab.showStrip(at)
    }

    private fun highlightTab(i: Int) {
        tabLabels.forEachIndexed { idx, tv ->
            tv.alpha = if (idx == i) 1f else 0.6f
            tv.isSelected = idx == i
            if (idx == i && highlighted != i && highlighted >= 0) Motion.nudge(tv)
        }
        highlighted = i
    }
    /** The tab highlighted last (-1: none yet, so the first one isn't animated). */
    private var highlighted = -1

    /** Test hook: which tab is showing / switch tab. */
    @androidx.annotation.VisibleForTesting internal fun currentTab() = pager.current
    internal fun goToTab(i: Int) = pager.goTo(i)
    internal val pagerReady get() = ::pager.isInitialized
    /** The road last handed to the 3D car (memory only; the emulator's road test bench reads it). */
    val lastRoad get() = carTab.lastRoad
    /** How smoothly Rust draws the scene; null when it does not. */
    @androidx.annotation.VisibleForTesting internal fun rustFpsForTest() = carTab.rustFps
    @androidx.annotation.VisibleForTesting internal fun failRustForTest() = carTab.rustFailed("a test")
    @androidx.annotation.VisibleForTesting internal fun rustDrawsForTest() = carTab.car3d?.rustScene == true
    @androidx.annotation.VisibleForTesting internal fun pagerForTest() = pager
    @androidx.annotation.VisibleForTesting internal fun tabForTest(i: Int): View = tabLabels[i]
    @androidx.annotation.VisibleForTesting internal fun showMoreForTest() = music.showMore()
    @androidx.annotation.VisibleForTesting internal fun closeSheetForTest() = go.closeSheet()

    /**
     * Drive Mode at 60 Hz, not the A57's 120: the 3D scene (road, buildings, markings) is redrawn every frame, and at
     * 120 Hz the phone had twice the work and dropped frames unevenly (owner, 9 Dec 2026: "terrible performance").
     * 60 smooth frames look better than 120 uneven ones. Only a wish: the system decides.
     */
    private fun sixtyHz() = quietly("Drive Mode at 60 Hz") {
        val d = if (android.os.Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
        val now = d?.mode ?: return@quietly
        val best = d.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .minByOrNull { Math.abs(it.refreshRate - 60f) } ?: return@quietly
        if (best.modeId != now.modeId) window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
    }

    // ---- How smoothly Drive Mode draws on the owner's phone: one PERF line a minute in the drive log ----
    private val frameMs = IntArray(4000)
    private var frameN = 0
    private var frameIssueNs = 0L
    private var frameGpuNs = 0L
    private var frameListener: android.view.Window.OnFrameMetricsAvailableListener? = null
    private val frameReport = object : Runnable {
        override fun run() {
            reportFrames()
            handler.postDelayed(this, PERF_EVERY_MS)
        }
    }

    private fun startFrameWatch() = quietly("frame timing") {
        val l = android.view.Window.OnFrameMetricsAvailableListener { _, m, _ ->
            if (m.getMetric(android.view.FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
            synchronized(frameMs) {
                if (frameN < frameMs.size) frameMs[frameN++] = (m.getMetric(android.view.FrameMetrics.TOTAL_DURATION) / 100_000L).toInt()
                // Where it went: the render thread turning the drawing into GPU work, and the GPU itself.
                frameIssueNs += m.getMetric(android.view.FrameMetrics.SYNC_DURATION) + m.getMetric(android.view.FrameMetrics.COMMAND_ISSUE_DURATION)
                if (android.os.Build.VERSION.SDK_INT >= 31) frameGpuNs += m.getMetric(android.view.FrameMetrics.GPU_DURATION)
            }
        }
        window.addOnFrameMetricsAvailableListener(l, handler)
        frameListener = l
        handler.postDelayed(frameReport, PERF_EVERY_MS)
    }

    private fun stopFrameWatch() {
        frameListener?.let { l -> runCatching { window.removeOnFrameMetricsAvailableListener(l) } }
        frameListener = null
        handler.removeCallbacks(frameReport)
    }

    /** The last minute's frames: how many, how long they took (tenths of ms), and where the main thread's time went. */
    private fun reportFrames() {
        var issue = 0L; var gpu = 0L
        val times = synchronized(frameMs) {
            issue = frameIssueNs; gpu = frameGpuNs; frameIssueNs = 0L; frameGpuNs = 0L
            frameMs.copyOf(frameN).also { frameN = 0 }
        }
        val parts = carTab.car3d?.takePerf()
        val heat = carTab.phoneHeat()
        if (times.size < 30) return
        times.sort()
        fun pct(p: Int) = times[((times.size - 1) * p / 100)] / 10f
        val budget = 1000f / (window.decorView.display?.refreshRate ?: 60f)
        val slow = times.count { it / 10f > budget * 1.5f } * 100 / times.size
        val hz = Math.round(window.decorView.display?.refreshRate ?: 0f)
        val draw = parts?.let { p ->
            val n = p[3].coerceAtLeast(1L)
            String.format(java.util.Locale.ROOT, "; drawing per frame: road %.1f ms, buildings %.1f ms, all %.1f ms",
                p[0] / 1e6 / n, p[1] / 1e6 / n, p[2] / 1e6 / n)
        } ?: ""
        val rt = String.format(java.util.Locale.ROOT, "; render thread %.1f ms, GPU %.1f ms per frame", issue / 1e6 / times.size, gpu / 1e6 / times.size)
        DriveLog.log(String.format(java.util.Locale.ROOT, "PERF: Drive Mode %d frames in the last minute at %d Hz - p50 %.1f ms, p90 %.1f ms, p99 %.1f ms, %d%% slow%s%s%s",
            times.size, hz, pct(50), pct(90), pct(99), slow, draw, rt, heat))
    }

    /** Back (gesture or button) closes an open panel first, Drive Mode only after that. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (go.sheetView != null) go.closeSheet() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    internal fun showSheet(title: String, items: List<SheetItem>) = go.showSheet(title, items)

    /** The song's colour, for the dark under it. */
    internal fun sceneInk(color: Int) { carTab.car3d?.musicInk = color }
    internal fun songStartsAt(song: View) = carTab.songStartsAt(song)

    /** The radio changed (or a thumb was tapped): the song card redraws at once. */
    internal fun songChanged() = music.refreshNow()

    /** True once the car has been connected while this screen was open. */
    private var sawCarConnected = false

    /**
     * Closes Drive Mode when you leave the car - otherwise it would keep the screen on (even over the
     * lock screen) in your pocket. Opened by hand while parked? Then it stays until you close it.
     */
    private fun closeIfLeftCar(): Boolean {
        // "Reconnecting" (stall + restart rebooted the radio) still counts as being in the car.
        val connected = Prefs(this).lastCarState.let { it == "Android Auto connected" || it == "Android Automotive" || it == DriveHold.STATE }
        if (connected) { sawCarConnected = true; return false }
        if (!sawCarConnected) return false
        DriveLog.log("Drive Mode: closed - you left the car")
        finish()
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        open = java.lang.ref.WeakReference(this)
        sixtyHz()
        startFrameWatch()
        // The demo drive: started before the screen is built, so it opens on the demo's car (a turn of the phone
        // carries on where it was).
        demo = intent.getBooleanExtra(EXTRA_DEMO, false)
        if (demo && !(savedInstanceState != null && com.daand.drivemusic.drive.DemoDrive.active)) {
            val d = com.daand.drivemusic.drive.DemoDrive
            if (d.start(this, if (intent.getBooleanExtra(EXTRA_DEMO_LEIDEN, false)) d.LEIDEN else d.ASSET)) DriveLog.log("DEMO: a drive through ${d.town} started")
            else demo = false
        }
        // Opened for a drive (the car is already connected): that counts as having seen the car, so
        // the end of the drive closes it even if it never got a refresh in front.
        if (Prefs(this).lastCarState.let { it == "Android Auto connected" || it == "Android Automotive" || it == DriveHold.STATE }) sawCarConnected = true
        Motion.enabled = Prefs(this).animations
        DriveLog.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Opened: the "tap to open" banner isn't needed any more.
        getSystemService(android.app.NotificationManager::class.java).cancel(DriveMonitorService.DRIVE_MODE_NOTIFICATION)
        val locked = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        DriveLog.log("Drive Mode: opened" + (if (locked) " over the lock screen" else "") + (if (savedInstanceState != null) " again (the screen turned or changed)" else "") +
            // Which of the two switches is off matters when the scene looks jumpy (22 Dec 2026).
            (if (!Prefs(this).animations) " - the app's animations are off" else "") +
            (if (!android.animation.ValueAnimator.areAnimatorsEnabled()) " - the phone's animations are off (animator scale " +
                android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) +
                ", power saving ${if (getSystemService(android.os.PowerManager::class.java).isPowerSaveMode) "on" else "off"})" else ""))
        val frame = android.widget.FrameLayout(this).apply { setBackgroundColor(Style.BG) }
        // Tabs: music controls and live car data, swipe between them (or tap the tab names).
        // MATCH_PARENT so the weighted button rows get real height (not collapsed to zero).
        backdrop = View(this).apply { background = com.daand.drivemusic.drive.SkyDrawable() }
        content = buildTabs()
        frame.addView(backdrop, -1, -1)
        carTab.stage?.let { frame.addView(it, -1, -1) }
        frame.addView(content, -1, -1)
        rootFrame = frame
        UpdatePrompt.addListener(promptChanged)
        promptChanged()
        setContentView(frame)
        if (demo) addDemoBadge(frame)
        // Opened by tapping the car on the home screen: the car carries straight on (no intro in between).
        val handoff = if (intent.getBooleanExtra(EXTRA_CAR_HANDOFF, false)) DriveCar3DView.toDriveMode?.takeIf { it.fresh() } else null
        DriveCar3DView.toDriveMode = null
        val car = carTab.car3d
        if (handoff != null && car != null && Motion.enabled) arrive(car, handoff)
        // Otherwise a calm arrival, no intro screen in between (not again after a rotation).
        else if (savedInstanceState == null && Motion.enabled) fadeIn()
        savedInstanceState?.getInt(STATE_TAB, -1)?.takeIf { it >= 0 }?.let { tab -> pager.post { pager.goTo(tab, animate = false) } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::pager.isInitialized) outState.putInt(STATE_TAB, pager.current)
    }

    /** The hand-off this Drive Mode came from (the home car's spot), to fly the car back to on closing. */
    private var cameFrom: DriveCar3DView.Handoff? = null
    private var cameInOrientation = 0
    private var flewHome = false

    /**
     * From the home screen: the car first drawn exactly where (and as) it was there, then gliding into its place on the
     * road while the world and the rest of Drive Mode come up around it.
     */
    private fun arrive(car: DriveCar3DView, h: DriveCar3DView.Handoff) {
        cameFrom = h; cameInOrientation = resources.configuration.orientation
        car.takeOver(h); car.labelAlpha = 0f; car.worldShown = 0f; content.alpha = 0f
        rootFrame.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                rootFrame.viewTreeObserver.removeOnPreDrawListener(this)
                h.rect?.let { car.flyTo(it); car.flown = 1f }
                Motion.play(560, interp = android.view.animation.DecelerateInterpolator(1.8f),
                    update = { f -> car.flown = 1f - f; car.worldShown = f }, end = { car.flown = 0f; car.worldShown = 1f })
                Motion.play(380, delayMs = 180, update = { f -> content.alpha = f }, end = {
                    content.alpha = 1f
                    Motion.play(320, update = { f -> car.labelAlpha = f }, end = { car.labelAlpha = 1f })
                })
                return true
            }
        })
    }

    /**
     * Closing after coming from the home screen's car: the rest fades away while the car flies back to its spot
     * on the home screen, which then carries on from there. False when that can't be done (then a plain close).
     */
    private fun flyHome(): Boolean {
        val h = cameFrom ?: return false
        val car = carTab.car3d ?: return false
        val to = h.rect ?: return false
        if (!Motion.enabled || !hasWindowFocus() || pager.current != TAB_CAR || !car.isShown ||
            resources.configuration.orientation != cameInOrientation) return false
        cameFrom = null
        car.labelAlpha = 0f
        car.flyTo(to)
        DriveCar3DView.toHome = car.handoffState(to)
        Motion.play(200, update = { f -> content.alpha = 1f - f })
        Motion.play(440, interp = android.view.animation.AccelerateDecelerateInterpolator(),
            update = { f -> car.flown = f; car.worldShown = 1f - f }, end = {
                // The car where the home screen will draw it: carry on from exactly this.
                DriveCar3DView.toHome = car.handoffState(to)
                flewHome = true; finish()
            })
        return true
    }

    /** Opening (not from the home screen's car): the world comes up out of the dark, the words rising into place over it. */
    private fun fadeIn() {
        val behind = carTab.stage ?: backdrop
        val rise = dp(24).toFloat()
        content.alpha = 0f; behind.alpha = 0f
        val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
        Motion.play(560, interp = ease, update = { f -> behind.alpha = f }, end = { behind.alpha = 1f })
        Motion.play(560, delayMs = 120, interp = ease, update = { f -> content.alpha = f; content.translationY = rise * (1 - f) },
            end = { content.alpha = 1f; content.translationY = 0f })
    }

    /** Closing: shrink a little and fade back into the home screen (res/anim/drive_mode_exit). */
    override fun finish() {
        if (!flewHome && !isFinishing && flyHome()) return
        super.finish()
        @Suppress("DEPRECATION")
        if (flewHome) overridePendingTransition(0, 0)   // the home screen is already showing the car in place
        else if (Motion.enabled) overridePendingTransition(R.anim.hold, R.anim.drive_mode_exit)
    }

    override fun onResume() {
        super.onResume()
        onScreen = true
        // You've seen it: the monitor stops pushing Drive Mode up for the rest of this drive.
        DriveMonitorService.instance?.noteDriveModeOnScreen()
        if (::pager.isInitialized) com.daand.drivemusic.obd.ObdManager.liveView = pager.current == TAB_CAR
        goImmersive()
        watchBars()
        handler.post(tick)
        carTab.onResume()
    }

    override fun onPause() {
        super.onPause()
        carTab.onPause()
        onScreen = false
        handler.removeCallbacks(reHide)
        handler.removeCallbacks(tick)
        com.daand.drivemusic.obd.ObdManager.liveView = false
    }

    /** Android Auto connecting / dropping switches the phone's mode (handled here, no rebuild): stay full screen. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        goImmersive()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) { goImmersive(); window.decorView.requestApplyInsets() }
    }

    /**
     * Full screen: no status bar, no navigation bar, and the camera cut-out used too. Re-applied whenever
     * the bars come back (a notification popping up, a swipe) - see [watchBars] - and the old full-screen
     * flag as well, which some phones still need over the lock screen.
     */
    @Suppress("DEPRECATION")
    private fun goImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        if (android.os.Build.VERSION.SDK_INT >= 30) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private val reHide = Runnable { if (onScreen) goImmersive() }
    /** Logged once per opening: is it really full screen (so a drive log shows it)? */
    private var fullScreenLogged = false
    private var barsLogged = false

    /** The bars came back (a pop-up, a swipe): hide them again after a moment, so you can still use what popped up. */
    private fun watchBars() {
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { v, insets ->
            val barsShown = insets.isVisible(WindowInsetsCompat.Type.statusBars()) || insets.isVisible(WindowInsetsCompat.Type.navigationBars())
            handler.removeCallbacks(reHide)
            if (barsShown && onScreen) handler.postDelayed(reHide, 3_000)
            // "full screen" is logged when it really happens - the bars can still be on their way out at the
            // first look; "still showing" (once) only says it wasn't full screen yet then.
            if (!fullScreenLogged && onScreen && hasWindowFocus() && (!barsShown || !barsLogged)) {
                if (barsShown) barsLogged = true else fullScreenLogged = true
                val locked = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
                DriveLog.log("Drive Mode: " + if (!barsShown) "full screen" + (if (locked) " (over the lock screen)" else "")
                    else "the system bars are still showing" + if (locked) " (over the lock screen)" else "")
            }
            androidx.core.view.ViewCompat.onApplyWindowInsets(v, insets)
        }
    }

    companion object {
        /** How often the PERF line goes into the drive log while Drive Mode shows. */
        const val PERF_EVERY_MS = 60_000L
        /** True while Drive Mode is in front - phone pop-ups would only cover its own buttons. */
        @Volatile var onScreen = false
        @Volatile private var open: java.lang.ref.WeakReference<DriveModeActivity>? = null

        /**
         * The drive ended: close Drive Mode now, even when it isn't in front. It only checked while on
         * screen, so after a drive it waited in the background and flashed up hours later when the
         * phone was unlocked. Opened by hand while parked (no car seen yet): left alone.
         */
        fun closeBecauseDriveEnded() {
            val a = open?.get() ?: return
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                if (a.sawCarConnected) { DriveLog.log("Drive Mode: closed - you left the car"); a.finish() }
            }
        }
        /**
         * The song or play state changed (the music app said so): show it now, not at the next 3-second tick -
         * a skip from the steering wheel shows the new title straight away.
         */
        fun mediaChanged() {
            val a = open?.get() ?: return
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed || !a.music.built()) return@runOnUiThread
                a.music.update()
            }
        }
        // In this order on screen (3 Dec: the car first - it's the tab Drive Mode opens on).
        private const val STATE_TAB = "drive_mode_tab"
        const val TAB_CAR = 0
        const val TAB_MUSIC = 1
        const val TAB_GO = 2
        const val TAB_RADIO = 3
        /** Opened by tapping the home screen's car: take over its [DriveCar3DView.toDriveMode] hand-off. */
        const val EXTRA_CAR_HANDOFF = "car_handoff"
        /** Open as the demo drive ([com.daand.drivemusic.drive.DemoDrive]): a mock ASX on a loop through Noordwijk. */
        const val EXTRA_DEMO = "demo"

        /** A real drive begins: the demo's made-up car makes way at once (the screen itself closes a moment later). */
        fun endDemo() { open?.get()?.takeIf { it.demo }?.run { stopDemo(); finish() } }
        /** With [EXTRA_DEMO]: the loop round Leiden instead. */
        const val EXTRA_DEMO_LEIDEN = "demo_leiden"
    }

    private fun vLp(weight: Float = 0f, height: Int = LinearLayout.LayoutParams.WRAP_CONTENT) = kit.vLp(weight, height)
    private fun hLp(weight: Float) = kit.hLp(weight)
    private fun dp(v: Int) = kit.dp(v)
    private val wide get() = kit.wide
}
