package com.daand.drivemusic.ui.pages

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*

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
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val results = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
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
            setupStepsLeft = host.setupPage.setupItems().count { !it.ok && !it.label.contains("optional") },
            adapterQuestion = prefs.adapterPromptPending,
            updateVersion = host.updatesPage.availableUpdate?.versionName,
            faultCode = car?.codes?.firstOrNull(),
            fullScreenMissing = host.setupPage.fullScreenMissing(),
        )
    }

    /** One card for everything waiting for you; each line is one tap to fix it. */
    private fun needsCard(items: List<NeedsYou.Item>) {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.rounded(Style.WARN_BG, dp(Style.R_CARD).toFloat())
            setPadding(dp(14), dp(10), dp(14), dp(6))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
            addView(TextView(ctx).apply {
                text = "Needs you"; textSize = 13f; typeface = Ui.MEDIUM; setTextColor(Style.AMBER)
            })
        }
        fun line(text: String, action: () -> Unit) = TextView(ctx).apply {
            this.text = "$text  ›"; textSize = 15f; setTextColor(Style.TEXT)
            minHeight = dp(56); gravity = android.view.Gravity.CENTER_VERTICAL
            isClickable = true; setOnClickListener { action() }; Feel.press(this, 0.98f)
        }
        items.forEach { item ->
            when (item.kind) {
                NeedsYou.Kind.ADAPTER -> {
                    card.addView(TextView(ctx).apply {
                        text = item.text; textSize = 15f; setTextColor(Style.TEXT); setPadding(0, dp(10), 0, dp(2))
                    })
                    card.addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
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
                        text = "Not now"; textSize = 13f; setTextColor(Style.TEXT2); minHeight = dp(56); minWidth = dp(64)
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
        if (host.page == Page.HOME && f.isAttachedToWindow) scroll.smoothScrollTo(0, (f.top - dp(8)).coerceAtLeast(0))
    }

    /** The search box above the grid: typing swaps the grid for the matching pages. */
    private fun searchBox(grid: LinearLayout, results: LinearLayout) {
        root.addView(android.widget.EditText(ctx).apply {
            hint = "Search settings…"; setSingleLine(); textSize = 15f
            setTextColor(Style.TEXT); setHintTextColor(Style.TEXT2)
            background = Style.rounded(Style.SURFACE2, dp(24).toFloat())
            setPadding(dp(18), dp(12), dp(18), dp(12)); minHeight = dp(48)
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

    private fun showSearch(grid: LinearLayout, results: LinearLayout) {
        results.removeAllViews()
        if (query.isBlank()) { grid.visibility = View.VISIBLE; results.visibility = View.GONE; return }
        grid.visibility = View.GONE; results.visibility = View.VISIBLE
        val found = HomeFeatures.search(query)
        if (found.isEmpty()) results.addView(TextView(ctx).apply {
            text = "Nothing found for \u201C${query.trim()}\u201D"; textSize = 14f; setTextColor(Style.TEXT2)
            setPadding(dp(4), dp(14), dp(4), dp(8))
        })
        found.forEach { f ->
            results.addView(LinearLayout(ctx).apply {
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
            into.addView(TextView(ctx).apply {
                text = group.en; textSize = 15f; typeface = Ui.MEDIUM
                setTextColor(Style.TEXT2); setPadding(dp(8), dp(22), 0, dp(2))
            })
            list.forEach { f -> into.addView(LinearLayout(ctx).apply { addFeatureRow(this, f, f.id in dots) }) }
        }
    }

    /** One feature row into [row] (a fresh LinearLayout): icon, title + state, an amber dot when it wants you, ›. */
    private fun addFeatureRow(row: LinearLayout, f: Feature, dot: Boolean) = row.apply {
        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
        background = Style.button(android.graphics.Color.TRANSPARENT, dp(Style.R_CARD).toFloat())
        setPadding(dp(8), dp(10), dp(8), dp(10)); minimumHeight = dp(64)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        isClickable = true; contentDescription = f.title; setOnClickListener { openFeature(f.id) }; Feel.press(this, 0.98f)
        addView(Ui.icon(ctx, f.icon), LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply { text = f.title; Ui.title(this, 17f) })
            featureState(f.id).takeIf { it.isNotBlank() }?.let { st ->
                addView(TextView(ctx).apply { text = st; textSize = 13f; setTextColor(Style.TEXT2); maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END })
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (dot) addView(View(ctx).apply {
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Style.AMBER) }
        }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(10) })
        addView(Ui.icon(ctx, LineIcon.Kind.CHEVRON, 16).apply { alpha = 0.6f }, LinearLayout.LayoutParams(dp(16), dp(16)))
    }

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
        return listOf(svc != null, prefs.lastCarState, svc?.currentSong(), svc?.currentArt()?.let { System.identityHashCode(it) },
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
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(4) }
        }

        // Name, fuel and range, status.
        column.addView(TextView(ctx).apply {
            // Big and calm, like a car maker's app: medium weight, a touch of spacing, no bold.
            text = prefs.carName.ifBlank { "My car" }; textSize = 32f; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            letterSpacing = 0.02f; setTextColor(Style.TEXT)
            setPadding(dp(4), dp(8), dp(4), 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val fuel = car?.fuelPct ?: saved?.snapshot?.fuelPct ?: prefs.lastFuelPct.takeIf { it in 0..100 }
        val range = car?.let { obd.rangeKm(it) } ?: saved?.rangeKm
        // Only once the car has shared a fuel level or range (the 2011 ASX may not report one): no empty gauge.
        if (prefs.obdEnabled && (fuel != null || range != null)) column.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), 0)
            minimumHeight = dp(44)   // a fingertip, even though the bar itself is slim
            isClickable = true; setOnClickListener { host.go(Page.STATS) }
            addView(FuelBarView(ctx).apply { pct = fuel })
            addView(TextView(ctx).apply {
                // Like the battery in Tesla's app: the percentage beside it; the range after it, quieter.
                text = android.text.SpannableStringBuilder().apply {
                    append(when { fuel != null -> "$fuel%"; range != null -> "$range km"; else -> "–" })
                    if (fuel != null && range != null) {
                        val start = length; append("   $range km")
                        setSpan(android.text.style.ForegroundColorSpan(Style.TEXT2), start, length, 0)
                    }
                }
                textSize = 17f; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(fuel?.let { FuelBarView.colorFor(it) } ?: FuelBarView.QUIET)
                fontFeatureSettings = Style.TABULAR; setPadding(dp(10), 0, 0, 0)
            })
        })
        val weatherFresh = System.currentTimeMillis() - prefs.lastWeatherAt < 3 * 60 * 60 * 1000L
        val weather = if (weatherFresh && prefs.lastWeatherSummary.isNotBlank()) "  ·  ${prefs.lastWeatherSummary}" else ""
        column.addView(TextView(ctx).apply {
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
        val photo = IntroImage.load(ctx, IntroImage.HERO)
        val photoMenu = {
            AlertDialog.Builder(ctx).setTitle("Car photo")
                .setItems(arrayOf("Show the 3D car", "Change photo", "Remove photo")) { _, i ->
                    when (i) {
                        0 -> { prefs.preferOwnPhoto = false; prefs.showTurntable = true; host.refresh() }
                        1 -> host.carPage.pickCarPhoto()
                        else -> { IntroImage.clear(ctx, IntroImage.HERO); host.refresh() }
                    }
                }.show()
        }
        val top: View = if (photo != null && CarScreen.showOwnPhoto(true, prefs.preferOwnPhoto, prefs.showTurntable)) CarPhotoView(ctx, photo).apply {
            fadeTo = Style.BG
            if (host.entering) Motion.settle(this)
            setOnClickListener { host.go(Page.STATS) }
            setOnLongClickListener { photoMenu(); true }
        } else if (prefs.showTurntable) homeCar().also { stage ->
            // Tap the car to drive: it carries straight on into Drive Mode (no separate button).
            stage.onTap = { openDriveMode() }
            stage.setOnLongClickListener {
                val first = if (photo != null) "Show my own photo" else "Use a photo of my own car"
                AlertDialog.Builder(ctx).setTitle("Car picture")
                    .setItems(arrayOf(first, "Hide the turning car")) { _, i ->
                        if (i == 1) { prefs.showTurntable = false; host.refresh() }
                        else if (photo != null) { prefs.preferOwnPhoto = true; host.refresh() }
                        else host.carPage.pickCarPhoto()
                    }.show(); true
            }
            updateHomeCar()
        } else android.widget.FrameLayout(ctx).apply {
            minimumHeight = dp(180)
            addView(TextView(ctx).apply {
                text = "🚗"; textSize = 96f; alpha = 0.12f; gravity = android.view.Gravity.CENTER
            }, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, dp(180)))
            addView(TextView(ctx).apply {
                text = "📷  Add a photo of your car\nstays on your phone"; textSize = 13f; setTextColor(Style.TEXT)
                gravity = android.view.Gravity.CENTER; minHeight = dp(48)
                background = Style.button(Style.SURFACE2, dp(Style.R_CARD).toFloat()); setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener { host.carPage.pickCarPhoto() }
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
        if (top is DriveCar3DView) column.addView(TextView(ctx).apply {
            text = "Tap the car for Drive Mode"; textSize = 13f; setTextColor(Style.TEXT2); gravity = android.view.Gravity.CENTER
            setPadding(0, 0, 0, dp(6))
            isClickable = true; minHeight = dp(48); setOnClickListener { openDriveMode() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        returningFromDriveMode = back != null

        // While driving: the song (cover + title on one line, full width), its controls on a line of
        // their own underneath - side by side, the three buttons squeezed the title to a letter or two.
        val song = svc?.currentSong()
        if (driving && svc != null) column.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.rounded(Style.SURFACE2, dp(12).toFloat())
            setPadding(dp(8), dp(8), dp(8), dp(2))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(12), 0, dp(12), dp(8)) }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                isClickable = true; setOnClickListener { openMusicApp() }
                // The cover, as the music app gives it (nothing is downloaded).
                svc.currentArt()?.let { art ->
                    addView(android.widget.ImageView(ctx).apply {
                        setImageBitmap(art); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        background = Style.rounded(Style.SURFACE, dp(8).toFloat()); clipToOutline = true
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
                listOf("⏮" to { svc.skipPrevious() }, "⏯" to { svc.playPause() }, "⏭" to { svc.skipNext() }).forEach { (sym, act) ->
                    addView(TextView(ctx).apply {
                        text = sym; textSize = 22f; setTextColor(Style.TEXT); gravity = android.view.Gravity.CENTER
                        background = Style.button(android.graphics.Color.TRANSPARENT, dp(10).toFloat())
                        contentDescription = when (sym) { "⏮" -> "Previous"; "⏯" -> "Play or pause"; else -> "Next" }
                        setOnClickListener { act(); handler.postDelayed({ refreshIfOn(Page.HOME) }, 600) }
                    }, LinearLayout.LayoutParams(0, dp(48), 1f))
                }
            })
        })

        // Round quick buttons, like a car app's: music, greeting, find the car, the car's numbers.
        column.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(10))
            fun round(icon: LineIcon.Kind, label: String, action: () -> Unit) = addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
                isClickable = true; contentDescription = label; setOnClickListener { action() }; Feel.press(this, 0.94f)
                // Tesla-style: just the icon, no circle and no caption (the name is read out by TalkBack).
                addView(android.widget.ImageView(ctx).apply {
                    setImageDrawable(LineIcon(icon, Style.TEXT, 1.6f)); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                    setPadding(dp(15), dp(15), dp(15), dp(15))
                    background = Style.button(android.graphics.Color.TRANSPARENT, dp(28).toFloat())
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(56), dp(56)))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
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
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            // Straight on the background, no card and no lines between the rows: the car app look.
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        fun row(icon: LineIcon.Kind, title: String, sub: String, accent: Boolean = false, warn: Boolean = false, action: () -> Unit) {
            list.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(12), dp(8), dp(12)); minimumHeight = dp(68)
                isClickable = true; setOnClickListener { action() }; Feel.press(this, 0.98f)
                background = Style.button(android.graphics.Color.TRANSPARENT, dp(Style.R_CARD).toFloat())
                addView(android.widget.ImageView(ctx).apply {
                    setImageDrawable(LineIcon(icon, when { warn -> Style.AMBER; accent -> Style.PRIMARY; else -> Style.TEXT2 }))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(ctx).apply {
                        text = title; textSize = 18f; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                        setTextColor(if (accent) Style.PRIMARY else Style.TEXT)
                    })
                    if (sub.isNotBlank()) addView(TextView(ctx).apply {
                        text = sub; textSize = 13f; setTextColor(if (warn) Style.AMBER else Style.TEXT2); maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(ctx).apply { text = "›"; textSize = 20f; setTextColor(Style.TEXT2); alpha = 0.6f; setPadding(dp(8), 0, 0, 0) })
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
        }) { host.go(Page.STATS) }
        val lastMins = Regex("""- (\d+) min""").find(prefs.lastDrive)?.groupValues?.get(1)
        row(LineIcon.Kind.CLOCK, "Last drive", when (lastMins) { null -> "No drives yet"; "0" -> "Under a minute"; else -> "$lastMins min" } +
            obd.trip.takeIf { !driving && it.km >= 0.1 }?.let { "  ·  %.1f km".format(java.util.Locale.ROOT, it.km) }.orEmpty()) { lastDriveDetails() }
        val spot = Parking.spot(ctx)
        row(LineIcon.Kind.PIN, "Location", spot?.let { "Parked " + CarScreen.since(it.time, System.currentTimeMillis()) }
            ?: if (prefs.rememberParking) "Saved when you next park" else "Not remembered - tap to turn on") { whereIsMyCar() }
        val fault = host.issuesPage.faultBox()
        if (prefs.obdEnabled) row(LineIcon.Kind.WARN, "Faults", when (fault) { "None" -> "None"; "–" -> "Not read yet"; else -> fault },
            warn = fault != "None" && fault != "–") { host.go(Page.ISSUES) }
        row(LineIcon.Kind.WRENCH, "Service", serviceStateText()) { host.go(Page.SERVICE) }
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
        val intent = Intent(ctx, DriveModeActivity::class.java)
        val car = (homeStage as? DriveCar3DView)?.takeIf { it.isAttachedToWindow && it.isShown && host.page == Page.HOME }
        val rect = car?.imageOnScreen()
        if (!Motion.enabled || car == null || rect == null) { ctx.startActivity(intent); return }
        if (openingDriveMode) return
        openingDriveMode = true
        val column = car.parent as? android.view.ViewGroup
        column?.let { c -> for (i in 0 until c.childCount) c.getChildAt(i).takeIf { it !== car }?.animate()?.alpha(0f)?.setDuration(180)?.start() }
        for (i in 0 until root.childCount) root.getChildAt(i).takeIf { it !== column }?.animate()?.alpha(0f)?.setDuration(180)?.start()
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

    private fun homeCar(): CarStage = homeStage ?: (
        if (Car3DView.frameNames(ctx).size >= Car3D.MIN_FRAMES) DriveCar3DView(ctx).apply { showLabels = false; topInset = 0 }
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
        AlertDialog.Builder(ctx).setTitle("Last drive")
            .setMessage(prefs.lastDrive.replace(" - 0 min,", " - under a minute,").ifBlank { "No drives yet - connect to Android Auto and it shows up here." })
            .setPositiveButton("Open logs") { _, _ -> ctx.startActivity(Intent(ctx, LogActivity::class.java)) }
            .setNegativeButton("Close", null).show()
    }

    // ---------------------------------------------------------------- where's my car

    private fun whereIsMyCar() {
        val spot = Parking.spot(ctx)
        val tracker = Parking.trackerApp(ctx)
        val on = prefs.rememberParking && Parking.hasPermission(ctx) && Parking.hasBackgroundPermission(ctx)
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (spot != null) items += "Walk there in Maps" to {
            try { ctx.startActivity(Parking.mapsIntent(spot)) } catch (e: Exception) { host.toast("No maps app found") }
        }
        if (tracker != null) items += "Open ${tracker.second} (tracker)" to { ctx.startActivity(tracker.first) }
        items += (if (on) "Stop remembering where I park" else "Remember where I park") to {
            if (on) { prefs.rememberParking = false; DriveLog.log("Setting changed: remember parking = off"); host.refresh() }
            else enableParking()
        }
        val msg = when {
            spot != null -> "Saved ${Parking.whenText(spot.time)} when Android Auto disconnected (±${spot.accuracyM.toInt()} m)."
            on -> "Your car's spot is saved the next time Android Auto disconnects."
            else -> "Turn this on and the app saves where you parked each time Android Auto disconnects. " +
                "The spot stays on your phone."
        } + if (tracker == null) "" else "\n\nYour tracker's live position is only visible in ${tracker.second} - it doesn't share it with other apps."
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
        val dialog = AlertDialog.Builder(ctx).setTitle("Where's my car?").setView(box)
            .setNegativeButton("Close", null).create()
        box.addView(TextView(ctx).apply { text = msg; textSize = 14f; setPadding(0, 0, 0, dp(8)) })
        items.forEach { (label, action) ->
            box.addView(TextView(ctx).apply {
                text = label; textSize = 16f; Ui.link(this); setPadding(0, dp(12), 0, dp(12))
                setOnClickListener { dialog.dismiss(); action() }
            })
        }
        dialog.show()
    }

    /** Fine location first, then "Allow all the time" (Android asks for those separately). */
    private fun enableParking() {
        when {
            !Parking.hasPermission(ctx) ->
                ctx.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), MainActivity.REQ_PARKING)
            !Parking.hasBackgroundPermission(ctx) ->
                AlertDialog.Builder(ctx).setTitle("One more step")
                    .setMessage("The car disconnects while the app is in the background, so on the next screen choose " +
                        "\"Allow all the time\". The location is only read at that moment, and it stays on your phone.")
                    .setPositiveButton("Continue") { _, _ ->
                        ctx.requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), MainActivity.REQ_PARKING)
                    }.setNegativeButton("Cancel", null).show()
            else -> {
                prefs.rememberParking = true
                DriveLog.log("Setting changed: remember parking = on")
                host.toast("I'll remember where you park")
                host.refresh()
            }
        }
    }
}
