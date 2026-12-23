package com.daand.drivemusic.drive.tabs

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*

/**
 * The Car tab: the speed, the 3D car on its road, the live numbers - and the strip of numbers that sits above every
 * tab. Also owns the car's motion sensors and the road map feed that draw the road under the car.
 */
@SuppressLint("SetTextI18n")
internal class CarTab(private val a: DriveModeActivity) {
    private val kit get() = a.kit

    /** The drive mode button + gear advice row (built with the page). */
    private var coach: CoachRow? = null
    private fun coachRow(): View = CoachRow(a, { mapRoad }, { car3d }).also { coach = it }

    /** Easter egg: 7 quick taps on the car. */
    private val eggTaps = EasterEggs.Taps()

    /** The speed small at the top left of the other tabs; beside it (Go, Radio) range, engine and battery. */
    lateinit var strip: LinearLayout; private set
    private lateinit var stripMore: View
    private val stripValues = mutableListOf<TextView>()
    /** There is a reading to show (the strip itself only shows away from the Car tab, see [showStrip]). */
    var stripShown = false; private set
    private var stripAt = 0f

    fun buildStrip(): View {
        strip = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            setPadding(kit.dp(24), 0, kit.dp(24), 0)
            setOnClickListener { a.goToTab(DriveModeActivity.TAB_CAR) }
            contentDescription = "Live car numbers. Tap for all car data"
        }
        val speed = speedNumber(if (kit.wide) 40 else 48, 15f)
        stripValues += speed.getChildAt(0) as TextView
        strip.addView(speed, LinearLayout.LayoutParams(0, -2, 1f))
        val more = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, unit) in listOf("km", "°C", "V").withIndex()) {
            val box = numberWithUnit(20f, 13f)
            (box.getChildAt(1) as TextView).text = unit
            stripValues += box.getChildAt(0) as TextView
            if (i == 0 && kit.tight) box.visibility = View.GONE   // the range has to make room for the speed
            more.addView(box, LinearLayout.LayoutParams(-2, -2).apply { marginStart = kit.dp(16) })
        }
        stripMore = more
        strip.addView(more, LinearLayout.LayoutParams(-2, -2))
        return strip
    }

    fun updateStrip() {
        if (!::strip.isInitialized) return
        val p = Prefs(a)
        val obd = com.daand.drivemusic.obd.ObdManager
        val s = if (p.obdOn) obd.live() else null
        if ((s != null) != stripShown) {
            stripShown = s != null
            obd.liveView = a.currentTab() == DriveModeActivity.TAB_CAR
            showStrip(stripAt)
        }
        if (s == null || strip.visibility != View.VISIBLE) return
        val v = CarDash.values(s, obd.trip, p.greetingDutch, obd.rangeKm(s))
        val texts = listOf(
            s.speedKmh?.toString() ?: "—",
            obd.rangeKm(s)?.toString() ?: "—",
            s.coolantC?.toString() ?: "—",
            s.volts?.let { "%.1f".format(java.util.Locale.ROOT, it) } ?: "—",
        )
        val colors = listOf(null, null, v["coolant"]?.second?.takeIf { it != CarDash.GOOD }, v["battery"]?.second)
        texts.forEachIndexed { i, t ->
            val tv = stripValues[i]
            if (Motion.target(tv) != t) Motion.rollTo(tv, t)
            val c = colors[i] ?: Style.TEXT
            if (tv.currentTextColor != c) tv.setTextColor(c)
        }
    }

    /** The pages stand at [at] (0 = Car, 1 = Music, 2 = Go): the small speed comes in as the big one slides away. */
    fun showStrip(at: Float) {
        stripAt = at
        strip.alpha = at.coerceIn(0f, 1f); stripMore.alpha = (at - 1f).coerceIn(0f, 1f)
        val was = strip.visibility
        strip.visibility = if (stripShown && at > 0.01f) View.VISIBLE else View.GONE
        if (was != strip.visibility) updateStrip()
    }

    /** A number with its unit small beside it, on one line of writing. */
    private fun numberWithUnit(sp: Float, unitSp: Float) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(TextView(a).apply {
            text = "—"; textSize = sp; typeface = Ui.MEDIUM; setTextColor(Style.TEXT); fontFeatureSettings = Style.TABULAR; maxLines = 1; includeFontPadding = false
        })
        addView(TextView(a).apply {
            textSize = unitSp; setTextColor(Style.SOFT); maxLines = 1; includeFontPadding = false; setPadding(kit.dp(4), 0, 0, 0)
        })
    }

    /** The speed, thin and large ([size] in dp: it fills its place whatever the phone's text size), km/h at its foot. */
    private fun speedNumber(size: Int, unitSp: Float) = numberWithUnit(size.toFloat(), unitSp).apply {
        (getChildAt(0) as TextView).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size.toFloat()); typeface = Ui.LIGHT; letterSpacing = -0.05f
        }
        (getChildAt(1) as TextView).text = if (Prefs(a).greetingDutch) "km/u" else "km/h"
    }

    private val carValues = HashMap<String, TextView>()
    private val carSubs = HashMap<String, TextView>()
    private val carLabels = HashMap<String, TextView>()
    /** The small unit beside a value, where it stands apart ("6.1" "L/100"). */
    private val carUnits = HashMap<String, TextView>()
    private lateinit var carWarning: TextView
    private lateinit var carStatus: TextView
    /** The 3D car with live values; null when switched off or the frames are missing. */
    var car3d: DriveCar3DView? = null
    /** What stands behind the whole screen: [car3d], or Rust's scene with it on top. */
    var stage: View? = null; private set
    /** The road and car drawn by Rust under [car3d], or null: the car view draws them itself. */
    private var rust: com.daand.drivemusic.drive.RustSceneView? = null
    /** Whichever draws the scene: how smoothly (the demo's badge and log line). */
    val fps get() = rustFps ?: car3d?.fps
    val rustFps get() = rust?.fps

    /** The tile rows: hidden while the adapter isn't set up (eight empty "—" tiles said nothing). */
    private val tileRows = mutableListOf<View>()

    fun build(): View {
        carWarning = TextView(a).apply {
            setTextColor(Color.WHITE); typeface = Ui.MEDIUM
            // Grows with the phone's text size only so far: a long warning at the largest size filled half the screen.
            // On its side the column is short, so smaller still.
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, minOf((if (kit.wide) 14f else 16f) * resources.configuration.fontScale, if (kit.wide) 15f else 19f))
            background = Style.rounded(Style.DANGER, kit.dp(Style.R_BIG).toFloat()); setPadding(kit.dp(16), kit.dp(10), kit.dp(16), kit.dp(10))
            visibility = View.GONE
            if (kit.wide) setPadding(paddingLeft, kit.dp(6), paddingRight, kit.dp(6))
        }
        carStatus = TextView(a).apply {
            setTextColor(Style.SOFT); textSize = 14f; gravity = Gravity.CENTER; setPadding(kit.dp(24), kit.dp(6), kit.dp(24), kit.dp(6))
        }
        // The 3D car with live values (DriveCar3DView), unless it's switched off ("Hide the turning car").
        val p = Prefs(a)
        car3d = if ((p.showTurntable || a.demo) && Car3DView.frameNames(a).size >= Car3D.MIN_FRAMES) DriveCar3DView(a).apply {
            onTap = {
                nudge()
                // Easter egg: 7 quick taps (standing still) - the rainbow road.
                if (eggTaps.tap(android.os.SystemClock.uptimeMillis()) && rainbow()) {
                    DriveLog.log("Drive Mode: rainbow road")
                    DoorChime.play(a, DoorChime.RAINBOW)
                }
            }
            showRoad = true
            roadAround = { roadNow() }
            headingDeg = { headingDeg() }
        } else null
        val car = car3d ?: return tiles()
        stage = if (p.rustScene && car.camera != null && rustCan()) rustStage(car) else car
        return if (kit.wide) wide(car) else tall(car)
    }

    private val gap get() = kit.dp(24)
    private fun row(h: Int = -2, weight: Float = 0f, top: Int = 0, side: Int = gap) =
        LinearLayout.LayoutParams(-1, h, weight).apply { setMargins(side, top, side, 0) }

    /** Upright: the speed over the sky, the advice under it, then the road and the car, and three numbers at the bottom. */
    private fun tall(car: DriveCar3DView) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        addView(speedHero(132), row(top = kit.dp(SPEED_TOP)))
        addView(coachRow(), LinearLayout.LayoutParams(-2, -2).apply { setMargins(kit.dp(20), kit.dp(8), kit.dp(20), 0) })
        addView(window(car), row(0, 1f, side = 0))
        addView(carWarning, row(side = kit.dp(20)).apply { bottomMargin = kit.dp(8) })   // under the car, never against its roof
        addView(numbers(), row())
        addView(carStatus, row(side = 0))
    }

    /** On its side: the words left, the numbers right, the car between them. */
    private fun wide(car: DriveCar3DView) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(speedHero(104), row(top = kit.dp(SPEED_TOP_WIDE)))
            addView(coachRow(), LinearLayout.LayoutParams(-2, -2).apply { setMargins(kit.dp(20), kit.dp(4), 0, 0) })
            addView(carWarning, row(top = kit.dp(4), side = 0).apply { marginStart = kit.dp(20) })
            addView(View(a), row(0, 1f))
            addView(carStatus, row(side = 0))
        }, LinearLayout.LayoutParams(0, -1, 1.2f))
        addView(window(car), LinearLayout.LayoutParams(0, -1, 1f))
        addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM; addView(numbers(), row()) }, LinearLayout.LayoutParams(0, -1, 0.9f))
    }

    /** The part of the page the car is seen through: fingers here are for the car (turn, pinch, tap), not for the tabs. */
    @SuppressLint("ClickableViewAccessibility")   // the car view does the clicking, and is there for the screen reader
    private fun window(car: DriveCar3DView) = View(a).apply {
        setOnTouchListener { v, e ->
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) v.parent.requestDisallowInterceptTouchEvent(true)
            val from = IntArray(2); val to = IntArray(2); v.getLocationInWindow(from); car.getLocationInWindow(to)
            val there = android.view.MotionEvent.obtain(e).apply { offsetLocation((from[0] - to[0]).toFloat(), (from[1] - to[1]).toFloat()) }
            car.dispatchTouchEvent(there); there.recycle()
            true
        }
    }

    private var hero: View? = null

    private fun speedHero(size: Int): View = speedNumber(size, 17f).also {
        hero = it
        carValues["speed"] = it.getChildAt(0) as TextView
        tileRows += it
    }

    /** Engine, fuel now and range; a tap shows the other four, another tap these again. */
    private fun numbers(): View {
        val dutch = Prefs(a).greetingDutch
        // On its side: name and value on one line, but not on a small screen (the name was cut to two letters there):
        // there it stands above the value, four of them two by two.
        val beside = kit.wide && a.resources.configuration.screenWidthDp >= 720
        // Little room across: text still grows with the phone's setting, but only so far, so no number is cut off.
        val small = kit.tight || kit.wide && !beside
        fun TextView.upTo(sp: Float, mostDp: Float) {
            if (small) setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, minOf(sp * resources.configuration.fontScale, mostDp)) else textSize = sp
        }
        fun set(vararg of: Pair<String, String>): LinearLayout {
            val four = of.size > 3
            val items = of.map { (key, label) ->
                val less = !kit.wide && (four || kit.tight)
                val value = numberWithUnit(20f, 13f)
                (value.getChildAt(0) as TextView).upTo(if (less) 20f else 24f, 22f)
                (value.getChildAt(1) as TextView).upTo(if (less) 13f else 15f, 14f)
                carValues[key] = value.getChildAt(0) as TextView; carUnits[key] = value.getChildAt(1) as TextView
                val name = TextView(a).apply { text = label; upTo(14f, 15f); setTextColor(Style.SOFT); maxLines = 1 }.also { carLabels[key] = it }
                LinearLayout(a).apply {
                    if (beside) {
                        gravity = Gravity.CENTER_VERTICAL
                        addView(name, LinearLayout.LayoutParams(0, -2, 1f)); addView(value)
                    } else { orientation = LinearLayout.VERTICAL; addView(name, LinearLayout.LayoutParams(-2, -2)); addView(value, LinearLayout.LayoutParams(-2, -2).apply { topMargin = kit.dp(2) }) }
                }
            }
            return LinearLayout(a).apply {
                orientation = if (kit.wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                if (kit.wide && !beside && four) items.chunked(2).forEach { two ->
                    addView(LinearLayout(a).apply { two.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) } }, LinearLayout.LayoutParams(-1, -2))
                } else items.forEachIndexed { i, item ->
                    addView(item, if (kit.wide) LinearLayout.LayoutParams(-1, if (beside) kit.dp(if (four) 34 else 42) else -2)
                        // Equal parts, so nothing shifts when a number grows; on a tight screen each gets what it needs first.
                        else if (i < of.size - 1) LinearLayout.LayoutParams(if (kit.tight) -2 else 0, -2, 1f) else LinearLayout.LayoutParams(-2, -2))
                }
            }
        }
        val sets = listOf(
            set("coolant" to if (dutch) "Motor" else "Engine", "fuel" to if (dutch) "Verbruik nu" else "Fuel now", "load" to CarDash.loadLabel(null, dutch)),
            set("rpm" to if (dutch) "Toeren" else "RPM", "trip" to if (dutch) "Deze rit" else "This trip", "battery" to if (dutch) "Accu" else "Battery", "outside" to if (dutch) "Buiten" else "Outside"))
        val dots = sets.map { View(a).apply { background = Style.rounded(Color.WHITE, kit.dp(3).toFloat()) } }
        var shown = 0
        fun show() { sets.forEachIndexed { i, v -> v.visibility = if (i == shown) View.VISIBLE else View.INVISIBLE; dots[i].alpha = if (i == shown) 0.9f else 0.3f } }
        show()
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(android.widget.FrameLayout(a).apply { sets.forEach { addView(it, android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)) } })
            addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER
                dots.forEach { addView(it, LinearLayout.LayoutParams(kit.dp(5), kit.dp(5)).apply { setMargins(kit.dp(3), 0, kit.dp(3), 0) }) }
            }, LinearLayout.LayoutParams(-1, kit.dp(16)))
            setOnClickListener { shown = 1 - shown; show(); Motion.fadeIn(sets[shown]) }
            Feel.press(this, 0.98f)
            contentDescription = if (dutch) "Tik voor de andere cijfers" else "Tap for the other numbers"
            tileRows += this
        }
    }

    /** The car switched off: the numbers as tiles, over the sky. 4 rows of 2 (2 rows of 4 on its side), so every one stays tall enough to read. */
    private fun tiles(): View {
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(kit.dp(14), kit.dp(if (kit.wide) 12 else 44), kit.dp(14), kit.dp(4)) }
        root.addView(carWarning, row(side = 0).apply { bottomMargin = kit.dp(8) })
        root.addView(coachRow(), LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = kit.dp(8) })
        val all = listOf(
            "speed" to "Speed", "rpm" to "RPM", "coolant" to "Engine", "fuel" to "Fuel now",
            "trip" to "This trip", "battery" to "Battery", "load" to "Throttle · load", "temps" to "Outside · intake",
        )
        for (row in all.chunked(if (kit.wide) 4 else 2)) {
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            for ((key, label) in row) r.addView(carTile(key, label), kit.hLp(1f))
            root.addView(r, kit.vLp(weight = 1f))
            tileRows += r
        }
        root.addView(carStatus, row(side = 0))
        return root
    }

    private fun carTile(key: String, label: String) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = Style.rounded(Style.GLASS, kit.dp(Style.R_BIG).toFloat())
        setPadding(kit.dp(8), kit.dp(8), kit.dp(8), kit.dp(8))
        addView(TextView(a).apply { text = label; textSize = 14f; setTextColor(Style.SOFT); gravity = Gravity.CENTER }
            .also { carLabels[key] = it })
        val value = TextView(a).apply {
            text = "—"; typeface = Ui.MEDIUM; setTextColor(Style.TEXT); gravity = Gravity.CENTER
            fontFeatureSettings = Style.TABULAR
            maxLines = 1
            // Fill the tile as large as the text allows, on any screen and in portrait or landscape.
            setAutoSizeTextTypeUniformWithConfiguration(12, 48, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        carValues[key] = value
        addView(value, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        // Optional second, smaller line (e.g. the trip's average consumption under its distance).
        val sub = TextView(a).apply {
            setTextColor(Style.SOFT); textSize = 15f; gravity = Gravity.CENTER; maxLines = 1
            fontFeatureSettings = Style.TABULAR; visibility = View.GONE
        }
        carSubs[key] = sub
        addView(sub)
    }

    fun tick() {
        val p = Prefs(a)
        val obd = com.daand.drivemusic.obd.ObdManager
        val s = if (p.obdOn) obd.live() else null
        val range = if (s != null) obd.rangeKm(s) else null
        val v = CarDash.values(s, obd.trip, p.greetingDutch, range)
        // The motion sensors want the speed (curvature = turning rate / speed; still = learn the gyro's drift).
        carMotion.setSpeedKmh(s?.speedKmh, android.os.SystemClock.elapsedRealtime() - (System.currentTimeMillis() - (s?.at ?: 0L)).coerceAtLeast(0L))
        car3d?.update(s, range, obd.engineResting(), p.greetingDutch)
        coach?.update()
        carLabels["load"]?.let { val l = CarDash.loadLabel(range, p.greetingDutch); if (it.text != l) it.text = l }
        for ((key, sub) in carSubs) {
            // Landscape tiles are too short for a second line: it would shrink the main number.
            val t = if (kit.wide) "" else v["${key}_sub"]?.first ?: ""
            if (sub.text != t) sub.text = t
            val vis = if (t.isEmpty()) View.GONE else View.VISIBLE
            if (sub.visibility != vis) sub.visibility = vis
        }
        // No speed known: nothing there, rather than a dash as wide as the numbers are tall.
        hero?.alpha = if (v["speed"] == null) 0f else 1f
        for ((key, tv) in carValues) {
            var (text, color) = v[key] ?: ("—" to null)
            carUnits[key]?.let { u ->
                // Number and unit apart: "≈ 385 km" is a large 385 with a small km ("23% · 45%" stays whole).
                val at = if ('·' in text) -1 else text.indexOf(' ', if (text.startsWith("≈ ")) 2 else 0)
                val unit = if (at > 0) text.substring(at + 1) else ""
                if (at > 0) text = text.substring(0, at)
                text = text.removePrefix("≈ ")
                if (u.text != unit) u.text = unit
                if (color == CarDash.GOOD) color = null   // all well is white here: colour is for what needs a look
            }
            // First value after "—": count up like a dashboard waking up; after that just update.
            if (Motion.target(tv) != text) {
                // Then numbers roll to each new reading (several a second while driving) rather than jump.
                if (tv.text == "—" && text != "—") Motion.countUp(tv, text) else Motion.rollTo(tv, text)
            }
            val c = color ?: Style.TEXT
            if (tv.currentTextColor != c) tv.setTextColor(c)
        }
        val warning = CarDash.warning(s, p.greetingDutch)
        // The warning slides in and fades out, rather than popping.
        Motion.showIf(carWarning, warning != null)
        if (warning != null && carWarning.text != warning) carWarning.text = warning
        car3d?.let { car ->
            // Where the warning starts over the scene: the street name stays above it.
            car.bannerTop = if (!kit.wide && warning != null && carWarning.height > 0) topOver(carWarning, car) else Float.MAX_VALUE
        }
        // Red only for "stop / be careful"; amber with dark text for "get it checked".
        val severe = CarDash.warningIsSevere(s)
        if (warning != null && carWarning.tag != severe) {
            carWarning.tag = severe
            carWarning.background = Style.rounded(if (severe) Style.DANGER else Style.AMBER, kit.dp(Style.R_SMALL).toFloat())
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
        val size = if (p.obdOn) 14f else 18f
        if (carStatus.tag != size) { carStatus.tag = size; carStatus.textSize = size }
    }

    private val at = IntArray(2)
    /** How far down [car] the top of [view] is. */
    private fun topOver(view: View, car: View): Float {
        view.getLocationInWindow(at); val y = at[1]
        car.getLocationInWindow(at)
        return (y - at[1]).toFloat()
    }

    /** The Music tab's song starts here (its height depends on the words and the cover): the car stands above it. */
    fun songStartsAt(song: View) { car3d?.let { if (!kit.wide) it.songTop = topOver(song, it) } }

    private val bodyNow = Runnable { if (DriveModeActivity.onScreen) tick() }
    /** A fresh reading: the Car tab (or the strip above the tabs) shows it straight away. */
    private val liveNow = Runnable {
        if (!DriveModeActivity.onScreen || !a.pagerReady) return@Runnable
        if (a.currentTab() <= DriveModeActivity.TAB_MUSIC) tick()   // the scene is behind both
        updateStrip()
    }
    private val steerNow = Runnable { car3d?.steeringDeg = com.daand.drivemusic.obd.ObdManager.steeringDeg() }

    /** How the car is moving (phone gyroscope + GPS heading): bends the road under the 3D car. */
    private val carMotion = com.daand.drivemusic.drive.CarMotion()
    /** The road map (when the owner turned "Real road around the car" on and a map is installed). */
    val mapRoad by lazy { com.daand.drivemusic.drive.MapRoadFeed(a, carMotion) }

    /**
     * The road around the car for the 3D view: bending with the steering wheel (once taught; immediate) or the
     * phone's turning rate, the car's own path behind it.
     */
    private val mapGlide = com.daand.drivemusic.drive.MapRoad.Glide()

    /** The road last handed to the 3D car (memory only; the emulator's road test bench reads it). */
    @Volatile var lastRoad: com.daand.drivemusic.drive.RoadAround? = null; private set

    /** Not where it can't work, and not again right after a crash: Drive Mode opens by itself, and would crash in a circle. */
    private fun rustCan(): Boolean {
        val am = a.getSystemService(android.app.ActivityManager::class.java)
        val no = when {
            RustEngine.version == null -> return false   // (logged when it didn't load)
            am.deviceConfigurationInfo.reqGlEsVersion < 0x30000 -> "no OpenGL ES 3"
            heat() >= android.os.PowerManager.THERMAL_STATUS_SEVERE -> HOT
            android.os.Build.VERSION.SDK_INT >= 30 && quietly("why the app stopped last") {
                am.getHistoricalProcessExitReasons(a.packageName, 0, 1).firstOrNull()?.reason
            } in setOf(android.app.ApplicationExitInfo.REASON_CRASH_NATIVE, android.app.ApplicationExitInfo.REASON_CRASH) -> "the app crashed last time"
            else -> return true
        }
        DriveLog.log("ENGINE: Drive Mode drawn the old way ($no)")
        return false
    }
    private fun heat() = a.getSystemService(android.os.PowerManager::class.java).currentThermalStatus

    /** [car] over the scene Rust draws; if that fails, the car view draws it all again as before. */
    private fun rustStage(car: DriveCar3DView): View {
        val frame = android.widget.FrameLayout(a)
        val scene = com.daand.drivemusic.drive.RustSceneView(a, car, { placedNow() }, ::rustFailed)
        rust = scene
        frame.addView(scene, -1, -1); frame.addView(car, -1, -1)
        return frame
    }

    /** The car view draws the scene again, for as long as this screen is open. */
    internal fun rustFailed(why: String) {
        val scene = rust ?: return
        DriveLog.log("ENGINE: the Rust scene stopped ($why) - drawing it the old way")
        logScene()
        rust = null
        car3d?.rustScene = false
        scene.onPause(); (scene.parent as? android.view.ViewGroup)?.removeView(scene)
    }

    /** For the drive log: how smoothly Rust drew (the PERF line only sees Android's own views). */
    fun logScene() { rust?.fps?.takeIf { it.drew }?.let { DriveLog.log("${if (a.demo) "DEMO" else "PERF"}: fps - ${it.summary()}") } }

    /** Once a minute: how warm the phone is, for the PERF line. Too hot, and the lighter old drawing takes over. */
    fun phoneHeat(): String {
        val heat = heat()
        if (heat >= android.os.PowerManager.THERMAL_STATUS_SEVERE) rustFailed(HOT)
        val battery = quietly("the battery's temperature") {
            a.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -1)
        } ?: -1
        return "; battery ${if (battery > 0) "%.1f".format(java.util.Locale.ROOT, battery / 10f) else "?"} °C, heat $heat of 6"
    }

    /** The map's picture and how it lies under the car now. */
    internal fun placedNow(): com.daand.drivemusic.drive.RustSceneView.Placed? {
        val fixed = mapRoad.fresh() ?: return null
        val speedMs = speedMs(fixed.speedMs)
        val heading = headingDeg()
        trace(heading, speedMs)
        val pose = mapGlide.shown(fixed.result, fixed.atMs, speedMs, android.os.SystemClock.elapsedRealtime(), heading)
        return com.daand.drivemusic.drive.RustSceneView.Placed(fixed.result, pose, speedMs, fixed.jam)
    }

    /** (Asked by whichever scene draws; it takes one in so many ms.) */
    private fun trace(heading: Double?, speedMs: Float) {
        if (heading != null && !com.daand.drivemusic.drive.DemoDrive.active) com.daand.drivemusic.drive.TraceRecorder.motion(heading, Math.round(speedMs * 3.6f))
    }

    /** The car's own speed, else the GPS speed at the fix (no adapter). */
    private fun speedMs(gps: Float?) = com.daand.drivemusic.obd.ObdManager.live()?.speedKmh?.let { it / 3.6f } ?: gps ?: 0f
    private fun headingDeg() = if (carMotion.hasHeading()) Math.toDegrees(carMotion.heading().toDouble()) else null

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
        val speedMs = speedMs(fixed?.speedMs)
        // Driven along the road since the fix; a new fix's picture glides in from where the last one was drawn,
        // rather than jumping by the GPS error.
        // Moved on by the gyro's heading (dead reckoning) once it has one: turns the picture with the car, also
        // where the map's predicted road went another way.
        val heading = headingDeg()
        trace(heading, speedMs)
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

    fun onResume() {
        // A door or lamp changed: the car shows it now, not at the next once-a-second tick.
        com.daand.drivemusic.obd.ObdManager.onBodyChanged = { a.handler.post(bodyNow) }
        com.daand.drivemusic.obd.ObdManager.onLiveChanged = { a.handler.removeCallbacks(liveNow); a.handler.post(liveNow) }
        com.daand.drivemusic.obd.ObdManager.onSteeringChanged = { a.handler.removeCallbacks(steerNow); a.handler.post(steerNow) }
        carMotion.start(a)
        rust?.onResume()
        // The road map: for the 3D car's road, and for the gear advice's look-ahead (also with the car hidden).
        if (car3d != null || Prefs(a).gearAdvice) mapRoad.start()
    }

    fun onPause() {
        com.daand.drivemusic.obd.ObdManager.onBodyChanged = null
        a.handler.removeCallbacks(bodyNow)
        com.daand.drivemusic.obd.ObdManager.onLiveChanged = null
        a.handler.removeCallbacks(liveNow)
        com.daand.drivemusic.obd.ObdManager.onSteeringChanged = null
        a.handler.removeCallbacks(steerNow)
        rust?.onPause()
        carMotion.stop()
        mapRoad.stop()
    }

    fun onDestroy() {}

    private companion object {
        const val HOT = "the phone is too hot"
        /** Above the big speed (dp): its own line leaves room over the digits already. */
        const val SPEED_TOP = 0
        const val SPEED_TOP_WIDE = -12
    }
}
