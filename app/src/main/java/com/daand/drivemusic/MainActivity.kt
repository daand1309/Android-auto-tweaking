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
    override val updatesPage by lazy { made(UpdatesPage(this)) }
    override val statsPage by lazy { made(StatsPage(this)) }
    override val carPage by lazy { made(CarPage(this)) }
    private val driveModePage by lazy { made(DriveModePage(this)) }
    private val obdPage by lazy { made(ObdPage(this)) }
    private val greetingPage by lazy { made(GreetingPage(this)) }
    override val musicPage by lazy { made(MusicPage(this)) }
    private val homePage by lazy { made(HomePage(this)) }
    private val voicePage by lazy { made(VoicePage(this)) }
    override val tripsPage by lazy { made(TripsPage(this)) }
    override val setupPage by lazy { made(SetupPage(this)) }

    override lateinit var prefs: Prefs
    override lateinit var root: LinearLayout
    override lateinit var scroll: ScrollView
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
            if (ime > 0) homePage.keyboardOpened()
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
    override val entering: Boolean get() = animateNext == ENTER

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
            Page.HOME -> if (homePage.query.isNotBlank()) { homePage.query = ""; render() } else finish()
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
        if (page != Page.HOME) homePage.leaveHome()
        when (page) {
            Page.HOME -> { lastHomeSignature = homePage.signature(); homePage.render() }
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
            if (page == Page.HOME && homePage.query.isBlank()) {   // never redraw under someone typing a search
                homePage.updateHomeCar()
                val sig = homePage.signature()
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
            homePage.onPermission(requestCode, grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED)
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
        internal const val REQ_PARKING = 14
        internal const val REQ_BT_OBD = 15
        internal const val REQ_EXPORT = 10
        internal const val REQ_IMPORT = 11
        internal const val REQ_CAR_PHOTO = 13
        internal const val REQ_CONTACT = 31
        internal const val REQ_CALL = 32
        internal const val REQ_COMPANION = 33
    }

    override fun stopVoiceSample() = voicePage.stopVoiceSample()

    override fun featureState(id: String): String = homePage.featureState(id)

    override fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
