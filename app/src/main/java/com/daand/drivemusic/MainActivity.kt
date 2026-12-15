package com.daand.drivemusic

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import com.daand.drivemusic.ui.pages.*

/** Setup checklist, settings and test button. Everything is built in code to keep the project small. */
@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class MainActivity : Activity(), PageHost {

    /** The shared page-building helpers (title, header, addRow, ...). */
    private val kit = PageKit(this)
    override val activity: Activity get() = this

    // The pages that live in ui/pages (made on first use, then kept).
    /** Every page made so far, so pause / destroy reach the ones that hold something (the voice engine). */
    private val pages = mutableListOf<SettingsPage>()
    private fun <T : SettingsPage> made(p: T): T = p.also { pages.add(it) }

    private val helpPage by lazy { made(HelpPage(this)) }
    private val backupPage by lazy { made(BackupPage(this)) }
    private val themesPage by lazy { made(ThemesPage(this)) }
    override val issuesPage by lazy { made(IssuesPage(this)) }
    override val servicePage by lazy { made(ServicePage(this)) }
    internal val updatesPage by lazy { made(UpdatesPage(this)) }
    override val statsPage by lazy { made(StatsPage(this)) }
    override val carPage by lazy { made(CarPage(this)) }
    private val driveModePage by lazy { made(DriveModePage(this)) }
    private val obdPage by lazy { made(ObdPage(this)) }
    private val greetingPage by lazy { made(GreetingPage(this)) }
    private val musicPage by lazy { made(MusicPage(this)) }
    private val voicePage by lazy { made(VoicePage(this)) }
    override val tripsPage by lazy { made(TripsPage(this)) }
    override val setupPage by lazy { made(SetupPage(this)) }

    override lateinit var prefs: Prefs
    override lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Screen stays on while the app is open (it sits in a car holder); normal timeout again once you leave.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (intent?.action == android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            // "Play <song> on Bijrijder": pass the words to YouTube Music, then get out of the way.
            // Any app can send this, with any data attached: read defensively, pass on only clean text.
            val query = try { intent.getStringExtra(android.app.SearchManager.QUERY) } catch (e: Exception) { null }
            val extras = try { intent.extras } catch (e: Exception) { null }
            val from = referrer?.host ?: "phone"   // which app asked (e.g. the Gemini app)
            com.daand.drivemusic.car.MediaMenu.playFromSearch(this, DriveMonitorService.instance?.musicController(),
                DriveMonitorService.instance, query, extras, from)
            finish()
            return
        }
        DriveLog.init(this)
        prefs = Prefs(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(kit.dp(16), kit.dp(20), kit.dp(16), kit.dp(40))
        }
        // The home search box must not grab focus (and the keyboard, and scroll the page to it) on open.
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        scroll = ScrollView(this).apply {
            isFocusableInTouchMode = true
            descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS
            addView(root)
            setBackgroundColor(Style.BG)
            isFillViewport = true
            // A fling carries on after the finger lifts: the live redraw waits for it to come to rest.
            setOnScrollChangeListener { _, _, _, _, _ -> scrolledAt = android.os.SystemClock.uptimeMillis() }
        }
        setContentView(scroll)
        animateNext = ENTER
        Motion.enabled = prefs.animations
        // Android 12+: Android plays the launch animation (splash_icon.xml) - let it finish, then the logo grows a
        // little and fades while the home screen rises in under it.
        if (Build.VERSION.SDK_INT >= 31) {
            if (savedInstanceState == null && intent?.action == Intent.ACTION_MAIN && intent?.hasCategory(Intent.CATEGORY_LAUNCHER) == true && prefs.animations &&
                android.animation.ValueAnimator.areAnimatorsEnabled()) holdForLaunchAnimation()
            splashScreen.setOnExitAnimationListener { sv ->
                val icon = sv.iconView
                val rise = kit.dp(28).toFloat()
                scroll.alpha = 0f; scroll.translationY = rise
                Motion.play(520, interp = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f), update = { f ->
                    sv.alpha = (1 - f * 1.6f).coerceAtLeast(0f)
                    icon?.let { it.scaleX = 1 + 0.12f * f; it.scaleY = it.scaleX }
                    scroll.alpha = ((f - 0.15f) / 0.85f).coerceIn(0f, 1f); scroll.translationY = rise * (1 - f)
                }, end = { sv.remove(); scroll.alpha = 1f; scroll.translationY = 0f })
            }
        }
        // With the phone's animations off Android shows no launch animation at all: play our own.
        if (savedInstanceState == null && prefs.animations && !android.animation.ValueAnimator.areAnimatorsEnabled()) playLaunchIntro()
        window.statusBarColor = Style.BG
        window.navigationBarColor = Style.BG
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
        }
        // Android 15+ draws apps edge-to-edge (behind the status/navigation bars): pad the content
        // by the real bar sizes so page titles don't slide under the clock/notch.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )
            // The keyboard too: without its height at the bottom the page can't scroll what's under it
            // into view (home search results sat hidden behind the keyboard).
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            root.setPadding(kit.dp(16) + bars.left, kit.dp(16) + bars.top, kit.dp(16) + bars.right, kit.dp(40) + maxOf(bars.bottom, ime))
            if (ime > 0 && searchField?.hasFocus() == true) { scroll.removeCallbacks(searchToTop); scroll.post(searchToTop) }
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        setupPage.microGLooked = false   // back from the settings: apps may have been installed or removed
        touching = false
        if (setupPage.hasNotificationAccess()) {
            NotificationListenerService.requestRebind(ComponentName(this, DriveMonitorService::class.java))
        }
        render()
        handler.removeCallbacks(homeTick)
        handler.postDelayed(homeTick, 5000)
        // Quietly look for an update when the app is opened (at most every 6 hours).
        if (prefs.autoUpdateCheck && System.currentTimeMillis() - prefs.lastUpdateCheck > 6 * 60 * 60 * 1000L) {
            updatesPage.checkForUpdate(silent = true)
        }
        // The price you pay for fuel, for the area you're in: refreshed when it's a few hours old.
        // (Counted from the last attempt too - a lookup that can't succeed must not retry on every open.)
        if (FuelPrices.dueForLookup(prefs.fuelPriceAuto, prefs.fuelPriceQuoteAt, prefs.fuelPriceTriedAt,
                System.currentTimeMillis())) {
            tripsPage.refreshFuelPrice("the app was opened")
        }
    }

    // ---------------------------------------------------------------- pages

    override var group: LinearLayout? = null
    override var page = Page.HOME
        private set
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Test hook: open a page by name ("VOICE", "SETUP", ...). */
    @androidx.annotation.VisibleForTesting
    internal fun openPageForTest(name: String) = go(Page.valueOf(name))

    @androidx.annotation.VisibleForTesting
    internal fun pageNamesForTest(): List<String> = Page.values().map { it.name }

    /** Test hook: scroll the current page to the top or bottom; returns true if the page is taller than the screen. */
    @androidx.annotation.VisibleForTesting
    internal fun scrollForTest(toBottom: Boolean): Boolean {
        if (toBottom) scroll.fullScroll(android.view.View.FOCUS_DOWN) else scroll.scrollTo(0, 0)
        return (scroll.getChildAt(0)?.height ?: 0) > scroll.height
    }

    /**
     * Test hook: text that the layout had to cut off with "…". A phone with a big font scale is the
     * usual reason, and a cut-off value ("6° · light ra…") is unreadable in a way a screenshot review
     * misses - so the large-text test fails on these instead.
     */
    @androidx.annotation.VisibleForTesting
    internal fun cutOffTextsForTest(): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: android.view.View) {
            if (v.visibility != android.view.View.VISIBLE) return
            if (v is TextView) {
                val l = v.layout
                if (l != null && (0 until l.lineCount).any { l.getEllipsisCount(it) > 0 }) out += "${v.text}".take(48)
            }
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    /** Test hook: tappable things smaller than a fingertip (44 dp), so a big font can't squeeze them. */
    @androidx.annotation.VisibleForTesting
    internal fun smallTargetsForTest(): List<String> {
        val out = mutableListOf<String>()
        val min = kit.dp(44)
        fun walk(v: android.view.View) {
            if (v.visibility != android.view.View.VISIBLE) return
            if (v.isClickable && (v.height in 1 until min)) {
                val label = (v as? TextView)?.text?.toString() ?: v.contentDescription?.toString() ?: v.javaClass.simpleName
                out += "$label (${(v.height / resources.displayMetrics.density).toInt()}dp)"
            }
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    /** How the next render appears: glide in (a new page / app start), fade (going back), or not at all (a refresh). */
    private var animateNext = 0

    override fun go(p: Page, back: Boolean, section: String?) {
        page = p
        animateNext = if (back) BACK else ENTER
        render()
        if (section == null) { scroll.post { scroll.scrollTo(0, 0) }; return }
        // A search result opens the page at its section: scroll to that heading once the new page is laid out.
        root.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                root.viewTreeObserver.removeOnGlobalLayoutListener(this)
                val s = section.uppercase()
                val target = (0 until root.childCount).map { root.getChildAt(it) }.firstOrNull { (it as? TextView)?.text?.toString() == s }
                scroll.scrollTo(0, target?.let { (it.top - kit.dp(8)).coerceAtLeast(0) } ?: 0)
            }
        })
    }

    private fun handleBack() {
        when (page) {
            Page.HOME -> if (homeQuery.isNotBlank()) { homeQuery = ""; render() } else finish()
            Page.VOICE -> go(Page.GREETING, back = true)
            else -> go(Page.HOME, back = true)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = handleBack()

    override fun refresh() = render()

    private fun render() {
        if (page != Page.VOICE) voicePage.releaseVoiceEngine()
        val y = scroll.scrollY  // keep scroll position when re-drawing after a button tap
        root.removeAllViews()
        if (page != Page.HOME) searchField = null
        when (page) {
            Page.HOME -> renderHome()
            Page.SETUP -> setupPage.render()
            Page.MUSIC -> musicPage.render()
            Page.GREETING -> greetingPage.render()
            Page.VOICE -> voicePage.render()
            Page.DRIVE_MODE -> driveModePage.render()
            Page.UPDATES -> updatesPage.render()
            Page.HELP -> helpPage.render()
            Page.OBD -> obdPage.render()
            Page.STATS -> statsPage.render()
            Page.TRIPS -> tripsPage.render()
            Page.CAR -> carPage.render()
            Page.BACKUP -> backupPage.render()
            Page.THEMES -> themesPage.render()
            Page.SERVICE -> servicePage.render()
            Page.ISSUES -> issuesPage.render()
        }
        when (animateNext) { ENTER -> Motion.enter(root); BACK -> Motion.fadeIn(root) }
        animateNext = 0
        scroll.post { scroll.scrollTo(0, y) }
    }

    /** What's typed in the home search box ("" = show the grid). Kept across redraws. */
    private var homeQuery = ""

    /**
     * Home: your car (photo card), the big Drive Mode button, what needs you, then everything else as
     * icons - built from [HomeFeatures] so a new feature is one entry there - with a search box on top.
     */
    private fun renderHome() {
        lastHomeSignature = homeSignature()
        carCard()
        val needs = NeedsYou.items(needsState())
        if (needs.isNotEmpty()) needsCard(needs)
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        searchBox(grid, results)
        root.addView(results)
        root.addView(grid)
        featureGrid(grid, NeedsYou.dotted(needs))
        showSearch(grid, results)
        carOffLine()
    }

    private fun needsState(): NeedsYou.State {
        val car = if (prefs.obdEnabled) com.daand.drivemusic.obd.ObdManager.live() else null
        return NeedsYou.State(
            musicAppMissing = !MusicApps.isInstalled(packageManager, prefs.musicPackage),
            setupStepsLeft = setupPage.setupItems().count { !it.ok && !it.label.contains("optional") },
            adapterQuestion = prefs.adapterPromptPending,
            updateVersion = updatesPage.availableUpdate?.versionName,
            faultCode = car?.codes?.firstOrNull(),
            fullScreenMissing = setupPage.fullScreenMissing(),
        )
    }

    /** One card for everything waiting for you; each line is one tap to fix it. */
    private fun needsCard(items: List<NeedsYou.Item>) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.rounded(Style.WARN_BG, kit.dp(Style.R_CARD).toFloat())
            setPadding(kit.dp(14), kit.dp(10), kit.dp(14), kit.dp(6))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = kit.dp(10) }
            addView(TextView(this@MainActivity).apply {
                text = "Needs you"; textSize = 13f; typeface = Ui.MEDIUM; setTextColor(Style.AMBER)
            })
        }
        fun line(text: String, action: () -> Unit) = TextView(this).apply {
            this.text = "$text  ›"; textSize = 15f; setTextColor(Style.TEXT)
            minHeight = kit.dp(56); gravity = android.view.Gravity.CENTER_VERTICAL
            isClickable = true; setOnClickListener { action() }; Feel.press(this, 0.98f)
        }
        items.forEach { item ->
            when (item.kind) {
                NeedsYou.Kind.ADAPTER -> {
                    card.addView(TextView(this).apply {
                        text = item.text; textSize = 15f; setTextColor(Style.TEXT); setPadding(0, kit.dp(10), 0, kit.dp(2))
                    })
                    card.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(kit.quickBtn(if (prefs.greetingDutch) "Eruit gehaald" else "Taken out") {
                            com.daand.drivemusic.obd.AdapterReminder.answered(this@MainActivity, true); render()
                        })
                        addView(kit.quickBtn(if (prefs.greetingDutch) "Laat zitten" else "Leave it in") {
                            com.daand.drivemusic.obd.AdapterReminder.answered(this@MainActivity, false); render()
                        })
                    })
                }
                NeedsYou.Kind.FULL_SCREEN -> card.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(line(item.text) { setupPage.openFullScreenSetting() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(TextView(this@MainActivity).apply {
                        text = "Not now"; textSize = 13f; setTextColor(Style.TEXT2); minHeight = kit.dp(56); minWidth = kit.dp(64)
                        gravity = android.view.Gravity.CENTER
                        setOnClickListener { prefs.fullScreenNagDismissed = true; render() }
                    })
                })
                NeedsYou.Kind.MUSIC_APP -> card.addView(line(item.text) { musicPage.pickMusicApp() })
                NeedsYou.Kind.SETUP -> card.addView(line(item.text) { go(Page.SETUP) })
                NeedsYou.Kind.FAULT -> card.addView(line(item.text) { go(Page.ISSUES) })
                NeedsYou.Kind.UPDATE -> card.addView(line(item.text) { go(Page.UPDATES) })
            }
        }
        root.addView(card)
    }

    /** The home search box, while Home is shown (for [searchToTop]). */
    private var searchField: View? = null

    /**
     * Puts the search box at the top of the screen. One runnable, so typing doesn't queue one scroll
     * per letter; run again when the keyboard has finished opening (the first try can be clamped
     * because the room for the keyboard isn't there yet). Works without that room too (Android 13/14,
     * where the page doesn't get the keyboard's height): the box is near the top of the page anyway.
     */
    private val searchToTop = Runnable {
        val f = searchField ?: return@Runnable
        if (page == Page.HOME && f.isAttachedToWindow) scroll.smoothScrollTo(0, (f.top - kit.dp(8)).coerceAtLeast(0))
    }

    /** The search box above the grid: typing swaps the grid for the matching pages. */
    private fun searchBox(grid: LinearLayout, results: LinearLayout) {
        root.addView(android.widget.EditText(this).apply {
            hint = "Search settings…"; setSingleLine(); textSize = 15f
            setTextColor(Style.TEXT); setHintTextColor(Style.TEXT2)
            background = Style.rounded(Style.SURFACE2, kit.dp(24).toFloat())
            setPadding(kit.dp(18), kit.dp(12), kit.dp(18), kit.dp(12)); minHeight = kit.dp(48)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = kit.dp(12) }
            setText(homeQuery)
            // Typing a search: put the box at the top of the screen, so the results show under it and
            // above the keyboard.
            searchField = this
            val toTop = { scroll.removeCallbacks(searchToTop); scroll.postDelayed(searchToTop, 250) }
            setOnFocusChangeListener { _, has -> if (has) toTop() }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    homeQuery = e?.toString() ?: ""
                    showSearch(grid, results)
                    toTop()
                }
            })
        })
    }

    private fun showSearch(grid: LinearLayout, results: LinearLayout) {
        results.removeAllViews()
        if (homeQuery.isBlank()) { grid.visibility = View.VISIBLE; results.visibility = View.GONE; return }
        grid.visibility = View.GONE; results.visibility = View.VISIBLE
        val found = HomeFeatures.search(homeQuery)
        if (found.isEmpty()) results.addView(TextView(this).apply {
            text = "Nothing found for \u201C${homeQuery.trim()}\u201D"; textSize = 14f; setTextColor(Style.TEXT2)
            setPadding(kit.dp(4), kit.dp(14), kit.dp(4), kit.dp(8))
        })
        found.forEach { f ->
            results.addView(LinearLayout(this).apply {
                addFeatureRow(this, f, false)
            })
        }
    }

    /**
     * Every feature as a list, a quiet heading per group - the rows of a car maker's app (line icon, title,
     * what it says now, ›) rather than a grid of emoji tiles.
     */
    private fun featureGrid(into: LinearLayout, dots: Set<String>) {
        HomeFeatures.byGroup().forEach { (group, list) ->
            into.addView(TextView(this).apply {
                text = group.en; textSize = 15f; typeface = Ui.MEDIUM
                setTextColor(Style.TEXT2); setPadding(kit.dp(8), kit.dp(22), 0, kit.dp(2))
            })
            list.forEach { f -> into.addView(LinearLayout(this).apply { addFeatureRow(this, f, f.id in dots) }) }
        }
    }

    /** One feature row into [row] (a fresh LinearLayout): icon, title + state, an amber dot when it wants you, ›. */
    private fun addFeatureRow(row: LinearLayout, f: Feature, dot: Boolean) = row.apply {
        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
        background = Style.button(android.graphics.Color.TRANSPARENT, kit.dp(Style.R_CARD).toFloat())
        setPadding(kit.dp(8), kit.dp(10), kit.dp(8), kit.dp(10)); minimumHeight = kit.dp(64)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        isClickable = true; contentDescription = f.title; setOnClickListener { openFeature(f.id) }; Feel.press(this, 0.98f)
        addView(Ui.icon(this@MainActivity, f.icon), LinearLayout.LayoutParams(kit.dp(24), kit.dp(24)).apply { marginEnd = kit.dp(16) })
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply { text = f.title; Ui.title(this, 17f) })
            featureState(f.id).takeIf { it.isNotBlank() }?.let { st ->
                addView(TextView(this@MainActivity).apply { text = st; textSize = 13f; setTextColor(Style.TEXT2); maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END })
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (dot) addView(View(this@MainActivity).apply {
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Style.AMBER) }
        }, LinearLayout.LayoutParams(kit.dp(8), kit.dp(8)).apply { marginEnd = kit.dp(10) })
        addView(Ui.icon(this@MainActivity, LineIcon.Kind.CHEVRON, 16).apply { alpha = 0.6f }, LinearLayout.LayoutParams(kit.dp(16), kit.dp(16)))
    }

    /** What a grid icon / search result opens. */
    private fun openFeature(id: String) {
        val section = HomeFeatures.all.firstOrNull { it.id == id }?.let { HomeFeatures.sectionFor(homeQuery, it) }
        homeQuery = ""
        if (section != null && id == "car_data") { go(Page.OBD, section = section); return }
        if (section != null && id == "voice") { go(Page.VOICE, section = section); return }
        when (id) {
            "music" -> go(Page.MUSIC)
            "greeting" -> go(Page.GREETING)
            "voice" -> go(Page.VOICE)
            "drive_mode" -> go(Page.DRIVE_MODE)
            "car_data" -> go(Page.OBD)
            "car_stats" -> go(Page.STATS)
            "trips" -> go(Page.TRIPS)
            "service" -> go(Page.SERVICE)
            "car_screen" -> go(Page.CAR)
            "themes" -> go(Page.THEMES)
            "setup" -> go(Page.SETUP)
            "updates" -> go(Page.UPDATES)
            "backup" -> go(Page.BACKUP)
            "logs" -> startActivity(Intent(this, LogActivity::class.java))
            "diagnostics" -> startActivity(Intent(this, DiagnosticsActivity::class.java))
            "help" -> go(Page.HELP)
        }
    }

    /** The one-line state under an icon, so you often don't need to open it. */
    override fun featureState(id: String): String = when (id) {
        "music" -> MusicApps.label(this, prefs.musicPackage)
        "greeting" -> if (prefs.greetingEnabled) "On" else "Off"
        "voice" -> if (prefs.butler) "Butler" else "Sassy"
        "drive_mode" -> if (prefs.autoOpenDriveMode) "Opens by itself" else "Manual"
        "car_data" -> if (prefs.obdEnabled) "On · ${prefs.obdDeviceName.ifBlank { "no adapter" }}" else "Off"
        "car_stats" -> com.daand.drivemusic.obd.ObdManager.live()?.takeIf { com.daand.drivemusic.obd.LastReading.worthKeeping(it) }?.let { "Live" }
            ?: com.daand.drivemusic.obd.LastReading.load(this)?.let { com.daand.drivemusic.obd.LastReading.ago(System.currentTimeMillis() - it.snapshot.at) }
            ?: if (prefs.obdEnabled) "After a drive" else "Needs the adapter"
        "trips" -> if (!prefs.obdEnabled) "Needs the adapter"
            else com.daand.drivemusic.obd.TripHistory.load(this).size.let { if (it == 1) "1 trip" else "$it trips" }
        "service" -> serviceStateText()
        "car_screen" -> "Android Auto"
        "themes" -> Style.theme(prefs.theme).name
        "setup" -> setupPage.setupItems().count { !it.ok && !it.label.contains("optional") }.let { if (it == 0) "All done" else "$it left" }
        "updates" -> "Version ${packageManager.getPackageInfo(packageName, 0).versionName ?: "?"}"
        "backup" -> "Save / restore"
        "logs" -> "Your drives"
        "help" -> "Tips & privacy"
        else -> ""
    }

    private fun serviceStateText(): String {
        if (!prefs.serviceReminderOn) return "Off"
        val synced = prefs.serviceSyncAt > 0 && prefs.serviceSyncAt >= prefs.serviceDate
        if (!synced) return if (prefs.serviceDate > 0) "By date" else "Not set"
        val trips = com.daand.drivemusic.obd.TripHistory.load(this)
        val left = com.daand.drivemusic.obd.CarAlerts.serviceLeft(prefs.serviceSyncAt, prefs.serviceSyncKm, prefs.serviceSyncDays,
            com.daand.drivemusic.obd.TripHistory.kmSince(trips, prefs.serviceSyncAt), System.currentTimeMillis())
        return if (left.first <= 0 || left.second <= 0) "Due now" else "≈ %,d km left".format(java.util.Locale.ROOT, left.first)
    }

    /** "The app knows the car is off": said quietly at the bottom of the home screen. */
    private fun carOffLine() {
        val offMs = com.daand.drivemusic.obd.ObdManager.carOffForMs()
        if (offMs <= 0) return
        kit.text(com.daand.drivemusic.obd.Ignition.text(offMs, prefs.greetingDutch) +
            if (prefs.greetingDutch) " · adapter zit er nog in" else " · adapter still plugged in")
    }

    // ---------------------------------------------------------------- car data (OBD)

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        try {
            when (requestCode) {
                REQ_EXPORT -> {
                    contentResolver.openOutputStream(uri, "wt")!!.use { it.write(prefs.exportJson().toByteArray()) }
                    toast("Settings saved")
                    DriveLog.log("Settings backed up")
                }
                REQ_CAR_PHOTO, REQ_CONTACT -> carPage.onResult(requestCode, data)
                REQ_IMPORT -> {
                    // A settings backup is a few KB; refuse anything big (picked the wrong file?).
                    val bytes = contentResolver.openInputStream(uri)!!.use { it.readNBytesCompat(256 * 1024 + 1) }
                    require(bytes.size <= 256 * 1024) { "that file is too big to be a settings backup" }
                    val json = bytes.toString(Charsets.UTF_8)
                    val n = prefs.importJson(json)
                    toast("Restored $n settings")
                    DriveLog.log("Settings restored ($n)")
                    render()
                }
            }
        } catch (e: Exception) {
            toast("Couldn't ${when (requestCode) { REQ_EXPORT -> "save"; REQ_CAR_PHOTO -> "use that image"; else -> "restore" }}: ${e.message}")
        }
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < max) {
            val n = read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    // ---------------------------------------------------------------- home hero (car + status)

    /**
     * Keeps now-playing / driving status fresh - but only redraws when something on the home screen
     * actually changed. (Rebuilding the whole screen every few seconds while it stays on costs battery.)
     */
    private val homeTick = object : Runnable {
        override fun run() {
            // Try again just after the finger lifts, or the page stops sliding (a redraw would stop a fling dead).
            if (touching || android.os.SystemClock.uptimeMillis() - scrolledAt < SCROLL_REST_MS) { handler.postDelayed(this, 1000); return }
            if (page == Page.HOME && homeQuery.isBlank()) {   // never redraw under someone typing a search
                updateHomeCar()
                val sig = homeSignature()
                if (sig != lastHomeSignature) render()
            } else if ((page == Page.OBD || page == Page.STATS) && prefs.obdEnabled) {
                // Live values: redraw only when something shown changed (a rebuild under a finger loses the tap).
                val o = com.daand.drivemusic.obd.ObdManager
                val sig = "${o.status}|${o.live()?.copy(at = 0L)}|${o.trip.km.let { Math.round(it * 10) }}"
                if (sig != lastLiveSignature) { lastLiveSignature = sig; render() }
            }
            handler.postDelayed(this, 5000)
        }
    }

    /** When the page last moved (uptime ms): see [homeTick]. */
    private var scrolledAt = 0L
    private val SCROLL_REST_MS = 700L

    private var lastHomeSignature = ""
    private var lastLiveSignature = ""
    /** A finger is on the screen: the 5-second live redraw waits (it would swallow the tap). */
    private var touching = false

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> touching = true
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> touching = false
        }
        return super.dispatchTouchEvent(ev)
    }

    /** Everything the home screen shows that can change on its own (the rest changes via taps / resume). */
    private fun homeSignature(): String {
        val svc = DriveMonitorService.instance
        val weatherFresh = System.currentTimeMillis() - prefs.lastWeatherAt < 3 * 60 * 60 * 1000L
        return listOf(svc != null, prefs.lastCarState, svc?.currentSong(), svc?.currentArt()?.let { System.identityHashCode(it) },
            prefs.lastWeatherSummary, weatherFresh,
            prefs.lastDrive, prefs.parkedSpot, updatesPage.availableUpdate?.versionName,
            // The adapter question and "the car is off": show up (and go away) without a manual refresh.
            prefs.adapterPromptPending, com.daand.drivemusic.obd.ObdManager.carOffForMs() / 60_000L,
            setupPage.fullScreenMissing(), Voice.speaking, MusicApps.isInstalled(packageManager, prefs.musicPackage),
            // Car data: rounded so the screen only redraws when the shown value changes.
            com.daand.drivemusic.obd.ObdManager.live()?.let { "${it.coolantC}|${it.volts?.let { v -> Math.round(v * 10) }}|${it.codes}" }).joinToString("|")
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)   // nothing scheduled may run on a closed screen
        pages.forEach { it.onDestroy() }
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(homeTick)
        pages.forEach { it.onPause() }
    }

    /**
     * The home header, car-app style: your car's name, a fuel gauge with the range and how the car is
     * (parked / driving), the car itself big (the 3D car with its lamps lit while it's powered, or your own
     * photo), a row of round quick buttons, then one line per thing you check most - each with what it says now.
     * The car view is kept between redraws ([homeStage]) so it doesn't jump back to its start pose.
     */
    private fun carCard() {
        val svc = DriveMonitorService.instance
        val driving = svc != null && prefs.lastCarState == "Android Auto connected"
        val holding = prefs.lastCarState == DriveHold.STATE
        val obd = com.daand.drivemusic.obd.ObdManager
        val car = if (prefs.obdEnabled) obd.live() else null
        val saved = if (prefs.obdEnabled) com.daand.drivemusic.obd.LastReading.load(this) else null
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = kit.dp(4) }
        }

        // Name, fuel and range, status.
        column.addView(TextView(this).apply {
            // Big and calm, like a car maker's app: medium weight, a touch of spacing, no bold.
            text = prefs.carName.ifBlank { "My car" }; textSize = 32f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.02f; setTextColor(Style.TEXT)
            setPadding(kit.dp(4), kit.dp(8), kit.dp(4), 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val fuel = car?.fuelPct ?: saved?.snapshot?.fuelPct ?: prefs.lastFuelPct.takeIf { it in 0..100 }
        val range = car?.let { obd.rangeKm(it) } ?: saved?.rangeKm
        // Only once the car has shared a fuel level or range (the 2011 ASX may not report one): no empty gauge.
        if (prefs.obdEnabled && (fuel != null || range != null)) column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(kit.dp(4), 0, kit.dp(4), 0)
            minimumHeight = kit.dp(44)   // a fingertip, even though the bar itself is slim
            isClickable = true; setOnClickListener { go(Page.STATS) }
            addView(FuelBarView(this@MainActivity).apply { pct = fuel })
            addView(TextView(this@MainActivity).apply {
                // Like the battery in Tesla's app: the percentage beside it; the range after it, quieter.
                text = android.text.SpannableStringBuilder().apply {
                    append(when { fuel != null -> "$fuel%"; range != null -> "$range km"; else -> "–" })
                    if (fuel != null && range != null) {
                        val start = length; append("   $range km")
                        setSpan(android.text.style.ForegroundColorSpan(Style.TEXT2), start, length, 0)
                    }
                }
                textSize = 17f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(fuel?.let { FuelBarView.colorFor(it) } ?: FuelBarView.QUIET)
                fontFeatureSettings = Style.TABULAR; setPadding(kit.dp(10), 0, 0, 0)
            })
        })
        val weatherFresh = System.currentTimeMillis() - prefs.lastWeatherAt < 3 * 60 * 60 * 1000L
        val weather = if (weatherFresh && prefs.lastWeatherSummary.isNotBlank()) "  ·  ${prefs.lastWeatherSummary}" else ""
        column.addView(TextView(this).apply {
            text = when {
                svc == null -> "Setup needed"
                driving -> "Driving" + obd.trip.km.let { km -> if (km >= 0.5) "  ·  %.0f km so far".format(java.util.Locale.ROOT, km) else "" }
                holding -> "Android Auto reconnecting…"
                else -> "Parked$weather"
            }
            textSize = 14f; setPadding(kit.dp(4), kit.dp(4), kit.dp(4), 0)
            setTextColor(when { svc == null || holding -> Style.AMBER; driving -> Style.GREEN; else -> Style.TEXT2 })
            if (driving || holding) Motion.pulse(this)
        })

        // The car, big.
        val photo = IntroImage.load(this, IntroImage.HERO)
        val photoMenu = {
            AlertDialog.Builder(this).setTitle("Car photo")
                .setItems(arrayOf("Show the 3D car", "Change photo", "Remove photo")) { _, i ->
                    when (i) {
                        0 -> { prefs.preferOwnPhoto = false; prefs.showTurntable = true; render() }
                        1 -> carPage.pickCarPhoto()
                        else -> { IntroImage.clear(this, IntroImage.HERO); render() }
                    }
                }.show()
        }
        val top: View = if (photo != null && CarScreen.showOwnPhoto(true, prefs.preferOwnPhoto, prefs.showTurntable)) CarPhotoView(this, photo).apply {
            fadeTo = Style.BG
            if (animateNext == ENTER) Motion.settle(this)
            setOnClickListener { go(Page.STATS) }
            setOnLongClickListener { photoMenu(); true }
        } else if (prefs.showTurntable) homeCar().also { stage ->
            // Tap the car to drive: it carries straight on into Drive Mode (no separate button).
            stage.onTap = { openDriveMode() }
            stage.setOnLongClickListener {
                val first = if (photo != null) "Show my own photo" else "Use a photo of my own car"
                AlertDialog.Builder(this@MainActivity).setTitle("Car picture")
                    .setItems(arrayOf(first, "Hide the turning car")) { _, i ->
                        if (i == 1) { prefs.showTurntable = false; render() }
                        else if (photo != null) { prefs.preferOwnPhoto = true; render() }
                        else carPage.pickCarPhoto()
                    }.show(); true
            }
            updateHomeCar()
        } else android.widget.FrameLayout(this).apply {
            minimumHeight = kit.dp(180)
            addView(TextView(this@MainActivity).apply {
                text = "🚗"; textSize = 96f; alpha = 0.12f; gravity = android.view.Gravity.CENTER
            }, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, kit.dp(180)))
            addView(TextView(this@MainActivity).apply {
                text = "📷  Add a photo of your car\nstays on your phone"; textSize = 13f; setTextColor(Style.TEXT)
                gravity = android.view.Gravity.CENTER; minHeight = kit.dp(48)
                background = Style.button(Style.SURFACE2, kit.dp(Style.R_CARD).toFloat()); setPadding(kit.dp(14), kit.dp(8), kit.dp(14), kit.dp(8))
                setOnClickListener { carPage.pickCarPhoto() }
            }, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER).apply { topMargin = kit.dp(28) })
        }
        (top.parent as? android.view.ViewGroup)?.removeView(top)
        // Back from Drive Mode: the kept car is still where the opening move left it.
        top.animate().cancel(); top.translationX = 0f; top.translationY = 0f; top.scaleX = 1f; top.scaleY = 1f; top.alpha = 1f
        column.addView(top)
        // Back from Drive Mode: the car carries on as it arrived (turned the same way, lamps as lit).
        val back = DriveCar3DView.toHome?.takeIf { it.fresh() }
        DriveCar3DView.toHome = null
        if (back != null) (top as? DriveCar3DView)?.takeOver(back)
        if (top is DriveCar3DView) column.addView(TextView(this).apply {
            text = "Tap the car for Drive Mode"; textSize = 13f; setTextColor(Style.TEXT2); gravity = android.view.Gravity.CENTER
            setPadding(0, 0, 0, kit.dp(6))
            isClickable = true; minHeight = kit.dp(48); setOnClickListener { openDriveMode() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        returningFromDriveMode = back != null

        // While driving: the song (cover + title on one line, full width), its controls on a line of
        // their own underneath - side by side, the three buttons squeezed the title to a letter or two.
        val song = svc?.currentSong()
        if (driving && svc != null) column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.rounded(Style.SURFACE2, kit.dp(12).toFloat())
            setPadding(kit.dp(8), kit.dp(8), kit.dp(8), kit.dp(2))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(kit.dp(12), 0, kit.dp(12), kit.dp(8)) }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                isClickable = true; setOnClickListener { openMusicApp() }
                // The cover, as the music app gives it (nothing is downloaded).
                svc.currentArt()?.let { art ->
                    addView(android.widget.ImageView(this@MainActivity).apply {
                        setImageBitmap(art); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        background = Style.rounded(Style.SURFACE, kit.dp(8).toFloat()); clipToOutline = true
                        contentDescription = "Cover"
                    }, LinearLayout.LayoutParams(kit.dp(44), kit.dp(44)).apply { marginEnd = kit.dp(10) })
                }
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@MainActivity).apply {
                        text = song?.title ?: "Nothing playing"; textSize = 14f; setTextColor(Style.TEXT)
                        typeface = Ui.MEDIUM; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    song?.artist?.takeIf { it.isNotBlank() }?.let { artist ->
                        addView(TextView(this@MainActivity).apply {
                            text = artist; textSize = 13f; setTextColor(Style.TEXT2); maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                    }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                listOf("⏮" to { svc.skipPrevious() }, "⏯" to { svc.playPause() }, "⏭" to { svc.skipNext() }).forEach { (sym, act) ->
                    addView(TextView(this@MainActivity).apply {
                        text = sym; textSize = 22f; setTextColor(Style.TEXT); gravity = android.view.Gravity.CENTER
                        background = Style.button(android.graphics.Color.TRANSPARENT, kit.dp(10).toFloat())
                        contentDescription = when (sym) { "⏮" -> "Previous"; "⏯" -> "Play or pause"; else -> "Next" }
                        setOnClickListener { act(); handler.postDelayed({ refreshIfOn(Page.HOME) }, 600) }
                    }, LinearLayout.LayoutParams(0, kit.dp(48), 1f))
                }
            })
        })

        // Round quick buttons, like a car app's: music, greeting, find the car, the car's numbers.
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, kit.dp(4), 0, kit.dp(10))
            fun round(icon: LineIcon.Kind, label: String, action: () -> Unit) = addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
                isClickable = true; contentDescription = label; setOnClickListener { action() }; Feel.press(this, 0.94f)
                // Tesla-style: just the icon, no circle and no caption (the name is read out by TalkBack).
                addView(android.widget.ImageView(this@MainActivity).apply {
                    setImageDrawable(LineIcon(icon, Style.TEXT, 1.6f)); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                    setPadding(kit.dp(15), kit.dp(15), kit.dp(15), kit.dp(15))
                    background = Style.button(android.graphics.Color.TRANSPARENT, kit.dp(28).toFloat())
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(kit.dp(56), kit.dp(56)))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            round(LineIcon.Kind.PLAY, "Music") {
                if (svc == null) toast("Allow notification access first (Setup)")
                else { svc.startMusic("manual test button", requireCar = false); toast("Starting...") }
            }
            round(if (Voice.speaking) LineIcon.Kind.STOP else LineIcon.Kind.MIC, if (Voice.speaking) "Stop" else "Greeting") {
                if (Voice.speaking) Voice.stop("stop button on the home screen")
                else {
                    stopVoiceSample()   // a voice sample must not talk through the greeting
                    toast("Speaking...")
                    WelcomeAnnouncer.run(this@MainActivity, svc?.currentSong(), recordAsGreeted = false) { refreshIfOn(Page.HOME) }
                }
                refreshIfOn(Page.HOME)
            }
            round(LineIcon.Kind.PIN, "Find car") { whereIsMyCar() }
            round(LineIcon.Kind.CHART, "Stats") { go(Page.STATS) }
        })

        // One line per thing you check most, each with what it says right now.
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Straight on the background, no card and no lines between the rows: the car app look.
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        fun row(icon: LineIcon.Kind, title: String, sub: String, accent: Boolean = false, warn: Boolean = false, action: () -> Unit) {
            list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(kit.dp(8), kit.dp(12), kit.dp(8), kit.dp(12)); minimumHeight = kit.dp(68)
                isClickable = true; setOnClickListener { action() }; Feel.press(this, 0.98f)
                background = Style.button(android.graphics.Color.TRANSPARENT, kit.dp(Style.R_CARD).toFloat())
                addView(android.widget.ImageView(this@MainActivity).apply {
                    setImageDrawable(LineIcon(icon, when { warn -> Style.AMBER; accent -> Style.PRIMARY; else -> Style.TEXT2 }))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(kit.dp(24), kit.dp(24)).apply { marginEnd = kit.dp(16) })
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@MainActivity).apply {
                        text = title; textSize = 18f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(if (accent) Style.PRIMARY else Style.TEXT)
                    })
                    if (sub.isNotBlank()) addView(TextView(this@MainActivity).apply {
                        text = sub; textSize = 13f; setTextColor(if (warn) Style.AMBER else Style.TEXT2); maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(this@MainActivity).apply { text = "›"; textSize = 20f; setTextColor(Style.TEXT2); alpha = 0.6f; setPadding(kit.dp(8), 0, 0, 0) })
            })
        }
        // Drive Mode without the 3D car (switched off, or a photo instead): a row to open it.
        if (homeStage !is DriveCar3DView || !prefs.showTurntable || top !is DriveCar3DView)
            row(LineIcon.Kind.CAR, "Drive Mode", "Big buttons and live car data for the drive", accent = true) { openDriveMode() }
        if (prefs.obdEnabled) row(LineIcon.Kind.CHART, "Car stats", when {
            car != null && com.daand.drivemusic.obd.LastReading.worthKeeping(car) -> "Live" + CarScreen.volts(car.volts).let { if (it == "–") "" else "  ·  $it" }
            saved != null -> com.daand.drivemusic.obd.LastReading.glance(saved).take(2).joinToString("  ·  ") { it.second.substringBefore(" (") } +
                "  ·  " + com.daand.drivemusic.obd.LastReading.ago(System.currentTimeMillis() - saved.snapshot.at)
            else -> "After your next drive with the adapter"
        }) { go(Page.STATS) }
        val lastMins = Regex("""- (\d+) min""").find(prefs.lastDrive)?.groupValues?.get(1)
        row(LineIcon.Kind.CLOCK, "Last drive", when (lastMins) { null -> "No drives yet"; "0" -> "Under a minute"; else -> "$lastMins min" } +
            obd.trip.takeIf { !driving && it.km >= 0.1 }?.let { "  ·  %.1f km".format(java.util.Locale.ROOT, it.km) }.orEmpty()) { lastDriveDetails() }
        val spot = Parking.spot(this)
        row(LineIcon.Kind.PIN, "Location", spot?.let { "Parked " + CarScreen.since(it.time, System.currentTimeMillis()) }
            ?: if (prefs.rememberParking) "Saved when you next park" else "Not remembered - tap to turn on") { whereIsMyCar() }
        val fault = issuesPage.faultBox()
        if (prefs.obdEnabled) row(LineIcon.Kind.WARN, "Faults", when (fault) { "None" -> "None"; "–" -> "Not read yet"; else -> fault },
            warn = fault != "None" && fault != "–") { go(Page.ISSUES) }
        row(LineIcon.Kind.WRENCH, "Service", serviceStateText()) { go(Page.SERVICE) }
        column.addView(list)
        root.addView(column)
        // Back from Drive Mode: the car is already in place; everything around it fades back in.
        if (returningFromDriveMode && Motion.enabled) {
            returningFromDriveMode = false
            for (i in 0 until column.childCount) column.getChildAt(i).takeIf { it !== top }?.let { v ->
                v.alpha = 0f; v.animate().alpha(1f).setStartDelay(60).setDuration(320).start()
            }
        }
    }

    private var returningFromDriveMode = false

    private var openingDriveMode = false

    /**
     * Into Drive Mode in one move: everything but the car fades away, the car stays exactly where it is, and
     * Drive Mode opens with no animation of its own, drawing the car at that same spot (and turned the same way,
     * lamps as lit) before gliding it into its place there (DriveModeActivity.arrive). Straight in when
     * animations are off or the car isn't on screen.
     */
    private fun openDriveMode() {
        val intent = Intent(this, DriveModeActivity::class.java)
        val car = (homeStage as? DriveCar3DView)?.takeIf { it.isAttachedToWindow && it.isShown && page == Page.HOME }
        val rect = car?.imageOnScreen()
        if (!Motion.enabled || car == null || rect == null) { startActivity(intent); return }
        if (openingDriveMode) return
        openingDriveMode = true
        val column = car.parent as? android.view.ViewGroup
        column?.let { c -> for (i in 0 until c.childCount) c.getChildAt(i).takeIf { it !== car }?.animate()?.alpha(0f)?.setDuration(180)?.start() }
        for (i in 0 until root.childCount) root.getChildAt(i).takeIf { it !== column }?.animate()?.alpha(0f)?.setDuration(180)?.start()
        handler.postDelayed({
            openingDriveMode = false
            if (isFinishing || isDestroyed) return@postDelayed
            // Taken now (after the fade), so it's turned exactly as it is when Drive Mode draws it.
            DriveCar3DView.toDriveMode = car.handoffState(car.imageOnScreen() ?: rect)
            startActivity(intent.putExtra(DriveModeActivity.EXTRA_CAR_HANDOFF, true),
                android.app.ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle())
        }, 190)
    }

    /** The home screen's car, kept across redraws so it keeps turning where it was (and its lamps stay lit). */
    private var homeStage: CarStage? = null

    private fun homeCar(): CarStage = homeStage ?: (
        if (Car3DView.frameNames(this).size >= Car3D.MIN_FRAMES) DriveCar3DView(this).apply { showLabels = false; topInset = 0 }
        else CarStage.create(this)
    ).also { homeStage = it }

    /** The home car's lamps and glow follow the car (powered = the adapter's live reading). */
    private fun updateHomeCar() {
        val st = homeStage as? DriveCar3DView ?: return
        val obd = com.daand.drivemusic.obd.ObdManager
        val s = if (prefs.obdEnabled) obd.live() else null
        st.update(s, s?.let { obd.rangeKm(it) }, obd.engineResting(), prefs.greetingDutch)
    }

    private fun openMusicApp() {
        packageManager.getLaunchIntentForPackage(prefs.musicPackage)?.let { startActivity(it) } ?: toast("Music app not installed")
    }

    private fun lastDriveDetails() {
        AlertDialog.Builder(this).setTitle("Last drive")
            .setMessage(prefs.lastDrive.replace(" - 0 min,", " - under a minute,").ifBlank { "No drives yet - connect to Android Auto and it shows up here." })
            .setPositiveButton("Open logs") { _, _ -> startActivity(Intent(this, LogActivity::class.java)) }
            .setNegativeButton("Close", null).show()
    }

    // ---------------------------------------------------------------- where's my car

    private fun whereIsMyCar() {
        val spot = Parking.spot(this)
        val tracker = Parking.trackerApp(this)
        val on = prefs.rememberParking && Parking.hasPermission(this) && Parking.hasBackgroundPermission(this)
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (spot != null) items += "Walk there in Maps" to {
            try { startActivity(Parking.mapsIntent(spot)) } catch (e: Exception) { toast("No maps app found") }
        }
        if (tracker != null) items += "Open ${tracker.second} (tracker)" to { startActivity(tracker.first) }
        items += (if (on) "Stop remembering where I park" else "Remember where I park") to {
            if (on) { prefs.rememberParking = false; DriveLog.log("Setting changed: remember parking = off"); render() }
            else enableParking()
        }
        val msg = when {
            spot != null -> "Saved ${Parking.whenText(spot.time)} when Android Auto disconnected (±${spot.accuracyM.toInt()} m)."
            on -> "Your car's spot is saved the next time Android Auto disconnects."
            else -> "Turn this on and the app saves where you parked each time Android Auto disconnects. " +
                "The spot stays on your phone."
        } + if (tracker == null) "" else "\n\nYour tracker's live position is only visible in ${tracker.second} - it doesn't share it with other apps."
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(kit.dp(24), kit.dp(8), kit.dp(24), 0) }
        val dialog = AlertDialog.Builder(this).setTitle("Where's my car?").setView(box)
            .setNegativeButton("Close", null).create()
        box.addView(TextView(this).apply { text = msg; textSize = 14f; setPadding(0, 0, 0, kit.dp(8)) })
        items.forEach { (label, action) ->
            box.addView(TextView(this).apply {
                text = label; textSize = 16f; Ui.link(this); setPadding(0, kit.dp(12), 0, kit.dp(12))
                setOnClickListener { dialog.dismiss(); action() }
            })
        }
        dialog.show()
    }

    /** Fine location first, then "Allow all the time" (Android asks for those separately). */
    private fun enableParking() {
        when {
            !Parking.hasPermission(this) ->
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_PARKING)
            !Parking.hasBackgroundPermission(this) ->
                AlertDialog.Builder(this).setTitle("One more step")
                    .setMessage("The car disconnects while the app is in the background, so on the next screen choose " +
                        "\"Allow all the time\". The location is only read at that moment, and it stays on your phone.")
                    .setPositiveButton("Continue") { _, _ ->
                        requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_PARKING)
                    }.setNegativeButton("Cancel", null).show()
            else -> {
                prefs.rememberParking = true
                DriveLog.log("Setting changed: remember parking = on")
                toast("I'll remember where you park")
                render()
            }
        }
    }

    /** Opens the phone's file picker; a phone without one (it happens on stripped ROMs) gets a message, not a crash. */
    override fun pickDocument(intent: Intent, req: Int) {
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, req)
        } catch (e: android.content.ActivityNotFoundException) {
            toast("No file app found on this phone")
        }
    }


    /** A number input (comma or dot both fine); empty = 0. */
    override fun askNumber(title: String, hint: String, initial: Double, onOk: (Double) -> Unit) =
        askText(title, hint, if (initial > 0) "%.2f".format(java.util.Locale.ROOT, initial).trimEnd('0').trimEnd('.') else "", numeric = true) { input ->
            val v = input.replace(',', '.').trim().toDoubleOrNull() ?: 0.0
            onOk(v); render()
        }

    /** A one-line question: the keyboard is up straight away, the text selected, and its Done key answers OK. */
    override fun askText(title: String, hint: String, initial: String, numeric: Boolean, onOk: (String) -> Unit) {
        val input = android.widget.EditText(this).apply {
            setText(initial); this.hint = hint; setSingleLine()
            if (numeric) inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setSelectAllOnFocus(true)
            setPadding(kit.dp(16), kit.dp(12), kit.dp(16), kit.dp(12))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("OK") { _, _ -> onOk(input.text.toString().trim()) }
            .setNegativeButton("Cancel", null)
            .create()
        input.setOnEditorActionListener { _, action, _ ->
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick(); true
            } else false
        }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    /**
     * Android takes the launch screen away as soon as the home screen can draw, which on a fast phone cuts the logo's
     * animation short: hold the first draw until it has played (counted from when the app started, at most
     * [LogoArt.SPLASH_MS] + a frame or two).
     */
    private fun holdForLaunchAnimation() {
        val now = android.os.SystemClock.uptimeMillis()
        val started = android.os.Process.getStartUptimeMillis()
        // A cold start: the launch screen came up with the app. Otherwise (app already running) about now.
        val from = if (now - started in 0..4_000) started else now - 100
        val until = from + LogoArt.SPLASH_MS + 40
        if (until <= now) return
        val vto = window.decorView.viewTreeObserver
        vto.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (android.os.SystemClock.uptimeMillis() < until) return false
                window.decorView.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }

    /** The launch animation, drawn by the app (see LaunchIntroView), over the home screen; tap skips. */
    private fun playLaunchIntro() {
        val content = window.decorView as android.view.ViewGroup
        val intro = LaunchIntroView(this).apply { setBackgroundColor(Style.BG); isClickable = true }
        content.addView(intro, android.view.ViewGroup.LayoutParams(-1, -1))
        val rise = kit.dp(28).toFloat()
        fun out() {
            scroll.alpha = 0f; scroll.translationY = rise
            Motion.play(520, interp = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f), update = { f ->
                intro.alpha = (1 - f * 1.6f).coerceAtLeast(0f); intro.scaleX = 1 + 0.12f * f; intro.scaleY = intro.scaleX
                scroll.alpha = ((f - 0.15f) / 0.85f).coerceIn(0f, 1f); scroll.translationY = rise * (1 - f)
            }, end = { content.removeView(intro); scroll.alpha = 1f; scroll.translationY = 0f })
        }
        var gone = false
        intro.setOnClickListener { if (!gone) { gone = true; out() } }
        intro.play { handler.postDelayed({ if (!gone) { gone = true; out() } }, 120) }
    }


    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION) {
            greetingPage.onPermission(requestCode, grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
        } else if (requestCode == REQ_BT_OBD) {
            obdPage.onPermission(requestCode, grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
        } else if (requestCode == REQ_PARKING) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) enableParking()
            else toast("Location wasn't allowed - parking spot can't be saved")
        } else render()
    }

    // ---------------------------------------------------------------- updates

    /** Re-draw one page if that's the one on screen (used by callbacks that arrive later). */
    private fun refreshIfOn(which: Page) {
        if (!isDestroyed && page == which) render()
    }

    override fun openAppSettings(pkg: String) {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
    }

    companion object {
        private const val ENTER = 1
        private const val BACK = 2
        internal const val REQ_LOCATION = 3
        internal const val REQ_ROAD_GPS = 41
        private const val REQ_PARKING = 14
        internal const val REQ_BT_OBD = 15
        internal const val REQ_EXPORT = 10
        internal const val REQ_IMPORT = 11
        internal const val REQ_CAR_PHOTO = 13
        internal const val REQ_CONTACT = 31
        internal const val REQ_CALL = 32
        internal const val REQ_COMPANION = 33
    }

    override fun stopVoiceSample() = voicePage.stopVoiceSample()

    override fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
