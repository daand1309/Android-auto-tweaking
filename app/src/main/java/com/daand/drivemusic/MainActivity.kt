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

/** Setup checklist, settings and test button. Everything is built in code to keep the project small. */
@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private var availableUpdate: Updater.Release? = null
    private var updateBusy = false
    /** A fuel-price lookup is running (one at a time). */
    private var fuelPriceFetching = false
    private var updateMessage = ""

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
            setPadding(dp(16), dp(20), dp(16), dp(40))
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
                val rise = dp(28).toFloat()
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
            root.setPadding(dp(16) + bars.left, dp(16) + bars.top, dp(16) + bars.right, dp(40) + maxOf(bars.bottom, ime))
            if (ime > 0 && searchField?.hasFocus() == true) { scroll.removeCallbacks(searchToTop); scroll.post(searchToTop) }
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        microGLooked = false   // back from the settings: apps may have been installed or removed
        touching = false
        if (hasNotificationAccess()) {
            NotificationListenerService.requestRebind(ComponentName(this, DriveMonitorService::class.java))
        }
        render()
        handler.removeCallbacks(homeTick)
        handler.postDelayed(homeTick, 5000)
        // Quietly look for an update when the app is opened (at most every 6 hours).
        if (prefs.autoUpdateCheck && System.currentTimeMillis() - prefs.lastUpdateCheck > 6 * 60 * 60 * 1000L) {
            checkForUpdate(silent = true)
        }
        // The price you pay for fuel, for the area you're in: refreshed when it's a few hours old.
        // (Counted from the last attempt too - a lookup that can't succeed must not retry on every open.)
        if (FuelPrices.dueForLookup(prefs.fuelPriceAuto, prefs.fuelPriceQuoteAt, prefs.fuelPriceTriedAt,
                System.currentTimeMillis())) {
            refreshFuelPrice("the app was opened")
        }
    }

    // ---------------------------------------------------------------- pages

    private enum class Page(val title: String) {
        HOME("Bijrijder"), SETUP("Setup"), MUSIC("Music & driving"), GREETING("Welcome greeting"),
        VOICE("Voice"), DRIVE_MODE("Drive Mode"), UPDATES("Updates"), HELP("Help & privacy"),
        CAR("Car screen"), BACKUP("Backup & restore"), OBD("Car data (OBD)"), STATS("Car stats"), TRIPS("Trips & costs"), THEMES("Themes"), SERVICE("Service"), ISSUES("Possible issues")
    }

    private var page = Page.HOME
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
        val min = dp(44)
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

    private fun go(p: Page, back: Boolean = false, section: String? = null) {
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
                scroll.scrollTo(0, target?.let { (it.top - dp(8)).coerceAtLeast(0) } ?: 0)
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

    private class SetupItem(val label: String, val help: String, val ok: Boolean, val action: String, val onClick: () -> Unit)

    /** Everything the app needs from the phone, used both for the home-screen badge and the Setup page. */
    // Looking for MicroG lists every app on the phone: once per visit, not on every redraw of the home screen
    // (which happens on each new song).
    private var microGLooked = false
    private var microGPkg: String? = null
    private fun microG(): String? {
        if (!microGLooked) { microGPkg = MusicApps.findMicroG(this); microGLooked = true }
        return microGPkg
    }

    private fun setupItems(): List<SetupItem> {
        val pm = getSystemService(PowerManager::class.java)
        val music = prefs.musicPackage
        val items = mutableListOf(
            SetupItem("Notification access", "Required - lets the app control your music.",
                hasNotificationAccess(), "Open") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            SetupItem("Bijrijder: battery Unrestricted",
                "Battery → Unrestricted. Samsung: also check Settings → Battery → Background usage limits - Bijrijder must not be under Sleeping apps.",
                pm.isIgnoringBatteryOptimizations(packageName), "Open") { openAppSettings(packageName) },
        )
        // The music app's own battery step (skipped if it is this app, so it isn't listed twice).
        if (music != packageName) items += SetupItem("${MusicApps.label(this, music)}: battery Unrestricted", "Battery → Unrestricted.",
            pm.isIgnoringBatteryOptimizations(music), "Open") { openAppSettings(music) }
        items += listOf(
            SetupItem("Android Auto: battery Unrestricted", "Battery → Unrestricted.",
                pm.isIgnoringBatteryOptimizations(DriveMonitorService.ANDROID_AUTO), "Open") { openAppSettings(DriveMonitorService.ANDROID_AUTO) },
        )
        microG()?.let { mg ->
            items += SetupItem("MicroG: battery Unrestricted", "Keeps patched YouTube Music signed in.",
                pm.isIgnoringBatteryOptimizations(mg), "Open") { openAppSettings(mg) }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            // The app mostly runs without being opened; Android would otherwise take its permissions
            // away after a few months "unused" (Drive Mode pop-up, parking spot would stop working).
            items += SetupItem("Keep permissions when unused", "Turn off \"Remove permissions if app is unused\" / \"Pause app activity if unused\".",
                // Newer Android exempts apps with notification access by itself (the switch is then
                // greyed out), so that counts as done too.
                packageManager.isAutoRevokeWhitelisted || (Build.VERSION.SDK_INT >= 33 && hasNotificationAccess()), "Open") {
                try {
                    startActivity(Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, android.net.Uri.parse("package:$packageName")))
                } catch (e: Exception) { openAppSettings(packageName) }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            items += SetupItem("Notifications", "For Drive Mode pop-up and update alerts.",
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED, "Allow") {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            items += SetupItem("Nearby devices (optional)", "Shows your car's Bluetooth name in the log.",
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED, "Allow") {
                requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
            }
        }
        return items
    }

    private fun render() {
        if (page != Page.VOICE) releaseVoiceEngine()
        val y = scroll.scrollY  // keep scroll position when re-drawing after a button tap
        root.removeAllViews()
        if (page != Page.HOME) searchField = null
        when (page) {
            Page.HOME -> renderHome()
            Page.SETUP -> renderSetup()
            Page.MUSIC -> renderMusic()
            Page.GREETING -> renderGreeting()
            Page.VOICE -> renderVoice()
            Page.DRIVE_MODE -> renderDriveMode()
            Page.UPDATES -> renderUpdates()
            Page.HELP -> renderHelp()
            Page.OBD -> renderObd()
            Page.STATS -> renderStats()
            Page.TRIPS -> renderTrips()
            Page.CAR -> renderCar()
            Page.BACKUP -> renderBackup()
            Page.THEMES -> renderThemes()
            Page.SERVICE -> renderService()
            Page.ISSUES -> renderIssues()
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

    /** The Fault box: the first confirmed code, else how many things are being watched. */
    /**
     * The car screen (Tesla-app style): the car to turn around, and what the app knows about it - live while
     * driving, the last values while parked. Tiles open the page behind them.
     */
    private fun carScreen() {
        val car = com.daand.drivemusic.obd.ObdManager.live()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.rounded(Style.SURFACE, dp(Style.R_BIG).toFloat())
            setPadding(0, dp(6), 0, dp(10))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
        }
        card.addView(CarStage.create(this).apply { onTap = { nudge() } })
        val spot = Parking.spot(this)
        val fuel = car?.fuelPct ?: prefs.lastFuelPct.takeIf { it in 0..100 }
        val tiles: List<Triple<String, String, (() -> Unit)?>> = listOf(
            Triple("Battery", CarScreen.volts(car?.volts), null),
            Triple("Fuel", fuel?.let { "$it%" } ?: "–") { go(Page.TRIPS) },
            Triple("Engine", car?.coolantC?.let { "$it °C" } ?: "–", null),
            Triple("Parked", spot?.let { CarScreen.since(it.time, System.currentTimeMillis()) } ?: "–",
                spot?.let { s -> { runCatching { startActivity(Parking.mapsIntent(s)) } } }),
            Triple("Faults", faultBox()) { go(Page.ISSUES) },
            Triple("APK", CarScreen.apk(prefs.apkDate)) { go(Page.SERVICE) },
        )
        tiles.chunked(3).forEach { row ->
            card.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(4), dp(8), 0)
                row.forEach { (label, value, action) ->
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER
                        background = Style.button(Style.SURFACE2, dp(Style.R_CARD).toFloat())
                        setPadding(dp(6), dp(8), dp(6), dp(8)); minimumHeight = dp(56)
                        contentDescription = "$label: $value"
                        addView(TextView(this@MainActivity).apply {
                            text = value; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; gravity = android.view.Gravity.CENTER; maxLines = 1
                            // Shrinks to fit ("2 to watch" was cut off at a fixed size), never below 11 sp.
                            setAutoSizeTextTypeUniformWithConfiguration(11, 17, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(26)))
                        addView(TextView(this@MainActivity).apply { text = label; textSize = 12f; setTextColor(Style.TEXT2); gravity = android.view.Gravity.CENTER; maxLines = 1 })
                        if (action != null) { setOnClickListener { action() }; Feel.press(this, 0.97f) }
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
                }
            })
        }
        addCard(card)
    }

    private fun faultBox(): String {
        val issues = watchIssues()
        issues.firstOrNull { it.level == com.daand.drivemusic.obd.WatchList.Level.FAULT }?.code?.let { return it }
        return when {
            issues.isNotEmpty() -> "${issues.size} to watch"
            !prefs.obdEnabled -> "–"
            else -> "None"
        }
    }

    private fun needsState(): NeedsYou.State {
        val car = if (prefs.obdEnabled) com.daand.drivemusic.obd.ObdManager.live() else null
        return NeedsYou.State(
            musicAppMissing = !MusicApps.isInstalled(packageManager, prefs.musicPackage),
            setupStepsLeft = setupItems().count { !it.ok && !it.label.contains("optional") },
            adapterQuestion = prefs.adapterPromptPending,
            updateVersion = availableUpdate?.versionName,
            faultCode = car?.codes?.firstOrNull(),
            fullScreenMissing = fullScreenMissing(),
        )
    }

    /** One card for everything waiting for you; each line is one tap to fix it. */
    private fun needsCard(items: List<NeedsYou.Item>) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.rounded(Style.WARN_BG, dp(Style.R_CARD).toFloat())
            setPadding(dp(14), dp(10), dp(14), dp(6))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
            addView(TextView(this@MainActivity).apply {
                text = "Needs you"; textSize = 13f; typeface = Ui.MEDIUM; setTextColor(Style.AMBER)
            })
        }
        fun line(text: String, action: () -> Unit) = TextView(this).apply {
            this.text = "$text  ›"; textSize = 15f; setTextColor(Style.TEXT)
            minHeight = dp(56); gravity = android.view.Gravity.CENTER_VERTICAL
            isClickable = true; setOnClickListener { action() }; Feel.press(this, 0.98f)
        }
        items.forEach { item ->
            when (item.kind) {
                NeedsYou.Kind.ADAPTER -> {
                    card.addView(TextView(this).apply {
                        text = item.text; textSize = 15f; setTextColor(Style.TEXT); setPadding(0, dp(10), 0, dp(2))
                    })
                    card.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(quickBtn(if (prefs.greetingDutch) "Eruit gehaald" else "Taken out") {
                            com.daand.drivemusic.obd.AdapterReminder.answered(this@MainActivity, true); render()
                        })
                        addView(quickBtn(if (prefs.greetingDutch) "Laat zitten" else "Leave it in") {
                            com.daand.drivemusic.obd.AdapterReminder.answered(this@MainActivity, false); render()
                        })
                    })
                }
                NeedsYou.Kind.FULL_SCREEN -> card.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(line(item.text) { openFullScreenSetting() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(TextView(this@MainActivity).apply {
                        text = "Not now"; textSize = 13f; setTextColor(Style.TEXT2); minHeight = dp(56); minWidth = dp(64)
                        gravity = android.view.Gravity.CENTER
                        setOnClickListener { prefs.fullScreenNagDismissed = true; render() }
                    })
                })
                NeedsYou.Kind.MUSIC_APP -> card.addView(line(item.text) { pickMusicApp() })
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
        if (page == Page.HOME && f.isAttachedToWindow) scroll.smoothScrollTo(0, (f.top - dp(8)).coerceAtLeast(0))
    }

    /** The search box above the grid: typing swaps the grid for the matching pages. */
    private fun searchBox(grid: LinearLayout, results: LinearLayout) {
        root.addView(android.widget.EditText(this).apply {
            hint = "Search settings…"; setSingleLine(); textSize = 15f
            setTextColor(Style.TEXT); setHintTextColor(Style.TEXT2)
            background = Style.rounded(Style.SURFACE2, dp(24).toFloat())
            setPadding(dp(18), dp(12), dp(18), dp(12)); minHeight = dp(48)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) }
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
            setPadding(dp(4), dp(14), dp(4), dp(8))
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
                setTextColor(Style.TEXT2); setPadding(dp(8), dp(22), 0, dp(2))
            })
            list.forEach { f -> into.addView(LinearLayout(this).apply { addFeatureRow(this, f, f.id in dots) }) }
        }
    }

    /** One feature row into [row] (a fresh LinearLayout): icon, title + state, an amber dot when it wants you, ›. */
    private fun addFeatureRow(row: LinearLayout, f: Feature, dot: Boolean) = row.apply {
        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
        background = Style.button(android.graphics.Color.TRANSPARENT, dp(Style.R_CARD).toFloat())
        setPadding(dp(8), dp(10), dp(8), dp(10)); minimumHeight = dp(64)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        isClickable = true; contentDescription = f.title; setOnClickListener { openFeature(f.id) }; Feel.press(this, 0.98f)
        addView(Ui.icon(this@MainActivity, f.icon), LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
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
        }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(10) })
        addView(Ui.icon(this@MainActivity, LineIcon.Kind.CHEVRON, 16).apply { alpha = 0.6f }, LinearLayout.LayoutParams(dp(16), dp(16)))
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
    private fun featureState(id: String): String = when (id) {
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
        "setup" -> setupItems().count { !it.ok && !it.label.contains("optional") }.let { if (it == 0) "All done" else "$it left" }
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
        text(com.daand.drivemusic.obd.Ignition.text(offMs, prefs.greetingDutch) +
            if (prefs.greetingDutch) " · adapter zit er nog in" else " · adapter still plugged in")
    }

    /**
     * The same question the notification asks ("take the adapter out?"), so it can also be answered
     * when you open the app later - e.g. the notification was swiped away in the car.
     */
    private fun adapterPromptCard() {
        val mins = ((System.currentTimeMillis() - prefs.lastDriveEndAt) / 60_000L).toInt()
        val parked = if (prefs.lastDriveEndAt > 0 && mins in 0..(7 * 24 * 60))
            com.daand.drivemusic.obd.BatteryLog.parkedText(mins, prefs.greetingDutch) else null
        warnCard(if (prefs.greetingDutch)
            "OBD-adapter zit er nog in" + (parked?.let { " ($it)" } ?: "") + ". Haal hem eruit zodat hij geen stroom gebruikt."
        else
            "OBD adapter is still in the car" + (parked?.let { " ($it)" } ?: "") + ". Unplug it so it doesn't draw power while parked.")
        row(
            quickBtn(if (prefs.greetingDutch) "Eruit gehaald" else "Taken out") {
                com.daand.drivemusic.obd.AdapterReminder.answered(this, true); render()
            },
            quickBtn(if (prefs.greetingDutch) "Laat zitten" else "Leave it in") {
                com.daand.drivemusic.obd.AdapterReminder.answered(this, false); render()
            },
        )
    }

    /** May Bijrijder take the whole screen when the car connects? (Denied by default on Android 14+.) */
    private fun fullScreenAllowed(): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        val nm = getSystemService(NotificationManager::class.java) ?: return true
        return runCatching { nm.canUseFullScreenIntent() }.getOrDefault(true)
    }

    private fun fullScreenMissing(): Boolean =
        prefs.autoOpenDriveMode && !prefs.fullScreenNagDismissed && !fullScreenAllowed()

    private fun openFullScreenSetting() {
        try { startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName"))) }
        catch (e: Exception) { openAppSettings(packageName) }
    }

    private fun renderSetup() {
        pageHeader()
        val items = setupItems()
        val left = items.count { !it.ok && !it.label.contains("optional") }
        if (left == 0) {
            text("Everything the app needs is in place — the checks below are here if something stops working.")
        } else {
            text(if (left == 1) "One step left. The app works best when all of these are done."
                else "$left steps left. The app works best when all of these are done.")
        }
        header("Checklist")
        items.forEach { check(it.label, it.help, it.ok, it.action, it.onClick) }
        if (!hasNotificationAccess()) {
            header("Switch greyed out?")
            text("Android hides 'Notification access' for sideloaded apps until you allow restricted settings for Bijrijder.")
            button("Open app info") { openAppSettings(packageName) }
        }
    }

    private fun renderMusic() {
        pageHeader()
        val music = prefs.musicPackage
        val installed = MusicApps.isInstalled(packageManager, music)

        header("Music app")
        stepperLike("Playing from: ${MusicApps.label(this, music)}", "Change") { pickMusicApp() }
        if (!installed) warnCard("That app isn't installed on this phone - pick the one that plays your music.",
            action = "Choose app") { pickMusicApp() }

        header("When the car connects")
        switch("Start music automatically", prefs.autoStart) { prefs.autoStart = it; render() }
        if (prefs.autoStart) {
            stepper("Wait before pressing play", "${prefs.startDelaySec}s",
                { prefs.startDelaySec = (prefs.startDelaySec - 1).coerceAtLeast(0) },
                { prefs.startDelaySec = (prefs.startDelaySec + 1).coerceAtMost(30) })
        }
        switch("Set the media volume", prefs.setVolumeOnConnect) { prefs.setVolumeOnConnect = it; render() }
        if (prefs.setVolumeOnConnect) {
            stepper("Volume", "${prefs.connectVolumePct}%",
                { prefs.connectVolumePct = (prefs.connectVolumePct - 10).coerceAtLeast(10) },
                { prefs.connectVolumePct = (prefs.connectVolumePct + 10).coerceAtMost(100) })
        }

        header("When something interrupts it")
        switch("Put the music back on by itself", prefs.autoResume) { prefs.autoResume = it; render() }
        if (prefs.autoResume) {
            stepper("Wait before resuming", "${prefs.resumeDelaySec}s",
                { prefs.resumeDelaySec = (prefs.resumeDelaySec - 2).coerceAtLeast(2) },
                { prefs.resumeDelaySec = (prefs.resumeDelaySec + 2).coerceAtMost(60) })
            text("Never during calls, the Assistant, or while another app is playing.")
        }
        switch("Pause when you leave the car", prefs.pauseOnDisconnect) { prefs.pauseOnDisconnect = it }

        // This used to be its own "Sound" page, whose only advice was to come here.
        header("Radio")
        val stations = Radio.decode(prefs.radioStations)
        text("Internet radio for Drive Mode's Radio tab. Starting a station pauses YouTube Music; pressing play " +
            "there brings it back. About 60 MB of data an hour.")
        stations.forEachIndexed { i, st ->
            stepperLike(st.name, "Remove") {
                prefs.radioStations = Radio.encode(stations.filterIndexed { j, _ -> j != i }.ifEmpty { listOf(st) })
                render()
            }
        }
        if (stations.size < Radio.MAX_STATIONS) button("Add a station") { addRadioStation() }
        if (prefs.radioStations.isNotBlank()) button("Back to the Dutch stations") {
            // Wipes every station you added or removed: ask first.
            AlertDialog.Builder(this).setTitle("Back to the Dutch stations?")
                .setMessage("Your own list of stations is replaced by the standard Dutch ones.")
                .setPositiveButton("Reset") { _, _ -> prefs.radioStations = ""; render() }
                .setNegativeButton("Cancel", null).show()
        }
        switch("Radio on when I parked: start it again next drive", prefs.radioResume) { prefs.radioResume = it }
        switch("YouTube Music won't start: play the radio instead", prefs.radioFallback) { prefs.radioFallback = it }

        header("Sound")
        button("Open the equalizer") { openEqualizer() }
        button("Phone sound settings") {
            try { startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) } catch (e: Exception) { toast("Open Settings → Sounds") }
        }
        text("Music too quiet? Set the media volume above.\n" +
            "Quiet calls? Turn on VoLTE (Settings → Connections → Mobile networks) and raise the volume during the call.")
    }

    private fun renderGreeting() {
        pageHeader()
        switch("Welcome me when the car connects", prefs.greetingEnabled) { prefs.greetingEnabled = it; render() }
        if (!prefs.greetingEnabled) {
            text("Off. When it's on, the car connecting is the cue: a short spoken welcome with the time of day, " +
                "the weather, and anything the car wants to tell you.")
            return
        }
        button(if (Voice.speaking) "Stop" else "Test greeting", accent = true) {
            if (Voice.speaking) Voice.stop("you pressed stop")
            else {
                stopVoiceSample()
                toast("Speaking...")
                WelcomeAnnouncer.run(this, DriveMonitorService.instance?.currentSong(), recordAsGreeted = false) {
                    refreshIfOn(Page.GREETING)
                }
            }
            refreshIfOn(Page.GREETING)
        }
        header("What it says")
        stepperLike("Your name: ${prefs.greetingName.ifBlank { "not set" }}", "Change") { askName() }
        stepperLike("Birthday: ${prefs.birthday.ifBlank { "none" }}", "Change") { askBirthday() }
        switch("Short greeting (about 20 seconds)", prefs.greetingShort) { prefs.greetingShort = it; render() }
        switch("Say which song plays first", prefs.announceSong) { prefs.announceSong = it }

        header("Weather")
        switch("Weather in the greeting", prefs.weatherEnabled) { prefs.weatherEnabled = it; render() }
        if (prefs.weatherEnabled) switch("Ask before the forecast (green / red)", prefs.weatherAsk) { prefs.weatherAsk = it }
        if (prefs.weatherEnabled) {
            switch("Road conditions too", prefs.roadConditionsEnabled) { prefs.roadConditionsEnabled = it }
            val place = when {
                prefs.weatherPlace.isNotBlank() -> prefs.weatherPlace
                !prefs.weatherLat.isNaN() -> "your location"
                else -> "not set"
            }
            stepperLike("Location: $place", "Change") {
                AlertDialog.Builder(this).setTitle("Weather location")
                    .setItems(arrayOf("Use my location", "Type a city")) { _, i -> if (i == 0) useMyLocation() else askCity() }
                    .show()
            }
            if (needsTown()) warnCard("No town set and no location permission, so the weather would be silent.",
                action = "Choose location") { useMyLocation() }
        }

        header("How it sounds")
        switch("Speak Dutch (Nederlands)", prefs.greetingDutch) { prefs.greetingDutch = it; render() }
        navRow("Voice & style", (if (prefs.butler) "Butler" else "Sassy") + " · " +
            (if (prefs.voiceName.isBlank()) "automatic voice" else "your chosen voice") + " · tap to listen") { go(Page.VOICE) }

        header("During the drive")
        switch("Tell me when the weather or roads change", prefs.updatesWeather) { prefs.updatesWeather = it }
        switch("Breaking news (only what matters)", prefs.updatesNews) { prefs.updatesNews = it }
        switch("Ask first, with 🟢 / 🔴 buttons", prefs.askBeforeUpdates) { prefs.askBeforeUpdates = it; render() }
        if (prefs.followActive) {
            val until = java.text.SimpleDateFormat("EEE d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(prefs.followUntil))
            stepperLike("Following: ${prefs.followTopic} (until $until)", "Change") { askFollowTopic() }
            button("Stop following") {
                prefs.followTopic = ""; prefs.followUntil = 0L
                DriveLog.log("Setting changed: stopped following a story"); render()
            }
        } else {
            navRow("Follow a story", "New headlines about it from NU.nl and NOS during your drives (stops after 3 days)") { askFollowTopic() }
        }
        text("Checks every 10 minutes (first after ~8) and stays quiet unless something matters.\n" +
            "•  Weather: rain on its way (minutes ahead) or easing off, snow, ice, fog, strong gusts\n" +
            "•  News: alerts, disasters, closed motorways, big political news\n" +
            "•  Never: animals, sport, celebs - max 3 per drive, never during a call")
        button(if (prefs.followActive) "Check for news now (incl. your story)" else "Check for news now") { testDriveUpdate() }
        if (prefs.askBeforeUpdates) button("Try the question (🟢 / 🔴)") { tryUpdateQuestion() }
    }

    private fun askFollowTopic() = askText(
        "Follow a story",
        "Keywords, separated by commas - e.g. kabinet, coalitie, Jetten",
        prefs.followTopic.ifBlank { "kabinet, coalitie, Jetten" }
    ) { input ->
        val kws = News.keywords(input)
        if (kws.isEmpty()) {
            prefs.followTopic = ""; prefs.followUntil = 0L
        } else {
            prefs.followTopic = kws.joinToString(", ")
            prefs.followUntil = System.currentTimeMillis() + 3L * 24 * 60 * 60 * 1000
            toast("Following: ${prefs.followTopic}")
        }
        DriveLog.log("Setting changed: follow a story = '${prefs.followTopic}'")
        render()
    }

    /** Plays the "there is an update" question with a sample update, so you can try the buttons. */
    private fun tryUpdateQuestion() {
        // Never replace a real question from the drive (its update would silently never be read).
        if (UpdatePrompt.question != null || WelcomeAnnouncer.isBusy) { toast("Busy speaking - try again in a moment"); return }
        val dutch = prefs.greetingDutch
        val butler = prefs.butler
        val sample = DriveUpdates.compose(
            listOf(if (dutch) "Het is gaan regenen, dus de weg wordt nat." else "It has started to rain, so the roads will be wet."),
            null, dutch, butler, prefs.greetingName, withIntro = false)!!
        val question = DriveUpdates.askLine(dutch, butler)
        UpdatePrompt.open(this, if (dutch) "Test" else "Test", question)
        toast("Tap 🟢 or 🔴 in the notification (or open Drive Mode)")
        Greeter(this).speak(question, dutch) {
            UpdatePrompt.awaitAnswer(this) { yes ->
                Greeter(this).speak(if (yes) sample else DriveUpdates.declinedLine(dutch, butler), dutch) {}
            }
        }
    }

    /** Runs the news check now and reads out whatever passes the filter (or says nothing passed). */
    private var newsCheckRunning = false

    private fun testDriveUpdate() {
        if (newsCheckRunning) { toast("Already checking..."); return }
        newsCheckRunning = true
        toast("Checking the news...")
        Thread {
            val p = prefs
            val items = mutableListOf<News.Item>()
            var failed = 0
            items += News.fetchAll(p.greetingDutch, p.weatherPlace) { failed++ }
            val story = News.pick(items, System.currentTimeMillis(), emptyList())
            var followed: News.Item? = null
            var source = ""
            if (p.followActive) {
                val all = News.fetchFollow(p.greetingDutch) { failed++ }
                followed = News.pickFollowed(all, News.keywords(p.followTopic), System.currentTimeMillis(), emptyList())
                source = followed?.source ?: ""
                items += all
            }
            runOnUiThread {
                newsCheckRunning = false
                if (isDestroyed) return@runOnUiThread
                when {
                    items.isEmpty() && failed > 0 -> toast("Couldn't reach the news - no internet?")
                    story == null && followed == null -> toast("Checked ${items.size} headlines - nothing urgent enough to interrupt your music. 👍")
                    else -> {
                        val text = DriveUpdates.compose(emptyList(), story, p.greetingDutch, p.butler, p.greetingName,
                            followed = followed, source = source)!!
                        DriveLog.log("UPDATE (test): \"$text\"")
                        Greeter(this).speak(text, p.greetingDutch) {}
                    }
                }
            }
        }.start()
    }

    // ---------------------------------------------------------------- car data (OBD)

    private fun renderObd() {
        pageHeader()
        // Asked by the notification after a drive with the adapter: answerable here too.
        if (prefs.adapterPromptPending) adapterPromptCard()
        val carOffMs = com.daand.drivemusic.obd.ObdManager.carOffForMs()
        if (carOffMs > 0) text(com.daand.drivemusic.obd.Ignition.text(carOffMs, prefs.greetingDutch) +
            if (prefs.greetingDutch) " · de auto antwoordt niet meer (contact uit)" else " · the car's computer has stopped answering (ignition off)")
        switch("Read the car through an OBD adapter", prefs.obdEnabled) {
            prefs.obdEnabled = it
            DriveLog.log("Setting changed: OBD = $it")
            if (it && !com.daand.drivemusic.obd.ObdManager.hasPermission(this)) requestBtForObd()
            else if (it && prefs.obdDevice.isNotBlank()) DriveMonitorService.instance?.startObdIfDriving()
            render()
        }
        if (!prefs.obdEnabled) {
            text("Plug a Bluetooth OBD adapter (e.g. Vgate iCar Pro 2S) into the port under the dashboard. " +
                "During drives Bijrijder reads the engine temperature, battery voltage, fuel and warning lights, " +
                "and the voice tells you when something needs attention.")
            return
        }
        carScreen()
        button("Diagnostics - quick check or full test") { startActivity(Intent(this, DiagnosticsActivity::class.java)) }
        // The live block first: this page is opened while driving, so the numbers are what you came for.
        header("Right now")
        val obd = com.daand.drivemusic.obd.ObdManager
        val live = obd.live()
        if (live != null) {
            liveReport(com.daand.drivemusic.obd.CarStatusText.report(live, prefs.greetingDutch, obd.trip))
            text((obd.vin?.let { "VIN: $it · " } ?: "") + "${obd.supportedCount} values shared by your car")
        } else text("Status: ${obd.status}. Values appear here while you drive.")

        header("Adapter")
        stepperLike("Adapter: ${prefs.obdDeviceName.ifBlank { "not chosen" }}", "Choose") { chooseObdDevice() }
        text("First time: plug it in, ignition on, then in your phone's Bluetooth settings pair \"Android-Vlink\" " +
            "(PIN 1234). Then choose it above.")
        button("Open Bluetooth settings") {
            try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (e: Exception) { toast("Settings → Connections → Bluetooth") }
        }
        if (prefs.obdDevice.isNotBlank()) {
            if (obdTestRunning) button("Connecting to the adapter…", enabled = false) { }
            else button("Test connection (ignition on)", accent = true) { testObd() }
        }

        stepperLike("Engine size: %.1f L".format(java.util.Locale.ROOT, prefs.obdEngineLitres), "Change") {
            val sizes = listOf(1.6, 1.8, 2.0, 2.2, 1.0, 1.2, 1.4, 1.5, 2.4, 3.0)
            AlertDialog.Builder(this).setTitle("Engine size (for fuel use)")
                .setItems(sizes.map { "%.1f L".format(java.util.Locale.ROOT, it) + if (it == 1.6) "  (ASX 1.6 MIVEC)" else if (it == 1.8) "  (ASX 1.8 MIVEC)" else "" }.toTypedArray()) { _, i ->
                    prefs.obdEngineLitres = sizes[i]; render()
                }.show()
        }

        header("Your car")
        stepperLike("Fuel tank: ${Math.round(prefs.tankLitres)} L", "Change") {
            askNumber("Fuel tank size (litres)", "The 2011 ASX has about 60 L", prefs.tankLitres) {
                // Empty or a typo: keep the old size rather than silently jumping to the minimum.
                if (it >= 20 && it <= 150) prefs.tankLitres = it else toast("Enter a size between 20 and 150 litres")
            }
        }
        fuelPriceSection()
        serviceSection()
        batterySection()

        header("Early warnings")
        run {
            val history = com.daand.drivemusic.obd.TripHistory.load(this).mapNotNull { it.health }
            val dutch = prefs.greetingDutch
            val findings = com.daand.drivemusic.obd.CarTrends.findings(history)
            findings.forEach { f -> warnCard(com.daand.drivemusic.obd.CarTrends.message(f, dutch, false)) }
            val rows = com.daand.drivemusic.obd.CarTrends.overview(history, dutch)
            if (rows.isEmpty()) text("After a few drives with the adapter, the app learns what's normal for your car and " +
                "warns you when something slowly changes - before a fault code or warning light appears.")
            else {
                if (findings.isEmpty()) text("Nothing unusual. Compared with your car's normal from earlier drives:")
                rows.forEach { (k, v) -> statRow(k, v) }
                text("Tracks fuel mixture (air leaks, sensors), charging (alternator, belt), idle steadiness (plugs, coils), " +
                    "warm-up time (thermostat) and road temperature (cooling). A pending fault code (seen before the warning light comes on) is told once a second read confirms it.")
            }
        }

        driveModesBlock()

        header("What the voice tells you")
        switch("Remind me to take the adapter out after each drive", prefs.obdUnplugReminder) {
            prefs.obdUnplugReminder = it
            // Turning the reminder off also drops a question that's still open (it's in the app too).
            if (!it) com.daand.drivemusic.obd.AdapterReminder.clear(this)
            DriveLog.log("Setting changed: adapter reminder = $it"); render()
        }
        text("Always: overheating, the check-engine light (with the fault code explained), a weak battery or charging.")
        switch("When the engine is ready to drive (after a cold start)", prefs.obdReadySeconds > 0) {
            prefs.obdReadySeconds = if (it) 30 else 0; render()
        }
        if (prefs.obdReadySeconds > 0) {
            stepper("Idle first for", "${prefs.obdReadySeconds} s",
                { prefs.obdReadySeconds = (prefs.obdReadySeconds - 5).coerceAtLeast(10) },
                { prefs.obdReadySeconds = (prefs.obdReadySeconds + 5).coerceAtMost(120) })
            text("Longer automatically in the cold: at least 45 s near freezing, 60 s below -5 °C. " +
                "Skipped after a short stop (warm engine) or if you're already driving.")
        }
        switch("When the engine has warmed up", prefs.obdWarmup) { prefs.obdWarmup = it }
        switch("When fuel gets low", prefs.obdFuel) { prefs.obdFuel = it }
        text("Fault codes are only read, never cleared - clearing hides a problem instead of fixing it.")
    }

    /**
     * Car stats: the car's numbers - live while it answers, otherwise the last reading saved on the phone
     * ([com.daand.drivemusic.obd.LastReading]), with how old it is.
     */
    private fun renderStats() {
        pageHeader()
        val dutch = prefs.greetingDutch
        val obd = com.daand.drivemusic.obd.ObdManager
        val lr = com.daand.drivemusic.obd.LastReading
        // Live only while the engine computer answers: the quiet rounds after the ignition went off are not a reading.
        val live = obd.live()?.takeIf { lr.worthKeeping(it) }
        val saved = live?.let { com.daand.drivemusic.obd.LastReading.Saved(it, obd.rangeKm(it)) } ?: lr.load(this)
        if (saved == null) {
            text(if (dutch) (if (prefs.obdEnabled) "Nog geen meting bewaard. Na je volgende rit met de adapter blijven de " +
                "laatste waarden van de auto (accu, brandstof, motortemperatuur en de rest) hier staan tussen ritten."
                else "Hiervoor is een Bluetooth OBD-adapter nodig. Zet hem aan onder Car data; na een rit staan de laatste waarden hier.")
            else if (prefs.obdEnabled) "No reading saved yet. After your next drive with the adapter, the car's last values " +
                "(battery, fuel, engine temperature and everything else it shares) stay here between drives."
                else "Needs a Bluetooth OBD adapter. Turn it on under Car data; after a drive the car's last values show here.")
            button("Open Car data") { go(Page.OBD) }
            return
        }
        val at = saved.snapshot.at
        text(if (live != null) (if (dutch) "Live - de auto antwoordt nu." else "Live - the car is answering right now.")
            else (if (dutch) "Laatst gelezen " else "Last read ") + lr.ago(System.currentTimeMillis() - at, dutch) + " · " +
                java.text.SimpleDateFormat("EEE d MMM, HH:mm", java.util.Locale.getDefault()).format(java.util.Date(at)))
        liveReport((if (dutch) "In één oogopslag" else "At a glance") + "\n" +
            lr.glance(saved, dutch).joinToString("\n") { (k, v) -> "  $k: $v" })
        // The changes are kept with the saved reading; while live, show the ones saved so far this drive.
        val changes = if (live != null) lr.load(this) else saved
        changes?.changesSince?.let { since ->
            liveReport((if (dutch) "Sinds de rit ervoor (" + lr.gap(changes.snapshot.at - since, true) + " eerder)"
                else "Since the drive before (" + lr.gap(changes.snapshot.at - since) + " earlier)") + "\n" +
                changes.changes.ifEmpty { listOf(if (dutch) "geen veranderingen" else "no changes") }.joinToString("\n") { "  $it" })
        }
        header(if (dutch) "Alles wat de auto deelde" else "Everything the car shared")
        liveReport(com.daand.drivemusic.obd.CarStatusText.report(saved.snapshot, dutch))
        text(if (dutch) "Elke 30 s tijdens het rijden en aan het eind van de rit op je telefoon bewaard: zo was de auto toen " +
            "hij voor het laatst antwoordde. Snelheid en toerental zijn van dat moment, niet van nu."
            else "Saved on your phone every 30 s while driving and when the drive ends, so this is how the car was when " +
            "it last answered. Speed and revs are from that moment, not now.")
    }

    private fun requestBtForObd() {
        if (Build.VERSION.SDK_INT >= 31) requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQ_BT_OBD)
    }

    @android.annotation.SuppressLint("MissingPermission")  // checked right above the call
    private fun chooseObdDevice() {
        if (!com.daand.drivemusic.obd.ObdManager.hasPermission(this)) { requestBtForObd(); return }
        val adapter = getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        val bonded = try { adapter?.bondedDevices?.toList().orEmpty() } catch (e: SecurityException) { emptyList() }
        if (bonded.isEmpty()) { toast("No paired devices - pair \"Android-Vlink\" (PIN 1234) in Bluetooth settings first"); return }
        // Likely OBD adapters first.
        val sorted = bonded.sortedByDescending { com.daand.drivemusic.obd.BluetoothObd.looksLikeObd(it.name) }
        val labels = sorted.map { d ->
            val n = try { d.name } catch (e: SecurityException) { null } ?: d.address
            (if (com.daand.drivemusic.obd.BluetoothObd.looksLikeObd(n)) "🔧  " else "") + n
        }
        AlertDialog.Builder(this).setTitle("Which device is the OBD adapter?")
            .setItems(labels.toTypedArray()) { _, i ->
                val d = sorted[i]
                prefs.obdDevice = d.address
                prefs.obdDeviceName = (try { d.name } catch (e: SecurityException) { null }) ?: d.address
                DriveLog.log("Setting changed: OBD adapter = ${prefs.obdDeviceName}")
                // Chosen while driving (as on the first drive with the adapter): connect now, not next drive.
                if (prefs.obdEnabled) DriveMonitorService.instance?.startObdIfDriving()
                render()
            }.setNegativeButton("Cancel", null).show()
    }

    private var obdTestRunning = false

    private fun testObd() {
        if (obdTestRunning) return
        obdTestRunning = true
        render()  // the button turns into "Connecting…" so you can see it's busy
        val address = prefs.obdDevice
        val dutch = prefs.greetingDutch
        Thread {
            val result = com.daand.drivemusic.obd.ObdManager.testOnce(this, address, dutch)
            // The VIN stays on screen but out of the log (logs get shared).
            // DriveLog takes the VIN out of every line (LogPrivacy), so this can pass it straight on.
            DriveLog.log("OBD test: ${result.replace('\n', ' ')}")
            runOnUiThread {
                obdTestRunning = false
                // Worked during a drive: keep it connected for the rest of the drive.
                if (result.startsWith("Adapter ✓  Car ✓")) DriveMonitorService.instance?.startObdIfDriving()
                if (!isDestroyed && page == Page.OBD) render()
                if (!isDestroyed) AlertDialog.Builder(this).setTitle("OBD test").setMessage(result).setPositiveButton("OK", null).show()
            }
        }.start()
    }

    private fun renderVoice() {
        pageHeader(back = Page.GREETING)
        ensureVoiceEngine()
        val dutch = prefs.greetingDutch

        header("Style")
        row(
            styleCard("Sassy", "Cheeky one-liners", LineIcon.Kind.SPARK, !prefs.butler) { setStyle(butler = false) },
            styleCard("Butler", if (dutch) "Refined, polite (u)" else "Refined, British", LineIcon.Kind.HAT, prefs.butler) { setStyle(butler = true) },
        )
        button(if (Voice.speaking) "Stop" else "Hear a full greeting", accent = true) { previewVoice() }

        premiumVoiceSection(dutch)

        header(if (prefs.cloudVoiceOn) "Phone voice (fallback)" else "Voice")
        if (!voiceTtsReady) {
            text("Loading voices…")
        } else if (voiceList.isEmpty()) {
            text("No ${if (dutch) "Dutch" else "English"} voices installed on this phone.")
        } else {
            val accents = voiceList.map { VoicePicker.accent(it) }.distinct().sortedBy { if (it == "GB") "" else it }
            if (accents.size > 1) accentChips(listOf("") + accents)
            val names = VoicePicker.friendlyNames(voiceList)
            voiceRow("Automatic", if (prefs.butler && !dutch) "Best British voice for the butler" else "Best voice on this phone",
                prefs.voiceName.isBlank(), playing = samplePlaying == AUTO_SAMPLE,
                onPlay = { playSample(null, automatic = true) }) {
                prefs.voiceName = ""
                DriveLog.log("Setting changed: voice = automatic")
                render(); playSample(null, automatic = true)
            }
            voiceList.filter { accentFilter.isEmpty() || VoicePicker.accent(it) == accentFilter }
                .sortedWith(compareBy<android.speech.tts.Voice> { if (VoicePicker.offline(it)) 0 else 1 }
                    .thenByDescending { it.quality }.thenBy { names[it.name]?.first })
                .forEach { v ->
                    val (title, details) = names[v.name] ?: (v.name to "")
                    voiceRow(title, details, prefs.voiceName == v.name, playing = samplePlaying == v.name,
                        onPlay = { playSample(v) }) {
                        prefs.voiceName = v.name
                        DriveLog.log("Setting changed: voice = ${v.name}")
                        render(); playSample(v)
                    }
                }
            if (!dutch && voiceList.none { VoicePicker.accent(it) == "GB" }) {
                // No second button here: "Download more voices" below opens the very same screen.
                text("No British voice on this phone yet - \"Download more voices\" below adds one " +
                    "(English (United Kingdom)).")
            }
        }

        header("Delivery")
        stepper("Speed", "%.2fx".format(prefs.speechRate),
            { prefs.speechRate = (prefs.speechRate - 0.05f).coerceAtLeast(0.6f); sampleSoon() },
            { prefs.speechRate = (prefs.speechRate + 0.05f).coerceAtMost(1.4f); sampleSoon() })
        stepper("Pitch", "%.2f".format(prefs.speechPitch),
            { prefs.speechPitch = (prefs.speechPitch - 0.05f).coerceAtLeast(0.6f); sampleSoon() },
            { prefs.speechPitch = (prefs.speechPitch + 0.05f).coerceAtMost(1.4f); sampleSoon() })
        stepperLike("Say my name as: ${prefs.namePronunciation.ifBlank { "as written" }}", "Change") { askPronunciation() }

        header("Engine & downloads")
        if (voiceEngines.size > 1) stepperLike("Voice engine: ${voiceEngines.firstOrNull { it.name == prefs.ttsEngine }?.label ?: "automatic"}", "Change") { pickEngine(voiceEngines) }
        if (!MusicApps.isInstalled(packageManager, VoicePicker.GOOGLE_TTS)) {
            button("Get a better voice (Google)") {
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${VoicePicker.GOOGLE_TTS}"))) }
                catch (e: Exception) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${VoicePicker.GOOGLE_TTS}"))) }
            }
        }
        button("Download more voices") { openTtsSettings() }
        text("Tip: voices marked \"works offline\" keep working without signal.")
    }

    private fun openTtsSettings() {
        try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) } catch (e: Exception) { toast("Settings → General management → Text-to-speech") }
    }

    // ---------------------------------------------------------------- voice page: live engine + samples

    /** One speech engine while the Voice page is open, so ▶ plays instantly. Released when you leave. */
    private var voiceTts: android.speech.tts.TextToSpeech? = null
    private var voiceTtsReady = false
    private var voiceList: List<android.speech.tts.Voice> = emptyList()
    private var voiceEngines: List<android.speech.tts.TextToSpeech.EngineInfo> = emptyList()
    private var accentFilter = ""
    /** Which voice's sample is playing right now ("automatic" for the automatic row), so ▶ can become ⏹. */
    private var samplePlaying: String? = null
    private val sampleRunnable = Runnable { playSample(null, automatic = prefs.voiceName.isBlank()) }

    private fun ensureVoiceEngine() {
        if (voiceTts != null) return
        voiceTtsReady = false
        val onInit = android.speech.tts.TextToSpeech.OnInitListener { status ->
            runOnUiThread {
                val e = voiceTts ?: return@runOnUiThread
                if (status != android.speech.tts.TextToSpeech.SUCCESS) {
                    toast("No text-to-speech engine found"); releaseVoiceEngine(); return@runOnUiThread
                }
                voiceList = try { VoicePicker.usable(e.voices.orEmpty(), prefs.greetingDutch) } catch (_: Exception) { emptyList() }
                voiceEngines = try { e.engines } catch (_: Exception) { emptyList() }
                if (accentFilter.isNotEmpty() && voiceList.none { VoicePicker.accent(it) == accentFilter }) accentFilter = ""
                e.setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                e.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { if (id == SAMPLE_ID) runOnUiThread { samplePlaying = null; refreshIfOn(Page.VOICE) } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { if (id == SAMPLE_ID) runOnUiThread { samplePlaying = null; refreshIfOn(Page.VOICE) } }
                    override fun onError(id: String?, code: Int) { if (id == SAMPLE_ID) runOnUiThread { samplePlaying = null; refreshIfOn(Page.VOICE) } }
                })
                voiceTtsReady = true
                if (page == Page.VOICE) render()
            }
        }
        val engineName = VoicePicker.preferredEngine(this, prefs.ttsEngine)
        voiceTts = try {
            if (engineName != null) android.speech.tts.TextToSpeech(this, onInit, engineName)
            else android.speech.tts.TextToSpeech(this, onInit)
        } catch (e: Exception) { null }
    }

    private fun releaseVoiceEngine() {
        handler.removeCallbacks(sampleRunnable)
        voiceTts?.let { runCatching { it.stop(); it.shutdown() } }
        voiceTts = null
        voiceTtsReady = false
        samplePlaying = null
    }

    /**
     * A short line in [voice] (or the automatic choice) with the current speed and pitch. Tapping the
     * one that's already playing stops it, so you're never stuck waiting for a sample to finish.
     */
    /** Silences a voice that is only being tried out (the rows on the Voice page). */
    private fun stopVoiceSample() {
        runCatching { voiceTts?.stop() }
        samplePlaying = null
    }

    private fun playSample(voice: android.speech.tts.Voice?, automatic: Boolean = false) {
        val e = voiceTts ?: return
        if (!voiceTtsReady) return
        val dutch = prefs.greetingDutch
        val v = voice
            ?: (if (!automatic) voiceList.firstOrNull { it.name == prefs.voiceName } else null)
            ?: (if (prefs.butler && !dutch) VoicePicker.butlerVoice(voiceList) else null)
            ?: VoicePicker.best(voiceList, dutch)
        val id = if (automatic || v == null) AUTO_SAMPLE else v.name
        if (samplePlaying == id) {          // same one again: that's a stop
            runCatching { e.stop() }
            samplePlaying = null
            refreshIfOn(Page.VOICE)
            return
        }
        // Trying a voice while the full greeting is talking would play both at once.
        if (Voice.speaking) Voice.stop("you tried a different voice")
        try {
            if (v != null) e.voice = v else e.language = VoicePicker.localeFor(dutch)
            e.setSpeechRate(prefs.speechRate)
            e.setPitch(prefs.speechPitch)
            samplePlaying = id
            if (page == Page.VOICE) render()
            if (e.speak(shortSample(), android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, SAMPLE_ID) != android.speech.tts.TextToSpeech.SUCCESS) {
                samplePlaying = null
                refreshIfOn(Page.VOICE)
            }
        } catch (ex: Exception) {
            samplePlaying = null
            toast("Couldn't play that voice: ${ex.message}")
        }
    }

    /** Speed/pitch taps: play a sample once you stop tapping. */
    private fun sampleSoon() {
        handler.removeCallbacks(sampleRunnable)
        handler.postDelayed(sampleRunnable, 600)
    }

    private fun shortSample(): String {
        val dutch = prefs.greetingDutch
        val name = SpeechText.spokenName(prefs.namePronunciation.ifBlank { prefs.greetingName }, dutch)
        val hello = GreetingText.timeGreeting(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY), dutch)
        val who = if (name.isNotBlank()) ", $name" else ""
        return when {
            prefs.butler && dutch -> "$hello$who. Uw auto staat klaar, meneer, wanneer u maar wilt."
            prefs.butler -> "$hello$who. Your car is ready whenever you are, sir. Do take your time. I shan't."
            dutch -> "$hello$who. Zo klink ik in de auto."
            else -> "$hello$who. This is how I'll sound in the car."
        }
    }

    private fun setStyle(butler: Boolean) {
        val wasButler = prefs.butler
        prefs.greetingStyle = if (butler) "butler" else "sassy"
        if (butler && !wasButler) {
            if (!prefs.greetingDutch) {
                val v = if (voiceTtsReady) VoicePicker.butlerVoice(voiceList) else null
                when {
                    v != null -> {
                        prefs.voiceName = v.name
                        toast("Butler voice: ${VoicePicker.friendlyNames(voiceList)[v.name]?.first ?: v.name}")
                    }
                    voiceTtsReady -> toast("No British voice installed yet - see 'Get British voices' below")
                }
            }
            // A touch slower and lower: calm and composed.
            prefs.speechRate = 0.9f
            prefs.speechPitch = 0.9f
        } else if (!butler && wasButler) {
            prefs.speechRate = 0.95f
            prefs.speechPitch = 1.0f
        }
        DriveLog.log("Setting changed: greeting style = ${prefs.greetingStyle}")
        render()
        playSample(null, automatic = prefs.voiceName.isBlank())
    }

    private fun styleCard(title: String, subtitle: String, icon: LineIcon.Kind, selected: Boolean, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Style.button(if (selected) Style.HIGHLIGHT else Style.SURFACE, dp(Style.R_CARD).toFloat())
        setPadding(dp(14), dp(14), dp(14), dp(14))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(0, dp(6), dp(6), 0) }
        isClickable = true
        setOnClickListener { onClick() }
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(Ui.icon(this@MainActivity, icon, 24, Style.TEXT),
                LinearLayout.LayoutParams(dp(24), dp(24)).apply { setMargins(0, 0, dp(10), 0) })
            addView(TextView(this@MainActivity).apply {
                text = title; textSize = 17f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (selected) addView(Ui.icon(this@MainActivity, LineIcon.Kind.CHECK, 20, Style.PRIMARY),
                LinearLayout.LayoutParams(dp(20), dp(20)))
        })
        addView(TextView(this@MainActivity).apply { text = subtitle; textSize = 13f; setTextColor(Style.TEXT2) })
    }

    private fun accentChips(accents: List<String>) {
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        accents.forEach { acc ->
            val selected = accentFilter == acc
            bar.addView(TextView(this).apply {
                text = if (acc.isEmpty()) "All" else VoicePicker.accentName(acc)
                textSize = 14f; setTextColor(if (selected) Style.ON_PRIMARY else Style.TEXT)
                background = Style.button(if (selected) Style.PRIMARY else Style.SURFACE2, dp(18).toFloat())
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { setMargins(0, 0, dp(8), 0) }
                setOnClickListener { accentFilter = acc; render() }
            })
        }
        root.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(bar)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(6) }
        })
    }

    /** A voice: tap the row to choose it, ▶ to just listen. */
    private fun voiceRow(title: String, details: String, selected: Boolean, playing: Boolean, onPlay: () -> Unit, onSelect: () -> Unit) =
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = Style.button(if (selected) Style.HIGHLIGHT else Style.SURFACE, dp(Style.R_CARD).toFloat())
            setPadding(dp(16), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
            isClickable = true
            setOnClickListener { onSelect() }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(TextView(this@MainActivity).apply {
                        text = title; textSize = 16f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT)
                    })
                    if (selected) addView(Ui.icon(this@MainActivity, LineIcon.Kind.CHECK, 20, Style.PRIMARY),
                        LinearLayout.LayoutParams(dp(20), dp(20)).apply { setMargins(dp(8), 0, 0, 0) })
                })
                if (details.isNotBlank()) addView(TextView(this@MainActivity).apply {
                    text = details; textSize = 13f; setTextColor(Style.TEXT2); setPadding(0, dp(2), 0, 0)
                })
            })
            // Play icon (not the ▶ character, which some phones draw as a coloured emoji). Its corners
            // follow the card's: inner radius = outer radius - padding.
            addView(android.widget.ImageButton(this@MainActivity).apply {
                setImageResource(if (playing) R.drawable.ic_answer_no else R.drawable.ic_play); imageTintList = Style.tint(Style.TEXT)
                contentDescription = if (playing) "Stop" else "Listen"
                background = Style.button(Style.SURFACE2, dp(Style.R_CARD - 10).toFloat())
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(48))
                setOnClickListener { onPlay() }
                Feel.press(this, 0.9f)
            })
        })

    private fun renderDriveMode() {
        pageHeader()
        button("Open Drive Mode now", accent = true) { startActivity(Intent(this, DriveModeActivity::class.java)) }
        button(if (prefs.greetingDutch) "Demorit door Noordwijk" else "Demo drive through Noordwijk") {
            if (com.daand.drivemusic.roads.RoadPackStore.installed(this) == null)
                toast(if (prefs.greetingDutch) "Download eerst de wegenkaart (hieronder), dan rijdt de demo over echte wegen."
                      else "Download the road map first (below): the demo drives on real roads.")
            startActivity(Intent(this, DriveModeActivity::class.java).putExtra(DriveModeActivity.EXTRA_DEMO, true))
        }
        text(if (prefs.greetingDutch) "Een nagemaakte ASX rijdt een rondje van 4,7 km door Noordwijk (zes rotondes, ongeveer 8 minuten): Drive Mode laat zien wat het tijdens het rijden doet. Niets ervan wordt bewaard of geleerd."
             else "A mock ASX drives a 4.7 km loop through Noordwijk (six roundabouts, about 8 minutes): Drive Mode shows what it does on a drive. Nothing from it is kept or learned.")

        header("When it opens")
        switch("Open automatically when the car connects", prefs.autoOpenDriveMode) { prefs.autoOpenDriveMode = it; render() }
        if (prefs.autoOpenDriveMode && CompanionLink.supported(this)) {
            // The key to opening while the phone is in use (Android's companion-device exception).
            val names = CompanionLink.linkedNames(this)
            if (names.isEmpty()) {
                warnCard("While you're using the phone, Android only shows a banner to tap. Link your OBD adapter (or the " +
                    "screen in the car) once and Drive Mode opens by itself every time.", action = "Link") { linkCompanion() }
            } else statRow("Opens by itself", "yes - linked to " + names.joinToString())
        }
        if (prefs.autoOpenDriveMode) {
            text("The adapter or Android Auto connecting is enough - whichever comes first opens it once. " +
                "It takes the whole screen when the phone is locked or the screen is off; if you're using the " +
                "phone at that moment, Android shows a banner and Drive Mode opens by itself the moment the " +
                "screen goes off.")
            if (!fullScreenAllowed()) {
                warnCard("Android won't let Drive Mode take the screen yet: full-screen notifications are off for Bijrijder.",
                    action = "Allow it") { openFullScreenSetting() }
            }
        }

        header("Sounds")
        switch("Chime when a door opens", prefs.doorChime) { prefs.doorChime = it; if (it) DoorChime.play(this) }
        roadMapBlock()
    }

    /**
     * Drive modes (Eco / Normal / Performance): how the gear advice in Drive Mode coaches. Not an engine setting -
     * the app only reads the car. With the fuel each mode has used so far.
     */
    private fun driveModesBlock() {
        val dutch = prefs.greetingDutch
        val styles = com.daand.drivemusic.obd.DriveStyle.values()
        header(if (dutch) "Rijmodus" else "Drive mode")
        stepperLike((if (dutch) "Rijmodus: " else "Drive mode: ") + prefs.driveStyle.label(dutch), if (dutch) "Wissel" else "Change") {
            prefs.driveStyle = styles[(prefs.driveStyle.ordinal + 1) % styles.size]
            DriveLog.log("Setting changed: drive mode = ${prefs.driveStyle.key}"); render()
        }
        text(when (prefs.driveStyle) {
            com.daand.drivemusic.obd.DriveStyle.ECO -> if (dutch) "Vroeg opschakelen (rond 2.500 tpm), maar nooit zo laag dat de motor zwoegt. " +
                "Gas los zodra er iets langzamers aankomt: een lagere snelheid, bocht, rotonde of stoplicht - in de versnelling, dan verbruikt hij niets."
                else "Shift up early (around 2,500 rpm), but never so low the engine labours. Lift off as soon as something slower is " +
                "coming - a lower limit, a bend, a roundabout or lights - in gear, so it uses no fuel at all."
            com.daand.drivemusic.obd.DriveStyle.NORMAL -> if (dutch) "Opschakelen rond 3.000 tpm, gas los voor wat er aankomt, nooit te lage toeren onder belasting."
                else "Shift up around 3,000 rpm, lift off for what's coming, never too few revs under load."
            com.daand.drivemusic.obd.DriveStyle.PERFORMANCE -> if (dutch) "De motor in zijn sterke toerengebied: schakelen bij 6.000 tpm (de balk licht op), " +
                "terugschakelen onder ~3.000 tpm als je gas geeft. Geen gas-los-tips."
                else "Keeps the engine where it pulls: shift at 6,000 rpm (the bar lights up), down when under ~3,000 rpm with your " +
                "foot down. No lift-off hints."
        })
        switch(if (dutch) "Schakeladvies in Drive Mode" else "Gear advice in Drive Mode", prefs.gearAdvice) { prefs.gearAdvice = it; render() }
        val learned = com.daand.drivemusic.obd.GearCoach(prefs.gearLearned).gears()
        text((if (dutch) "Alleen op het scherm, nooit gesproken. " else "On screen only, never spoken. ") +
            if (learned.size == 5) (if (dutch) "Je versnellingen zijn geleerd." else "Your gears are learned.")
            else (if (dutch) "Tot je eigen versnellingen geleerd zijn (een paar ritten) gebruikt hij die van de ASX 1.6."
                  else "Until your own gears are learned (a few drives) it uses the ASX 1.6's."))
        text(if (dutch) "Kijkt vooruit op de echte weg (als die aan staat): lagere maximumsnelheid, bochten, rotondes. " +
            "De motor zelf blijft hetzelfde - de app leest de auto alleen."
            else "Looks ahead on the real road (when that's on): lower limits, bends, roundabouts. The engine itself stays " +
            "the same - the app only reads the car.")
        val fuel = com.daand.drivemusic.obd.ModeFuel(prefs.modeFuel)
        val rows = styles.mapNotNull { st -> fuel.per100(st)?.let { st to it } }
        if (rows.isNotEmpty()) {
            for ((st, l) in rows) statRow(st.label(dutch), "%.1f l/100 km · %.0f km".format(if (dutch) java.util.Locale("nl") else java.util.Locale.ROOT, l, fuel.km(st)))
        } else text(if (dutch) "Verbruik per modus verschijnt hier na een paar ritten (5 km per modus)." else "Fuel use per mode shows here after a few drives (5 km in a mode).")
    }

    private fun roadGpsAllowed() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    private fun askRoadGps() = requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_ROAD_GPS)

    /** "Real road around the car": the switch, the offline road map's status and its download button; then the 3D buildings. */
    private fun roadMapBlock() {
        val dutch = prefs.greetingDutch
        header(if (dutch) "Echte weg" else "Real road")
        switch(if (dutch) "Echte weg rond de auto" else "Real road around the car", prefs.realRoad) {
            prefs.realRoad = it
            // It needs the phone's precise location (GPS): ask now, not silently do nothing in the car.
            if (it && !roadGpsAllowed()) askRoadGps() else render()
        }
        if (prefs.realRoad && !roadGpsAllowed()) warnCard(
            if (dutch) "De echte weg heeft je precieze locatie nodig (alleen terwijl Drive Mode de weg toont, nooit opgeslagen)."
            else "The real road needs your precise location (only while Drive Mode shows the road, never stored).",
            action = if (dutch) "Toestaan" else "Allow") { askRoadGps() }
        mapPackRows(com.daand.drivemusic.roads.RoadPackStore, if (dutch) "Wegenkaart" else "Road map",
            if (dutch) "Download de wegenkaart" else "Download the road map", dutch)
        if (com.daand.drivemusic.roads.RoadPackStore.installed(this) == null) return
        text(if (dutch) "Maximumsnelheid, rijstroken en wegbreedte uit OpenStreetMap, en waar die ontbreken die van Rijkswaterstaat (de breedte gemeten uit de BGT). De kaart wordt elke maand ververst."
             else "Speed limits, lanes and road widths from OpenStreetMap, and where it has none, Rijkswaterstaat's (widths measured from the BGT). The map is refreshed monthly.")
        switch(if (dutch) "Verkeerslichten op de weg vooruit" else "Traffic lights on the road ahead", prefs.trafficLights) { prefs.trafficLights = it; render() }
        if (prefs.trafficLights) {
            mapPackRows(com.daand.drivemusic.roads.SignalPackStore, if (dutch) "Verkeerslichtenkaart" else "Traffic-lights map",
                if (dutch) "Download de verkeerslichtenkaart" else "Download the traffic-lights map", dutch)
            text(if (dutch) "Waar de verkeerslichten staan, uit OpenStreetMap: een stopstreep op de weg, de paal ernaast en hoe ver het volgende licht is. " +
                    "Of het rood of groen is, is niet openbaar - die gegevens krijgen alleen erkende dienstverleners."
                 else "Where the traffic lights stand, from OpenStreetMap: a stop line on the road, the pole beside it and how far the next one is. " +
                    "Whether it is red or green is not public - only certified service providers get that data.")
        }
        switch(if (dutch) "Wegmarkering" else "Road markings", prefs.roadMarkings) { prefs.roadMarkings = it; render() }
        if (prefs.roadMarkings) {
            mapPackRows(com.daand.drivemusic.roads.MarkingPackStore, if (dutch) "Markeringskaart" else "Road-markings map",
                if (dutch) "Download de markeringskaart" else "Download the road-markings map", dutch)
            text(if (dutch) "Uit OpenStreetMap: pijlen in de rijstroken voor kruisingen, rode fietsstroken, busstroken, vluchtstroken, " +
                    "zebrapaden en haaientanden (ook bij elke rotonde). Alleen waar de kaart ze kent - doorgetrokken of gestreepte lijnen staan er niet in."
                 else "From OpenStreetMap: arrows in the lanes before junctions, red cycle lanes, bus lanes, hard shoulders, " +
                    "zebra crossings and shark's teeth (also at every roundabout). Only where the map knows them - solid or dashed lines aren't in it.")
        }
        switch(if (dutch) "Fietspaden" else "Cycle paths", prefs.cyclePaths) { prefs.cyclePaths = it; render() }
        if (prefs.cyclePaths) {
            mapPackRows(com.daand.drivemusic.roads.CyclePackStore, if (dutch) "Fietspadenkaart" else "Cycle-path map",
                if (dutch) "Download de fietspadenkaart" else "Download the cycle-path map", dutch)
            text(if (dutch) "De vrijliggende fietspaden uit OpenStreetMap, roodbruin naast de weg (fietsstroken op de weg zelf horen bij de wegmarkering)."
                 else "Separate cycle paths from OpenStreetMap, red-brown beside the road (cycle lanes on the road itself are part of the road markings).")
        }
        switch(if (dutch) "Stoepen" else "Sidewalks", prefs.sidewalks) { prefs.sidewalks = it; render() }
        if (prefs.sidewalks) {
            mapPackRows(com.daand.drivemusic.roads.SidewalkPackStore, if (dutch) "Stoepenkaart" else "Sidewalk map",
                if (dutch) "Download de stoepenkaart" else "Download the sidewalk map", dutch)
            text(if (dutch) "De stoepen uit OpenStreetMap, als lichte stroken naast de weg."
                 else "Sidewalks from OpenStreetMap, as pale strips beside the road.")
        }
        switch(if (dutch) "Verkeersborden en gemeentegrenzen" else "Traffic signs and municipality borders", prefs.roadSigns) { prefs.roadSigns = it; render() }
        if (prefs.roadSigns) {
            mapPackRows(com.daand.drivemusic.roads.SignPackStore, if (dutch) "Verkeersbordenkaart" else "Traffic-signs map",
                if (dutch) "Download de verkeersbordenkaart" else "Download the traffic-signs map", dutch)
            text(if (dutch) "Borden naast de weg vooruit, uit de landelijke verkeersbordendatabase van de NDW: maximumsnelheid, voorrang, stop, " +
                    "eenrichtingsverkeer, parkeren en de plaatsnaamborden. Waar de weg een andere gemeente in gaat een blauw gemeentebord " +
                    "(grenzen van PDOK / Kadaster). Niet elk bord is even recent opgenomen. Gegevens: NDW en PDOK / Kadaster, CC-BY 4.0."
                 else "Signs beside the road ahead, from NDW's national traffic-sign database: speed limits, priority, give way, stop, " +
                    "no entry, parking and the place-name signs. Where the road enters another municipality, a blue municipality sign " +
                    "(borders from PDOK / Kadaster). Not every sign was recorded equally recently. Data: NDW and PDOK / Kadaster, CC-BY 4.0.")
        }
        switch(if (dutch) "Files op de weg vooruit" else "Traffic jams on the road ahead", prefs.trafficJams) { prefs.trafficJams = it; render() }
        if (prefs.trafficJams) text(if (dutch) "Live van de NDW (de Nationale Databank Wegverkeersgegevens), elke 2 minuten: hoe ver de file is en hoeveel vertraging, en de weg rood waar hij staat. " +
                "De hele landelijke lijst wordt opgehaald, je positie wordt niet verstuurd. Ongeveer 10 MB per uur rijden."
             else "Live from NDW (the Dutch national road data office), every 2 minutes: how far the jam is and the delay, and the road red where it stands. " +
                "The whole country's list is fetched, your position is never sent. About 10 MB per hour of driving.")
        switch(if (dutch) "Parkeerplaatsen en vrije plekken" else "Car parks and garage spaces", prefs.parking) { prefs.parking = it; render() }
        if (prefs.parking) {
            mapPackRows(com.daand.drivemusic.roads.ParkingPackStore, if (dutch) "Parkeerkaart" else "Car parks map",
                if (dutch) "Download de parkeerkaart" else "Download the car parks map", dutch)
            mapPackRows(com.daand.drivemusic.roads.GaragePackStore, if (dutch) "Garagelijst" else "Garages list",
                if (dutch) "Download de garagelijst" else "Download the garages list", dutch)
            text(if (dutch) "Parkeerterreinen uit OpenStreetMap op de grond rond de auto. Rij je bij een garage of P+R die zijn vrije plekken " +
                    "deelt (open data van de RDW), dan zie je hoeveel er vrij zijn. Alleen de garages in de buurt worden gevraagd, " +
                    "dus de RDW ziet in welke plaats je bent; verder wordt niets verstuurd."
                 else "Car parks from OpenStreetMap on the ground round the car. Near a garage or P+R that shares its free spaces " +
                    "(the RDW's open data) you see how many are free. Only the garages near you are asked, so the RDW can tell " +
                    "which town you are in; nothing else is sent.")
        }
        switch(if (dutch) "Water en groen" else "Water and green areas", prefs.landAreas) { prefs.landAreas = it; render() }
        if (prefs.landAreas) {
            mapPackRows(com.daand.drivemusic.roads.LandPackStore, if (dutch) "Water- en groenkaart" else "Water and green map",
                if (dutch) "Download de water- en groenkaart" else "Download the water and green map", dutch)
            text(if (dutch) "Water, parken, weilanden en bossen uit OpenStreetMap plat op de grond rond de auto, onder de weg."
                 else "Water, parks, meadows and woods from OpenStreetMap, flat on the ground round the car, under the road.")
        }
        switch(if (dutch) "Bomen langs de weg" else "Trees along the road", prefs.trees) { prefs.trees = it; render() }
        if (prefs.trees) {
            mapPackRows(com.daand.drivemusic.roads.TreePackStore, if (dutch) "Bomenkaart" else "Tree map",
                if (dutch) "Download de bomenkaart" else "Download the tree map", dutch)
            text(if (dutch) "Bomen en bomenrijen uit OpenStreetMap, rechtop naast de weg getekend."
                 else "Trees and tree rows from OpenStreetMap, drawn upright beside the road.")
        }
        switch(if (dutch) "Winkels en plekken" else "Shops and places", prefs.places) { prefs.places = it; render() }
        if (prefs.places) {
            mapPackRows(com.daand.drivemusic.roads.PlacePackStore, if (dutch) "Plekkenkaart" else "Places map",
                if (dutch) "Download de plekkenkaart" else "Download the places map", dutch)
            text(if (dutch) "Winkels, tankstations, laadpunten, eten en apotheken uit OpenStreetMap, als klein bordje naast de weg."
                 else "Shops, fuel, charging points, food and pharmacies from OpenStreetMap, as small labels beside the road.")
        }
        switch(if (dutch) "Leer mijn vaste routes" else "Learn my usual routes", prefs.learnRoutes) { prefs.learnRoutes = it; render() }
        if (prefs.learnRoutes) {
            val learned = com.daand.drivemusic.roads.RouteMemory.get(this).size
            text(if (dutch) "Drive Mode onthoudt welke kant je op gaat bij kruisingen en rotondes, en tekent de weg vooruit daarna zo. " +
                    "Je richtingaanwijzer gaat altijd voor. Alleen op deze telefoon."
                 else "Drive Mode remembers which way you go at junctions and roundabouts, and draws the road ahead that way next time. " +
                    "Your indicator always comes first. Kept on this phone only.")
            if (learned > 0) {
                statRow(if (dutch) "Geleerd" else "Learned", if (dutch) "$learned kruisingen" else "$learned junctions")
                button(if (dutch) "Vergeet geleerde routes" else "Forget learned routes", danger = true) {
                    AlertDialog.Builder(this).setTitle(if (dutch) "Alles vergeten?" else "Forget everything?")
                        .setMessage(if (dutch) "Drive Mode begint opnieuw met leren." else "Drive Mode starts learning again from scratch.")
                        .setPositiveButton(if (dutch) "Vergeten" else "Forget") { _, _ -> com.daand.drivemusic.roads.RouteMemory.get(this).clear(); render() }
                        .setNegativeButton(if (dutch) "Bewaren" else "Keep", null).show()
                }
            }
        }
        switch(if (dutch) "3D-gebouwen langs de weg" else "3D buildings along the road", prefs.buildings3d) { prefs.buildings3d = it }
        mapPackRows(com.daand.drivemusic.roads.BuildingPackStore, if (dutch) "Gebouwenkaart" else "Buildings map",
            if (dutch) "Download de gebouwenkaart" else "Download the buildings map", dutch)
        text(if (dutch) "Gebouwen uit OpenStreetMap, met hun hoogte waar die bekend is. De kaart is groter dan de wegenkaart: download hem via wifi."
             else "Buildings from OpenStreetMap, with their height where it is known. The map is bigger than the road map: download it on Wi-Fi.")
    }

    /** A map pack's status row and download button ([store]: the road map or the buildings map). */
    private fun mapPackRows(store: com.daand.drivemusic.roads.MapPackStore<*>, title: String, downloadLabel: String, dutch: Boolean) {
        val st = store.status(this)
        val have = store.installed(this)
        // A download reports progress from its own thread; redraw this page while it is showing.
        store.onChange = { runOnUiThread { if (!isDestroyed && page == Page.DRIVE_MODE) render() } }
        val value = when (st) {
            is com.daand.drivemusic.roads.MapPackStore.Status.None -> if (dutch) "Nog niet gedownload" else "Not downloaded yet"
            is com.daand.drivemusic.roads.MapPackStore.Status.Downloading -> (if (dutch) "Downloaden " else "Downloading ") + st.percent + "%"
            is com.daand.drivemusic.roads.MapPackStore.Status.Ready -> roadMapSummary(st, dutch)
            is com.daand.drivemusic.roads.MapPackStore.Status.Failed -> when (st.why) {
                com.daand.drivemusic.roads.MapPackStore.Why.NEEDS_WIFI ->
                    if (dutch) "Wacht op wifi - tik nogmaals om mobiel internet te gebruiken" else "Waiting for Wi-Fi - tap again to use mobile data"
                com.daand.drivemusic.roads.MapPackStore.Why.OFFLINE -> if (dutch) "Geen verbinding, probeer het later" else "No connection, try again later"
                com.daand.drivemusic.roads.MapPackStore.Why.NO_SPACE -> if (dutch) "Te weinig opslagruimte" else "Not enough free storage"
                com.daand.drivemusic.roads.MapPackStore.Why.NOT_PUBLISHED -> if (dutch) "De kaart is nog niet gepubliceerd" else "The map is not published yet"
                com.daand.drivemusic.roads.MapPackStore.Why.BAD_CHECKSUM -> if (dutch) "Download beschadigd, probeer opnieuw" else "Download damaged, try again"
                else -> if (dutch) "Downloaden mislukt" else "Download failed"
            } + (if (have != null) "\n" + roadMapSummary(have, dutch) else "")
        }
        statRow(title, value)
        val busy = st is com.daand.drivemusic.roads.MapPackStore.Status.Downloading
        val label = when {
            busy -> if (dutch) "Bezig met downloaden..." else "Downloading..."
            have == null -> downloadLabel
            else -> if (dutch) "Zoek een nieuwere kaart" else "Check for a newer map"
        }
        button(label, accent = have == null && !busy, enabled = !busy) {
            store.download(this, allowMetered = st is com.daand.drivemusic.roads.MapPackStore.Status.Failed && st.needsUnmetered)
        }
    }

    private fun roadMapSummary(r: com.daand.drivemusic.roads.MapPackStore.Status.Ready, dutch: Boolean): String {
        val months = java.text.DateFormatSymbols(java.util.Locale(if (dutch) "nl" else "en")).shortMonths
        val m = (r.buildDate / 100 % 100 - 1).coerceIn(0, 11)
        val size = if (r.sizeBytes < 1_048_576L) "${maxOf(1L, Math.round(r.sizeBytes / 1024.0))} KB" else "${Math.round(r.sizeBytes / 1_048_576.0)} MB"
        return (if (dutch) "Nederland" else "Netherlands") + ", $size, ${r.buildDate % 100} ${months[m]}"
    }

    /** Themes and animations: how the whole app looks. A new theme shows up here by itself (Style.ALL_THEMES). */
    private fun renderThemes() {
        pageHeader()
        header("Theme")
        Style.ALL_THEMES.forEach { t ->
            val current = Style.theme(prefs.theme).id == t.id
            stepperLike(t.name, if (current) "In use" else "Use", swatch = t, inUse = current) {
                if (!current) { prefs.theme = t.id; Style.apply(t.id); recreate() }
            }
        }
        header("Animations")
        switch("Animations (launch, pages, power-up sweep)", prefs.animations) {
            prefs.animations = it; Motion.enabled = it; render()
        }
        text("The Drive Mode intro has its own switch under Drive Mode.")
    }

    /** Everything the app keeps an eye on: confirmed codes, codes being checked, early codes, trends. */
    private fun watchIssues(): List<com.daand.drivemusic.obd.WatchList.Issue> {
        // One snapshot for both: the codes and the count that backs them must come from the same read.
        val live = if (prefs.obdEnabled) com.daand.drivemusic.obd.ObdManager.live() else null
        return com.daand.drivemusic.obd.WatchList.build(
        com.daand.drivemusic.obd.CodeTracker(prefs.storedCodeLog), com.daand.drivemusic.obd.CodeTracker(prefs.pendingCodeLog),
        live?.codes.orEmpty(), live?.codeCount,
        com.daand.drivemusic.obd.CarTrends.findings(com.daand.drivemusic.obd.TripHistory.load(this).mapNotNull { it.health }),
        prefs.greetingDutch,
        catalyst = latestCatalyst())
    }

    /** The catalyst self-test's latest result (saved per drive, see ObdManager). */
    private fun latestCatalyst(): com.daand.drivemusic.obd.OnBoardTests.Catalyst? =
        com.daand.drivemusic.obd.CatalystLog.decode(prefs.catalystLog).lastOrNull()?.second
            ?.let { com.daand.drivemusic.obd.OnBoardTests.Catalyst(it, it <= 1.0) }

    /** "Possible issues": opened from the Fault box on Home. */
    private fun renderIssues() {
        val issues = watchIssues()
        val faults = issues.count { it.level == com.daand.drivemusic.obd.WatchList.Level.FAULT }
        pageHeader(icon = LineIcon.Kind.WARN, state = when {
            issues.isEmpty() -> "Nothing to report"
            faults > 0 -> "$faults ${if (faults == 1) "fault" else "faults"} · ${issues.size} tracked"
            else -> "${issues.size} being watched"
        })
        if (issues.isEmpty()) {
            text(if (!prefs.obdEnabled) "Switch on Car data (OBD adapter) and the app starts watching your car."
                else "Nothing to report. The app watches for fault codes (each one is checked on several reads before it " +
                    "counts), early codes the car isn't sure about yet, and slow changes over your drives - fuel mixture, " +
                    "charging, idle, warm-up and running temperature.")
        }
        val names = mapOf(
            com.daand.drivemusic.obd.WatchList.Level.FAULT to "Faults",
            com.daand.drivemusic.obd.WatchList.Level.CHECKING to "Being checked",
            com.daand.drivemusic.obd.WatchList.Level.EARLY to "Early warnings",
            com.daand.drivemusic.obd.WatchList.Level.TREND to "Slow changes",
        )
        issues.groupBy { it.level }.forEach { (level, list) ->
            header(names.getValue(level))
            list.forEach { i ->
                addRow(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(12), dp(14), dp(12)); minimumHeight = dp(56)
                    addView(TextView(this@MainActivity).apply {
                        text = i.title; textSize = 15f; typeface = Ui.MEDIUM
                        setTextColor(if (level == com.daand.drivemusic.obd.WatchList.Level.FAULT) Style.AMBER else Style.TEXT)
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = i.detail; textSize = 13f; setTextColor(Style.TEXT2); setPadding(0, dp(3), 0, 0)
                    })
                })
            }
        }
        // What the car saved when the code was stored (mode 02), and its own catalyst test (mode 06).
        com.daand.drivemusic.obd.FreezeFrame.decode(prefs.freezeFrame)?.let { f ->
            header("When ${f.code} was stored")
            f.values.forEach { (pid, v) ->
                statRow(com.daand.drivemusic.obd.Pids.ALL.firstOrNull { it.pid == pid }?.let { if (prefs.greetingDutch) it.nl else it.en } ?: "%02X".format(pid),
                    com.daand.drivemusic.obd.Pids.format(pid, v))
            }
            text("The car saves this snapshot at the moment it stores a fault code - it helps a garage see what was going on.")
        }
        com.daand.drivemusic.obd.CatalystLog.decode(prefs.catalystLog).let { log ->
            if (log.isEmpty()) return@let
            header("Catalytic converter self-test")
            val now = log.last().second
            statRow("Latest", "%d%% of its limit · %s".format(java.util.Locale.ROOT, Math.round(now * 100), if (now <= 1.0) "within it" else "over it"))
            if (log.size >= 3) statRow("Over ${log.size} drives", "%d%% → %d%%".format(java.util.Locale.ROOT,
                Math.round(log.first().second * 100), Math.round(now * 100)))
            text("The car tests its own catalytic converter while driving; above 100% it stores P0420.")
        }
        if (issues.isNotEmpty()) text("Codes are only read, never cleared - clearing hides a problem instead of fixing it. " +
            "Live values and the full diagnostics are on Car data.")
        if (prefs.obdEnabled) button("Open Car data") { go(Page.OBD) }
    }

    /** Service has its own page: the reminder works by date without the adapter too. */
    private fun renderService() {
        pageHeader()
        serviceSection(heading = false)
        rdwSection()
        if (!prefs.obdEnabled) text("Counting down by km needs the OBD adapter (Car data); by date works without it.")
    }

    /** APK and recalls from the RDW's open data, by number plate. */
    private fun rdwSection() {
        header("APK & recalls (RDW)")
        val plate = Rdw.plate(prefs.plate)
        stepperLike("Number plate: " + (plate?.let { "set" } ?: "not set"), if (plate == null) "Set" else "Change") {
            askText("Number plate", "e.g. AB-123-C", prefs.plate) { v ->
                if (v.isBlank()) { prefs.plate = ""; prefs.apkDate = ""; prefs.recalls = ""; render(); return@askText }
                val p = Rdw.plate(v)
                if (p == null) toast("A Dutch plate has 6 letters and digits") else {
                    prefs.plate = p; prefs.rdwCheckedAt = 0L
                    DriveLog.log("Setting changed: number plate set")   // never the plate itself
                    Rdw.checkIfDue(this, force = true) { render() }; render()
                }
            }
        }
        if (plate == null) {
            text("With your plate the app reads the APK expiry date and any open recall from the RDW's open data, " +
                "and reminds you in the greeting a month before the APK runs out. Only the plate is sent to the RDW.")
            return
        }
        val apk = Rdw.date(prefs.apkDate)
        val today = java.time.LocalDate.now()
        statRow("APK valid until", apk?.let {
            val days = java.time.temporal.ChronoUnit.DAYS.between(today, it)
            "%d %s %d".format(it.dayOfMonth, it.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault()), it.year) +
                if (days < 0) " - expired!" else " ($days days)"
        } ?: if (prefs.rdwCheckedAt == 0L) "checking…" else "unknown")
        val recalls = Rdw.decode(prefs.recalls)
        if (recalls.isEmpty()) statRow("Open recalls", if (prefs.rdwCheckedAt == 0L) "checking…" else "none")
        else recalls.forEach { warnCard("Open recall ${it.ref}: ${it.what}. The dealer fixes it free of charge.", action = "Details") {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.rdw.nl/terugroepacties"))) } catch (e: Exception) { }
        } }
        if (prefs.rdwCheckedAt > 0) text("Checked " + java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(prefs.rdwCheckedAt)) +
            " - again weekly after a drive. Reminder in the greeting from 30 days before the APK date.")
        button("Check now") { Rdw.checkIfDue(this, force = true) { render(); toast("Checked with the RDW") } }
    }

    /** [heading]: on Car data it needs one; on its own page the page title already says "Service". */
    private fun serviceSection(heading: Boolean = true) {
        if (heading) header("Service")
        switch("Remind me in the greeting when it's due", prefs.serviceReminderOn) { prefs.serviceReminderOn = it; render() }
        if (prefs.serviceReminderOn) {
            val trips = com.daand.drivemusic.obd.TripHistory.load(this)
            val synced = prefs.serviceSyncAt > 0 && prefs.serviceSyncAt >= prefs.serviceDate
            val left = if (synced) com.daand.drivemusic.obd.CarAlerts.serviceLeft(prefs.serviceSyncAt, prefs.serviceSyncKm, prefs.serviceSyncDays,
                com.daand.drivemusic.obd.TripHistory.kmSince(trips, prefs.serviceSyncAt), System.currentTimeMillis()) else null
            stepperLike("Same as the car's dashboard: " + when {
                left == null -> "not synced"
                left.first <= 0 || left.second <= 0 -> "service due now"
                else -> "≈ %,d km · %d days left".format(java.util.Locale.ROOT, left.first, left.second)
            }, "Sync") { syncServiceWithCar() }
            com.daand.drivemusic.obd.TripHistory.odometer(trips, prefs.odoKm, prefs.odoAt)?.let { odo ->
                statRow("Odometer now", "≈ %,d km".format(java.util.Locale.ROOT, odo))
                // Odometer now + km left now: right even when the two were typed in on different days.
                left?.let { statRow("Next service at", "≈ %,d km".format(java.util.Locale.ROOT, odo + maxOf(0, it.first))) }
            }
            text("The ASX keeps its own service reminder in the instrument cluster, which an OBD adapter can't read " +
                "(and the app never writes to the car). Type in what the dashboard shows and the app counts down " +
                "with your drives, so both remind you at the same time. After a service, sync again.")
            val svc = if (prefs.serviceDate > 0) java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(prefs.serviceDate)) else "not set"
            stepperLike("Or by date - last service: $svc", "Change") { pickServiceDate() }
            if (prefs.serviceDate > 0 && !synced) {
                val km = com.daand.drivemusic.obd.TripHistory.kmSince(trips, prefs.serviceDate)
                stepper("Service every", "%,d km".format(java.util.Locale.ROOT, prefs.serviceKm),
                    { prefs.serviceKm = (prefs.serviceKm - 1000).coerceAtLeast(1000) },
                    { prefs.serviceKm = (prefs.serviceKm + 1000).coerceAtMost(60000) })
                text("Driven since: %,d km (counted from your drives with the adapter).".format(java.util.Locale.ROOT, Math.round(km)))
            }
        }
    }

    private fun renderUpdates() {
        pageHeader()
        val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        val upd = availableUpdate

        header("This phone")
        statRow("Installed version", version)
        if (prefs.updateStatus.isNotEmpty() && updateMessage.isEmpty()) statRow("Last update", prefs.updateStatus)
        if (updateMessage.isNotEmpty()) text(updateMessage)

        header("Update")
        if (upd == null) {
            text("No update waiting to install." + if (prefs.autoUpdateCheck) " The app checks once a day by itself, or tap below to check now." else " Tap below to check now.")
        } else {
            statRow("Available", "${upd.versionName} - ready to install")
            // The detailed changelog - one line per commit since the installed version, from GitHub's
            // compare API - when we managed to fetch it; the release note is the fallback.
            val changes = prefs.updateChangelog.takeIf { prefs.updateChangelogFor == upd.versionName && it.isNotBlank() }
            if (changes != null) {
                header("What's new in ${upd.versionName}")
                text(changes.lines().filter { it.isNotBlank() }.joinToString("\n") { "•  $it" }.take(4000))
            } else if (upd.notes.isNotBlank()) {
                text(upd.notes.take(400))
            }
            button(if (updateBusy) "Downloading..." else "Install ${upd.versionName}", accent = true,
                enabled = !updateBusy) { if (!updateBusy) installUpdate(upd) }
            text("Bijrijder checks the file's checksum and signature before handing it to Android, " +
                "and Android always asks you to confirm.")
        }
        button(if (updateBusy) "Working..." else "Check for updates now", enabled = !updateBusy) {
            if (!updateBusy) checkForUpdate(silent = false)
        }
        switch("Check automatically (daily)", prefs.autoUpdateCheck) { prefs.autoUpdateCheck = it }
    }

    private fun renderHelp() {
        pageHeader()

        header("If the music keeps pausing")
        text("• Samsung: put YouTube Music, Android Auto, MicroG and Bijrijder in 'Never sleeping apps'.\n" +
            "• YouTube Music: turn on Smart downloads; turn off 'Remind me to take a break'.\n" +
            "• Logs show GOOGLE ASSISTANT before pauses? Lower 'Hey Google' sensitivity.\n" +
            "• Wired Android Auto dropping? Try a short, good USB cable.\n" +
            "• Music doesn't start at all? Music & driving → check which app it plays from.")
        button("Open the drive logs") { startActivity(Intent(this, LogActivity::class.java)) }

        header("The car screen")
        navRow("Car screen setup", "Show Bijrijder in Android Auto") { go(Page.CAR) }

        header("Privacy")
        text("• Internet only for update checks (GitHub), weather (Open-Meteo, location rounded to ~10 km; in NL/BE also the Buienradar rain radar, rounded to ~5 km; MET Norway and wttr.in as backups, ~10 km - MET Norway is told the app's name and GitHub page), fuel prices " +
            "(ANWB's station database: a box of about 15 km around a position rounded to ~1 km) and, if on, " +
            "internet radio (the station you play; adding one searches radio-browser.info with the words you type), " +
            "drive news (NU.nl, NOS, NL Times and regional newsrooms; Google News is searched for your town name).\n" +
            "• Notifications are never read. Logs stay on the phone unless you share them.\n" +
            "• Where's my car (optional): your parked spot is saved on the phone only, never sent anywhere.\n" +
            "• The premium voice (if you set it up) sends the spoken text to Microsoft, and nothing else.\n" +
            "• APK & recalls (if you enter your plate): the plate is sent to the RDW's open data, weekly - never logged.\n" +
            "• FM tip: worked out on the phone from a built-in list of Dutch FM transmitters (frequencies: radios.nl; " +
            "places: © OpenStreetMap contributors) - nothing is sent.\n" +
            "• Traffic jams (Drive Mode, real road, if on): NDW's list for the whole country, every 2 minutes - your position is never sent.\n" +
            "• Car screen shortcuts: Home / Work and up to 3 favourite contacts you pick yourself - stored on the phone only, never logged.\n" +
            "• No overlay, accessibility, SMS or storage access, and no access to your contact list (only a contact you pick).")

        header("Still stuck?")
        text("Home → Music & driving is where the music settings live; Home → Setup runs the checklist again and " +
            "explains a greyed-out switch.\nFor help from someone else: Home → Logs → Share sends a file with what " +
            "happened, your Android version and your music app.")
    }

    private fun renderCar() {
        pageHeader()
        text("Android Auto hides apps that aren't from the Play Store until you allow them once. " +
            "This takes a minute and survives updates.")
        button("Open Android Auto settings", accent = true) { openAndroidAutoSettings() }
        header("In Android Auto")
        stepRow(1, "Scroll down to Version (Versie) and tap it about 10 times → OK.")
        stepRow(2, "Tap ⋮ (top right) → Developer settings (Ontwikkelaarsinstellingen).")
        stepRow(3, "Tick Unknown sources (Onbekende bronnen).")
        stepRow(4, "Back in the Android Auto settings → Customise launcher (Launcher aanpassen) → tick Bijrijder.")
        stepRow(5, "Unplug the phone and reconnect it.")
        header("What you get")
        text("Bijrijder in the car's app grid, so the phone can stay in its holder: play / next, Find fuel " +
            "(Waze on the car screen), Navigate home or to work, Call a favourite, and under More: previous, " +
            "like / dislike, auto-resume and the weather. The Welcome button replays the greeting (or skips it).")

        header("FM to the car")
        text("No Bluetooth or AUX in the car: the screen sends the sound to the car radio over FM. A real station " +
            "on (or next to) that frequency means crackle. This finds a frequency nobody uses where you drive " +
            "(here, Home and Work) - set it on the screen and on the car radio.")
        val fm = prefs.fmFrequency
        stepperLike("Your FM frequency: " + (if (fm > 0) "%.1f MHz".format(java.util.Locale.ROOT, fm) else "not set"), if (fm > 0) "Change" else "Set") {
            askText("FM frequency", "87.5 - 108.0, e.g. 107.9", if (fm > 0) "%.1f".format(java.util.Locale.ROOT, fm) else "", numeric = true) { v ->
                val f = FmTip.parseMhz(v)
                if (f == null) toast("FM runs from 87.5 to 108.0 MHz - check the number on the screen") else { prefs.fmFrequency = f; render() }
            }
        }
        button("Find the best FM frequency here", accent = true) { findFmFrequency() }

        header("Navigate (Home / Work)")
        for ((label, enc) in listOf("Home" to prefs.placeHome, "Work" to prefs.placeWork)) {
            val place = Shortcuts.decodePlace(enc)
            stepperLike("$label: ${place?.name ?: "not set"}", if (place == null) "Set" else "Change") { askPlace(label) }
        }

        header("Call (up to ${Shortcuts.MAX_FAVOURITES} favourites)")
        val favs = Shortcuts.decodeFavourites(prefs.favourites)
        favs.forEachIndexed { i, f ->
            stepperLike(f.name, "Remove") {
                prefs.favourites = Shortcuts.encodeFavourites(favs.filterIndexed { j, _ -> j != i }); render()
            }
        }
        if (favs.size < Shortcuts.MAX_FAVOURITES) button("Pick a contact") {
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_PICK, android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI), REQ_CONTACT)
            } catch (e: Exception) { toast("No contacts app to pick from") }
        }
        text("Only the contact you pick is read (Android hands over just that one), and it stays on this phone. " +
            "Calls go through the car, hands-free - from the car screen or Drive Mode's Go tab. Allow phone calls " +
            "when asked, so one tap starts the call.")
    }

    /** Search radio-browser.info by name (only the words you type are sent) and pick one. */
    private fun addRadioStation() = askText("Add a station", "e.g. Joe, Radio West, BBC Radio 2", "") { q ->
        if (q.isBlank()) return@askText
        toast("Searching...")
        Thread {
            val found = Radio.search(q)
            runOnUiThread {
                if (found.isEmpty()) { toast("No station found for \"$q\" (or no signal)"); return@runOnUiThread }
                AlertDialog.Builder(this).setTitle("Pick a station")
                    .setItems(found.map { it.name }.toTypedArray()) { _, i -> addCheckedStation(found[i]) }.show()
            }
        }.start()
    }

    /**
     * Android only plays encrypted (https) streams. Many stations list an http address but answer on
     * https too: try that; a station that really only streams unencrypted can't be added.
     */
    private fun addCheckedStation(found: Radio.Station) {
        toast("Checking ${found.name}...")
        Thread {
            // The same filter as "near you": it must answer, in a format Android plays (MP3 / plain AAC);
            // an AAC+ stream is swapped for the station's MP3 stream if it has one.
            val first = Radio.Station(found.name, Radio.httpsVariant(found.url))
            val st = when (Radio.probe(first.url)) {
                Radio.Probe.PLAYS -> first
                Radio.Probe.AAC_PLUS -> Radio.findMp3(first)?.takeIf { Radio.probe(it.url) == Radio.Probe.PLAYS }?.copy(name = found.name)
                Radio.Probe.NO -> null
            }
            runOnUiThread {
                if (st == null) { toast("${found.name} doesn't answer, or streams in a format Android can't play - try another."); return@runOnUiThread }
                prefs.radioStations = Radio.encode(Radio.add(Radio.decode(prefs.radioStations), st))
                DriveLog.log("Setting changed: radio station '${st.name}' added")
                toast("${st.name} added"); render()
            }
        }.start()
    }

    /** Checks your frequency and suggests the three quietest - everything worked out on the phone. */
    private fun findFmFrequency() {
        toast("Checking the FM band where you drive...")
        Thread {
            val here = Here.position(this)
            val where = listOfNotNull(here) + listOf(prefs.placeHome, prefs.placeWork).mapNotNull { Shortcuts.decodePlace(it) }.map { it.lat to it.lon }
            val txs = FmTip.transmitters(this)
            runOnUiThread {
                if (where.isEmpty()) { toast("Your position isn't known - allow location, or set Home on this page"); return@runOnUiThread }
                if (txs.isEmpty()) { toast("The FM list is missing from this version"); return@runOnUiThread }
                val mine = prefs.fmFrequency.takeIf { it > 0 }?.let { FmTip.verdict(it, where, txs) }
                val picks = FmTip.best(where, txs)
                DriveLog.log("FM: checked ${where.size} place(s) - yours ${mine?.let { FmTip.describe(it, false) } ?: "not set"}; best " +
                    picks.joinToString { "%.1f".format(java.util.Locale.ROOT, it.mhz) })
                val msg = (mine?.let { "Yours now: ${FmTip.describe(it, prefs.greetingDutch)}\n\n" } ?: "") +
                    "Quietest here" + (if (where.size > 1) ", Home and Work" else "") + ":\n" +
                    picks.joinToString("\n") { "•  " + FmTip.describe(it, prefs.greetingDutch) } +
                    "\n\nSet the same frequency on the screen and on the car radio, then save it here."
                fun use(v: FmTip.Verdict) {
                    prefs.fmFrequency = v.mhz
                    toast("Saved - now set %.1f on the screen and the car radio".format(java.util.Locale.ROOT, v.mhz)); render()
                }
                AlertDialog.Builder(this).setTitle("Best FM frequency").setMessage(msg)
                    .setPositiveButton("Use %.1f".format(java.util.Locale.ROOT, picks.first().mhz)) { _, _ -> use(picks.first()) }
                    .setNeutralButton("Pick another") { _, _ ->
                        AlertDialog.Builder(this).setTitle("Use which?")
                            .setItems(picks.map { "%.1f MHz  (%s)".format(java.util.Locale.ROOT, it.mhz, FmTip.word(it.score, prefs.greetingDutch)) }.toTypedArray()) { _, i -> use(picks[i]) }
                            .show()
                    }
                    .setNegativeButton("Close", null).show()
            }
        }.start()
    }

    /** Android's own "link this device" dialog; afterwards Drive Mode may open by itself. */
    private fun linkCompanion() {
        val obd = prefs.obdDevice.takeIf { it.isNotBlank() }
        if (obd == null) toast("Pick the screen in the car (or another Bluetooth device that's always in the car)")
        CompanionLink.link(this, obd, show = { sender ->
            try {
                @Suppress("DEPRECATION")
                startIntentSenderForResult(sender, REQ_COMPANION, null, 0, 0, 0)
            } catch (e: Exception) { toast("Couldn't open Android's link dialog") }
        }) { ok, what -> runOnUiThread { toast(if (ok) "Linked to $what - Drive Mode will open by itself" else "Not linked: $what"); render() } }
    }

    /** Home / Work: where you are now, or an address (looked up by Android's own geocoder). */
    private fun askPlace(label: String) {
        val save = { name: String, lat: Double, lon: Double ->
            val enc = Shortcuts.Place(name.ifBlank { label }, lat, lon).encode()
            if (label == "Home") prefs.placeHome = enc else prefs.placeWork = enc
            DriveLog.log("Setting changed: $label set for the car screen")   // never where it is
            toast("$label saved"); render()
        }
        AlertDialog.Builder(this).setTitle(label)
            .setItems(arrayOf("Where I am now", "Type an address", "Clear")) { _, i ->
                when (i) {
                    0 -> { toast("Finding your location..."); Thread {
                        val here = Here.position(this)
                        runOnUiThread { if (here == null) toast("Couldn't get your location (allowed?)") else save(label, here.first, here.second) }
                    }.start() }
                    1 -> askText("$label address", "e.g. Kerkstraat 1, Noordwijk", "") { q ->
                        if (q.isBlank()) return@askText
                        Thread {
                            val a = try {
                                @Suppress("DEPRECATION")
                                android.location.Geocoder(this).getFromLocationName(q, 1)?.firstOrNull()
                            } catch (e: Exception) { null }
                            runOnUiThread { if (a == null) toast("Address not found") else save(q, a.latitude, a.longitude) }
                        }.start()
                    }
                    else -> { if (label == "Home") prefs.placeHome = "" else prefs.placeWork = ""; render() }
                }
            }.show()
    }

    private fun openAndroidAutoSettings() {
        val aa = DriveMonitorService.ANDROID_AUTO
        val launch = packageManager.getLaunchIntentForPackage(aa)
        try {
            if (launch != null) startActivity(launch) else openAppSettings(aa)
        } catch (e: Exception) {
            toast("Open Settings → Connected devices → Connection preferences → Android Auto")
        }
    }

    private fun renderBackup() {
        pageHeader()
        header("What a backup holds")
        text("Your name, voice, location, car and adapter details, service intervals and every switch - " +
            "so you don't have to set the app up again after a reinstall or a new phone.\n" +
            "Your radio stations are in it too.\n" +
            "Not in it: your trips, battery history, fuel log, logs and pictures (those stay on the phone), and nothing " +
            "personal - no number plate, no Home / Work, no favourite contacts (set those again on a new phone).")

        header("Save")
        button("Save settings to a file", accent = true) {
            @Suppress("DEPRECATION")
            pickDocument(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "drive-music-settings.json")
            }, REQ_EXPORT)
        }
        header("Restore")
        button("Restore settings from a file") {
            @Suppress("DEPRECATION")
            pickDocument(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }, REQ_IMPORT)
        }
        text("A restore only changes what the file contains - anything it doesn't mention stays as it is on this phone.")
    }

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
                REQ_CAR_PHOTO -> { prefs.preferOwnPhoto = true; saveImageInBackground(uri, IntroImage.HERO, "Car photo set") }
                REQ_CONTACT -> {
                    val p = android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER
                    val n = android.provider.ContactsContract.Contacts.DISPLAY_NAME
                    contentResolver.query(uri, arrayOf(n, p), null, null, null)?.use { c ->
                        if (!c.moveToFirst()) return
                        val number = c.getString(1).orEmpty()
                        if (!Shortcuts.validNumber(number)) { toast("That contact has no usable number"); return }
                        val fav = Shortcuts.Favourite(c.getString(0).orEmpty().ifBlank { number }, number)
                        prefs.favourites = Shortcuts.encodeFavourites(Shortcuts.addFavourite(Shortcuts.decodeFavourites(prefs.favourites), fav))
                        DriveLog.log("Setting changed: a favourite contact added for the car screen")   // no name, no number
                        toast("${fav.name} added"); render()
                        // One tap from Drive Mode starts the call (without it, the dialer opens and needs another tap).
                        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED)
                            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), REQ_CALL)
                    }
                }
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

    /** Decoding/scaling a big photo can take a moment - don't freeze the screen while it does. */
    private fun saveImageInBackground(uri: android.net.Uri, name: String?, done: String) {
        toast("Processing image...")
        Thread {
            val error = try {
                if (name == null) IntroImage.save(this, uri) else IntroImage.save(this, uri, name)
                null
            } catch (e: Exception) { e.message ?: e.javaClass.simpleName
            } catch (e: OutOfMemoryError) { "image is too big" }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                toast(if (error == null) done else "Couldn't use that image: $error")
                render()
            }
        }.start()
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
            prefs.lastDrive, prefs.parkedSpot, availableUpdate?.versionName,
            // The adapter question and "the car is off": show up (and go away) without a manual refresh.
            prefs.adapterPromptPending, com.daand.drivemusic.obd.ObdManager.carOffForMs() / 60_000L,
            fullScreenMissing(), Voice.speaking, MusicApps.isInstalled(packageManager, prefs.musicPackage),
            // Car data: rounded so the screen only redraws when the shown value changes.
            com.daand.drivemusic.obd.ObdManager.live()?.let { "${it.coolantC}|${it.volts?.let { v -> Math.round(v * 10) }}|${it.codes}" }).joinToString("|")
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)   // nothing scheduled may run on a closed screen
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(homeTick)
        releaseVoiceEngine()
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
                .apply { topMargin = dp(4) }
        }

        // Name, fuel and range, status.
        column.addView(TextView(this).apply {
            // Big and calm, like a car maker's app: medium weight, a touch of spacing, no bold.
            text = prefs.carName.ifBlank { "My car" }; textSize = 32f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.02f; setTextColor(Style.TEXT)
            setPadding(dp(4), dp(8), dp(4), 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val fuel = car?.fuelPct ?: saved?.snapshot?.fuelPct ?: prefs.lastFuelPct.takeIf { it in 0..100 }
        val range = car?.let { obd.rangeKm(it) } ?: saved?.rangeKm
        // Only once the car has shared a fuel level or range (the 2011 ASX may not report one): no empty gauge.
        if (prefs.obdEnabled && (fuel != null || range != null)) column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), 0)
            minimumHeight = dp(44)   // a fingertip, even though the bar itself is slim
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
                fontFeatureSettings = Style.TABULAR; setPadding(dp(10), 0, 0, 0)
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
            textSize = 14f; setPadding(dp(4), dp(4), dp(4), 0)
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
                        1 -> pickCarPhoto()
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
                        else pickCarPhoto()
                    }.show(); true
            }
            updateHomeCar()
        } else android.widget.FrameLayout(this).apply {
            minimumHeight = dp(180)
            addView(TextView(this@MainActivity).apply {
                text = "🚗"; textSize = 96f; alpha = 0.12f; gravity = android.view.Gravity.CENTER
            }, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, dp(180)))
            addView(TextView(this@MainActivity).apply {
                text = "📷  Add a photo of your car\nstays on your phone"; textSize = 13f; setTextColor(Style.TEXT)
                gravity = android.view.Gravity.CENTER; minHeight = dp(48)
                background = Style.button(Style.SURFACE2, dp(Style.R_CARD).toFloat()); setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener { pickCarPhoto() }
            }, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER).apply { topMargin = dp(28) })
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
            setPadding(0, 0, 0, dp(6))
            isClickable = true; minHeight = dp(48); setOnClickListener { openDriveMode() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        returningFromDriveMode = back != null

        // While driving: the song (cover + title on one line, full width), its controls on a line of
        // their own underneath - side by side, the three buttons squeezed the title to a letter or two.
        val song = svc?.currentSong()
        if (driving && svc != null) column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.rounded(Style.SURFACE2, dp(12).toFloat())
            setPadding(dp(8), dp(8), dp(8), dp(2))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(12), 0, dp(12), dp(8)) }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                isClickable = true; setOnClickListener { openMusicApp() }
                // The cover, as the music app gives it (nothing is downloaded).
                svc.currentArt()?.let { art ->
                    addView(android.widget.ImageView(this@MainActivity).apply {
                        setImageBitmap(art); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        background = Style.rounded(Style.SURFACE, dp(8).toFloat()); clipToOutline = true
                        contentDescription = "Cover"
                    }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(10) })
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
                        background = Style.button(android.graphics.Color.TRANSPARENT, dp(10).toFloat())
                        contentDescription = when (sym) { "⏮" -> "Previous"; "⏯" -> "Play or pause"; else -> "Next" }
                        setOnClickListener { act(); handler.postDelayed({ refreshIfOn(Page.HOME) }, 600) }
                    }, LinearLayout.LayoutParams(0, dp(48), 1f))
                }
            })
        })

        // Round quick buttons, like a car app's: music, greeting, find the car, the car's numbers.
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(10))
            fun round(icon: LineIcon.Kind, label: String, action: () -> Unit) = addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
                isClickable = true; contentDescription = label; setOnClickListener { action() }; Feel.press(this, 0.94f)
                // Tesla-style: just the icon, no circle and no caption (the name is read out by TalkBack).
                addView(android.widget.ImageView(this@MainActivity).apply {
                    setImageDrawable(LineIcon(icon, Style.TEXT, 1.6f)); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                    setPadding(dp(15), dp(15), dp(15), dp(15))
                    background = Style.button(android.graphics.Color.TRANSPARENT, dp(28).toFloat())
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(56), dp(56)))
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
                setPadding(dp(8), dp(12), dp(8), dp(12)); minimumHeight = dp(68)
                isClickable = true; setOnClickListener { action() }; Feel.press(this, 0.98f)
                background = Style.button(android.graphics.Color.TRANSPARENT, dp(Style.R_CARD).toFloat())
                addView(android.widget.ImageView(this@MainActivity).apply {
                    setImageDrawable(LineIcon(icon, when { warn -> Style.AMBER; accent -> Style.PRIMARY; else -> Style.TEXT2 }))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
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
                addView(TextView(this@MainActivity).apply { text = "›"; textSize = 20f; setTextColor(Style.TEXT2); alpha = 0.6f; setPadding(dp(8), 0, 0, 0) })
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
        val fault = faultBox()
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

    /** Weather is switched on but has no place to look up: it would silently never be told. */
    private fun needsTown() = prefs.greetingEnabled && prefs.weatherEnabled && prefs.weatherLat.isNaN() &&
        checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED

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
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        val dialog = AlertDialog.Builder(this).setTitle("Where's my car?").setView(box)
            .setNegativeButton("Close", null).create()
        box.addView(TextView(this).apply { text = msg; textSize = 14f; setPadding(0, 0, 0, dp(8)) })
        items.forEach { (label, action) ->
            box.addView(TextView(this).apply {
                text = label; textSize = 16f; Ui.link(this); setPadding(0, dp(12), 0, dp(12))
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
    private fun pickDocument(intent: Intent, req: Int) {
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, req)
        } catch (e: android.content.ActivityNotFoundException) {
            toast("No file app found on this phone")
        }
    }

    private fun pickCarPhoto() {
        @Suppress("DEPRECATION")
        pickDocument(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "image/*"
        }, REQ_CAR_PHOTO)
    }


    /** Title row for a sub-page with a back arrow. */
    /** The page's header: the home icon grown up - back, icon, name and the same state line as on Home. */
    private fun pageHeader(back: Page = Page.HOME, icon: LineIcon.Kind? = null, state: String? = null) {
        group = null
        val f = HomeFeatures.forPage(page.name) ?: icon?.let { Feature("", FeatureGroup.CAR, page.title, it, emptyList()) }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(12))
            // Back as a plain chevron, then the title - no icon box (the icon is on the home list already).
            addView(android.widget.ImageView(this@MainActivity).apply {
                setImageDrawable(LineIcon(LineIcon.Kind.CHEVRON, Style.TEXT)); rotation = 180f
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = Style.button(Color.TRANSPARENT, dp(24).toFloat())
                contentDescription = "Back"; setOnClickListener { go(back, back = true) }
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(4) })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply { text = page.title; Ui.title(this, 24f) })
                if (f != null) addView(TextView(this@MainActivity).apply {
                    text = state ?: featureState(f.id); textSize = 13f; setTextColor(Style.TEXT2)
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        })
    }


    /** Menu row: title + short subtitle, opens something when tapped. */
    private fun navRow(title: String, subtitle: String, highlight: Boolean = false, warn: Boolean = false, onClick: () -> Unit) =
        (if (highlight || warn) ::addCard else ::addRow)(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = if (highlight || warn) Style.button(if (highlight) Style.HIGHLIGHT else Style.WARN_BG, dp(Style.R_CARD).toFloat())
                else Style.button(Color.TRANSPARENT, 0f)
            setPadding(dp(16), dp(14), dp(14), dp(14))
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also {
                it.topMargin = dp(8); layoutParams = it
            }
            isClickable = true
            setOnClickListener { onClick() }
            Feel.press(this, 0.98f)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@MainActivity).apply {
                    text = title; textSize = 16f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT)
                })
                addView(TextView(this@MainActivity).apply {
                    text = subtitle; textSize = 13f; setTextColor(Style.TEXT2); setPadding(0, dp(2), 0, 0)
                })
            })
            addView(Ui.icon(this@MainActivity, LineIcon.Kind.CHEVRON, 16).apply { alpha = 0.6f }, LinearLayout.LayoutParams(dp(16), dp(16)))
        })

    /** Half-width button for the home screen's quick actions. */
    private fun quickBtn(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; textSize = 15f; Ui.secondary(this)
        setPadding(dp(12), dp(14), dp(12), dp(14))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, dp(6), dp(6), 0)
        }
        setOnClickListener { onClick() }
        Feel.press(this)
    }

    // ---------------------------------------------------------------- greeting settings

    /**
     * A setting as a card: "Name: value" shows the name small on top and the value big underneath,
     * with the action as an accent word on the right. The whole card is the tap target.
     */
    private fun stepperLike(label: String, action: String, swatch: Style.Theme? = null, inUse: Boolean = false, onClick: () -> Unit) {
        val cut = label.indexOf(": ")
        val title = if (cut > 0) label.substring(0, cut) else label
        val value = if (cut > 0) label.substring(cut + 2) else ""
        addRow(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = Style.button(Color.TRANSPARENT, 0f)
            setPadding(dp(16), dp(12), dp(14), dp(12))
            minimumHeight = dp(56)
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also {
                it.topMargin = dp(8); layoutParams = it
            }
            isClickable = true
            contentDescription = "$label. $action"
            setOnClickListener { onClick() }
            Feel.press(this, 0.98f)
            if (swatch != null) addView(themeSwatch(swatch))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@MainActivity).apply {
                    text = title; textSize = if (value.isEmpty()) 15f else 13f
                    setTextColor(if (value.isEmpty()) Style.TEXT else Style.TEXT2)
                })
                if (value.isNotEmpty()) addView(TextView(this@MainActivity).apply {
                    text = value; textSize = 16f; setTextColor(Style.TEXT); typeface = Ui.MEDIUM
                    setPadding(0, dp(2), 0, 0)
                })
            })
            // "In use" is a state, not an action: a grey word with a check in the theme colour.
            val actionView: View = if (inUse) LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(4), dp(8))
                addView(Ui.icon(this@MainActivity, LineIcon.Kind.CHECK, 16, Style.PRIMARY),
                    LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(6) })
                addView(TextView(this@MainActivity).apply { text = action; textSize = 14f; setTextColor(Style.TEXT2); typeface = Ui.MEDIUM })
            } else TextView(this@MainActivity).apply {
                text = action; textSize = 14f; Ui.link(this); setPadding(dp(12), dp(8), dp(4), dp(8))
            }
            addView(actionView)
        })
    }

    /** A small preview of a theme: its background with a button colour and the accent on it. */
    private fun themeSwatch(t: Style.Theme) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(t.bg); cornerRadius = dp(10).toFloat(); setStroke(dp(1), t.surface2)
        }
        setPadding(dp(6), dp(6), dp(6), dp(6))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(View(this@MainActivity).apply { background = Style.rounded(t.surface2, dp(5).toFloat()) },
            LinearLayout.LayoutParams(dp(18), dp(28)).apply { marginEnd = dp(4) })
        addView(View(this@MainActivity).apply { background = Style.rounded(t.primary, dp(5).toFloat()) },
            LinearLayout.LayoutParams(dp(18), dp(28)))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { marginEnd = dp(14) }
    }

    /** Battery before each start: how long the car stood, adapter in or out, and the drain check. */
    private fun batterySection() {
        val events = prefs.batteryEvents
        header("Battery")
        val dutch = prefs.greetingDutch
        // The test that tells most: how far it dips while the starter turns.
        val cranks = com.daand.drivemusic.obd.CrankCheck.decode(prefs.crankLog)
        val dayFmt = java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault())
        cranks.takeLast(4).reversed().forEach { (day, v) ->
            statRow("Start " + dayFmt.format(java.util.Date(day * 86_400_000L)), "dipped to %.2f V · %s".format(java.util.Locale.ROOT, v, com.daand.drivemusic.obd.CrankCheck.verdict(v)))
        }
        text("Starting test: with the adapter connected before you start (ignition on, wait ~20-30 s; in winter the " +
            "voice says when it's ready, once a week), the app watches the voltage while the starter turns. " +
            "10.0 V or higher is good, 9.6-10.0 V tired, below 9.6 V replace it soon.")
        if (events.isEmpty()) return
        val fmt = java.text.SimpleDateFormat("EEE d MMM HH:mm", java.util.Locale.getDefault())
        events.takeLast(8).reversed().forEach { e ->
            statRow(fmt.format(java.util.Date(e.at)), "%.2f V · %s · %s".format(java.util.Locale.ROOT, e.volts,
                com.daand.drivemusic.obd.BatteryLog.parkedText(e.parkedMin, dutch), com.daand.drivemusic.obd.BatteryLog.adapterText(e.adapter, dutch)))
        }
        val c = com.daand.drivemusic.obd.BatteryLog.compare(events)
        text(when {
            c == null -> "Read with the ignition on before starting (lights and radio draw on it, so ~11.5-12.3 V is normal). " +
                "Answer the 'take the adapter out' reminder and after a few nights parked with it in and out, this shows whether it drains the battery."
            c.drainSuspected -> "After 12 h+ parked: %.2f V with the adapter left in vs %.2f V taken out - it looks like the adapter drains the battery. Take it out when parking for longer."
                .format(java.util.Locale.ROOT, c.leftIn, c.out)
            else -> "After 12 h+ parked: %.2f V with the adapter left in vs %.2f V taken out - no sign that it drains the battery."
                .format(java.util.Locale.ROOT, c.leftIn, c.out)
        })
        if (com.daand.drivemusic.obd.CarAlerts.batteryTrendWeak(prefs.batteryLog)) warnCard("The battery is getting weaker over the last days.")
    }

    /**
     * An amber card for something that needs attention. With an [action] it carries the fix itself, so a
     * warning never sits there without a way out of it.
     */
    private fun warnCard(msg: String, action: String? = null, onClick: (() -> Unit)? = null) =
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.rounded(Style.WARN_BG, dp(Style.R_CARD).toFloat())
            setPadding(dp(16), dp(12), dp(16), dp(12))
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also {
                it.topMargin = dp(8); layoutParams = it
            }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.TOP
                addView(Ui.icon(this@MainActivity, LineIcon.Kind.WARN, 20, Style.AMBER),
                    LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) })
                addView(TextView(this@MainActivity).apply {
                    text = msg; textSize = 14f; setTextColor(Style.TEXT); setLineSpacing(dp(2).toFloat(), 1f)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            })
            if (action != null && onClick != null) addView(Button(this@MainActivity).apply {
                text = action; isAllCaps = false; textSize = 14f; setTextColor(Style.ON_BRIGHT)
                background = Style.button(Style.AMBER, dp(12).toFloat()); stateListAnimator = null
                setPadding(dp(18), dp(10), dp(18), dp(10)); minHeight = dp(44)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(10) }
                Feel.press(this); setOnClickListener { onClick() }
            })
        })

    /** A numbered instruction: the step number in a bubble, the instruction beside it. */
    private fun stepRow(n: Int, instruction: String) = addRow(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.TOP
        background = null
        setPadding(dp(14), dp(12), dp(14), dp(12))
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also {
            it.topMargin = dp(8); layoutParams = it
        }
        addView(TextView(this@MainActivity).apply {
            text = "$n"; textSize = 14f; typeface = Ui.MEDIUM; gravity = android.view.Gravity.CENTER
            setTextColor(Style.TEXT); background = Style.rounded(Style.SURFACE2, dp(13).toFloat())
            val sz = dp(26); layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = dp(12) }
        })
        addView(TextView(this@MainActivity).apply {
            text = instruction; textSize = 14f; setTextColor(Style.TEXT); setLineSpacing(dp(2).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
    })

    /** Copy the car's own service reminder: km left, then time left (days, weeks or months). */
    private fun syncServiceWithCar() = askText("Service: km left", "What the dashboard shows, e.g. 3200", "", numeric = true) { kmIn ->
        val km = kmIn.filter { it.isDigit() || it == '-' }.toIntOrNull()
        if (km == null) { toast("Type the km the dashboard shows"); return@askText }
        askText("Service: time left", "e.g. 45 days or 2 months", "") { timeIn ->
            val days = com.daand.drivemusic.obd.CarAlerts.parseDays(timeIn)
            if (days == null) { toast("Type e.g. 45 days or 2 months"); return@askText }
            prefs.serviceSyncKm = km.coerceIn(-60_000, 60_000); prefs.serviceSyncDays = days
            prefs.serviceSyncAt = System.currentTimeMillis(); prefs.lastServiceReminder = 0L
            DriveLog.log("Setting changed: service synced with the dashboard ($km km, $days days)")
            render()
            // The ODO line under it (optional): the app keeps it up to date with your drives.
            askText("Odometer (ODO) - optional", "e.g. 168815 (leave empty to skip)", "", numeric = true) { odoIn ->
                val odo = odoIn.filter { it.isDigit() }.toIntOrNull()?.takeIf { it in 1..2_000_000 } ?: return@askText
                prefs.odoKm = odo; prefs.odoAt = System.currentTimeMillis()
                DriveLog.log("Setting changed: odometer synced with the dashboard")   // the reading itself isn't logged
                render()
            }
        }
    }

    /** A number input (comma or dot both fine); empty = 0. */
    private fun askNumber(title: String, hint: String, initial: Double, onOk: (Double) -> Unit) =
        askText(title, hint, if (initial > 0) "%.2f".format(java.util.Locale.ROOT, initial).trimEnd('0').trimEnd('.') else "", numeric = true) { input ->
            val v = input.replace(',', '.').trim().toDoubleOrNull() ?: 0.0
            onOk(v); render()
        }

    private fun pickServiceDate() {
        val c = java.util.Calendar.getInstance().apply { if (prefs.serviceDate > 0) timeInMillis = prefs.serviceDate }
        android.app.DatePickerDialog(this, { _, y, m, d ->
            prefs.serviceDate = java.util.Calendar.getInstance().apply { set(y, m, d, 12, 0) }.timeInMillis
            prefs.lastServiceReminder = 0L
            render()
        }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).apply {
            datePicker.maxDate = System.currentTimeMillis()
        }.show()
    }

    // ---------------------------------------------------------------- trips & costs

    /**
     * Fuel price for the cost per trip: looked up for the area you're in (ANWB's station database,
     * every Dutch fuel station, no account), with the price you type in as the fallback.
     */
    private fun fuelPriceSection() {
        val fuel = FuelPrices.Fuel.of(prefs.fuelType)
        switch("Look up the fuel price for my area", prefs.fuelPriceAuto) { on ->
            prefs.fuelPriceAuto = on
            DriveLog.log("Setting changed: automatic fuel price = $on")
            if (on) refreshFuelPrice("you turned automatic lookup on")
            render()
        }
        if (prefs.fuelPriceAuto) {
            val quoted = prefs.fuelPriceQuoted
            val at = prefs.fuelPriceQuoteAt
            when {
                quoted > 0 && System.currentTimeMillis() - at <= FuelPrices.USABLE_MS -> {
                    stepperLike("${fuel.en}: €%.3f per litre".format(java.util.Locale.ROOT, quoted), "Refresh") {
                        refreshFuelPrice("you tapped refresh")
                    }
                    if (prefs.fuelPriceQuoteSource.isNotEmpty()) text(prefs.fuelPriceQuoteSource + " · " + ageText(at))
                }
                fuelPriceFetching -> button("Looking up the price around you...", enabled = false) { }
                quoted > 0 -> {
                    stepperLike("${fuel.en}: €%.3f (out of date)".format(java.util.Locale.ROOT, quoted), "Refresh") {
                        refreshFuelPrice("you tapped refresh")
                    }
                    text("Older than a week: costs use the price you typed in until this is refreshed.")
                }
                else -> {
                    stepperLike("${fuel.en}: not looked up yet", "Look up") { refreshFuelPrice("you tapped look up") }
                    text("Needs your location (approximate is enough) and internet. The position is rounded to about a kilometre before it is sent.")
                }
            }
            stepperLike("Fuel: ${fuel.en}", "Change") {
                android.app.AlertDialog.Builder(this).setTitle("Which fuel does the car take?")
                    .setItems(FuelPrices.Fuel.values().map { it.en }.toTypedArray()) { _, i ->
                        prefs.fuelType = FuelPrices.Fuel.values()[i].code
                        prefs.fuelTypeSetByUser = true
                        refreshFuelPrice("you changed the fuel type"); render()
                    }.show()
            }
        }
        stepperLike(
            (if (prefs.fuelPriceAuto) "Price if the lookup fails: " else "Fuel price: ") +
                (if (prefs.fuelPrice > 0) "€%.2f per litre".format(java.util.Locale.ROOT, prefs.fuelPrice) else "not set"),
            "Change",
        ) {
            askNumber("Fuel price per litre (€)", "e.g. 2.05 - leave empty to hide costs", prefs.fuelPrice) {
                // Say so when the number is out of range instead of quietly storing something else (tank
                // size already works that way) - a typo like "20" used to become €10 without a word.
                if (it < 0.0 || it > 10.0) toast("Enter a price between €0 and €10 per litre")
                else { prefs.fuelPrice = it; render() }
            }
        }
    }

    private fun ageText(at: Long): String {
        val mins = ((System.currentTimeMillis() - at) / 60_000L).coerceAtLeast(0)
        return when {
            mins < 2 -> if (prefs.greetingDutch) "net opgehaald" else "just fetched"
            mins < 60 -> if (prefs.greetingDutch) "$mins min geleden" else "$mins min ago"
            mins < 48 * 60 -> if (prefs.greetingDutch) "${mins / 60} u geleden" else "${mins / 60} h ago"
            else -> if (prefs.greetingDutch) "${mins / (24 * 60)} dagen geleden" else "${mins / (24 * 60)} days ago"
        }
    }

    /**
     * One request for the stations in a box around you, off the main thread. Called when the app opens
     * (at most every few hours) and when you tap Look up / Refresh.
     */
    private fun refreshFuelPrice(reason: String) {
        if (!prefs.fuelPriceAuto || fuelPriceFetching) return
        val fuel = FuelPrices.Fuel.of(prefs.fuelType)
        fuelPriceFetching = true
        // Why it happened: three lookups in half a minute in your log looked like a bug until the cause
        // (you tapping "refresh") was in the line as well.
        DriveLog.log("FUEL: looking up the price ($reason)")
        Thread({
            val here = com.daand.drivemusic.DriveUpdates.whereAreWe(this)
                ?: prefs.weatherLat.takeIf { !it.isNaN() }?.let { lat -> prefs.weatherLon.takeIf { !it.isNaN() }?.let { lon -> lat to lon } }
            val quote: FuelPrices.Quote? = if (here == null) {
                // Nothing was asked of the network, so this must not start the "don't try again" timer:
                // granting location (or one drive, which sets weatherLat) has to be enough on its own.
                DriveLog.log("FUEL: no position yet - keeping the manual price")
                null
            } else {
                // A real attempt: remembered even when it fails, so opening the app a minute later
                // doesn't hammer a server that just said no.
                prefs.fuelPriceTriedAt = System.currentTimeMillis()
                try {
                    FuelPrices.fetch(here.first, here.second, fuel)
                } catch (e: Throwable) {
                    // Throwable, not Exception: a huge answer can fail with an Error, and then the flag
                    // below would stay set and the page would say "looking up..." for the whole session.
                    DriveLog.log("FUEL: lookup failed (${e.javaClass.simpleName}: ${e.message})")
                    null
                }
            }
            runOnUiThread {
                fuelPriceFetching = false
                if (quote != null) {
                    prefs.fuelPriceQuoted = quote.euro
                    prefs.fuelPriceQuoteAt = System.currentTimeMillis()
                    prefs.fuelPriceQuoteSource = if (quote.national) {
                        // The station service had nothing, so this is the official country-wide figure:
                        // say so, or it looks like the price at the pump around the corner.
                        val month = FuelPrices.periodLabel(quote.nationalMonth ?: "", prefs.greetingDutch)
                        if (prefs.greetingDutch) "landelijk gemiddelde ($month)" else "national average ($month)"
                    } else {
                        listOfNotNull(
                            listOf(quote.nearestName, quote.nearestPlace).filter { it.isNotBlank() }.joinToString(", ").takeIf { it.isNotEmpty() },
                            "%.1f km".format(java.util.Locale.ROOT, quote.nearestKm),
                            if (prefs.greetingDutch) "mediaan van ${quote.stations} stations" else "median of ${quote.stations} stations",
                        ).joinToString("\u00A0· ")
                    }
                }
                if (!isDestroyed && page == Page.OBD) render()
            }
        }, "fuel-price").start()
    }

    private fun renderTrips() {
        pageHeader()
        val trips = com.daand.drivemusic.obd.TripHistory.load(this)
        if (trips.isEmpty()) {
            text("Your drives appear here once the OBD adapter is connected: distance, fuel, costs and a driving score.")
            if (!prefs.obdEnabled) {
                warnCard("Trips need the adapter: the car reports distance and fuel, and the app can't guess them.",
                    action = "Set up the adapter") { go(Page.OBD) }
            } else if (prefs.obdDevice.isBlank()) {
                warnCard("No adapter chosen yet, so no trips are being recorded.",
                    action = "Choose the adapter") { go(Page.OBD) }
            }
            return
        }
        val price = prefs.fuelPriceForCosts   // fetched for your area while it's fresh, else what you typed
        val now = System.currentTimeMillis()
        tripStatsHeader(trips, now)
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.DAY_OF_WEEK, cal.firstDayOfWeek)
        val weekStart = cal.timeInMillis
        val monthStart = java.util.Calendar.getInstance().apply { set(java.util.Calendar.DAY_OF_MONTH, 1); set(java.util.Calendar.HOUR_OF_DAY, 0) }.timeInMillis
        fun line(label: String, since: Long) {
            val t = com.daand.drivemusic.obd.TripHistory.totals(trips, since)
            if (t.trips == 0) return
            // Two deliberate lines: a narrow card can't fit five values, and wrapped at the separators
            // the break lands on a "·", which then dangles at the start of the next line.
            val distance = listOfNotNull(
                "%.0f km".format(java.util.Locale.ROOT, t.km),
                t.per100?.let { "%.1f L/100".format(java.util.Locale.ROOT, it) },
            ).joinToString(" · ")
            // Each drive is priced with the price from its own day, so the totals don't move when you
            // update the fuel price. Drives from before this was kept fall back to today's price.
            val cost = trips.filter { it.at >= since }.sumOf { it.cost(price) }
            val fuel = listOfNotNull(
                if (t.litres > 0) "%.1f L".format(java.util.Locale.ROOT, t.litres) else null,
                if (price > 0 && cost > 0) "€%.2f".format(java.util.Locale.ROOT, cost) else null,
                if (t.trips == 1) "1 trip" else "${t.trips} trips",
            ).joinToString(" · ")
            statRow(label, if (fuel.isEmpty()) distance else "$distance\n$fuel")
        }
        // Last month in a sentence (also said once in the first greeting of the month).
        run {
            val last = java.time.YearMonth.now().minusMonths(1)
            MonthlySummary.text(MonthlySummary.month(trips, last, price), MonthlySummary.month(trips, last.minusMonths(1), price), prefs.greetingDutch, false)
                ?.let { header("Last month"); text(it) }
        }
        header("Totals")
        line("This week", weekStart)
        line("This month", monthStart)
        line("All time", 0)
        if (price <= 0) text("Set the fuel price under Car data (OBD) → Your car to see costs.")

        // Fill-ups the adapter saw (the fuel level jumped between two drives).
        header("Fill-ups")
        val fills = com.daand.drivemusic.obd.FuelLog.decode(prefs.fuelLog)
        if (fills.isEmpty()) text("Seen by the adapter: when the fuel level is 10+ points higher at the start of a drive than " +
            "where the last one ended. After two fill-ups you'll see what the car really uses.")
        else {
            val real = com.daand.drivemusic.obd.FuelLog.consumption(fills, prefs.tankLitres, { a, b -> trips.filter { it.at in a until b }.sumOf { it.km } })
            real?.let { c ->
                statRow("Real consumption", "%.1f L/100 over %.0f km".format(java.util.Locale.ROOT, c.per100, c.km))
                com.daand.drivemusic.obd.FuelLog.costPerKm(c, price.takeIf { it > 0 } ?: fills.last().price)?.let {
                    statRow("Fuel per km", "€%.3f".format(java.util.Locale.ROOT, it))
                }
            } ?: text("After the next fill-up (and 100+ km in between) you'll see what the car really uses.")
            val fmt = java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault())
            fills.takeLast(5).reversed().forEach { f ->
                statRow(fmt.format(java.util.Date(f.at)), "%d%% → %d%% · ≈ %.0f L".format(java.util.Locale.ROOT, f.beforePct, f.afterPct, f.litres) +
                    if (f.price > 0) " · ≈ €%.0f".format(java.util.Locale.ROOT, f.cost) else "")
            }
        }
        header("Recent drives")
        val fmt = java.text.SimpleDateFormat("EEE d MMM, HH:mm", java.util.Locale.getDefault())
        for (t in trips.sortedBy { it.at }.takeLast(30).reversed()) {  // newest first
            statRow(fmt.format(java.util.Date(t.at)), com.daand.drivemusic.obd.TripNotice.text(t, price, prefs.greetingDutch, multiline = true) +
                if (t.codes.isNotEmpty()) "\n${t.codes.joinToString()}" else "")
        }
        button("Clear trip history", danger = true) {
            AlertDialog.Builder(this).setTitle("Clear all trips?").setMessage("Distance, fuel and costs for every drive - this can't be undone.")
                .setPositiveButton("Clear") { _, _ -> com.daand.drivemusic.obd.TripHistory.clear(this); render() }
                .setNegativeButton("Cancel", null).show()
        }
    }

    /** A label over a value, in a card - for the trips page. */
    /**
     * The live report as cards - one per group (Engine, Air & fuel, ...) with the label left and the value
     * right-aligned, instead of a wall of "Label: value" text. Lines that aren't "Label: value" stay text.
     */
    private fun liveReport(report: String) {
        var card: LinearLayout? = null
        for (raw in report.lines()) {
            val line = raw.trimEnd()
            if (line.isBlank()) { card = null; continue }
            val indented = line.startsWith(" ")
            val colon = line.indexOf(": ")
            if (!indented) {
                card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = Style.rounded(Style.SURFACE, dp(Style.R_CARD).toFloat())
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
                    addView(TextView(this@MainActivity).apply {
                        text = line.trim(); textSize = 13f; setTextColor(Style.TEXT2); typeface = Ui.MEDIUM
                        setPadding(0, 0, 0, dp(4))
                    })
                }
                root.addView(card)
                continue
            }
            val c = card ?: run { text(line.trim()); null } ?: continue
            if (colon < 0) { c.addView(TextView(this).apply { text = line.trim(); textSize = 14f; setTextColor(Style.TEXT) }); continue }
            val label = line.substring(0, colon).trim(); val value = line.substring(colon + 2).trim()
            if (value.length > 22) {
                // A long value (a fault code's meaning): label on top, value under it, not squeezed right.
                c.addView(TextView(this).apply { text = label; textSize = 15f; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; setPadding(0, dp(6), 0, 0) })
                c.addView(TextView(this).apply { text = value; textSize = 14f; setTextColor(Style.TEXT2); setPadding(0, dp(2), 0, dp(4)) })
                continue
            }
            c.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(5), 0, dp(5))
                addView(TextView(this@MainActivity).apply {
                    text = label; textSize = 15f; setTextColor(Style.TEXT2)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(this@MainActivity).apply {
                    text = value; textSize = 15f; setTextColor(Style.TEXT)
                    typeface = Ui.MEDIUM; gravity = android.view.Gravity.END
                    fontFeatureSettings = "tnum"
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            })
        }
    }

    /**
     * The top of the Trips page, like a car maker's stats screen: the driving score in a ring with this month's
     * km and consumption beside it, this week's drive days (and the streak), then km per month as bars.
     */
    private fun tripStatsHeader(trips: List<com.daand.drivemusic.obd.TripRecord>, now: Long) {
        val stats = com.daand.drivemusic.obd.TripStats
        val dutch = prefs.greetingDutch
        val monthStart = java.time.LocalDate.now().withDayOfMonth(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val month = com.daand.drivemusic.obd.TripHistory.totals(trips, monthStart)
        fun big(label: String, value: String, color: Int) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(6))
            addView(TextView(this@MainActivity).apply { text = label; textSize = 14f; setTextColor(Style.TEXT2) })
            addView(TextView(this@MainActivity).apply {
                text = value; textSize = 26f; setTextColor(color); fontFeatureSettings = Style.TABULAR
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
        }
        addCard(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(12), dp(4), dp(4))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
                addView(ScoreRingView(this@MainActivity).apply { value = stats.recentScore(trips, now) },
                    LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
                addView(TextView(this@MainActivity).apply {
                    text = if (dutch) "Rijstijl · 30 dagen" else "Driving score · 30 days"; textSize = 12f; setTextColor(Style.TEXT2)
                    gravity = android.view.Gravity.CENTER; setPadding(0, dp(6), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(20) })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(big(if (dutch) "Deze maand" else "This month", "%.0f km".format(java.util.Locale.ROOT, month.km), Style.GREEN))
                addView(big(if (dutch) "Verbruik" else "Consumption",
                    (month.per100 ?: com.daand.drivemusic.obd.TripHistory.typicalPer100(trips))?.let { "%.1f L/100".format(java.util.Locale.ROOT, it) } ?: "–",
                    Style.TEXT))
                addView(big(if (dutch) "Ritten" else "Drives", "${month.trips}", Style.TEXT))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        })
        val streak = stats.streak(trips, now)
        addCard(TextView(this).apply {
            text = when {
                streak >= 2 -> if (dutch) "$streak dagen op rij gereden" else "$streak-day streak"
                else -> if (dutch) "Deze week" else "This week"
            }
            textSize = 17f; setTextColor(Style.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(4), dp(22), dp(4), dp(10))
        })
        addCard(WeekDotsView(this).apply {
            days = stats.week(trips, now); today = java.time.LocalDate.now().dayOfWeek.value - 1; this.dutch = dutch
            contentDescription = (if (dutch) "Gereden deze week: " else "Driven this week: ") + days.count { it } + (if (dutch) " dagen" else " days")
        })
        val months = stats.months(trips, now)
        addCard(MonthBarsView(this).apply {
            scaleTop = stats.scaleTop(months.maxOf { it.second }); this.dutch = dutch; this.months = months
            setPadding(0, dp(12), 0, 0)
        })
    }

    private fun statRow(label: String, value: String) = addRow(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = null
        setPadding(dp(16), dp(12), dp(16), dp(12))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        addView(TextView(this@MainActivity).apply { text = label; textSize = 13f; setTextColor(Style.TEXT2) })
        addView(TextView(this@MainActivity).apply { text = value; textSize = 16f; setTextColor(Style.TEXT); setPadding(0, dp(2), 0, 0) })
    })

    /** A one-line question: the keyboard is up straight away, the text selected, and its Done key answers OK. */
    private fun askText(title: String, hint: String, initial: String, numeric: Boolean = false, onOk: (String) -> Unit) {
        val input = android.widget.EditText(this).apply {
            setText(initial); this.hint = hint; setSingleLine()
            if (numeric) inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setSelectAllOnFocus(true)
            setPadding(dp(16), dp(12), dp(16), dp(12))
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

    private fun askPronunciation() = askText(
        "How should the name sound?",
        "e.g. Mister Dik-hof (leave empty to use the name)",
        prefs.namePronunciation
    ) {
        prefs.namePronunciation = it
        render()
        playSample(null, automatic = prefs.voiceName.isBlank())
    }

    /** The real greeting (your style, voice, weather) - not counted as "greeted" for the next drive. */
    /** The optional premium butler voice (Microsoft Azure, free tier). */
    private fun premiumVoiceSection(dutch: Boolean) {
        header("Premium voice (free)")
        switch("Posh premium voice (Microsoft Azure)", prefs.cloudVoiceOn) {
            prefs.cloudVoiceOn = it
            DriveLog.log("Setting changed: premium voice = ${if (it) "on" else "off"}")
            render()
        }
        if (!prefs.cloudVoiceOn) {
            // The privacy point comes first: long texts fold to their first sentence.
            text("A much more natural voice from Microsoft - the spoken text (incl. your name and the weather) goes to " +
                "Microsoft. Free: Microsoft's free allowance is 500,000 characters a month; a greeting is ~300. Needs a " +
                "free Azure account and internet; without signal the phone voice speaks.")
            return
        }
        val key = prefs.azureKey
        stepperLike("Azure key: " + (if (key.isBlank()) "not set" else "••••" + key.takeLast(4)), if (key.isBlank()) "Paste" else "Change") {
            askText("Azure Speech key", "Key 1 from your Speech resource", "") { input ->
                val k = input.filter { it.isLetterOrDigit() }
                if (k.length < 20) { toast("That doesn't look like a key"); return@askText }
                prefs.azureKey = k
                DriveLog.log("Setting changed: premium voice key set")   // never the key itself
                render()
            }
        }
        stepperLike("Region: ${prefs.azureRegion}", "Change") {
            askText("Azure region", "As shown on your Speech resource, e.g. westeurope", prefs.azureRegion) { input ->
                val r = CloudVoice.region(input)
                if (r == null) toast("Type the region, e.g. westeurope") else { prefs.azureRegion = r; render() }
            }
        }
        stepperLike("Voice: " + (if (dutch) "Maarten (Dutch)" else CloudVoice.BRITISH_VOICES[CloudVoice.voiceFor(prefs, false)]), if (dutch) "" else "Choose") {
            if (dutch) return@stepperLike
            val ids = CloudVoice.BRITISH_VOICES.keys.toList()
            AlertDialog.Builder(this).setTitle("British voice")
                .setItems(ids.map { CloudVoice.BRITISH_VOICES[it] }.toTypedArray()) { _, i ->
                    prefs.azureVoice = ids[i]; render()
                    Greeter(this).speak(sampleButlerLine(), false) {}
                }.show()
        }
        button("Hear the premium voice") {
            toast("Speaking... turn up the media volume")
            Greeter(this).speak(if (dutch) "Goedemiddag, meneer. Alles staat voor u klaar." else sampleButlerLine(), dutch) {}
        }
        val used = CloudVoice.usedThisMonth(prefs)
        text("Free allowance this month: %,d of %,d characters used (about %d greetings left). At the limit the phone voice takes over until next month - it never costs anything."
            .format(java.util.Locale.ROOT, used, CloudVoice.MONTHLY_CAP, (CloudVoice.MONTHLY_CAP - used) / 400))
        if (key.isBlank()) text("Set up (5 minutes, free):\n" +
            "1. portal.azure.com → Create a resource → Speech (Azure AI services).\n" +
            "2. Pricing tier: Free F0 - the free tier can't be charged. Region: West Europe.\n" +
            "3. Open it → Keys and Endpoint → copy Key 1 → Paste above.")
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
        val rise = dp(28).toFloat()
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

    private fun sampleButlerLine() = "Good afternoon, sir. The car is warm, the music is ready, and the weather is behaving itself. Shall we?"

    private fun previewVoice() {
        if (Voice.speaking) { Voice.stop("you pressed stop"); refreshIfOn(Page.VOICE); return }
        stopVoiceSample()
        toast("Speaking... turn up the media volume")
        WelcomeAnnouncer.run(this, DriveMonitorService.instance?.currentSong(), recordAsGreeted = false) {
            refreshIfOn(Page.VOICE)
        }
    }

    /** Re-draw one page if that's the one on screen (used by callbacks that arrive later). */
    private fun refreshIfOn(which: Page) {
        if (!isDestroyed && page == which) render()
    }

    private fun pickEngine(engines: List<android.speech.tts.TextToSpeech.EngineInfo>) {
        val labels = listOf("Automatic (Google if installed)") + engines.map { it.label }
        AlertDialog.Builder(this)
            .setTitle("Voice engine")
            .setItems(labels.toTypedArray()) { _, i ->
                prefs.ttsEngine = if (i == 0) "" else engines[i - 1].name
                prefs.voiceName = ""  // voices belong to an engine
                DriveLog.log("Setting changed: voice engine = ${prefs.ttsEngine.ifBlank { "automatic" }}")
                releaseVoiceEngine()  // reload the voice list from the new engine
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askName() = askText("How should the voice call you?", "e.g. Mr. Smith", prefs.greetingName) {
        prefs.greetingName = it
        render()
    }

    private fun askBirthday() = askText("Your birthday (MM-DD)", "e.g. 04-27 - leave empty for none", prefs.birthday) { input ->
        val v = input.trim()
        if (v.isEmpty() || Regex("""^\d{2}-\d{2}$""").matches(v)) {
            prefs.birthday = v
            if (v.isNotEmpty()) toast("A birthday greeting will play on $v")
            render()
        } else toast("Please use MM-DD, e.g. 04-27")
    }

    private fun askCity() = askText("Weather for which city?", "e.g. Utrecht", prefs.weatherPlace) { city ->
        if (city.isBlank()) return@askText
        Thread {
            val place = try { Weather.findPlace(city, prefs.greetingDutch) } catch (e: Exception) { null }
            runOnUiThread {
                if (place == null) toast("Couldn't find '$city'") else {
                    saveWeatherLocation(place.lat, place.lon, place.name)
                    toast("Weather location: ${place.name}")
                }
            }
        }.start()
    }

    private fun saveWeatherLocation(lat: Double, lon: Double, name: String) {
        prefs.weatherLat = Weather.round(lat)
        prefs.weatherLon = Weather.round(lon)
        prefs.weatherPlace = name
        DriveLog.log("Setting changed: weather location = ${name.ifBlank { "current location" }}")
        render()
    }

    private fun useMyLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
            return
        }
        val lm = getSystemService(android.location.LocationManager::class.java)
        val provider = if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(android.location.LocationManager.FUSED_PROVIDER))
            android.location.LocationManager.FUSED_PROVIDER else android.location.LocationManager.NETWORK_PROVIDER
        toast("Finding your location...")
        val onLocation = { loc: android.location.Location? ->
            val l = loc ?: lm.getLastKnownLocation(android.location.LocationManager.PASSIVE_PROVIDER)
            if (l == null) toast("Couldn't get your location - try 'Type a city'") else Thread {
                val name = try {
                    @Suppress("DEPRECATION")
                    android.location.Geocoder(this).getFromLocation(l.latitude, l.longitude, 1)?.firstOrNull()?.locality ?: ""
                } catch (e: Exception) { "" }
                runOnUiThread { saveWeatherLocation(l.latitude, l.longitude, name); toast("Weather location saved") }
            }.start()
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) lm.getCurrentLocation(provider, null, mainExecutor) { onLocation(it) }
            else onLocation(null)  // Android 10: last known location
        } catch (e: Exception) {
            toast("Location unavailable: ${e.message}")
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) useMyLocation()
            else toast("No problem - use 'Type a city' instead")
        } else if (requestCode == REQ_BT_OBD) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) { if (page == Page.OBD) chooseObdDevice() }
            else toast("Needed to talk to the OBD adapter")
            render()
        } else if (requestCode == REQ_PARKING) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) enableParking()
            else toast("Location wasn't allowed - parking spot can't be saved")
        } else render()
    }

    // ---------------------------------------------------------------- updates

    private fun checkForUpdate(silent: Boolean) {
        updateBusy = true
        if (!silent) { updateMessage = "Checking..."; render() }
        Thread {
            val (release, msg) = try {
                val r = Updater.checkForUpdate(this)
                r to (if (r == null) "You have the latest version" else "Version ${r.versionName} is available")
            } catch (e: Throwable) {
                // Throwable: an Error here would leave updateBusy set and the button saying "Checking..."
                // for the rest of the session.
                null to "Couldn't check for updates (${e.message ?: "no internet?"})"
            }
            runOnUiThread {
                updateBusy = false
                availableUpdate = release
                updateMessage = if (!silent || release != null) msg else ""
                if (!isFinishing && !isDestroyed) render()
            }
        }.start()
    }

    private fun installUpdate(r: Updater.Release) {
        if (!Updater.canInstall(this)) {
            toast("Allow 'Install unknown apps' for Bijrijder, then tap Install again")
            try { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
            catch (e: android.content.ActivityNotFoundException) { openAppSettings(packageName) }
            return
        }
        updateBusy = true
        updateMessage = "Downloading version ${r.versionName}..."
        render()
        DriveLog.log("UPDATE: downloading version ${r.versionName}")
        Thread {
            try {
                var lastShown = -10
                val apk = Updater.downloadAndVerify(this, r) { pct ->
                    if (pct >= lastShown + 10) {
                        lastShown = pct
                        runOnUiThread {
                            updateMessage = "Downloading version ${r.versionName}... $pct%"
                            // Only the Updates page shows it: don't rebuild whatever other page is open.
                            if (page == Page.UPDATES && !isFinishing && !isDestroyed) render()
                        }
                    }
                }
                DriveLog.log("UPDATE: download verified (checksum + signature OK)")
                // Mid-drive the restart stops the music: the monitor puts it back on when it comes back.
                if (DriveMonitorService.instance?.inDrive == true) prefs.updateMidDriveAt = System.currentTimeMillis()
                Updater.install(this, apk)
                runOnUiThread {
                    updateBusy = false; updateMessage = "Verified - confirm the update on the next screen"
                    if (!isFinishing && !isDestroyed) render()
                }
            } catch (e: Throwable) {
                // Throwable, not Exception: an Error while unpacking a big file would leave updateBusy
                // set, and the Updates page would say "Downloading..." until the app was restarted.
                DriveLog.log("UPDATE: failed - ${e.javaClass.simpleName}: ${e.message}")
                runOnUiThread {
                    updateBusy = false; updateMessage = e.message ?: "something went wrong"
                    if (!isFinishing && !isDestroyed) render()
                }
            }
        }.start()
    }

    // ---------------------------------------------------------------- helpers

    private fun pickTheme() {
        val ids = Style.THEMES.keys.toList()
        AlertDialog.Builder(this)
            .setTitle("Theme")
            .setItems(Style.THEMES.values.toTypedArray()) { _, i ->
                prefs.theme = ids[i]
                Style.apply(prefs.theme)
                recreate()  // redraw everything, including the status bar colours
            }
            .show()
    }

    private fun pickMusicApp() {
        val candidates = MusicApps.youtubeMusicCandidates(this)
        val others = MusicApps.launchableApps(this).filter { a -> candidates.none { it.pkg == a.pkg } }
        val all = candidates + others
        val labels = all.map { (if (it in candidates) "★ " else "") + "${it.label}\n${it.pkg}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Which app plays your music?")
            .setItems(labels) { _, i ->
                prefs.musicPackage = all[i].pkg
                DriveLog.log("Setting changed: music app = ${all[i].pkg}")
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun hasNotificationAccess() =
        NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    private fun openAppSettings(pkg: String) {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun title(s: String) = root.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 0, 0, dp(6))
        addView(TextView(this@MainActivity).apply { text = s; Ui.title(this, 30f) })
    })

    /** A section heading; the rows after it go into a new card. */
    private fun header(s: String) {
        group = null
        root.addView(TextView(this).apply {
            // Quiet, in sentence case, like a car maker's app (no shouting capitals).
            text = s.replaceFirstChar { it.uppercase() }; textSize = 15f; typeface = Ui.MEDIUM
            setTextColor(Style.TEXT2)
            setPadding(dp(4), dp(22), 0, dp(6))
        })
    }

    /** The section card rows are going into: a new one starts after a heading or any other view. */
    private var group: LinearLayout? = null

    private fun openGroup(): LinearLayout? = group?.takeIf { root.childCount > 0 && root.getChildAt(root.childCount - 1) === it }

    /** Adds a row to the current section card (rows inside one card, thin lines between them). */
    private fun addRow(v: View) {
        val g = openGroup() ?: LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.rounded(Style.SURFACE, dp(Style.R_CARD + 2).toFloat()); clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(6) }
            root.addView(this); group = this
        }
        if (g.childCount > 0) g.addView(View(this).apply { setBackgroundColor(Style.BG) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(14) })
        g.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    /** A view that stands on its own (a warning, a big button): closes the current card. */
    private fun addCard(v: View) { group = null; root.addView(v) }


    /**
     * Explanation text. Inside a card it becomes the card's footnote; long ones fold to their first
     * sentence + "More ›" (tap to read it all, tap again to fold).
     */
    private fun text(s: String) {
        val inCard = openGroup() != null
        // The Help page is there to be read: nothing folds there.
        val short = if (page == Page.HELP) null else TextFold.short(s)
        fun shown(folded: Boolean): CharSequence {
            if (short == null) return s
            val tail = if (folded) "  More ›" else "  Less ‹"
            return android.text.SpannableStringBuilder(if (folded) short else s).append(tail).apply {
                setSpan(android.text.style.ForegroundColorSpan(Style.TEXT), length - tail.length, length, 0)
                setSpan(android.text.style.TypefaceSpan("sans-serif-medium"), length - tail.length, length, 0)
            }
        }
        val tv = TextView(this).apply {
            text = shown(true); setTextColor(Style.TEXT2); setLineSpacing(dp(3).toFloat(), 1f)
            textSize = if (inCard) 13f else 14f
            if (inCard) setPadding(dp(14), dp(10), dp(14), dp(12)) else setPadding(dp(4), dp(6), dp(4), dp(8))
            if (short != null) {
                var folded = true
                minHeight = dp(44)
                setOnClickListener { folded = !folded; text = shown(folded) }
            }
        }
        if (inCard) addRow(tv) else root.addView(tv)
    }


    /**
     * The page's main action (accent / danger) is a big button of its own; any other button is a
     * "label ›" row in the current card.
     */
    private fun button(label: String, accent: Boolean = false, danger: Boolean = false, enabled: Boolean = true,
                       onClick: () -> Unit) {
        if (!accent && !danger) {
            addRow(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                background = Style.button(Color.TRANSPARENT, 0f)
                setPadding(dp(16), dp(12), dp(14), dp(12)); minimumHeight = dp(52)
                isEnabled = enabled; if (!enabled) alpha = 0.55f
                isClickable = true; contentDescription = label
                setOnClickListener { if (enabled) onClick() }
                Feel.press(this, 0.98f)
                addView(TextView(this@MainActivity).apply { text = label; textSize = 15f; setTextColor(Style.TEXT) },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(Ui.icon(this@MainActivity, LineIcon.Kind.CHEVRON, 16).apply { alpha = 0.6f }, LinearLayout.LayoutParams(dp(16), dp(16)))
            })
            return
        }
        addCard(Button(this).apply {
            text = label; textSize = 16f
            isEnabled = enabled; if (!enabled) alpha = 0.55f
            if (danger) Ui.danger(this) else Ui.main(this)
            minHeight = dp(52)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            setOnClickListener { onClick() }
            Feel.press(this, 0.97f)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        })
    }


    private fun row(vararg views: View) = root.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, dp(4))
        views.forEach { addView(it) }
    })

    /** A value you nudge up/down: card with the name on the left and compact round − value + on the right. */
    private fun stepper(label: String, value: String, minus: () -> Unit, plus: () -> Unit) {
        fun round(kind: LineIcon.Kind, desc: String, act: () -> Unit) = Ui.icon(this, kind, 18, Style.TEXT).apply {
            background = Style.button(Style.SURFACE2, dp(22).toFloat())
            setPadding(dp(13), dp(13), dp(13), dp(13))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            isClickable = true; contentDescription = "$desc $label"
            setOnClickListener { act(); render() }
            Feel.press(this, 0.9f)
        }
        addRow(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = null
            setPadding(dp(16), dp(8), dp(10), dp(8))
            minimumHeight = dp(60)
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also {
                it.topMargin = dp(8); layoutParams = it
            }
            addView(TextView(this@MainActivity).apply {
                text = label; textSize = 15f; setTextColor(Style.TEXT)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(round(LineIcon.Kind.MINUS, "Less", minus))
            addView(TextView(this@MainActivity).apply {
                text = value; textSize = 16f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT)
                gravity = android.view.Gravity.CENTER; maxLines = 1; fontFeatureSettings = Style.TABULAR
                minWidth = dp(64); setPadding(dp(6), 0, dp(6), 0)
            })
            addView(round(LineIcon.Kind.PLUS, "More", plus))
        })
    }

    private fun check(label: String, help: String, ok: Boolean, action: String, onClick: () -> Unit) {
        addRow(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.TOP
            background = null
            setPadding(dp(14), dp(12), dp(14), dp(12))
            (LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)).also {
                it.topMargin = dp(8); layoutParams = it
            }
            addView(Ui.icon(this@MainActivity, if (ok) LineIcon.Kind.CHECK else LineIcon.Kind.WARN, 26, Color.WHITE).apply {
                setPadding(dp(6), dp(6), dp(6), dp(6))
                background = Style.rounded(if (ok) Style.GREEN else Style.AMBER, dp(13).toFloat())
                val sz = dp(26); layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = dp(12) }
            })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@MainActivity).apply {
                    text = label; textSize = 15f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT)
                })
                addView(TextView(this@MainActivity).apply {
                    text = help; textSize = 13f; setTextColor(Style.TEXT2); setLineSpacing(dp(2).toFloat(), 1f)
                    setPadding(0, dp(2), 0, 0)
                })
                // The fix button sits under the text, so the title gets the full width.
                if (!ok) addView(Button(this@MainActivity).apply {
                    text = action; textSize = 14f; Ui.secondary(this)
                    setPadding(dp(18), dp(10), dp(18), dp(10)); minHeight = dp(44)
                    Feel.press(this)
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
                    setOnClickListener { onClick() }
                })
            })
        })
    }

    private fun switch(label: String, value: Boolean, onChange: (Boolean) -> Unit) = addRow(Switch(this).apply {
        text = label; textSize = 15f; isChecked = value; setTextColor(Style.TEXT)
        background = null
        setPadding(dp(14), dp(14), dp(14), dp(14))
        Ui.switch(this)
        (LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)).also {
            it.topMargin = dp(8); layoutParams = it
        }
        setOnCheckedChangeListener { sw, v ->
            sw.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            onChange(v); DriveLog.log("Setting changed: $label = $v")
        }
    })

    companion object {
        private const val ENTER = 1
        private const val BACK = 2
        private const val REQ_LOCATION = 3
        private const val REQ_ROAD_GPS = 41
        private const val REQ_PARKING = 14
        private const val REQ_BT_OBD = 15
        private const val REQ_EXPORT = 10
        private const val REQ_IMPORT = 11
        private const val REQ_CAR_PHOTO = 13
        private const val REQ_CONTACT = 31
        private const val REQ_CALL = 32
        private const val REQ_COMPANION = 33
        /** Utterance id for a voice sample on the Voice page. */
        private const val SAMPLE_ID = "sample"
        /** Key for the "Automatic" row (it has no voice name of its own). */
        private const val AUTO_SAMPLE = "auto"
    }

    private fun openEqualizer() {
        val i = Intent(android.media.audiofx.AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
            putExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, 0)
            putExtra(android.media.audiofx.AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            putExtra(android.media.audiofx.AudioEffect.EXTRA_CONTENT_TYPE, android.media.audiofx.AudioEffect.CONTENT_TYPE_MUSIC)
        }
        if (i.resolveActivity(packageManager) != null) startActivity(i)
        else {
            toast("No system equalizer found - opening sound settings")
            try { startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) } catch (e: Exception) {}
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
