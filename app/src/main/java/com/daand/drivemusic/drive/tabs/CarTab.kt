package com.daand.drivemusic.drive.tabs

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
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

    private lateinit var strip: LinearLayout
    private val stripValues = mutableListOf<TextView>()
    var stripShown = false

    /** Speed · range · engine · battery: visible on every tab while the adapter gives data; tap = Car tab. */
    fun buildStrip(): View {
        strip = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(kit.dp(12), kit.dp(10), kit.dp(12), 0); visibility = View.GONE
            setOnClickListener { a.goToTab(DriveModeActivity.TAB_CAR) }
            contentDescription = "Live car numbers. Tap for all car data"
        }
        for (unit in listOf("km/h", "km range", "engine", "volt")) {
            val v = TextView(a).apply {
                setTextColor(Style.TEXT); typeface = Ui.MEDIUM; textSize = if (kit.wide) 18f else 22f
                gravity = Gravity.CENTER; fontFeatureSettings = Style.TABULAR; maxLines = 1; text = "—"
            }
            stripValues += v
            // Quiet: no boxes, just the numbers (status colours stay) and their grey labels.
            strip.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(kit.dp(4), kit.dp(6), kit.dp(4), kit.dp(6))
                isDuplicateParentStateEnabled = true
                setOnClickListener { a.goToTab(DriveModeActivity.TAB_CAR) }
                addView(v)
                addView(TextView(a).apply { text = unit; textSize = 12f; setTextColor(Style.TEXT2); gravity = Gravity.CENTER })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(kit.dp(4), 0, kit.dp(4), 0) })
        }
        return strip
    }

    fun updateStrip() {
        if (!::strip.isInitialized) return
        val p = Prefs(a)
        val obd = com.daand.drivemusic.obd.ObdManager
        val s = if (p.obdOn) obd.live() else null
        // On the car tab the big tiles say it all; without data the strip would only show dashes.
        val show = s != null && a.currentTab() != DriveModeActivity.TAB_CAR
        if (show != stripShown) {
            stripShown = show
            strip.visibility = if (show) View.VISIBLE else View.GONE
            obd.liveView = a.currentTab() == DriveModeActivity.TAB_CAR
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

    private val carValues = HashMap<String, TextView>()
    private val carSubs = HashMap<String, TextView>()
    private val carLabels = HashMap<String, TextView>()
    private lateinit var carWarning: TextView
    private lateinit var carStatus: TextView
    /** The 3D car with live values; null when switched off or the frames are missing. */
    var car3d: DriveCar3DView? = null
    /** The road and car drawn by Rust under [car3d] (the demo, with the trial switched on), or null. */
    private var rust: com.daand.drivemusic.drive.RustSceneView? = null
    /** Whichever draws the scene: how smoothly (the demo's badge and log line). */
    val fps get() = rustFps ?: car3d?.fps
    val rustFps get() = rust?.fps

    /** The tile rows: hidden while the adapter isn't set up (eight empty "—" tiles said nothing). */
    private val tileRows = mutableListOf<View>()

    fun build(): View {
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Style.BG); setPadding(kit.dp(14), kit.dp(8), kit.dp(14), kit.dp(14)) }
        carWarning = TextView(a).apply {
            setTextColor(Color.WHITE); textSize = 16f; typeface = Ui.MEDIUM
            background = Style.rounded(0xFFB71C1C.toInt(), kit.dp(12).toFloat()); setPadding(kit.dp(14), kit.dp(10), kit.dp(14), kit.dp(10))
            visibility = View.GONE
        }
        root.addView(carWarning, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = kit.dp(8) })
        val all = listOf(
            "speed" to "Speed", "rpm" to "RPM", "coolant" to "Engine", "fuel" to "Fuel now",
            "trip" to "This trip", "battery" to "Battery", "load" to "Throttle · load", "temps" to "Outside · intake",
        )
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
        } else null
        val stage: View? = car3d?.let { car -> if (a.demo && p.rustScene && RustEngine.version != null && car.camera != null) rustStage(car) else car }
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
            val carCol: android.view.ViewGroup = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                if (!kit.wide) addView(hero, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
                if (!kit.wide) addView(coachRow(), LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = kit.dp(4) })
                addView(stage, kit.vLp(weight = 1f))
                // Landscape: under the car (the numbers' column is short; there it squeezed them half out of sight).
                if (kit.wide) addView(coachRow(), LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = kit.dp(4) })
            }
            val grid = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            if (kit.wide) grid.addView(hero, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (kit.wide) {
                val side = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                side.addView(carCol, LinearLayout.LayoutParams(0, -1, 1.6f).apply { marginEnd = kit.dp(12) })
                side.addView(grid, LinearLayout.LayoutParams(0, -1, 1f))
                root.addView(side, kit.vLp(weight = 1f))
            } else {
                root.addView(carCol, kit.vLp(weight = 2.2f))
                root.addView(grid, kit.vLp(weight = 1.1f))
            }
            for (row in quiet.chunked(3)) {
                val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                // Tight margins in landscape: there the rows only just fit under the speed.
                for ((key, label) in row) r.addView(quietTile(key, label),
                    if (kit.wide) LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(kit.dp(2), 0, kit.dp(2), 0) } else kit.hLp(1f))
                grid.addView(r, if (kit.wide) LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = kit.dp(2) } else kit.vLp(weight = 1f))
                tileRows += r
            }
            tileRows += hero
            carStatus = TextView(a).apply { setTextColor(Style.TEXT2); textSize = 14f; gravity = Gravity.CENTER; setPadding(0, kit.dp(6), 0, 0) }
            root.addView(carStatus, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
            return root
        }
        root.addView(coachRow(), LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = kit.dp(8) })
        // Without the car: 4 rows of 2 (2 rows of 4 in landscape), so every tile stays tall enough to read.
        val tileHost: LinearLayout = if (kit.wide && car3d != null) {
            val side = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            side.addView(car3d, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = kit.dp(8) })
            val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            side.addView(col, LinearLayout.LayoutParams(0, -1, 1.25f))
            root.addView(side, kit.vLp(weight = 1f))
            col
        } else {
            car3d?.let { root.addView(it, kit.vLp(weight = 1.7f)) }
            root
        }
        val tiles = all.chunked(if (kit.wide && car3d == null) 4 else 2)
        for (row in tiles) {
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            for ((key, label) in row) r.addView(carTile(key, label), kit.hLp(1f))
            tileHost.addView(r, kit.vLp(weight = 1f))
            tileRows += r
        }
        carStatus = TextView(a).apply { setTextColor(Style.TEXT2); textSize = 14f; gravity = Gravity.CENTER; setPadding(0, kit.dp(6), 0, 0) }
        root.addView(carStatus, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        return root
    }

    /** The speed, big and light, "km/h" small under it: the first thing the eye finds. */
    private fun speedHero() = LinearLayout(a).apply {
        // Landscape is short: "72 km/h" on one line; portrait: the number big with km/h under it.
        orientation = if (kit.wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = if (kit.wide) Gravity.CENTER or Gravity.BOTTOM else Gravity.CENTER_HORIZONTAL
        setPadding(kit.dp(4), kit.dp(2), kit.dp(4), 0)
        val value = TextView(a).apply {
            text = "—"; textSize = if (kit.wide) 40f else 68f; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(Style.TEXT); gravity = Gravity.CENTER; fontFeatureSettings = Style.TABULAR; includeFontPadding = false
            maxLines = 1
        }
        carValues["speed"] = value
        addView(value)
        addView(TextView(a).apply {
            text = "km/h"; textSize = 13f; setTextColor(Style.TEXT2); gravity = Gravity.CENTER; letterSpacing = 0.08f
            if (kit.wide) setPadding(kit.dp(6), 0, 0, kit.dp(6))
        }.also { carLabels["speed"] = it })
    }

    /**
     * A number as plain text with no box around it: what it is in small grey letters on top, the value under it
     * (as in a car maker's stats screen). The value takes whatever height is left, so nothing is cut off.
     */
    private fun quietTile(key: String, label: String) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(kit.dp(2), if (kit.wide) 0 else kit.dp(2), kit.dp(2), if (kit.wide) 0 else kit.dp(2))
        addView(TextView(a).apply {
            text = label; textSize = 12f; setTextColor(Style.TEXT2); gravity = Gravity.CENTER; letterSpacing = 0.04f; maxLines = 1
        }.also { carLabels[key] = it }, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        val value = TextView(a).apply {
            text = "—"; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setTextColor(Style.TEXT)
            gravity = Gravity.CENTER; fontFeatureSettings = Style.TABULAR; maxLines = 1; includeFontPadding = false
            setAutoSizeTextTypeUniformWithConfiguration(10, 28, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        carValues[key] = value
        addView(value, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = kit.dp(2) })
    }

    private fun carTile(key: String, label: String) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = Style.rounded(Style.SURFACE, kit.dp(Style.R_CARD).toFloat())
        setPadding(kit.dp(8), kit.dp(8), kit.dp(8), kit.dp(8))
        addView(TextView(a).apply { text = label; textSize = 14f; setTextColor(Style.TEXT2); gravity = Gravity.CENTER }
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
            setTextColor(Style.TEXT2); textSize = 15f; gravity = Gravity.CENTER; maxLines = 1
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
        val statusLp = carStatus.layoutParams as LinearLayout.LayoutParams
        val wantWeight = if (p.obdOn) 0f else 1f
        if (statusLp.weight != wantWeight) {
            statusLp.weight = wantWeight; statusLp.height = if (p.obdOn) LinearLayout.LayoutParams.WRAP_CONTENT else 0
            carStatus.textSize = if (p.obdOn) 14f else 20f
            carStatus.layoutParams = statusLp
        }
    }

    private val bodyNow = Runnable { if (DriveModeActivity.onScreen) tick() }
    /** A fresh reading: the Car tab (or the strip above the tabs) shows it straight away. */
    private val liveNow = Runnable {
        if (!DriveModeActivity.onScreen || !a.pagerReady) return@Runnable
        if (a.currentTab() == DriveModeActivity.TAB_CAR) tick() else if (stripShown) updateStrip()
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

    /** [car] over the scene Rust draws; if that fails, the car view draws it all again as before. */
    private fun rustStage(car: DriveCar3DView): View {
        car.rustScene = true
        val frame = android.widget.FrameLayout(a)
        val scene = com.daand.drivemusic.drive.RustSceneView(a, car, { placedNow() }) { why ->
            DriveLog.log("ENGINE: the Rust scene stopped ($why) - drawing it the old way")
            rust?.let { it.onPause(); frame.removeView(it) }; rust = null
            car.rustScene = false
        }
        rust = scene
        frame.addView(scene, -1, -1); frame.addView(car, -1, -1)
        return frame
    }

    /** The map's picture and how it lies under the car now. */
    private fun placedNow(): com.daand.drivemusic.drive.RustSceneView.Placed? {
        val fixed = mapRoad.fresh() ?: return null
        val speedMs = speedMs(fixed.speedMs)
        val pose = mapGlide.shown(fixed.result, fixed.atMs, speedMs, android.os.SystemClock.elapsedRealtime(), headingDeg())
        return com.daand.drivemusic.drive.RustSceneView.Placed(fixed.result, pose, speedMs)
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
        if (heading != null && !com.daand.drivemusic.drive.DemoDrive.active) com.daand.drivemusic.drive.TraceRecorder.motion(heading, Math.round(speedMs * 3.6f))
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
}
