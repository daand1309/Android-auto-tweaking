package com.daand.drivemusic.ui.pages

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*
import com.daand.drivemusic.ui.Morph
import com.daand.drivemusic.ui.Sheet
import com.daand.drivemusic.ui.Stack

/**
 * Home: your car (photo card or the 3D car), the big Drive Mode button, what needs you, then every feature as a
 * list with a search box on top. The 5 s live redraw ([MainActivity]'s homeTick) asks it for [signature] and [updateHomeCar].
 */
@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class HomePage(host: PageHost) : SettingsPage(host) {

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val packageManager get() = ctx.packageManager
    private val scroll get() = host.scroll

    /** The keyboard came up: keep the search box in view. */
    fun keyboardOpened() {
        if (searchField?.hasFocus() == true) { scroll.removeCallbacks(searchToTop); scroll.post(searchToTop) }
    }

    /** Re-draw Home if it's the page on screen (used by callbacks that arrive later). */
    private fun refreshIfOn(which: Page) {
        if (!ctx.isDestroyed && host.page == which) host.refresh()
    }

    /** Leaving Home: the search box is gone. */
    fun leaveHome() { searchField = null }

    override fun onDestroy() = handler.removeCallbacksAndMessages(null)   // nothing scheduled may run on a closed screen

    override fun onPermission(req: Int, granted: Boolean): Boolean {
        if (req != MainActivity.REQ_PARKING) return false
        if (granted) enableParking() else host.toast("Location wasn't allowed - parking spot can't be saved")
        return true
    }

    /** What's typed in the home search box ("" = show the grid). Kept across redraws. */
    var query = ""

    /**
     * Home: your car (photo card), the big Drive Mode button, what needs you, then everything else as
     * icons - built from [HomeFeatures] so a new feature is one entry there - with a search box on top.
     */
    override fun render() {
        carCard()
        val needs = NeedsYou.items(needsState())
        if (needs.isNotEmpty()) needsCard(needs)
        val grid = Stack(ctx); val results = Stack(ctx)
        searchBox(grid, results)
        root.addView(results)
        root.addView(grid)
        into(grid) { featureGrid(NeedsYou.dotted(needs)) }
        showSearch(grid, results)
        carOffLine()
    }

    private fun needsState(): NeedsYou.State {
        val car = if (prefs.obdEnabled) com.daand.drivemusic.obd.ObdManager.live() else null
        return NeedsYou.State(
            musicAppMissing = !MusicApps.isInstalled(packageManager, prefs.musicPackage),
            setupStepsLeft = host.setupPage.setupItems().count { !it.ok && !it.label.contains("optional") },
            adapterQuestion = prefs.adapterPromptPending,
            updateVersion = host.updatesPage.availableUpdate?.versionName,
            faultCode = car?.codes?.firstOrNull(),
            fullScreenMissing = host.setupPage.fullScreenMissing(),
        )
    }

    /** One card for everything waiting for you; each line is one tap to fix it. */
    private fun needsCard(items: List<NeedsYou.Item>) {
        val card = Stack(ctx, lines = true).apply {
            background = Style.glass(dp(Style.R_GLASS).toFloat(), Style.WARN_BG); clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
            addView(TextView(ctx).apply {
                text = "Needs you"; textSize = 14f; typeface = Ui.MEDIUM; setTextColor(Style.AMBER); setPadding(dp(16), dp(12), dp(16), dp(2))
            })
        }
        fun line(text: String, action: () -> Unit) = line(text, end = chevron(), onClick = action).also { if (card.childCount == 1) it.setTag(R.id.no_line, true) }
        items.forEach { item ->
            when (item.kind) {
                NeedsYou.Kind.ADAPTER -> {
                    card.addView(TextView(ctx).apply {
                        text = item.text; textSize = 16f; setTextColor(Style.TEXT); setPadding(dp(16), dp(8), dp(16), dp(2)); setTag(R.id.no_line, true)
                    })
                    card.addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), 0, dp(10), dp(12)); setTag(R.id.no_line, true)
                        addView(quickBtn(if (prefs.greetingDutch) "Eruit gehaald" else "Taken out") {
                            com.daand.drivemusic.obd.AdapterReminder.answered(ctx, true); host.refresh()
                        })
                        addView(quickBtn(if (prefs.greetingDutch) "Laat zitten" else "Leave it in") {
                            com.daand.drivemusic.obd.AdapterReminder.answered(ctx, false); host.refresh()
                        })
                    })
                }
                NeedsYou.Kind.FULL_SCREEN -> card.addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(line(item.text) { host.setupPage.openFullScreenSetting() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(TextView(ctx).apply {
                        text = "Not now"; textSize = 14f; setTextColor(Style.QUIET); minHeight = dp(56); minWidth = dp(76)
                        gravity = android.view.Gravity.CENTER
                        setOnClickListener { prefs.fullScreenNagDismissed = true; host.refresh() }
                    })
                })
                NeedsYou.Kind.MUSIC_APP -> card.addView(line(item.text) { host.musicPage.pickMusicApp() })
                NeedsYou.Kind.SETUP -> card.addView(line(item.text) { host.go(Page.SETUP) })
                NeedsYou.Kind.FAULT -> card.addView(line(item.text) { host.go(Page.ISSUES) })
                NeedsYou.Kind.UPDATE -> card.addView(line(item.text) { host.go(Page.UPDATES) })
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
     * where the host.page doesn't get the keyboard's height): the box is near the top of the host.page anyway.
     */
    private val searchToTop = Runnable {
        val f = searchField ?: return@Runnable
        if (host.page == Page.HOME && f.isAttachedToWindow) scroll.smoothScrollTo(0, host.view.under(f))
    }

    /** The search box above the grid: typing swaps the grid for the matching pages. */
    private fun searchBox(grid: View, results: Stack) {
        root.addView(android.widget.EditText(ctx).apply {
            hint = "Search settings…"; setSingleLine(); textSize = 16f
            setTextColor(Style.TEXT); setHintTextColor(Style.QUIET)
            background = Style.glass(dp(28).toFloat())
            setCompoundDrawablesRelative(LineIcon(LineIcon.Kind.SEARCH, Style.SOFT).apply { setBounds(0, 0, dp(22), dp(22)) }, null, null, null); compoundDrawablePadding = dp(12)
            setPadding(dp(18), dp(12), dp(20), dp(12)); minHeight = dp(56)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) }
            setText(query)
            // Typing a search: put the box at the top of the screen, so the results show under it and
            // above the keyboard.
            searchField = this
            val toTop = { scroll.removeCallbacks(searchToTop); scroll.postDelayed(searchToTop, 250) }
            setOnFocusChangeListener { _, has -> if (has) toTop() }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    query = e?.toString() ?: ""
                    showSearch(grid, results)
                    toTop()
                }
            })
        })
    }

    private fun showSearch(grid: View, results: Stack) {
        results.removeAllViews()
        grid.visibility = if (query.isBlank()) View.VISIBLE else View.GONE
        results.visibility = if (query.isBlank()) View.GONE else View.VISIBLE
        if (query.isBlank()) return
        val found = HomeFeatures.search(query)
        into(results) {
            if (found.isEmpty()) text("Nothing found for \u201C${query.trim()}\u201D")
            found.forEach { featureRow(it, false) }
        }
    }

    /** Every feature as a list, a card per group: its icon, its name, what it says now. */
    private fun featureGrid(dots: Set<String>) = HomeFeatures.byGroup().forEach { (group, list) ->
        header(group.en)
        list.forEach { featureRow(it, it.id in dots) }
    }

    /** [dot]: it wants you. */
    private fun featureRow(f: Feature, dot: Boolean) = navRow(f.title, featureState(f.id), f.icon, key = "feature ${f.id}", dot = dot) { openFeature(f.id) }

    /** What a grid icon / search result opens. */
    private fun openFeature(id: String) {
        val section = HomeFeatures.all.firstOrNull { it.id == id }?.let { HomeFeatures.sectionFor(query, it) }
        query = ""
        if (section != null && id == "car_data") { host.go(Page.OBD, section = section); return }
        if (section != null && id == "voice") { host.go(Page.VOICE, section = section); return }
        when (id) {
            "music" -> host.go(Page.MUSIC)
            "greeting" -> host.go(Page.GREETING)
            "voice" -> host.go(Page.VOICE)
            "drive_mode" -> host.go(Page.DRIVE_MODE)
            "car_data" -> host.go(Page.OBD)
            "car_stats" -> host.go(Page.STATS)
            "trips" -> host.go(Page.TRIPS)
            "service" -> host.go(Page.SERVICE)
            "car_screen" -> host.go(Page.CAR)
            "themes" -> host.go(Page.THEMES)
            "setup" -> host.go(Page.SETUP)
            "updates" -> host.go(Page.UPDATES)
            "backup" -> host.go(Page.BACKUP)
            "logs" -> ctx.startActivity(Intent(ctx, LogActivity::class.java))
            "diagnostics" -> ctx.startActivity(Intent(ctx, DiagnosticsActivity::class.java))
            "help" -> host.go(Page.HELP)
        }
    }

    /** The one-line state under an icon, so you often don't need to open it. */
    fun featureState(id: String): String = when (id) {
        "music" -> MusicApps.label(ctx, prefs.musicPackage)
        "greeting" -> if (prefs.greetingEnabled) "On" else "Off"
        "voice" -> if (prefs.butler) "Butler" else "Sassy"
        "drive_mode" -> if (prefs.autoOpenDriveMode) "Opens by itself" else "Manual"
        "car_data" -> if (prefs.obdEnabled) "On · ${prefs.obdDeviceName.ifBlank { "no adapter" }}" else "Off"
        "car_stats" -> com.daand.drivemusic.obd.ObdManager.live()?.takeIf { com.daand.drivemusic.obd.LastReading.worthKeeping(it) }?.let { "Live" }
            ?: com.daand.drivemusic.obd.LastReading.load(ctx)?.let { com.daand.drivemusic.obd.LastReading.ago(System.currentTimeMillis() - it.snapshot.at) }
            ?: if (prefs.obdEnabled) "After a drive" else "Needs the adapter"
        "trips" -> if (!prefs.obdEnabled) "Needs the adapter"
            else com.daand.drivemusic.obd.TripHistory.load(ctx).size.let { if (it == 1) "1 trip" else "$it trips" }
        "service" -> serviceStateText()
        "car_screen" -> "Android Auto"
        "themes" -> Style.theme(prefs.theme).name
        "setup" -> host.setupPage.setupItems().count { !it.ok && !it.label.contains("optional") }.let { if (it == 0) "All done" else "$it left" }
        "updates" -> "Version ${packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"}"
        "backup" -> "Save / restore"
        "logs" -> "Your drives"
        "help" -> "Tips & privacy"
        else -> ""
    }

    private fun serviceStateText(): String {
        if (!prefs.serviceReminderOn) return "Off"
        val synced = prefs.serviceSyncAt > 0 && prefs.serviceSyncAt >= prefs.serviceDate
        if (!synced) return if (prefs.serviceDate > 0) "By date" else "Not set"
        val trips = com.daand.drivemusic.obd.TripHistory.load(ctx)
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

    /** Everything the home screen shows that can change on its own (the rest changes via taps / resume). */
    fun signature(): String {
        val svc = DriveMonitorService.instance
        val weatherFresh = System.currentTimeMillis() - prefs.lastWeatherAt < 3 * 60 * 60 * 1000L
        return listOf(svc != null, prefs.lastCarState, svc?.currentSong(), if (RadioPlayer.on) RadioPlayer.station?.name else null, svc?.currentArt()?.let { System.identityHashCode(it) },
            prefs.lastWeatherSummary, weatherFresh,
            prefs.lastDrive, prefs.parkedSpot, host.updatesPage.availableUpdate?.versionName,
            // The adapter question and "the car is off": show up (and go away) without a manual refresh.
            prefs.adapterPromptPending, com.daand.drivemusic.obd.ObdManager.carOffForMs() / 60_000L,
            host.setupPage.fullScreenMissing(), Voice.speaking, MusicApps.isInstalled(packageManager, prefs.musicPackage),
            // Car data: rounded so the screen only redraws when the shown value changes.
            com.daand.drivemusic.obd.ObdManager.live()?.let { "${it.coolantC}|${it.volts?.let { v -> Math.round(v * 10) }}|${it.codes}" }).joinToString("|")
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
        val saved = if (prefs.obdEnabled) com.daand.drivemusic.obd.LastReading.load(ctx) else null
        val column = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val fuel = car?.fuelPct ?: saved?.snapshot?.fuelPct ?: prefs.lastFuelPct.takeIf { it in 0..100 }
        val range = car?.let { obd.rangeKm(it) } ?: saved?.rangeKm
        val weatherFresh = System.currentTimeMillis() - prefs.lastWeatherAt < 3 * 60 * 60 * 1000L
        val weather = if (weatherFresh && prefs.lastWeatherSummary.isNotBlank()) " · ${prefs.lastWeatherSummary}" else ""
        // Name and status, straight on the sky.
        val words = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(12), dp(8), 0)
            addView(TextView(ctx).apply {
                text = prefs.carName.ifBlank { "My car" }; textSize = 44f; typeface = Ui.MEDIUM; letterSpacing = -0.025f
                setTextColor(Style.TEXT); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; includeFontPadding = false
            })
            addView(TextView(ctx).apply {
                text = when {
                    svc == null -> "Setup needed"
                    driving -> "Driving" + obd.trip.km.let { km -> if (km >= 0.5) " · %.0f km so far".format(java.util.Locale.ROOT, km) else "" }
                    holding -> "Android Auto reconnecting…"
                    else -> "Parked$weather"
                }
                textSize = 16f; typeface = Ui.MEDIUM; setPadding(dp(1), dp(2), 0, 0); maxLines = 2;
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(if (svc == null || holding) Style.AMBER else Style.TEXT)
                if (driving || holding) Motion.pulse(this)
            })
        }

        // The car, big.
        val photo = IntroImage.load(ctx, IntroImage.HERO)
        val photoMenu = {
            Sheet(ctx, "Car photo")
                .item("Show the 3D car", icon = LineIcon.Kind.CAR) { prefs.preferOwnPhoto = false; prefs.showTurntable = true; host.refresh() }
                .item("Change photo", icon = LineIcon.Kind.REFRESH) { host.carPage.pickCarPhoto() }
                .item("Remove photo", icon = LineIcon.Kind.TRASH) { IntroImage.clear(ctx, IntroImage.HERO); host.refresh() }.show()
        }
        val top: View = if (photo != null && CarScreen.showOwnPhoto(true, prefs.preferOwnPhoto, prefs.showTurntable)) CarPhotoView(ctx, photo).apply {
            if (host.entering) Motion.settle(this)
            setOnClickListener { host.go(Page.STATS) }
            setOnLongClickListener { photoMenu(); true }
        } else if (prefs.showTurntable) homeCar().also { stage ->
            // Tap the car to drive: it carries straight on into Drive Mode (no separate button).
            stage.onTap = { openDriveMode() }
            stage.setOnLongClickListener {
                Sheet(ctx, "Car picture")
                    .item(if (photo != null) "Show my own photo" else "Use a photo of my own car", icon = LineIcon.Kind.PERSON) {
                        if (photo != null) { prefs.preferOwnPhoto = true; host.refresh() } else host.carPage.pickCarPhoto()
                    }
                    .item("Hide the turning car", icon = LineIcon.Kind.CLOSE) { prefs.showTurntable = false; host.refresh() }.show(); true
            }
            updateHomeCar()
        } else android.widget.FrameLayout(ctx).apply {
            minimumHeight = dp(180)
            addView(TextView(ctx).apply {
                text = "Add a photo of your car\nstays on your phone"; textSize = 13f; setTextColor(Style.TEXT)
                gravity = android.view.Gravity.CENTER; minHeight = dp(48)
                background = Style.button(Style.GLASS, dp(28).toFloat()); setPadding(dp(20), dp(8), dp(20), dp(8))
                setOnClickListener { host.carPage.pickCarPhoto() }
            }, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER).apply { topMargin = dp(28) })
        }
        (top.parent as? android.view.ViewGroup)?.removeView(top)
        // Back from Drive Mode: the kept car is still where the opening move left it.
        Motion.slot(top, R.id.motion_enter, null); top.translationX = 0f; top.translationY = 0f; top.scaleX = 1f; top.scaleY = 1f; top.alpha = 1f
        // Back from Drive Mode: the car carries on as it arrived (turned the same way, lamps as lit).
        val back = DriveCar3DView.toHome?.takeIf { it.fresh() }
        DriveCar3DView.toHome = null
        val hero = if (top is DriveCar3DView) android.widget.FrameLayout(ctx).apply {
            // The parked car in the world outside, up to the edges and behind the clock; the page begins at its foot.
            addView(top, -1, -1)
            words.setPadding(dp(24), dp(12), dp(24), dp(56)); words.tag = UNDER_CLOCK
            // White words over the bright haze by day.
            words.background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x4D0E1A30, 0x590E1A30, 0x000E1A30))
            addView(words, -1, -2)
            addView(TextView(ctx).apply {
                text = "Tap the car for Drive Mode"; textSize = 14f; setTextColor(Style.SOFT); gravity = android.view.Gravity.CENTER
                isClickable = true; setOnClickListener { openDriveMode() }
            }, android.widget.FrameLayout.LayoutParams(-1, dp(48), android.view.Gravity.BOTTOM))
            top.worldShown = 1f
            if (back != null) { top.takeOver(back); if (Motion.enabled) Motion.play(420, update = { top.worldShown = it }, end = { top.worldShown = 1f }) }
            val m = ctx.resources.displayMetrics
            addBleed(this, (m.heightPixels * if (m.widthPixels > m.heightPixels) 0.8f else 0.56f).toInt())
        } else null
        if (hero == null) { column.addView(words); column.addView(top) }
        returningFromDriveMode = back != null

        // Range and fuel, only once the car has shared one (the 2011 ASX may not report a level): no empty gauge.
        if (prefs.obdEnabled && (fuel != null || range != null)) column.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(8), 0)
            minimumHeight = dp(56)
            isClickable = true; setOnClickListener { host.go(Page.STATS) }; Feel.press(this, 0.98f)
            addView(Ui.icon(ctx, LineIcon.Kind.FUEL, color = Style.TEXT), LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(12) })
            fun word(t: String, sp: Float, c: Int) = TextView(ctx).apply { text = t; textSize = sp; typeface = Ui.MEDIUM; setTextColor(c); fontFeatureSettings = Style.TABULAR }
            val low = fuel?.let { FuelBarView.colorFor(it) } ?: Style.TEXT
            if (range != null) { addView(word("$range", 22f, Style.TEXT)); addView(word(" km", 17f, Style.SOFT)) }
            addView(FuelBarView(ctx).apply { pct = fuel; visibility = if (fuel == null) View.INVISIBLE else View.VISIBLE },
                LinearLayout.LayoutParams(0, dp(5), 1f).apply { setMargins(if (range != null) dp(14) else 0, 0, dp(14), 0) })
            if (fuel != null) addView(word("$fuel%", 17f, low))
        })

        // While driving: the song (cover + title on one line, full width), its controls on a line of
        // their own underneath - side by side, the three buttons squeezed the title to a letter or two.
        val radio = if (RadioPlayer.on) RadioPlayer.station?.name else null
        val song = if (radio != null) GreetingText.Song(radio, "") else svc?.currentSong()
        if (driving) column.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.glass(dp(Style.R_GLASS).toFloat())
            setPadding(dp(12), dp(12), dp(12), dp(2))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(8), dp(4), dp(8), dp(8)) }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                isClickable = true; setOnClickListener { openMusicApp() }
                // The cover, as the music app gives it (nothing is downloaded).
                svc.currentArt()?.takeIf { radio == null }?.let { art ->
                    addView(android.widget.ImageView(ctx).apply {
                        setImageBitmap(art); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        background = Style.rounded(Style.GLASS, dp(12).toFloat()); clipToOutline = true
                        contentDescription = "Cover"
                    }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(10) })
                }
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(ctx).apply {
                        text = song?.title ?: "Nothing playing"; textSize = 14f; setTextColor(Style.TEXT)
                        typeface = Ui.MEDIUM; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    song?.artist?.takeIf { it.isNotBlank() }?.let { artist ->
                        addView(TextView(ctx).apply {
                            text = artist; textSize = 13f; setTextColor(Style.TEXT2); maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                    }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                listOf(Triple(LineIcon.Kind.PREV, "Previous") { svc.skipPrevious() }, Triple(LineIcon.Kind.PLAY, "Play or pause") { svc.playPause() },
                    Triple(LineIcon.Kind.NEXT, "Next") { svc.skipNext() }).forEach { (icon, name, act) ->
                    addView(android.widget.ImageView(ctx).apply {
                        setImageDrawable(LineIcon(icon, Style.TEXT)); setPadding(0, dp(14), 0, dp(14))
                        background = Style.button(android.graphics.Color.TRANSPARENT, dp(28).toFloat())
                        contentDescription = name
                        setOnClickListener { act(); handler.postDelayed({ refreshIfOn(Page.HOME) }, 600) }
                    }, LinearLayout.LayoutParams(0, dp(56), 1f))
                }
            })
        })

        // Round quick buttons, like a car app's: music, greeting, find the car, the car's numbers.
        column.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(12))
            (layoutParams ?: LinearLayout.LayoutParams(-1, -2)).let { layoutParams = (it as LinearLayout.LayoutParams).apply { setMargins(-dp(5), 0, -dp(5), 0) } }
            // Just the icon, no caption (TalkBack reads the name).
            fun round(icon: LineIcon.Kind, label: String, action: () -> Unit) = addView(android.widget.ImageView(ctx).apply {
                setImageDrawable(LineIcon(icon, Style.TEXT, 1.6f)); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                setPadding(0, dp(19), 0, dp(19)); background = Style.glass(dp(24).toFloat(), press = true)
                isClickable = true; contentDescription = label; setOnClickListener { action() }; Feel.press(this, 0.94f)
            }, LinearLayout.LayoutParams(0, dp(64), 1f).apply { setMargins(dp(5), 0, dp(5), 0) })
            round(LineIcon.Kind.PLAY, "Music") {
                if (svc == null) host.toast("Allow notification access first (Setup)")
                else { svc.startMusic("manual test button", requireCar = false); host.toast("Starting...") }
            }
            round(if (Voice.speaking) LineIcon.Kind.STOP else LineIcon.Kind.MIC, if (Voice.speaking) "Stop" else "Greeting") {
                if (Voice.speaking) Voice.stop("stop button on the home screen")
                else {
                    host.stopVoiceSample()   // a voice sample must not talk through the greeting
                    host.toast("Speaking...")
                    WelcomeAnnouncer.run(ctx, svc?.currentSong(), recordAsGreeted = false) { refreshIfOn(Page.HOME) }
                }
                refreshIfOn(Page.HOME)
            }
            round(LineIcon.Kind.PIN, "Find car") { whereIsMyCar() }
            round(LineIcon.Kind.CHART, "Stats") { host.go(Page.STATS) }
        })

        // One line per thing you check most, each with what it says right now.
        fun row(icon: LineIcon.Kind, title: String, sub: String, accent: Boolean = false, warn: Boolean = false, action: () -> Unit) =
            navRow(title, sub, icon, color = when { warn -> Style.AMBER; accent -> Style.PRIMARY; else -> Style.TEXT }, onClick = action)
        root.addView(column)
        // Drive Mode without the 3D car (switched off, or a photo instead): a row to open it.
        if (homeStage !is DriveCar3DView || !prefs.showTurntable || top !is DriveCar3DView)
            row(LineIcon.Kind.CAR, "Drive Mode", "Big buttons and live car data for the drive", accent = true) { openDriveMode() }
        if (prefs.obdEnabled) row(LineIcon.Kind.CHART, "Car stats", when {
            car != null && com.daand.drivemusic.obd.LastReading.worthKeeping(car) -> "Live" + CarScreen.volts(car.volts).let { if (it == "–") "" else " · $it" }
            saved != null -> com.daand.drivemusic.obd.LastReading.glance(saved).take(2).joinToString(" · ") { it.second.substringBefore(" (") } +
                " · " + com.daand.drivemusic.obd.LastReading.ago(System.currentTimeMillis() - saved.snapshot.at)
            else -> "After your next drive with the adapter"
        }) { host.go(Page.STATS) }
        val lastMins = Regex("""- (\d+) min""").find(prefs.lastDrive)?.groupValues?.get(1)
        row(LineIcon.Kind.CLOCK, "Last drive", when (lastMins) { null -> "No drives yet"; "0" -> "Under a minute"; else -> "$lastMins min" } +
            obd.trip.takeIf { !driving && it.km >= 0.1 }?.let { " · %.1f km".format(java.util.Locale.ROOT, it.km) }.orEmpty()) { lastDriveDetails() }
        val spot = Parking.spot(ctx)
        row(LineIcon.Kind.PIN, "Location", spot?.let { "Parked " + CarScreen.since(it.time, System.currentTimeMillis()) }
            ?: if (prefs.rememberParking) "Saved when you next park" else "Not remembered - tap to turn on") { whereIsMyCar() }
        val fault = host.issuesPage.faultBox()
        if (prefs.obdEnabled) row(LineIcon.Kind.WARN, "Faults", when (fault) { "None" -> "None"; "–" -> "Not read yet"; else -> fault },
            warn = fault != "None" && fault != "–") { host.go(Page.ISSUES) }
        row(LineIcon.Kind.WRENCH, "Service", serviceStateText()) { host.go(Page.SERVICE) }
        // Back from Drive Mode: the car is already in place; everything around it fades back in.
        if (returningFromDriveMode && Motion.enabled) {
            returningFromDriveMode = false
            (listOfNotNull(hero, openGroup()) + column).flatMap { Morph.parts(it) }.filter { it !== top }.forEach { v ->
                v.alpha = 0f; Motion.slot(v, R.id.motion_enter, Motion.play(320, 60, update = { v.alpha = it }))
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
        val intent = Intent(ctx, DriveModeActivity::class.java)
        val car = (homeStage as? DriveCar3DView)?.takeIf { it.isAttachedToWindow && it.isShown && host.page == Page.HOME }
        val rect = car?.imageOnScreen()
        if (!Motion.enabled || car == null || rect == null) { ctx.startActivity(intent); return }
        if (openingDriveMode) return
        openingDriveMode = true
        if (car.showRoad) Motion.play(180, update = { car.worldShown = 1f - it }, end = { car.worldShown = 0f })
        val column = car.parent as? android.view.ViewGroup
        (Morph.parts(root) + column?.let { Morph.parts(it) }.orEmpty()).filter { it !== car && it !== column }.forEach { v ->
            Motion.slot(v, R.id.motion_enter, Motion.play(180, update = { v.alpha = 1 - it }))
        }
        handler.postDelayed({
            openingDriveMode = false
            if (ctx.isFinishing || ctx.isDestroyed) return@postDelayed
            // Taken now (after the fade), so it's turned exactly as it is when Drive Mode draws it.
            DriveCar3DView.toDriveMode = car.handoffState(car.imageOnScreen() ?: rect)
            ctx.startActivity(intent.putExtra(DriveModeActivity.EXTRA_CAR_HANDOFF, true),
                android.app.ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle())
        }, 190)
    }

    /** The home screen's car, kept across redraws so it keeps turning where it was (and its lamps stay lit). */
    private var homeStage: CarStage? = null

    /** Other colours: the car is made again. */
    fun forgetCar() { homeStage = null }

    private fun homeCar(): CarStage = homeStage ?: (
        if (Car3DView.frameNames(ctx).size >= Car3D.MIN_FRAMES) DriveCar3DView(ctx).apply { atHome = true }
        else CarStage.create(ctx)
    ).also { homeStage = it }

    /** The home car's lamps and glow follow the car (powered = the adapter's live reading). */
    fun updateHomeCar() {
        val st = homeStage as? DriveCar3DView ?: return
        val obd = com.daand.drivemusic.obd.ObdManager
        val s = if (prefs.obdEnabled) obd.live() else null
        st.update(s, s?.let { obd.rangeKm(it) }, obd.engineResting(), prefs.greetingDutch)
    }

    private fun openMusicApp() {
        packageManager.getLaunchIntentForPackage(prefs.musicPackage)?.let { ctx.startActivity(it) } ?: host.toast("Music app not installed")
    }

    private fun lastDriveDetails() {
        Sheet(ctx, "Last drive")
            .text(prefs.lastDrive.replace(" - 0 min,", " - under a minute,").ifBlank { "No drives yet - connect to Android Auto and it shows up here." })
            .button("Open logs") { ctx.startActivity(Intent(ctx, LogActivity::class.java)) }
            .button("Close").show()
    }

    // ---------------------------------------------------------------- where's my car

    private fun whereIsMyCar() {
        val spot = Parking.spot(ctx)
        val tracker = Parking.trackerApp(ctx)
        val on = prefs.rememberParking && Parking.hasPermission(ctx) && Parking.hasBackgroundPermission(ctx)
        val msg = when {
            spot != null -> "Saved ${Parking.whenText(spot.time)} when Android Auto disconnected (±${spot.accuracyM.toInt()} m)."
            on -> "Your car's spot is saved the next time Android Auto disconnects."
            else -> "Turn this on and the app saves where you parked each time Android Auto disconnects. " +
                "The spot stays on your phone."
        } + if (tracker == null) "" else "\n\nYour tracker's live position is only visible in ${tracker.second} - it doesn't share it with other apps."
        val sheet = Sheet(ctx, "Where's my car?").text(msg)
        if (spot != null) sheet.item("Walk there in Maps", icon = LineIcon.Kind.NAV) {
            try { ctx.startActivity(Parking.mapsIntent(spot)) } catch (e: Exception) { host.toast("No maps app found") }
        }
        if (tracker != null) sheet.item("Open ${tracker.second} (tracker)", icon = LineIcon.Kind.PIN) { ctx.startActivity(tracker.first) }
        sheet.item(if (on) "Stop remembering where I park" else "Remember where I park", icon = if (on) LineIcon.Kind.CLOSE else LineIcon.Kind.STAR) {
            if (on) { prefs.rememberParking = false; DriveLog.log("Setting changed: remember parking = off"); host.refresh() }
            else enableParking()
        }
        sheet.show()
    }

    /** Fine location first, then "Allow all the time" (Android asks for those separately). */
    private fun enableParking() {
        when {
            !Parking.hasPermission(ctx) ->
                ctx.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), MainActivity.REQ_PARKING)
            !Parking.hasBackgroundPermission(ctx) ->
                Sheet(ctx, "One more step")
                    .text("The car disconnects while the app is in the background, so on the next screen choose " +
                        "\"Allow all the time\". The location is only read at that moment, and it stays on your phone.")
                    .button("Continue") { ctx.requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), MainActivity.REQ_PARKING) }
                    .button("Cancel").show()
            else -> {
                prefs.rememberParking = true
                DriveLog.log("Setting changed: remember parking = on")
                host.toast("I'll remember where you park")
                host.refresh()
            }
        }
    }
}
