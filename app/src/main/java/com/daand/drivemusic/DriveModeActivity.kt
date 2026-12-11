package com.daand.drivemusic

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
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

/**
 * Big-button, full-screen dashboard for the phone in its holder. Large touch targets, high
 * contrast, stays awake, hides the system bars. Controls the music via the running service.
 */
@SuppressLint("SetTextI18n")
class DriveModeActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var nowPlaying: TextView
    /** The song's cover (from the music app itself - see CoverArt); hidden when it has none. */
    private lateinit var cover: android.widget.ImageView
    private var coverShown: android.graphics.Bitmap? = null
    private lateinit var status: TextView
    private lateinit var thumbs: LinearLayout
    private val thumbButtons = mutableListOf<View>()
    private lateinit var sourceBtn: Button
    private lateinit var playBtn: android.widget.ImageButton
    private lateinit var rootFrame: android.widget.FrameLayout
    private var promptView: View? = null
    /** The bottom-left button: plays the welcome - and cuts it short while it's talking. */

    /** Opened as the demo drive (see [EXTRA_DEMO]). */
    private var demo = false
    private val Prefs.obdOn get() = obdEnabled || com.daand.drivemusic.drive.DemoDrive.active

    /**
     * The demo's badge, top middle: "Demo drive · Noordwijk" with a line that fills as the drive goes; at the end
     * "Demo finished · tap to drive again". A tap restarts it.
     */
    private fun addDemoBadge(frame: android.widget.FrameLayout) {
        val dutch = Prefs(this).greetingDutch
        val label = TextView(this).apply {
            setTextColor(Style.TEXT); textSize = 13f; typeface = Ui.MEDIUM; gravity = Gravity.CENTER
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = Style.rounded(Style.SURFACE2, dp(20).toFloat())
            minHeight = dp(40)
            contentDescription = if (dutch) "Demorit, tik om opnieuw te beginnen" else "Demo drive, tap to start again"
        }
        val bar = View(this).apply { background = Style.rounded(Style.PRIMARY, dp(2).toFloat()) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(label)
            addView(bar, LinearLayout.LayoutParams(0, dp(3)).apply { topMargin = dp(4) })
            setPadding(dp(8), dp(8), dp(8), dp(8))
            Feel.press(this)
            setOnClickListener {
                com.daand.drivemusic.drive.DemoDrive.start(this@DriveModeActivity)
                DriveLog.log("DEMO: started again")
            }
        }
        frame.addView(box, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(52) })
        val tick = object : Runnable {
            override fun run() {
                val d = com.daand.drivemusic.drive.DemoDrive
                label.text = if (d.finished()) (if (dutch) "Demo klaar · tik om opnieuw te rijden" else "Demo finished · tap to drive again")
                    else (if (dutch) "Demorit · Noordwijk" else "Demo drive · Noordwijk")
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
        if (demo && !isChangingConfigurations) { com.daand.drivemusic.drive.DemoDrive.stop(); DriveLog.log("DEMO: ended") }
        UpdatePrompt.removeListener(promptChanged)
        RadioPlayer.removeListener(radioChanged)
        handler.removeCallbacksAndMessages(null)   // nothing scheduled may run on a closed screen
        super.onDestroy()
    }

    private fun buildPrompt(question: String): View = LinearLayout(this).apply {
        orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(Style.BG)  // solid: nothing shows through behind the question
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
            if (onCar) updateCarPage() else { updateDynamic(); car3d?.autoSpin = false }   // no turning on a hidden tab
            updateStrip()
            // On the Radio tab: the stations near you follow you (looked up again when 10 minutes are up).
            if (::pager.isInitialized && pager.current == TAB_RADIO) RadioNearby.refresh(this@DriveModeActivity) { if (!isDestroyed) refreshRadio() }
            // Live car data (car tab, or the numbers above the tabs): every second. Otherwise every 3 s.
            val live = (onCar || stripShown) && Prefs(this@DriveModeActivity).obdOn && com.daand.drivemusic.obd.ObdManager.live() != null
            handler.postDelayed(this, if (live) 1000L else 3000L)
        }
    }

    // ---------------------------------------------------------------- tabs

    private lateinit var pager: SwipePager
    private val tabLabels = mutableListOf<TextView>()

    private fun buildTabs(): View {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Style.BG) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dp(12), dp(10), dp(12), dp(2)) }
        // Big, solid tab buttons: easy to find and hit at a glance (64 dp tall; 56 in landscape - the least for a tap while driving).
        val tabHeight = dp(if (wide) 56 else 64)
        // The car first: it's where Drive Mode opens (the car carries on from the home screen), then the rest.
        listOf(R.drawable.ic_gauge to "Car", R.drawable.ic_music to "Music", R.drawable.ic_navigate to "Go", R.drawable.ic_radio to "Radio").forEachIndexed { i, (icon, label) ->
            val tv = TextView(this).apply {
                // Four tabs: one line each, shrinking a little on narrow phones rather than wrapping.
                text = label; textSize = if (wide) 17f else 15f; gravity = Gravity.CENTER
                setPadding(dp(4), dp(if (wide) 0 else 6), dp(4), dp(if (wide) 0 else 6)); maxLines = 1
                tag = icon  // the icon goes inline, right next to the word (see highlightTab)
                setOnClickListener { pager.goTo(i) }
                Feel.press(this, 0.97f)
            }
            tabLabels += tv
            bar.addView(tv, LinearLayout.LayoutParams(0, tabHeight, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        column.addView(buildStrip(), LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        // The tabs go at the bottom (added below): that's where the thumb is with the phone in a holder.
        pager = SwipePager(this)
        pager.addPage(buildCarPage())
        pager.addPage(buildUi())
        pager.addPage(buildGoPage())
        pager.addPage(buildRadioPage())
        pager.onPageChanged = { i ->
            highlightTab(i)
            // Only the Car tab asks the car fast: the numbers above the tabs are fine at the normal pace
            // (fast everywhere overloaded the ELM327 - 37% unanswered on 18 Nov).
            com.daand.drivemusic.obd.ObdManager.liveView = i == TAB_CAR
            if (i == TAB_GO) refreshGo()
            if (i == TAB_RADIO) refreshRadio()
            handler.removeCallbacks(tick); handler.post(tick)
        }
        column.addView(pager, LinearLayout.LayoutParams(-1, 0, 1f))
        bar.setPadding(dp(12), dp(4), dp(12), dp(10))
        column.addView(bar, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        highlightTab(0)
        return column
    }

    private fun highlightTab(i: Int) {
        tabLabels.forEachIndexed { idx, tv ->
            val on = idx == i
            // Selected tab: raised card, accent icon (the accent is kept for what matters most).
            tv.setTextColor(if (on) Style.TEXT else Style.TEXT2)
            val icon = dp(if (wide) 22 else 26)
            val d = getDrawable(tv.tag as Int)!!.mutate().apply {
                setBounds(0, 0, icon, icon); setTint(if (on) Style.PRIMARY else Style.TEXT2)
            }
            // Portrait: icon above the word (four tabs fit side by side); landscape: beside it.
            // (An icon inside the text pushed the word onto a hidden second line on narrow tabs.)
            if (wide) tv.setCompoundDrawablesRelative(d, null, null, null) else tv.setCompoundDrawablesRelative(null, d, null, null)
            tv.compoundDrawablePadding = dp(if (wide) 8 else 2)
            tv.typeface = Ui.MEDIUM
            // Both are solid buttons; the selected one is raised with a red bar along its bottom.
            val r = dp(Style.R_CARD).toFloat()
            val fresh = on && highlighted != i && highlighted >= 0
            tv.background = if (on) android.graphics.drawable.LayerDrawable(arrayOf(
                Style.rounded(Style.SURFACE2, r),
                android.graphics.drawable.GradientDrawable().apply { setColor(Style.PRIMARY); cornerRadius = dp(2).toFloat() },
            )).apply {
                setLayerGravity(1, Gravity.BOTTOM or Gravity.FILL_HORIZONTAL); setLayerHeight(1, dp(4))
                setLayerInsetLeft(1, dp(18)); setLayerInsetRight(1, dp(18)); setLayerInsetBottom(1, dp(2))
                // A newly chosen tab: its bar grows out from the middle, and the tab gives a small nudge.
                if (fresh && tv.width > dp(40)) {
                    val half = tv.width / 2 - dp(2)
                    val bar = this
                    Motion.play(240, update = { f ->
                        val inset = (half + (dp(18) - half) * f).toInt()
                        bar.setLayerInsetLeft(1, inset); bar.setLayerInsetRight(1, inset); bar.invalidateSelf()
                    })
                }
            }
            else Style.rounded(Style.SURFACE, r)
            if (fresh) Motion.nudge(tv)
        }
        highlighted = i
    }
    /** The tab highlighted last (-1: none yet, so the first one isn't animated). */
    private var highlighted = -1

    /** Test hook: which tab is showing / switch tab. */
    @androidx.annotation.VisibleForTesting internal fun currentTab() = pager.current
    @androidx.annotation.VisibleForTesting internal fun pagerForTest() = pager
    @androidx.annotation.VisibleForTesting internal fun showMoreForTest() = showMore()
    @androidx.annotation.VisibleForTesting internal fun closeSheetForTest() = closeSheet()

    // ---------------------------------------------------------------- live numbers above the tabs

    private lateinit var strip: LinearLayout
    private val stripValues = mutableListOf<TextView>()
    private var stripShown = false

    /** Speed · range · engine · battery: visible on every tab while the adapter gives data; tap = Car tab. */
    private fun buildStrip(): View {
        strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), dp(10), dp(12), 0); visibility = View.GONE
            setOnClickListener { pager.goTo(TAB_CAR) }
            contentDescription = "Live car numbers. Tap for all car data"
        }
        for (unit in listOf("km/h", "km range", "engine", "volt")) {
            val v = TextView(this).apply {
                setTextColor(Style.TEXT); typeface = Ui.MEDIUM; textSize = if (wide) 18f else 22f
                gravity = Gravity.CENTER; fontFeatureSettings = Style.TABULAR; maxLines = 1; text = "—"
            }
            stripValues += v
            // Quiet: no boxes, just the numbers (status colours stay) and their grey labels.
            strip.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(dp(4), dp(6), dp(4), dp(6))
                isDuplicateParentStateEnabled = true
                setOnClickListener { pager.goTo(TAB_CAR) }
                addView(v)
                addView(TextView(this@DriveModeActivity).apply { text = unit; textSize = 12f; setTextColor(Style.TEXT2); gravity = Gravity.CENTER })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
        return strip
    }

    private fun updateStrip() {
        if (!::strip.isInitialized) return
        val p = Prefs(this)
        val obd = com.daand.drivemusic.obd.ObdManager
        val s = if (p.obdOn) obd.live() else null
        // On the car tab the big tiles say it all; without data the strip would only show dashes.
        val show = s != null && pager.current != TAB_CAR
        if (show != stripShown) {
            stripShown = show
            strip.visibility = if (show) View.VISIBLE else View.GONE
            obd.liveView = pager.current == TAB_CAR
        }
        if (!show) return
        val v = CarDash.values(s, obd.trip, p.greetingDutch, obd.rangeKm(s))
        val texts = listOf(
            s!!.speedKmh?.toString() ?: "—",
            obd.rangeKm(s)?.toString() ?: "—",
            s.coolantC?.let { "$it°" } ?: "—",
            s.volts?.let { "%.1f".format(java.util.Locale.ROOT, it) } ?: "—",
        )
        val colors = listOf(null, null, v["coolant"]?.second, v["battery"]?.second)
        texts.forEachIndexed { i, t ->
            val tv = stripValues[i]
            if (Motion.target(tv) != t) Motion.rollTo(tv, t)
            val c = colors[i] ?: Style.TEXT
            if (tv.currentTextColor != c) tv.setTextColor(c)
        }
    }

    // ---------------------------------------------------------------- car tab (live OBD data)

    private val carValues = HashMap<String, TextView>()
    private val carSubs = HashMap<String, TextView>()
    private val carLabels = HashMap<String, TextView>()
    private lateinit var carWarning: TextView
    private lateinit var carStatus: TextView
    /** The 3D car with live values; null when switched off or the frames are missing. */
    private var car3d: DriveCar3DView? = null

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
        val parts = car3d?.takePerf()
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
        DriveLog.log(String.format(java.util.Locale.ROOT, "PERF: Drive Mode %d frames in the last minute at %d Hz - p50 %.1f ms, p90 %.1f ms, p99 %.1f ms, %d%% slow%s%s",
            times.size, hz, pct(50), pct(90), pct(99), slow, draw, rt))
    }
    /** The tile rows: hidden while the adapter isn't set up (eight empty "—" tiles said nothing). */
    private val tileRows = mutableListOf<View>()

    private fun buildCarPage(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Style.BG); setPadding(dp(14), dp(8), dp(14), dp(14)) }
        carWarning = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 16f; typeface = Ui.MEDIUM
            background = Style.rounded(0xFFB71C1C.toInt(), dp(12).toFloat()); setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = View.GONE
        }
        root.addView(carWarning, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        val all = listOf(
            "speed" to "Speed", "rpm" to "RPM", "coolant" to "Engine", "fuel" to "Fuel now",
            "trip" to "This trip", "battery" to "Battery", "load" to "Throttle · load", "temps" to "Outside · intake",
        )
        // The 3D car with live values (DriveCar3DView), unless it's switched off ("Hide the turning car").
        val p = Prefs(this)
        car3d = if ((p.showTurntable || demo) && Car3DView.frameNames(this).size >= Car3D.MIN_FRAMES) DriveCar3DView(this).apply {
            onTap = {
                nudge()
                // Easter egg: 7 quick taps (standing still) - the rainbow road.
                if (eggTaps.tap(android.os.SystemClock.uptimeMillis()) && rainbow()) {
                    DriveLog.log("Drive Mode: rainbow road")
                    DoorChime.play(this@DriveModeActivity, DoorChime.RAINBOW)
                }
            }
            showRoad = true
            roadAround = { roadNow() }
        } else null
        // With the car: the calm look of a car's own screen - the speed big over the car on its road, the
        // other numbers as plain text underneath (no boxes). Portrait: speed, car, 2 rows of 3. Landscape: speed
        // and car on the left, 3 rows of 2 beside them. Outside temperature is on the car itself.
        if (car3d != null) {
            val quiet = listOf("rpm" to "RPM", "coolant" to "Engine", "fuel" to "Fuel now",
                "trip" to "This trip", "battery" to "Battery", "load" to "Throttle · load")
            // Landscape is short: the speed sits in the corner over the car (as on a car's own screen) rather
            // than above it, which left the car a thumbnail.
            val hero = speedHero()
            // Landscape: the car has the whole left side; the speed heads the numbers on the right.
            val carCol: android.view.ViewGroup = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                if (!wide) addView(hero, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
                if (!wide) addView(coachRow(), LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
                addView(car3d, vLp(weight = 1f))
                // Landscape: under the car (the numbers' column is short; there it squeezed them half out of sight).
                if (wide) addView(coachRow(), LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            }
            val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            if (wide) grid.addView(hero, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (wide) {
                val side = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                side.addView(carCol, LinearLayout.LayoutParams(0, -1, 1.6f).apply { marginEnd = dp(12) })
                side.addView(grid, LinearLayout.LayoutParams(0, -1, 1f))
                root.addView(side, vLp(weight = 1f))
            } else {
                root.addView(carCol, vLp(weight = 2.2f))
                root.addView(grid, vLp(weight = 1.1f))
            }
            for (row in quiet.chunked(3)) {
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                // Tight margins in landscape: there the rows only just fit under the speed.
                for ((key, label) in row) r.addView(quietTile(key, label),
                    if (wide) LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(2), 0, dp(2), 0) } else hLp(1f))
                grid.addView(r, if (wide) LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(2) } else vLp(weight = 1f))
                tileRows += r
            }
            tileRows += hero
            carStatus = TextView(this).apply { setTextColor(Style.TEXT2); textSize = 14f; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0) }
            root.addView(carStatus, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
            return root
        }
        root.addView(coachRow(), LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        // Without the car: 4 rows of 2 (2 rows of 4 in landscape), so every tile stays tall enough to read.
        val tileHost: LinearLayout = if (wide && car3d != null) {
            val side = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            side.addView(car3d, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(8) })
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            side.addView(col, LinearLayout.LayoutParams(0, -1, 1.25f))
            root.addView(side, vLp(weight = 1f))
            col
        } else {
            car3d?.let { root.addView(it, vLp(weight = 1.7f)) }
            root
        }
        val tiles = all.chunked(if (wide && car3d == null) 4 else 2)
        for (row in tiles) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((key, label) in row) r.addView(carTile(key, label), hLp(1f))
            tileHost.addView(r, vLp(weight = 1f))
            tileRows += r
        }
        carStatus = TextView(this).apply { setTextColor(Style.TEXT2); textSize = 14f; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0) }
        root.addView(carStatus, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        return root
    }

    // ---------------------------------------------------------------- drive modes + gear advice

    private val advisor = com.daand.drivemusic.obd.GearAdvisor()
    private var advisedAt = 0L
    private var modeButton: TextView? = null
    private var adviceMain: TextView? = null
    private var adviceSub: TextView? = null
    private var adviceRow: LinearLayout? = null
    private var adviceKind: com.daand.drivemusic.obd.GearAdvisor.Kind? = null

    /**
     * The drive mode (one tap: Eco → Normal → Performance) and the gear advice beside it: which gear, when to
     * lift off for what's coming on the road. Not engine settings - the app never writes to the car.
     */
    private fun coachRow(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(60)
        background = Style.rounded(Style.SURFACE, dp(Style.R_SMALL).toFloat())
        setPadding(dp(2), dp(2), dp(12), dp(2))
        adviceRow = this
        val dutch = Prefs(this@DriveModeActivity).greetingDutch
        modeButton = TextView(this@DriveModeActivity).apply {
            textSize = 16f; typeface = Ui.MEDIUM; gravity = Gravity.CENTER; setTextColor(Style.TEXT)
            background = Style.button(Style.SURFACE2, dp(Style.R_SMALL).toFloat())
            setPadding(dp(14), 0, dp(14), 0); minWidth = dp(96)
            setOnClickListener {
                val p = Prefs(this@DriveModeActivity)
                val all = com.daand.drivemusic.obd.DriveStyle.values()
                p.driveStyle = all[(p.driveStyle.ordinal + 1) % all.size]
                DriveLog.log("Drive Mode: drive mode ${p.driveStyle.key}")
                showMode(); updateCoach()
            }
            // Easter egg: hold the button for the mode this car doesn't have.
            setOnLongClickListener { turbo(); true }
            Feel.press(this)
        }
        addView(modeButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(56)))   // Drive Mode: ≥ 56 dp
        addView(LinearLayout(this@DriveModeActivity).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            adviceMain = TextView(this@DriveModeActivity).apply {
                textSize = 20f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT); maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END; fontFeatureSettings = Style.TABULAR
            }
            adviceSub = TextView(this@DriveModeActivity).apply {
                textSize = 13f; setTextColor(Style.TEXT2); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                fontFeatureSettings = Style.TABULAR; visibility = View.GONE
            }
            addView(adviceMain); addView(adviceSub)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
        visibility = if (Prefs(this@DriveModeActivity).gearAdvice) View.VISIBLE else View.GONE
        showMode()
        adviceMain?.text = if (dutch) "Schakeladvies onderweg" else "Gear advice while driving"
        adviceMain?.setTextColor(Style.TEXT2)
    }

    private val eggTaps = EasterEggs.Taps()
    private var turboUntil = 0L

    /** "Turbo": a mode the 1.6 MIVEC doesn't have - says so, dryly, while stars streak past behind the car. */
    private fun turbo() {
        if (android.os.SystemClock.uptimeMillis() < turboUntil) return
        turboUntil = android.os.SystemClock.uptimeMillis() + EasterEggs.TURBO_MS
        val dutch = Prefs(this).greetingDutch
        DriveLog.log("Drive Mode: turbo")
        modeButton?.text = "Turbo"
        adviceMain?.let { it.setTextColor(Style.PRIMARY); Motion.swapText(it, if (dutch) "Turbo: niet aanwezig" else "Turbo: not fitted") }
        adviceSub?.let { it.text = if (dutch) "De 1.6 MIVEC doet al zijn best" else "The 1.6 MIVEC is already doing its best"; it.visibility = View.VISIBLE }
        car3d?.warp()
        Greeter(this).speak(if (dutch) "Turbomodus inschakelen. Even kijken. Geen turbo gevonden. De één punt zes zegt dat hij al zijn best doet."
            else "Engaging turbo mode. Checking. No turbo found. The one point six says it's already doing its best.", dutch) {}
        modeButton?.postDelayed({
            if (isFinishing) return@postDelayed
            showMode(); adviceKind = null; updateCoach()
        }, EasterEggs.TURBO_MS)
    }

    private fun showMode() {
        val p = Prefs(this)
        val st = p.driveStyle
        modeButton?.let { b ->
            b.text = st.label(p.greetingDutch)
            b.contentDescription = (if (p.greetingDutch) "Rijmodus: " else "Drive mode: ") + st.label(p.greetingDutch) +
                (if (p.greetingDutch) ". Tik om te wisselen" else ". Tap to change")
        }
    }

    /** The advice for the latest reading (once per reading), with what's coming on the map's road. */
    private fun updateCoach() {
        val row = adviceRow ?: return
        val p = Prefs(this)
        val want = if ((p.gearAdvice || com.daand.drivemusic.drive.DemoDrive.active) && p.obdOn) View.VISIBLE else View.GONE
        if (row.visibility != want) row.visibility = want
        if (want != View.VISIBLE) return
        if (android.os.SystemClock.uptimeMillis() < turboUntil) return   // the Turbo joke has the row for now
        val obd = com.daand.drivemusic.obd.ObdManager
        val s = obd.live()
        val dutch = p.greetingDutch
        val style = p.driveStyle
        val a = if (s?.speedKmh != null && s.rpm != null) {
            if (s.at != advisedAt) {
                advisedAt = s.at
                advisor.learned(obd.learnedGears())
                val fixed = mapRoad.fresh()
                val speedMs = s.speedKmh / 3.6f
                val on = com.daand.drivemusic.drive.MapRoad.Glide.moved(speedMs, android.os.SystemClock.elapsedRealtime() - (fixed?.atMs ?: 0L))
                lastAdvice = advisor.advise(com.daand.drivemusic.obd.GearAdvisor.Reading(s.at, s.speedKmh, s.rpm,
                    s.extra[0x04], warm = (s.coolantC ?: 70) >= 60, brake = obd.body()?.brake == true,
                    coming = fixed?.result?.coming?.movedOn(on) ?: com.daand.drivemusic.roads.RoadEvents.Coming.NONE,
                    limitKmh = fixed?.result?.maxSpeedKmh ?: 0), style, dutch)
                logAdvice(lastAdvice, s, style, fixed != null)
            }
            lastAdvice
        } else null
        val main: String; val sub: String; val color: Int
        when {
            a == null -> { main = if (dutch) "Schakeladvies onderweg" else "Gear advice while driving"; sub = ""; color = Style.TEXT2 }
            a.kind == com.daand.drivemusic.obd.GearAdvisor.Kind.NONE -> {
                main = a.gear?.let { if (dutch) "In $it" else "In $it" } ?: ""
                sub = ""; color = Style.TEXT2
            }
            else -> {
                main = a.text; sub = a.sub
                color = when (a.kind) { com.daand.drivemusic.obd.GearAdvisor.Kind.UP -> Style.PRIMARY; com.daand.drivemusic.obd.GearAdvisor.Kind.SHIFT_NOW -> Style.ON_PRIMARY; com.daand.drivemusic.obd.GearAdvisor.Kind.DOWN -> Style.AMBER; com.daand.drivemusic.obd.GearAdvisor.Kind.LIFT_OFF -> Style.GREEN; else -> Style.TEXT }
            }
        }
        adviceMain?.let { if (Motion.target(it) != main && it.text != main) Motion.swapText(it, main); if (it.currentTextColor != color) it.setTextColor(color) }
        adviceSub?.let { tv ->
            if (tv.text != sub) tv.text = sub
            val vis = if (sub.isEmpty()) View.GONE else View.VISIBLE
            if (tv.visibility != vis) tv.visibility = vis
        }
        // Shift now (Performance, near the red line): the row lights up.
        val kind = a?.kind
        if (kind != adviceKind) {
            val was = adviceKind; adviceKind = kind
            row.background = Style.rounded(if (kind == com.daand.drivemusic.obd.GearAdvisor.Kind.SHIFT_NOW) Style.PRIMARY else Style.SURFACE, dp(Style.R_SMALL).toFloat())
            if (kind != null && kind != com.daand.drivemusic.obd.GearAdvisor.Kind.NONE && kind != was) Motion.nudge(row)
        }
    }
    private var lastAdvice: com.daand.drivemusic.obd.GearAdvisor.Advice? = null
    private var loggedAdvice: com.daand.drivemusic.obd.GearAdvisor.Advice? = null

    /**
     * One log line each time the advice shown changes (not its countdown), to check its timing after a drive: what it
     * said, and the speed, revs and load then. No position - "50 zone in 300 m" is a distance along the road only.
     */
    private fun logAdvice(a: com.daand.drivemusic.obd.GearAdvisor.Advice?, s: com.daand.drivemusic.obd.CarSnapshot,
                          style: com.daand.drivemusic.obd.DriveStyle, map: Boolean) {
        val was = loggedAdvice
        if (a == null || (was != null && was.kind == a.kind && was.gear == a.gear && was.to == a.to)) return
        loggedAdvice = a
        if (a.kind == com.daand.drivemusic.obd.GearAdvisor.Kind.NONE && (was == null || was.kind == com.daand.drivemusic.obd.GearAdvisor.Kind.NONE)) return
        DriveLog.log("GEAR: ${style.key} " + (if (a.kind == com.daand.drivemusic.obd.GearAdvisor.Kind.NONE) "advice gone" else "${a.text}" +
            (if (a.sub.isNotEmpty()) " (${a.sub})" else "")) +
            " - ${s.speedKmh} km/h, ${s.rpm} rpm, gear ${a.gear ?: "?"}, load ${s.extra[0x04]?.let { Math.round(it).toString() + "%" } ?: "?"}" +
            if (map) "" else ", no map")
    }

    /** The speed, big and light, "km/h" small under it: the first thing the eye finds. */
    private fun speedHero() = LinearLayout(this).apply {
        // Landscape is short: "72 km/h" on one line; portrait: the number big with km/h under it.
        orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = if (wide) Gravity.CENTER or Gravity.BOTTOM else Gravity.CENTER_HORIZONTAL
        setPadding(dp(4), dp(2), dp(4), 0)
        val value = TextView(this@DriveModeActivity).apply {
            text = "—"; textSize = if (wide) 40f else 68f; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(Style.TEXT); gravity = Gravity.CENTER; fontFeatureSettings = Style.TABULAR; includeFontPadding = false
            maxLines = 1
        }
        carValues["speed"] = value
        addView(value)
        addView(TextView(this@DriveModeActivity).apply {
            text = "km/h"; textSize = 13f; setTextColor(Style.TEXT2); gravity = Gravity.CENTER; letterSpacing = 0.08f
            if (wide) setPadding(dp(6), 0, 0, dp(6))
        }.also { carLabels["speed"] = it })
    }

    /**
     * A number as plain text with no box around it: what it is in small grey letters on top, the value under it
     * (as in a car maker's stats screen). The value takes whatever height is left, so nothing is cut off.
     */
    private fun quietTile(key: String, label: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(2), if (wide) 0 else dp(2), dp(2), if (wide) 0 else dp(2))
        addView(TextView(this@DriveModeActivity).apply {
            text = label; textSize = 12f; setTextColor(Style.TEXT2); gravity = Gravity.CENTER; letterSpacing = 0.04f; maxLines = 1
        }.also { carLabels[key] = it }, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        val value = TextView(this@DriveModeActivity).apply {
            text = "—"; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setTextColor(Style.TEXT)
            gravity = Gravity.CENTER; fontFeatureSettings = Style.TABULAR; maxLines = 1; includeFontPadding = false
            setAutoSizeTextTypeUniformWithConfiguration(10, 28, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        carValues[key] = value
        addView(value, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(2) })
    }

    private fun carTile(key: String, label: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = Style.rounded(Style.SURFACE, dp(Style.R_CARD).toFloat())
        setPadding(dp(8), dp(8), dp(8), dp(8))
        addView(TextView(this@DriveModeActivity).apply { text = label; textSize = 14f; setTextColor(Style.TEXT2); gravity = Gravity.CENTER }
            .also { carLabels[key] = it })
        val value = TextView(this@DriveModeActivity).apply {
            text = "—"; typeface = Ui.MEDIUM; setTextColor(Style.TEXT); gravity = Gravity.CENTER
            fontFeatureSettings = Style.TABULAR
            maxLines = 1
            // Fill the tile as large as the text allows, on any screen and in portrait or landscape.
            setAutoSizeTextTypeUniformWithConfiguration(12, 48, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        carValues[key] = value
        addView(value, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        // Optional second, smaller line (e.g. the trip's average consumption under its distance).
        val sub = TextView(this@DriveModeActivity).apply {
            setTextColor(Style.TEXT2); textSize = 15f; gravity = Gravity.CENTER; maxLines = 1
            fontFeatureSettings = Style.TABULAR; visibility = View.GONE
        }
        carSubs[key] = sub
        addView(sub)
    }

    private fun updateCarPage() {
        val p = Prefs(this)
        val obd = com.daand.drivemusic.obd.ObdManager
        val s = if (p.obdOn) obd.live() else null
        val range = if (s != null) obd.rangeKm(s) else null
        val v = CarDash.values(s, obd.trip, p.greetingDutch, range)
        // The motion sensors want the speed (curvature = turning rate / speed; still = learn the gyro's drift).
        carMotion.setSpeedKmh(s?.speedKmh, android.os.SystemClock.elapsedRealtime() - (System.currentTimeMillis() - (s?.at ?: 0L)).coerceAtLeast(0L))
        car3d?.update(s, range, obd.engineResting(), p.greetingDutch)
        updateCoach()
        carLabels["load"]?.let { val l = CarDash.loadLabel(range, p.greetingDutch); if (it.text != l) it.text = l }
        for ((key, sub) in carSubs) {
            // Landscape tiles are too short for a second line: it would shrink the main number.
            val t = if (wide) "" else v["${key}_sub"]?.first ?: ""
            if (sub.text != t) sub.text = t
            val vis = if (t.isEmpty()) View.GONE else View.VISIBLE
            if (sub.visibility != vis) sub.visibility = vis
        }
        for ((key, tv) in carValues) {
            val (text, color) = v[key] ?: ("—" to null)
            // First value after "—": count up like a dashboard waking up; after that just update.
            if (Motion.target(tv) != text) {
                // Then numbers roll to each new reading (several a second while driving) rather than jump.
                if (tv.text == "—" && text != "—") Motion.countUp(tv, text) else Motion.rollTo(tv, text)
            }
            val c = color ?: Style.TEXT
            if (tv.currentTextColor != c) tv.setTextColor(c)
        }
        val warning = CarDash.warning(s, p.greetingDutch)
        // The warning slides in and fades out, rather than popping (it moves the car below it).
        Motion.showIf(carWarning, warning != null)
        if (warning != null && carWarning.text != warning) carWarning.text = warning
        // Red only for "stop / be careful"; amber with dark text for "get it checked".
        val severe = CarDash.warningIsSevere(s)
        if (warning != null && carWarning.tag != severe) {
            carWarning.tag = severe
            carWarning.background = Style.rounded(if (severe) Style.DANGER else Style.AMBER, dp(Style.R_SMALL).toFloat())
            carWarning.setTextColor(if (severe) Color.WHITE else Style.ON_BRIGHT)
        }
        val statusText = when {
            !p.obdOn -> "Set up \"Car data (OBD)\" in the app to see live engine data here."
            s == null -> "Waiting for the car… (${obd.status})"
            else -> ""  // live: the numbers say it all
        }
        if (carStatus.text != statusText) carStatus.text = statusText
        carStatus.visibility = if (statusText.isEmpty()) View.GONE else View.VISIBLE
        // Not set up: the explanation takes the tiles' place (Find fuel works without the adapter).
        val tilesVis = if (p.obdOn) View.VISIBLE else View.GONE
        tileRows.forEach { if (it.visibility != tilesVis) it.visibility = tilesVis }
        val statusLp = carStatus.layoutParams as LinearLayout.LayoutParams
        val wantWeight = if (p.obdOn) 0f else 1f
        if (statusLp.weight != wantWeight) {
            statusLp.weight = wantWeight; statusLp.height = if (p.obdOn) LinearLayout.LayoutParams.WRAP_CONTENT else 0
            carStatus.textSize = if (p.obdOn) 14f else 20f
            carStatus.layoutParams = statusLp
        }
    }

    // ---------------------------------------------------------------- Go tab: fuel, places, calls

    private lateinit var goList: LinearLayout
    /** Find fuel's answer: a Choice, a message, or null while looking / not looked yet. */
    private var fuelResult: Any? = null
    private var fuelAt = 0L
    private var fuelLooking = false

    private fun buildGoPage(): View {
        // Four big tiles that fill the page: nothing to scroll.
        goList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Style.BG); setPadding(dp(10), dp(8), dp(10), dp(4)) }
        return goList
    }

    /** One big row: icon, title, a smaller line under it. No [onClick] = just information. */
    private fun goRow(icon: LineIcon.Kind?, title: String, sub: String, accent: Int? = null, titleLines: Int = 1, onClick: (() -> Unit)?) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(10), dp(18), dp(10))
        background = if (onClick != null) Style.button(Style.SURFACE, dp(Style.R_BIG).toFloat()) else Style.rounded(Style.SURFACE, dp(Style.R_BIG).toFloat())
        // The line icon in a fixed column (blank when there is none), so the titles line up.
        addView(android.widget.FrameLayout(this@DriveModeActivity).apply {
            if (icon != null) addView(Ui.icon(this@DriveModeActivity, icon, if (wide) 32 else 40, Style.TEXT),
                android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(if (wide) 46 else 56), -2))
        addView(LinearLayout(this@DriveModeActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@DriveModeActivity).apply {
                text = title; setTextColor(accent ?: Style.TEXT); typeface = Ui.MEDIUM
                textSize = if (wide) 18f else if (titleLines > 1) 19f else 21f; maxLines = titleLines; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (sub.isNotBlank()) addView(TextView(this@DriveModeActivity).apply {
                text = sub; setTextColor(Style.TEXT2); textSize = if (wide) 13f else 15f; maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END; fontFeatureSettings = Style.TABULAR
            })
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
        if (onClick != null) { setOnClickListener { onClick() }; Feel.press(this, 0.98f) }
        contentDescription = "$title. $sub"
    }

    /** Fills the Go tab; the fuel search starts by itself the first time (and again after 10 minutes). */
    private fun refreshGo() {
        if (!::goList.isInitialized) return
        val p = Prefs(this)
        val dutch = p.greetingDutch
        if (!fuelLooking && (fuelResult == null || System.currentTimeMillis() - fuelAt > 10 * 60_000L)) lookForFuel()
        goList.removeAllViews()

        val fuelTile = when (val r = fuelResult) {
            is FuelStops.Choice -> {
                val good = if (dutch) "Dichtbij, goede prijs" else "Nearest good price"
                val cheap = if (dutch) "Goedkoopste" else "Cheapest"
                fun line(st: FuelStops.Stop) = "%s · €%.3f · %.1f km".format(java.util.Locale.ROOT, st.station.name, st.price, st.km)
                tile(LineIcon.Kind.FUEL, if (dutch) "Tanken" else "Fuel", "%s €%.3f\n%.1f km".format(java.util.Locale.ROOT, r.nearestGood.station.name, r.nearestGood.price, r.nearestGood.km)) {
                    if (r.nearestGood == r.cheapest) navigate(r.cheapest, "$good · $cheap")
                    else showSheet(if (dutch) "Tanken" else "Fuel", listOf(
                        SheetItem(LineIcon.Kind.FUEL, good, line(r.nearestGood)) { navigate(r.nearestGood, good) },
                        SheetItem(null, cheap, line(r.cheapest)) { navigate(r.cheapest, cheap) }))
                }
            }
            is String -> tile(LineIcon.Kind.FUEL, if (dutch) "Tanken" else "Fuel", if (dutch) "Lukt nu niet - tik opnieuw" else "Not now - tap to retry") { fuelResult = null; refreshGo() }
            else -> tile(LineIcon.Kind.FUEL, if (dutch) "Tanken" else "Fuel", if (dutch) "Zoeken…" else "Looking…", onClick = null)
        }
        fun placeTile(icon: LineIcon.Kind, label: String, enc: String) = Shortcuts.decodePlace(enc).let { place ->
            if (place == null) tile(icon, label, if (dutch) "Nog niet ingesteld (app → Car screen)" else "Not set (app → Car screen)", onClick = null)
            else tile(icon, label, if (dutch) "Waze, autoscherm" else "Waze, car screen") { navigate(place.lat, place.lon, "NAVIGATE: to $label") }
        }
        val favs = Shortcuts.decodeFavourites(p.favourites)
        val callTile = tile(LineIcon.Kind.PHONE, if (dutch) "Bellen" else "Call",
            favs.joinToString(" · ") { it.name }.ifEmpty { if (dutch) "Kies favorieten in de app" else "Pick favourites in the app" }) {
            if (favs.isEmpty()) showSheet(if (dutch) "Bellen" else "Call", listOf(SheetItem(LineIcon.Kind.PHONE,
                if (dutch) "Nog geen favorieten" else "No favourites yet", if (dutch) "Kies er tot 3 in de app → Car screen" else "Pick up to 3 in the app → Car screen", null)))
            else showSheet(if (dutch) "Bellen" else "Call", favs.mapIndexed { i, fav ->
                SheetItem(LineIcon.Kind.PHONE, fav.name, if (dutch) "Handsfree via de auto" else "Hands-free through the car") { call(fav, i) } })
        }
        val four = listOf(fuelTile, placeTile(LineIcon.Kind.HOME, if (dutch) "Naar huis" else "Home", p.placeHome),
            placeTile(LineIcon.Kind.WORK, if (dutch) "Naar werk" else "Work", p.placeWork), callTile)
        // Portrait: 2 x 2. Landscape: one row of four, so the tiles are tall enough for their text.
        val rows = four.chunked(if (wide) 4 else 2)
        for (row in rows) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (t in row) r.addView(t, hLp(1f))
            goList.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    /** A big square-ish tile: icon, word, one or two small lines. No [onClick] = just information. */
    private fun tile(icon: LineIcon.Kind?, label: String, sub: String, selected: Boolean = false, onClick: (() -> Unit)?) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), dp(8))
        val r = dp(Style.R_BIG).toFloat()
        background = when {
            selected -> android.graphics.drawable.GradientDrawable().apply { setColor(Style.SURFACE); cornerRadius = r; setStroke(dp(3), Style.GREEN) }
            onClick != null -> Style.button(Style.SURFACE, r)
            else -> Style.rounded(Style.SURFACE, r)
        }
        if (icon != null) addView(Ui.icon(this@DriveModeActivity, icon, if (wide) 32 else 40, Style.TEXT),
            LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6); gravity = Gravity.CENTER_HORIZONTAL })
        addView(TextView(this@DriveModeActivity).apply {
            text = label; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; gravity = Gravity.CENTER
            maxLines = 2; textSize = if (wide) 17f else 21f; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        if (sub.isNotBlank()) addView(TextView(this@DriveModeActivity).apply {
            text = sub; setTextColor(if (selected) Style.GREEN else Style.TEXT2); textSize = if (wide) 12f else 13f; gravity = Gravity.CENTER
            maxLines = if (wide) 1 else 2; ellipsize = android.text.TextUtils.TruncateAt.END; fontFeatureSettings = Style.TABULAR
        })
        if (onClick != null) { setOnClickListener { onClick() }; Feel.press(this, 0.97f) }
        contentDescription = "$label. $sub"
    }

    // ---------------------------------------------------------------- the pop-up panel (⋯, Call, Near you, All stations)

    private class SheetItem(val icon: LineIcon.Kind?, val title: String, val sub: String, val onClick: (() -> Unit)?)
    private var sheetView: View? = null

    private fun closeSheet() { sheetView?.let { rootFrame.removeView(it) }; sheetView = null }

    /** Back (gesture or button) closes an open panel first, Drive Mode only after that. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (sheetView != null) closeSheet() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    /** Full-screen panel with big rows; a tap acts and closes it. One big Close at the bottom (thumb reach). */
    private fun showSheet(title: String, items: List<SheetItem>) {
        closeSheet()
        val dutch = Prefs(this).greetingDutch
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Style.BG); setPadding(dp(14), dp(18), dp(14), dp(12))
            isClickable = true   // taps don't fall through to Drive Mode underneath
        }
        box.addView(TextView(this).apply { text = title; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; textSize = 24f; setPadding(dp(6), 0, dp(6), dp(12)) })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (it in items) list.addView(goRow(it.icon, it.title, it.sub, titleLines = 2, onClick = it.onClick?.let { act -> { closeSheet(); act() } }).apply {
                minimumHeight = dp(if (wide) 64 else 80) },
            LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        box.addView(android.widget.ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        box.addView(Button(this).apply {
            text = if (dutch) "Sluiten" else "Close"; isAllCaps = false; textSize = 20f; setTextColor(Style.TEXT); typeface = Ui.MEDIUM
            setCompoundDrawablesRelative(LineIcon(LineIcon.Kind.CLOSE, Style.TEXT).apply { setBounds(0, 0, dp(24), dp(24)) }, null, null, null)
            compoundDrawablePadding = dp(12)
            background = Style.button(Style.SURFACE2, dp(Style.R_BIG).toFloat()); stateListAnimator = null
            setOnClickListener { closeSheet() }; Feel.press(this)
        }, LinearLayout.LayoutParams(-1, dp(if (wide) 56 else 68)).apply { topMargin = dp(8) })
        sheetView = box
        rootFrame.addView(box, android.widget.FrameLayout.LayoutParams(-1, -1))
    }

    private fun lookForFuel() {
        fuelLooking = true
        val dutch = Prefs(this).greetingDutch
        val fuel = FuelPrices.Fuel.of(Prefs(this).fuelType)
        Thread({
            val here = currentPosition()
            val result: Any = when {
                here == null -> if (dutch) "Je locatie is niet bekend. Sta locatie toe voor Bijrijder." else "Your position isn't known. Allow location for Bijrijder."
                else -> try {
                    FuelStops.choose(FuelPrices.stationsAround(here.first, here.second), here.first, here.second, fuel)
                        ?: (if (dutch) "Geen tankstation met ${fuel.nl} binnen 15 km." else "No station selling ${fuel.en} within 15 km.")
                } catch (e: Exception) {
                    DriveLog.log("FUEL: station lookup failed (${e.javaClass.simpleName}: ${e.message})")
                    if (dutch) "De prijzen zijn nu niet op te halen (geen bereik?)." else "Couldn't get the prices right now (no signal?)."
                }
            }
            runOnUiThread {
                fuelLooking = false
                fuelResult = result; fuelAt = System.currentTimeMillis()
                if (!isDestroyed) refreshGo()
            }
        }, "find-fuel").start()
    }

    /** Your position for the fuel search, on the phone only: a recent fix, else a fresh one (≤ 10 s). */
    private fun currentPosition(): Pair<Double, Double>? = Here.position(this)

    private fun navigate(stop: FuelStops.Stop, why: String) = navigate(stop.station.lat, stop.station.lon,
        "FUEL: navigating to ${stop.station.name}", " ($why, €%.3f, %.1f km)".format(java.util.Locale.ROOT, stop.price, stop.km))

    /** Turn-by-turn in Waze (shows on the car screen too); Google Maps, then any maps app, if it isn't there. */
    private fun navigate(lat: Double, lon: Double, what: String, detail: String = "") {
        // Best: Android Auto opens your navigation app (Waze) on the car screen; the phone stays here.
        if (com.daand.drivemusic.car.CarLink.navigate(lat, lon)) {
            DriveLog.log("$what on the car screen$detail")
            return
        }
        val tries = listOf(
            "Waze" to android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(FuelStops.wazeUri(lat, lon))).setPackage("com.waze"),
            "Google Maps" to android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(FuelStops.navUri(lat, lon))).setPackage("com.google.android.apps.maps"),
            "a maps app" to android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("geo:$lat,$lon?q=$lat,$lon")),
        )
        for ((app, intent) in tries) {
            try {
                startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                // The route reaches Waze (also on the car screen when it runs there); Drive Mode goes straight
                // back on top of the phone - same moment, while we're still in front (that's what allows it).
                startActivity(android.content.Intent(this, DriveModeActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                DriveLog.log("$what with $app, Drive Mode kept in front$detail")
                return
            } catch (e: android.content.ActivityNotFoundException) { /* next one */ }
        }
        DriveLog.log("$what: no maps app to navigate with")
    }

    /** A favourite: through the car's own phone screen when Bijrijder runs there, else straight from the phone (audio goes to the car). */
    private fun call(f: Shortcuts.Favourite, index: Int) {
        val where = when {
            com.daand.drivemusic.car.CarLink.call(f.number) -> "on the car screen"
            else -> {
                val direct = checkSelfPermission(android.Manifest.permission.CALL_PHONE) == android.content.pm.PackageManager.PERMISSION_GRANTED
                val uri = android.net.Uri.parse(Shortcuts.telUri(f.number))
                try {
                    startActivity(android.content.Intent(if (direct) android.content.Intent.ACTION_CALL else android.content.Intent.ACTION_DIAL, uri)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    if (direct) "from the phone" else "dialer opened (allow calls in the app for one tap)"
                } catch (e: Exception) { "failed (${e.javaClass.simpleName})" }
            }
        }
        DriveLog.log("CALL: favourite ${index + 1} from Drive Mode - $where")   // no name, no number
    }

    // ---------------------------------------------------------------- Radio tab

    private lateinit var radioList: LinearLayout
    private val radioChanged: () -> Unit = { refreshRadio(); lastShown = ""; updateDynamic() }

    private fun buildRadioPage(): View {
        radioList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Style.BG); setPadding(dp(10), dp(8), dp(10), dp(4)) }
        RadioPlayer.addListener(radioChanged)
        return radioList
    }

    /** What's on (with stop / keep), your first six stations as tiles, then "near you" and "all stations". */
    private fun refreshRadio() {
        if (!::radioList.isInitialized) return
        val dutch = Prefs(this).greetingDutch
        radioList.removeAllViews()
        val st = RadioPlayer.station
        val state = RadioPlayer.state
        val mine = Radio.decode(Prefs(this).radioStations)

        // What's on: name and song (or what's happening), a big stop - and Keep for a station near you.
        if (st != null && state != RadioPlayer.State.OFF) {
            val line = when (state) {
                RadioPlayer.State.CONNECTING -> if (RadioPlayer.problem.isNotBlank()) (if (dutch) "Signaal kwijt - " else "Signal lost - ") + RadioPlayer.problem + "…"
                    else if (dutch) "Verbinden…" else "Tuning in…"
                RadioPlayer.State.PLAYING -> RadioPlayer.nowPlaying ?: (if (dutch) "Speelt nu" else "Playing")
                else -> (if (dutch) "Lukt niet: " else "Didn't work: ") + RadioPlayer.problem
            }
            val now = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(8), dp(8), dp(8))
                background = Style.rounded(Style.SURFACE, dp(Style.R_BIG).toFloat())
            }
            now.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@DriveModeActivity).apply { text = st.name; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; textSize = 19f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                addView(TextView(this@DriveModeActivity).apply { text = line; textSize = 14f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(when (state) { RadioPlayer.State.PLAYING -> Style.GREEN; RadioPlayer.State.ERROR -> Style.AMBER; else -> Style.TEXT2 }) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (RadioPlayer.on && mine.none { it.url == st.url } && mine.size < Radio.MAX_STATIONS)
                now.addView(Button(this).apply {
                    text = if (dutch) "Bewaar" else "Keep"; isAllCaps = false; setTextColor(Style.TEXT); typeface = Ui.MEDIUM
                    background = Style.button(Style.SURFACE2, dp(Style.R_CARD).toFloat()); stateListAnimator = null
                    setOnClickListener { Prefs(this@DriveModeActivity).radioStations = Radio.encode(Radio.add(mine, st)); DriveLog.log("RADIO: '${st.name}' added to your stations"); refreshRadio() }
                }, LinearLayout.LayoutParams(dp(84), dp(56)).apply { marginEnd = dp(8) })
            now.addView(Button(this).apply {
                // Stop (or try again after an error): a line icon on the neutral button, not the accent fill.
                Ui.secondary(this)
                setCompoundDrawablesRelative(LineIcon(if (state == RadioPlayer.State.ERROR) LineIcon.Kind.REFRESH else LineIcon.Kind.STOP, Style.TEXT)
                    .apply { setBounds(0, 0, dp(24), dp(24)) }, null, null, null)
                contentDescription = if (state == RadioPlayer.State.ERROR) "Try again" else "Stop the radio"
                setOnClickListener { if (state == RadioPlayer.State.ERROR) RadioPlayer.play(this@DriveModeActivity, st) else RadioPlayer.stop("you pressed stop") }
            }, LinearLayout.LayoutParams(dp(68), dp(56)))
            radioList.addView(now, LinearLayout.LayoutParams(-1, dp(if (wide) 64 else 78)).apply { bottomMargin = dp(8) })
        }

        // Your first six stations, big; the one playing has a green edge.
        val six = mine.take(6)
        val perRow = if (wide) 3 else 2
        for (pair in six.chunked(perRow)) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (s in pair) {
                val playing = RadioPlayer.on && s == st
                r.addView(tile(null, s.name.removePrefix("NPO ").removePrefix("Radio ").ifBlank { s.name }.let { if (it.length <= 3) s.name else it },
                    if (playing) (if (dutch) "speelt nu" else "on now") else "", selected = playing) { RadioPlayer.toggle(this, s) }, hLp(1f))
            }
            repeat(perRow - pair.size) { r.addView(View(this), hLp(1f)) }
            radioList.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        // Near you / all stations (and back to music while the radio plays): one tap away.
        RadioNearby.refresh(this) { if (!isDestroyed) refreshRadio() }
        val near = RadioNearby.current()?.filter { nb -> mine.none { it.url == nb.station.url } }
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun chip(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label; isAllCaps = false; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; fitText(11, if (wide) 15 else 17, 1)
            background = Style.button(Style.SURFACE2, dp(Style.R_CARD).toFloat()); stateListAnimator = null
            setOnClickListener { onClick() }; Feel.press(this)
        }
        if (RadioPlayer.on) chips.addView(chip(if (dutch) "Muziek" else "Music") { RadioPlayer.backToMusic(this) }, hLp(0.8f))
        chips.addView(chip((if (dutch) "Buurt" else "Near you") + when { near == null -> "…"; else -> " (${near.size})" }) {
            showSheet(if (dutch) "Bij jou in de buurt" else "Near you",
                near.orEmpty().map { n -> SheetItem(LineIcon.Kind.PIN, n.station.name, "${n.km} km") { RadioPlayer.toggle(this, n.station) } }
                    .ifEmpty { listOf(SheetItem(LineIcon.Kind.PIN, if (dutch) "Nog niets" else "Nothing yet", if (dutch) "Locatie uit, of geen bereik" else "Location off, or no signal", null)) })
        }, hLp(1f))
        chips.addView(chip(if (dutch) "Alle zenders" else "All stations") {
            showSheet(if (dutch) "Jouw zenders" else "Your stations", mine.map { s ->
                SheetItem(LineIcon.Kind.RADIO, s.name, if (RadioPlayer.on && s == st) (if (dutch) "speelt nu" else "on now") else "") { RadioPlayer.toggle(this, s) } })
        }, hLp(1f))
        radioList.addView(chips, LinearLayout.LayoutParams(-1, dp(if (wide) 56 else 60)))
    }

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
            if (com.daand.drivemusic.drive.DemoDrive.start(this)) DriveLog.log("DEMO: a drive through Noordwijk started")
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
        DriveLog.log("Drive Mode: opened" + if (locked) " over the lock screen" else "")
        val frame = android.widget.FrameLayout(this).apply { setBackgroundColor(Style.BG) }
        // Tabs: music controls and live car data, swipe between them (or tap the tab names).
        // MATCH_PARENT so the weighted button rows get real height (not collapsed to zero).
        frame.addView(buildTabs(), android.widget.FrameLayout.LayoutParams(-1, -1))
        rootFrame = frame
        UpdatePrompt.addListener(promptChanged)
        promptChanged()
        setContentView(frame)
        if (demo) addDemoBadge(frame)
        // Opened by tapping the car on the home screen: the car carries straight on (no intro in between).
        val handoff = if (intent.getBooleanExtra(EXTRA_CAR_HANDOFF, false)) DriveCar3DView.toDriveMode?.takeIf { it.fresh() } else null
        DriveCar3DView.toDriveMode = null
        val car = car3d
        if (handoff != null && car != null && Motion.enabled) arrive(car, handoff)
        // Otherwise a calm arrival, no intro screen in between (not again after a rotation).
        else if (savedInstanceState == null && Motion.enabled) fadeIn(frame)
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

    /** Everything on screen except [car]: the views beside it at every level up to the window. */
    private fun allBut(car: View): List<View> {
        val out = ArrayList<View>()
        var child: View = car
        var parent = car.parent as? android.view.ViewGroup
        while (parent != null) {
            parent.clipChildren = false; parent.clipToPadding = false   // the car travels outside its own box
            for (i in 0 until parent.childCount) parent.getChildAt(i).takeIf { it !== child }?.let { out += it }
            if (parent === rootFrame) break
            child = parent; parent = parent.parent as? android.view.ViewGroup
        }
        return out
    }

    /**
     * From the home screen: the Car tab, with the car first drawn exactly where (and as) it was on the home
     * screen, then gliding into its place here while the rest of Drive Mode fades in around it.
     */
    private fun arrive(car: DriveCar3DView, h: DriveCar3DView.Handoff) {
        cameFrom = h; cameInOrientation = resources.configuration.orientation
        car.takeOver(h); car.labelAlpha = 0f
        val others = allBut(car)
        others.forEach { it.alpha = 0f }
        rootFrame.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                rootFrame.viewTreeObserver.removeOnPreDrawListener(this)
                pager.goTo(TAB_CAR, animate = false)
                val from = h.rect; val to = car.imageOnScreen()
                if (from == null || to == null || to.width() <= 0f) {
                    others.forEach { it.alpha = 1f }; car.labelAlpha = 1f; return true
                }
                val sc = from.width() / to.width()
                val loc = IntArray(2); car.getLocationOnScreen(loc)
                car.pivotX = 0f; car.pivotY = 0f; car.scaleX = sc; car.scaleY = sc
                car.translationX = from.left - (loc[0] + (to.left - loc[0]) * sc)
                car.translationY = from.top - (loc[1] + (to.top - loc[1]) * sc)
                car.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(560)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f))
                    .withEndAction { Motion.play(320, update = { f -> car.labelAlpha = f }, end = { car.labelAlpha = 1f }) }.start()
                others.forEach { it.animate().alpha(1f).setStartDelay(180).setDuration(380).start() }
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
        val car = car3d ?: return false
        val to = h.rect ?: return false
        if (!Motion.enabled || !hasWindowFocus() || pager.current != TAB_CAR || !car.isShown ||
            resources.configuration.orientation != cameInOrientation) return false
        val rest = car.imageAtRest() ?: return false
        if (rest.width() <= 0f) return false
        cameFrom = null
        car.animate().cancel()
        val loc = IntArray(2); car.getLocationOnScreen(loc)
        val lx = loc[0] - car.translationX; val ly = loc[1] - car.translationY   // where the view is laid out
        val sc = to.width() / rest.width()
        car.pivotX = 0f; car.pivotY = 0f
        car.labelAlpha = 0f
        DriveCar3DView.toHome = car.handoffState(to)
        allBut(car).forEach { it.animate().alpha(0f).setStartDelay(0).setDuration(200).start() }
        car.animate().translationX(to.left - (lx + (rest.left - lx) * sc)).translationY(to.top - (ly + (rest.top - ly) * sc))
            .scaleX(sc).scaleY(sc).setDuration(440).setInterpolator(android.view.animation.AccelerateDecelerateInterpolator())
            .withEndAction {
                // The car where the home screen will draw it: carry on from exactly this.
                DriveCar3DView.toHome = car.handoffState(to)
                flewHome = true; finish()
            }.start()
        return true
    }

    /**
     * Opening (not from the home screen's car): the screen rises in out of the dark - the page fades up from a little
     * lower and smaller, the car settling into its place a moment later, like it pulling up.
     */
    private fun fadeIn(frame: android.widget.FrameLayout) {
        val content = frame.getChildAt(0) ?: return
        val car = car3d
        val rise = dp(24).toFloat()
        content.alpha = 0f; content.translationY = rise; content.scaleX = 0.97f; content.scaleY = 0.97f
        car?.let { it.alpha = 0f; it.scaleX = 0.9f; it.scaleY = 0.9f }
        val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
        Motion.play(560, interp = ease, update = { f ->
            content.alpha = f; content.translationY = rise * (1 - f)
            content.scaleX = 0.97f + 0.03f * f; content.scaleY = content.scaleX
        }, end = { content.alpha = 1f; content.translationY = 0f; content.scaleX = 1f; content.scaleY = 1f })
        if (car != null) Motion.play(760, delayMs = 120, interp = ease, update = { f ->
            car.alpha = f; car.scaleX = 0.9f + 0.1f * f; car.scaleY = car.scaleX
        }, end = { car.alpha = 1f; car.scaleX = 1f; car.scaleY = 1f })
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
        // A door or lamp changed: the car shows it now, not at the next once-a-second tick.
        com.daand.drivemusic.obd.ObdManager.onBodyChanged = { handler.post(bodyNow) }
        com.daand.drivemusic.obd.ObdManager.onLiveChanged = { handler.removeCallbacks(liveNow); handler.post(liveNow) }
        com.daand.drivemusic.obd.ObdManager.onSteeringChanged = { handler.removeCallbacks(steerNow); handler.post(steerNow) }
        carMotion.start(this)
        // The road map: for the 3D car's road, and for the gear advice's look-ahead (also with the car hidden).
        if (car3d != null || Prefs(this).gearAdvice) mapRoad.start()
    }

    private val bodyNow = Runnable { if (onScreen) updateCarPage() }
    /** A fresh reading: the Car tab (or the strip above the tabs) shows it straight away. */
    private val liveNow = Runnable {
        if (!onScreen || !::pager.isInitialized) return@Runnable
        if (pager.current == TAB_CAR) updateCarPage() else if (stripShown) updateStrip()
    }
    private val steerNow = Runnable { car3d?.steeringDeg = com.daand.drivemusic.obd.ObdManager.steeringDeg() }

    /** How the car is moving (phone gyroscope + GPS heading): bends the road under the 3D car. */
    private val carMotion = com.daand.drivemusic.drive.CarMotion()
    /** The road map (when the owner turned "Real road around the car" on and a map is installed). */
    private val mapRoad by lazy { com.daand.drivemusic.drive.MapRoadFeed(this, carMotion) }

    /**
     * The road around the car for the 3D view: bending with the steering wheel (once taught; immediate) or the
     * phone's turning rate, the car's own path behind it.
     */
    private val mapGlide = com.daand.drivemusic.drive.MapRoad.Glide()

    /** The road last handed to the 3D car (memory only; the emulator's road test bench reads it). */
    @Volatile var lastRoad: com.daand.drivemusic.drive.RoadAround? = null; private set

    private fun roadNow(): com.daand.drivemusic.drive.RoadAround = roadNowBuilt().also { lastRoad = it }

    private fun roadNowBuilt(): com.daand.drivemusic.drive.RoadAround {
        val steer = com.daand.drivemusic.obd.ObdManager.steeringDeg()
        val k = if (steer != null && (com.daand.drivemusic.obd.ObdManager.live()?.speedKmh ?: 0) > 0) DriveCar.steeringCurvature(steer)
            else carMotion.curvature()
        val trail = carMotion.trailInCarFrame().takeIf { it.size >= 3 }
        // The map's road, moved on by what the car drove since its GPS fix (fixes come once a second).
        val fixed = mapRoad.fresh()
        val map = fixed?.result
        val mr = com.daand.drivemusic.drive.MapRoad
        // The car's own speed, else the GPS speed at the fix (no adapter): driven along the road since the fix.
        val speedMs = com.daand.drivemusic.obd.ObdManager.live()?.speedKmh?.let { it / 3.6f } ?: fixed?.speedMs ?: 0f
        // Driven along the road since the fix; a new fix's picture glides in from where the last one was drawn,
        // rather than jumping by the GPS error.
        // Moved on by the gyro's heading (dead reckoning) once it has one: turns the picture with the car, also
        // where the map's predicted road went another way.
        val heading = if (carMotion.hasHeading()) Math.toDegrees(carMotion.heading().toDouble()) else null
        val pose = mapGlide.shown(map, fixed?.atMs ?: 0L, speedMs, android.os.SystemClock.elapsedRealtime(), heading)
        val ahead = map?.let { mr.aheadLine(it, pose) }?.takeIf { it.size >= 2 }
        val centre = com.daand.drivemusic.drive.RoadShape.build(k, trail, ahead)
        return com.daand.drivemusic.drive.RoadAround(centre,
            map?.let { mr.layout(it) } ?: com.daand.drivemusic.drive.RoadLayout.TWO_WAY,
            map?.let { mr.sideRoads(it, pose) }.orEmpty(),
            map?.let { mr.buildings(it) }.orEmpty(), pose,
            fromMap = map != null, speedLimitKmh = map?.maxSpeedKmh ?: 0,
            signals = map?.let { mr.signals(it, pose, com.daand.drivemusic.drive.MapRoad.Glide.moved(speedMs, android.os.SystemClock.elapsedRealtime() - (fixed?.atMs ?: 0L))) }.orEmpty(),
            jam = fixed?.jam?.let { j ->
                // Moved on by what the car drove since the fix, like the traffic lights.
                val on = com.daand.drivemusic.drive.MapRoad.Glide.moved(speedMs, android.os.SystemClock.elapsedRealtime() - fixed.atMs)
                com.daand.drivemusic.traffic.JamAhead(if (j.inJam) 0f else (j.aheadM - on).coerceAtLeast(0f),
                    if (j.inJam) (j.lengthM - on).toInt().coerceAtLeast(1) else j.lengthM, j.delayS, j.kind, j.fromM - on, j.toM - on)
            }, step = mapGlide.step, network = map?.let { mr.network(it) }.orEmpty(),
                networkEdges = map?.let { mr.networkEdges(it) }.orEmpty(),
                networkSolid = map?.let { mr.networkArt(it).solid }.orEmpty(), networkDashes = map?.let { mr.networkArt(it).dashes }.orEmpty(),
                parking = map?.parking.orEmpty(), land = map?.land ?: com.daand.drivemusic.roads.LandAround.NONE, marks = map?.marks ?: com.daand.drivemusic.roads.MarksAround.NONE, garage = fixed?.garage,
                streetName = map?.streetName,
                trees = map?.let { mr.trees(it, pose) } ?: com.daand.drivemusic.roads.RoadAhead.NO_TREES,
                places = map?.places.orEmpty(), placesNow = map?.let { mr.places(it, pose) } ?: com.daand.drivemusic.roads.RoadAhead.NO_TREES,
                signs = map?.let { mr.signs(it, pose, com.daand.drivemusic.drive.MapRoad.Glide.moved(speedMs, android.os.SystemClock.elapsedRealtime() - (fixed?.atMs ?: 0L))) }.orEmpty())
    }

    override fun onPause() {
        super.onPause()
        com.daand.drivemusic.obd.ObdManager.onBodyChanged = null
        handler.removeCallbacks(bodyNow)
        com.daand.drivemusic.obd.ObdManager.onLiveChanged = null
        handler.removeCallbacks(liveNow)
        com.daand.drivemusic.obd.ObdManager.onSteeringChanged = null
        handler.removeCallbacks(steerNow)
        carMotion.stop()
        mapRoad.stop()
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

    private fun svc() = DriveMonitorService.instance
    private lateinit var songBar: SongProgressView

    private fun buildUi(): View {
        nowPlaying = TextView(this).apply {
            setTextColor(Style.TEXT); typeface = Ui.MEDIUM
            gravity = Gravity.CENTER; fitText(16, 28, 3)
        }
        songBar = SongProgressView(this).apply { visibility = View.INVISIBLE }
        cover = SquareImage(this, if (wide) 1f else 0.62f).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = Style.rounded(Style.SURFACE2, dp(Style.R_BIG).toFloat()); clipToOutline = true
            contentDescription = "Cover"; visibility = View.GONE
        }
        status = TextView(this).apply {
            setTextColor(Style.TEXT2); textSize = 13f; gravity = Gravity.CENTER; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        // The song card: cover, title and artist, one small status line.
        val songCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = Style.rounded(Style.SURFACE, dp(Style.R_BIG).toFloat()); setPadding(dp(12), dp(12), dp(12), dp(10))
            addView(cover, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 0, 1.2f).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(8) })
            addView(nowPlaying, LinearLayout.LayoutParams(-1, 0, 0.8f))
            addView(songBar, LinearLayout.LayoutParams(-1, dp(4)).apply { setMargins(dp(24), dp(6), dp(24), dp(8)) })
            addView(status, LinearLayout.LayoutParams(-1, -2))
        }

        // Big transport row (horizontal: weight drives WIDTH, height fills the row).
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        // The same three buttons for whatever is playing: songs for YouTube Music, stations for the radio.
        controls.addView(bigButton(LineIcon(LineIcon.Kind.PREV, Color.WHITE), "Previous", accent = false) {
            if (RadioPlayer.on) RadioPlayer.step(this, -1) else svc()?.skipPrevious(); flash() }, hLp(1f))
        playBtn = bigButton(getDrawable(R.drawable.ic_play)!!, "Play", accent = true) {
            if (RadioPlayer.on) RadioPlayer.stop("you pressed pause") else svc()?.playPause()
            handler.postDelayed({ updateDynamic() }, 300) }
        controls.addView(playBtn, hLp(1.4f))
        controls.addView(bigButton(LineIcon(LineIcon.Kind.NEXT, Color.WHITE), "Next", accent = false) {
            if (RadioPlayer.on) RadioPlayer.step(this, 1) else svc()?.skipNext(); flash() }, hLp(1f))

        // One row: like · radio switch · dislike · ⋯ (Welcome, auto-resume and Close live behind ⋯).
        thumbs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun chipLp(w: Float) = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, w).apply { setMargins(dp(5), 0, dp(5), 0) }
        fun thumb(up: Boolean) = Button(this).apply {
            Ui.secondary(this)
            setCompoundDrawablesRelative(LineIcon(if (up) LineIcon.Kind.THUMB_UP else LineIcon.Kind.THUMB_DOWN, Style.TEXT)
                .apply { setBounds(0, 0, dp(if (wide) 26 else 30), dp(if (wide) 26 else 30)) }, null, null, null)
            contentDescription = if (up) "Like this song" else "Dislike this song and skip it"
            setOnClickListener {
                val ok = svc()?.rate(up, "Drive Mode") == true
                status.text = when { !ok -> "YouTube Music didn't take the ${if (up) "like" else "dislike"}"; up -> "Liked"; else -> "Disliked - skipping" }
                lastShown = ""; handler.postDelayed({ updateDynamic() }, 2_500)
            }
            Feel.press(this)
        }.also { thumbButtons += it }
        thumbs.addView(thumb(true), chipLp(1f))
        // One tap between the two: "Radio 2" <-> "Music" (YouTube Music keeps its place).
        sourceBtn = Button(this).apply {
            isAllCaps = false; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; fitText(11, if (wide) 15 else 17, 1)
            background = Style.button(Style.SURFACE2, dp(Style.R_CARD).toFloat()); stateListAnimator = null
            setOnClickListener {
                if (RadioPlayer.on) RadioPlayer.backToMusic(this@DriveModeActivity)
                else RadioPlayer.play(this@DriveModeActivity, RadioPlayer.lastStation(this@DriveModeActivity))
                lastShown = ""; handler.postDelayed({ updateDynamic() }, 400)
            }
            Feel.press(this)
        }
        thumbs.addView(sourceBtn, chipLp(2f))
        thumbs.addView(thumb(false), chipLp(1f))
        thumbs.addView(Button(this).apply {
            text = "⋯"; textSize = 24f; setTextColor(Style.TEXT); contentDescription = "More: welcome, auto-resume, close"
            background = Style.button(Style.SURFACE2, dp(Style.R_CARD).toFloat()); stateListAnimator = null
            setOnClickListener { showMore() }; Feel.press(this)
        }, chipLp(1f))

        val pad = if (wide) dp(10) else dp(14)
        if (wide) {
            // Landscape: the song on the left, the buttons on the right - nothing gets squashed.
            val root = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Style.BG); setPadding(pad, pad, pad, pad) }
            val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            right.addView(controls, vLp(weight = 2f))
            right.addView(thumbs, vLp(weight = 0.8f))
            root.addView(songCard, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
            root.addView(right, LinearLayout.LayoutParams(0, -1, 1.3f))
            return root
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Style.BG); setPadding(pad, dp(6), pad, dp(4)) }
        root.addView(songCard, vLp(weight = 2.4f))
        root.addView(controls, vLp(weight = 2f))
        root.addView(thumbs, LinearLayout.LayoutParams(-1, dp(58)).apply { val m = dp(6); setMargins(m, m, m, m) })
        return root
    }

    /** ⋯ : what used to be the bottom row - Welcome (or Skip while it talks), auto-resume for this drive, Close. */
    private fun showMore() {
        val dutch = Prefs(this).greetingDutch
        val speaking = Voice.speaking
        val resumeOn = ResumeToggle.isOnNow(this)
        showSheet(if (dutch) "Meer" else "More", listOf(
            if (speaking) SheetItem(LineIcon.Kind.NEXT, if (dutch) "Stem overslaan" else "Skip the voice", "") { Voice.stop("skip button in Drive Mode"); updateDynamic() }
            else SheetItem(LineIcon.Kind.SPEAKER, if (dutch) "Welkom opnieuw" else "Welcome", if (dutch) "Begroeting, weer en wegen" else "Greeting, weather and roads") {
                WelcomeAnnouncer.run(this, svc()?.currentSong(), recordAsGreeted = false); updateDynamic() },
            SheetItem(LineIcon.Kind.REPEAT, (if (dutch) "Automatisch hervatten: " else "Auto-resume: ") + (if (resumeOn) (if (dutch) "aan" else "on") else (if (dutch) "uit" else "off")),
                if (dutch) "Tik om te wisselen (deze rit)" else "Tap to switch (this drive)") { ResumeToggle.tapNow(this, "Drive Mode"); updateDynamic() },
            SheetItem(LineIcon.Kind.CLOSE, if (dutch) "Drive Mode sluiten" else "Close Drive Mode", "") { finish() },
        ))
    }

    private var lastShown = ""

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
                if (a.isFinishing || a.isDestroyed || !a.built()) return@runOnUiThread
                a.updateDynamic()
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
    }

    private fun built() = ::nowPlaying.isInitialized && ::status.isInitialized && ::playBtn.isInitialized && ::cover.isInitialized && ::sourceBtn.isInitialized

    /** Refreshes song / status / buttons - only touching the views when something changed (saves redraws). */
    private fun updateDynamic() {
        val s = svc()
        val prefs = Prefs(this)
        val song = s?.currentSong()
        val songText = song?.let { "${it.title}${if (it.artist.isNotBlank()) "\n${it.artist}" else ""}" }
            ?: if (s == null) "Monitor not running" else "Nothing playing"
        val statusText = if (s == null) "Open the app and grant Notification access" else when (prefs.lastCarState) {
            "not connected", "" -> "Not connected to the car"
            DriveHold.STATE -> "Android Auto reconnecting…"
            else -> prefs.lastCarState
        }
        val radio = RadioPlayer.station?.takeIf { RadioPlayer.on }
        val statusText2 = when {
            radio == null -> statusText
            RadioPlayer.state == RadioPlayer.State.CONNECTING -> if (RadioPlayer.problem.isNotBlank()) "Signal lost - ${RadioPlayer.problem}…"
                else "Tuning in… YouTube Music plays until it's there"
            else -> "Radio · previous and next change station · YouTube Music waits in the background"
        }
        val songText2 = if (radio != null) "${radio.name}\n${RadioPlayer.nowPlaying ?: "Radio"}" else songText
        val playing = s?.isPlaying() == true || radio != null
        val resumeOn = ResumeToggle.isOnNow(this)
        val speaking = Voice.speaking
        val art = s?.currentArt()
        // The song's progress line (not for the radio: a live stream has no length). Cheap: checked every time.
        if (::songBar.isInitialized) {
            val prog = if (radio == null) s?.songProgress() else null
            val was = songBar.song
            if (prog?.positionMs != was?.positionMs || prog?.playing != was?.playing || prog?.durationMs != was?.durationMs) songBar.song = prog
        }
        val key = "$songText2|$statusText2|$playing|${RadioPlayer.lastStation(this).name}|$resumeOn|$speaking|${System.identityHashCode(art)}"
        if (key == lastShown) return
        lastShown = key
        Motion.swapText(nowPlaying, songText2)
        if (::sourceBtn.isInitialized) {
            sourceBtn.text = if (RadioPlayer.switchingToMusic()) "Music…" else if (radio != null) "Music" else RadioPlayer.lastStation(this).name.removePrefix("NPO ")
            sourceBtn.contentDescription = if (radio != null) "Switch back to YouTube Music" else "Switch to the radio"
            // Like / dislike are for YouTube Music's songs: not while the radio plays.
            thumbButtons.forEach { it.visibility = if (radio != null) View.GONE else View.VISIBLE }
        }
        val shownArt = if (radio != null) null else art
        if (shownArt !== coverShown) {
            coverShown = shownArt
            cover.setImageBitmap(shownArt)
            cover.visibility = if (shownArt == null) View.GONE else View.VISIBLE
            if (shownArt != null) Motion.fadeIn(cover)
        }
        status.text = statusText2
        val icon = if (playing) R.drawable.ic_pause else R.drawable.ic_play
        if (playBtn.tag != icon) { if (playBtn.tag != null) Motion.pop(playBtn); playBtn.tag = icon }
        playBtn.setImageResource(icon)
        playBtn.contentDescription = if (playing) "Pause" else "Play"
    }

    private fun flash() = handler.postDelayed({ updateDynamic() }, 400)

    /** Big icon-only transport button. Only play gets the accent colour; the rest stay calm. */
    private fun bigButton(icon: android.graphics.drawable.Drawable, desc: String, accent: Boolean, onClick: () -> Unit) = android.widget.ImageButton(this).apply {
        setImageDrawable(icon); contentDescription = desc
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        imageTintList = Style.tint(if (accent) Style.ON_PRIMARY else Color.WHITE)
        background = Style.button(if (accent) Style.PRIMARY else Style.SURFACE2, dp(Style.R_BIG).toFloat())
        // Icon about half the button, whatever its size (portrait, landscape, small phones).
        addOnLayoutChangeListener { v, l, t, r, btm, _, _, _, _ ->
            val pad = (minOf(r - l, btm - t) * 0.27f).toInt()
            // Applied on the next frame: changing padding in the middle of a layout pass is ignored/warned about.
            if (v.paddingLeft != pad) v.post { v.setPadding(pad, pad, pad, pad) }
        }
        setOnClickListener { onClick() }
        Feel.press(this)
    }

    /** Smaller button: icon on top, one short label underneath (shrinks to fit, never split mid-word). */
    private fun smallButton(icon: Int, label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false
        // Landscape rows are short: icon beside the label (not above it), so the label can stay readable.
        // One line, shrinking to fit: with two lines allowed, auto-size happily broke a word in half
        // ("Welcom/e", "Auto-resu/me on" in the screenshots).
        // Landscape caps the size lower, so the three labels come out (nearly) the same size.
        fitText(9, if (wide) 14 else 17, 1); setPadding(dp(6), dp(6), dp(6), dp(6))
        val d = getDrawable(icon)!!.mutate().apply { setBounds(0, 0, dp(26), dp(26)) }
        if (wide) setCompoundDrawablesRelative(d, null, null, null) else setCompoundDrawablesRelative(null, d, null, null)
        compoundDrawablePadding = dp(if (wide) 8 else 2)
        compoundDrawableTintList = Style.tint(Style.TEXT)
        setTextColor(Style.TEXT); background = Style.button(Style.SURFACE2, dp(Style.R_CARD).toFloat()); stateListAnimator = null
        setOnClickListener { onClick() }
        Feel.press(this)
    }

    /**
     * A square picture: as tall as its row in portrait (but at most [maxShare] of the width, so the
     * song text keeps room), as large as its column allows in landscape.
     */
    private class SquareImage(ctx: android.content.Context, private val maxShare: Float) : android.widget.ImageView(ctx) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val w = MeasureSpec.getSize(widthSpec); val h = MeasureSpec.getSize(heightSpec)
            val side = minOf(if (h > 0) h else w, (w * maxShare).toInt()).coerceAtLeast(0)
            setMeasuredDimension(side, side)
        }
    }

    /** Vertical child: full width, weighted height (0 so the weight controls it). */
    private fun vLp(weight: Float = 0f, height: Int = LinearLayout.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, if (weight > 0) 0 else height, weight).apply {
            val m = dp(6); setMargins(m, m, m, m)
        }

    /** Horizontal child: weighted width (0 so the weight controls it), full row height. */
    private fun hLp(weight: Float) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply {
            val m = dp(6); setMargins(m, m, m, m)
        }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Wide screen (landscape phone / car mount): side-by-side layouts instead of stacked ones. */
    private val wide get() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    /** Shrinks the text until it fits the button - whole words only, never "Welco/me". */
    private fun TextView.fitText(minSp: Int, maxSp: Int, lines: Int) {
        maxLines = lines
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        setAutoSizeTextTypeUniformWithConfiguration(minSp, maxSp, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
    }
}
