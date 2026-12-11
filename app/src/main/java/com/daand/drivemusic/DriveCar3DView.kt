package com.daand.drivemusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.daand.drivemusic.obd.CarSnapshot

/**
 * The 3D car for Drive Mode's Car tab (see [DriveCar]): live values pinned to the bonnet, roof and tailgate
 * that follow the car as it turns (and fade when the car hides that spot), a glow under the car in the colour
 * of how it is, and the front three-quarter pose held still while you drive.
 */
class DriveCar3DView(context: Context) : Car3DView(context) {
    private val anchorsJson = runCatching { context.assets.open("car3d/anchors.json").use { it.reader().readText() } }.getOrDefault("")
    private val anchors: Map<String, List<DriveCar.Spot>> = DriveCar.parseAnchors(anchorsJson)
    private val ground: DriveCar.Ground? = DriveCar.Ground.parse(anchorsJson)
    private val camera: DriveCar.Camera? = DriveCar.Camera.parse(anchorsJson)
    /** The opening doors, bonnet and tailgate (assets/car3d/doors.json and the pictures in doors/), or null without them. */
    private val doors: CarDoors? = runCatching { context.assets.open("car3d/doors.json").use { it.reader().readText() } }
        .getOrNull()?.let { CarDoors.parse(it) }
    /** The parts open now (from the body computer), how far each is shown open (0..1), and since when it waits. */
    private var doorTarget: Set<String> = emptySet()
    private val doorShown = HashMap<String, Float>()
    /** A part just opened: the car turns to show it, and it swings open once it's there (or after a moment). */
    private var showcase: String? = null
    private var showcaseAt = 0L
    private var lastDoorAt = 0L
    private val sprites = object : android.util.LruCache<String, android.graphics.Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }
    private val missing = HashSet<String>()
    private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val spriteRect = RectF()
    /**
     * Where the road goes and what it looks like (Drive Mode sets it: the phone's motion sensors, the steering
     * angle, the map). Null, or null back: the straight two-lane road. Asked at most every [ROAD_EVERY_MS].
     */
    var roadAround: (() -> com.daand.drivemusic.drive.RoadAround?)? = null
    private var roadGeo: RoadGeo? = null
    /** The last road asked for (for the indicator hint: side roads from the map). */
    private var roadNowCached: com.daand.drivemusic.drive.RoadAround? = null
    private var easedCentre: FloatArray? = null
    private var roadGeoAt = 0L
    /** The parking bay: how far it has slid back since driving off (model units; [DriveCar.BAY_FADE] = gone). */
    private var bayOffset = -1f
    private var parkShown = 0f
    /** Drive Mode: the car stands on a road that moves with your speed while you drive (room kept below it). */
    var showRoad = false
        set(v) { field = v; bottomRoom = if (v && ground != null) 0.16f else 0f }
    private var roadShown = 0f
    /** Following the car from behind (driving) rather than the front view in the bay. */
    private var chasing = false
    /** How far the road has moved under the car (model units), and when the last frame was drawn. */
    private var travelled = 0f
    private var lastDrawAt = 0L
    /** 60 Hz frames passed since the last draw (see [drawUnder]); [fk] turns a per-frame ease share into this draw's. */
    private var frameK = 1f
    private fun fk(share: Float): Float = 1f - Math.pow((1f - share).toDouble(), frameK.toDouble()).toFloat()
    private var speedKmh = 0
    private var dutch = false
    private var speedShown = 0f
    private var rpm: Int? = null
    /** Labels shown (0..1): Drive Mode lets them fade in once the car has arrived from the home screen. */
    var labelAlpha = 1f
        set(v) { field = v; invalidate() }
    private var labels: Map<String, DriveCar.Label> = emptyMap()
    private var glowColor = 0
    /** Shown opacity per spot (0..1), eased towards seen / hidden. */
    private val shown = HashMap<String, Float>()
    private var stillSince = 0L
    private var lastSpeed: Int? = null
    private var speedSeenAt = 0L
    private var lastRpm: Int? = null
    private var rpmSeenAt = 0L
    /** Live values pinned to the car (Drive Mode); the home screen shows the car clean (only what's open). */
    var showLabels = true
    /** Lamps: powered (target) and the shown level easing towards it; braking until [brakeUntil]. */
    private var powered = false
    private var power = 0f
    private var brakeUntil = 0L
    private var brake = 0f
    private var lastKmh: Int? = null
    /** Doors and lamps from the body computer (null = not known: lamps follow [powered] instead). */
    private var body: com.daand.drivemusic.obd.Body? = null
    private val blinkers = com.daand.drivemusic.obd.Body.Blinkers()
    /** Lamps shown (0..1), easing towards on / off. */
    private var lights = 0f
    /** How bright the headlights are (side lights only: a dim parking glow) and how far towards high beam. */
    private var beam = 0f
    private var high = 0f
    private var lastKmhAt = 0L
    /** The road scene (eased 0..1): wet road, reversing, the indicator's hint, the headlight cones on the ground. */
    private var wet = 0f
    private var rev = 0f
    private var hintShown = 0f
    private var hintSide = 1
    private var hintTurn = false
    private var lowGround = 0f
    private var fogGround = 0f
    /** Steering wheel angle in degrees (left = +, null = straight): bends the reversing guide lines once wired up. */
    var steeringDeg: Float? = null
        set(v) { if (v != field) { field = v; if (rev > 0f) invalidate() } }
    private val lampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
    }
    private val d = resources.displayMetrics.density

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f * d; style = Paint.Style.STROKE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14 * resources.displayMetrics.scaledDensity; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = Style.TABULAR
    }

    init {
        contentDescription = "Your car in 3D with live values. Drag sideways to turn it."
        // Room above the roof for its label.
        topInset = (30 * d).toInt()
    }

    /** New reading (every second on the Car tab). */
    fun update(s: CarSnapshot?, rangeKm: Int?, resting: Boolean, dutch: Boolean) {
        val now = System.currentTimeMillis()
        this.dutch = dutch
        // A reading now and then comes without the speed or the revs (a question missed, the quick lane's answer):
        // that is not the engine stopping. Only gone for [DriveCar.READING_GONE_MS] counts - else at a crawl or a red
        // light one gap swung the camera to the front, faded the road and put the car back in its parking bay.
        s?.speedKmh?.let { lastSpeed = it; speedSeenAt = now }
        val speedNow = s?.speedKmh ?: lastSpeed?.takeIf { s != null && now - speedSeenAt < DriveCar.READING_GONE_MS }
        s?.rpm?.takeIf { s.engineRunning }?.let { lastRpm = it; rpmSeenAt = now }
        speedKmh = speedNow ?: 0
        val newRpm = s?.rpm?.takeIf { s.engineRunning } ?: lastRpm?.takeIf { s != null && now - rpmSeenAt < DriveCar.READING_GONE_MS }
        if ((newRpm == null) != (rpm == null)) invalidate()
        rpm = newRpm
        val moving = (speedNow ?: 0) >= DriveCar.MOVING_KMH
        if (moving || stillSince == 0L) stillSince = now
        // The camera: from the front in the bay when parked, behind and zoomed out while driving. Never spins by
        // itself here; something open turns the car to show it (a finger can still turn it round).
        chasing = DriveCar.chase(chasing, speedNow, newRpm != null, now - stillSince, body?.driverOpen == true)
        autoSpin = false
        if (doorTarget.isEmpty()) glideTo(if (chasing && !benchFrontView) DriveCar.CHASE_FRAME else DriveCar.PARKED_FRAME, if (benchFrontView) 0L else DriveCar.SWING_MS)
        // The bay: there when parked with the engine off, already gone if this screen opens on the move.
        if (bayOffset < 0f) bayOffset = if (speedKmh >= DriveCar.MOVING_KMH) DriveCar.BAY_FADE else 0f
        else if (s != null && newRpm == null && !resting && speedKmh == 0 && bayOffset > 0f) { bayOffset = 0f; invalidate() }
        // Lamps: on while the car answers (ignition on); brake lights when slowing down hard.
        val nowPowered = s != null && com.daand.drivemusic.obd.LastReading.worthKeeping(s)
        // While the car answers and this car is on screen, ask for the doors and lamps too.
        val obd = com.daand.drivemusic.obd.ObdManager
        if (nowPowered && isShown) { obd.wantBody(); obd.wantSteering() }
        steeringDeg = if (nowPowered) obd.steeringDeg() else null
        val b = if (nowPowered) obd.body() else null
        if (b != body) { body = b; invalidate() }
        updateDoors(b)
        blinkers.update(b, now)
        if (blinkers.left || blinkers.right) invalidate()
        if (s != null && DriveCar.braking(lastKmh, s.speedKmh, s.at - lastKmhAt)) brakeUntil = now + DriveCar.BRAKE_HOLD_MS
        if (s?.speedKmh != null && s.at != lastKmhAt) { lastKmh = s.speedKmh; lastKmhAt = s.at }
        if (nowPowered != powered) { powered = nowPowered; invalidate() }
        if (now < brakeUntil || brake > 0f) invalidate()
        val l = if (showLabels) DriveCar.labels(s, rangeKm, resting, dutch, b) else DriveCar.openLabels(b, dutch)
        val g = DriveCar.glow(s, b)
        if (l != labels || g != glowColor) { labels = l; glowColor = g; invalidate() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Drive Mode gives it a share of the screen: take exactly that.
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY)
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Continuous motion is allowed: the app's own setting and the phone's "remove animations". */
    private fun moving() = Motion.enabled && android.animation.ValueAnimator.areAnimatorsEnabled()

    override fun carShake(): Float =
        if (moving() && powered) DriveCar.shake(rpm, android.os.SystemClock.uptimeMillis(), d) else 0f

    /**
     * Time spent drawing on the main thread (ns), summed since the last [takePerf]: [0] the road and everything on the
     * ground, [1] the buildings, [2] all of it under the car; [3] frames. Only for the drive log's PERF line.
     */
    private val perfNs = LongArray(4)

    /** The sums since the last call (see [perfNs]), then cleared; null without a frame. */
    fun takePerf(): LongArray? {
        if (perfNs[3] == 0L) return null
        val out = perfNs.copyOf(); perfNs.fill(0L); return out
    }

    override fun drawUnder(canvas: Canvas, dst: RectF) {
        val t0 = System.nanoTime()
        try { drawUnderTimed(canvas, dst) } finally { perfNs[2] += System.nanoTime() - t0; perfNs[3]++ }
    }

    private fun drawUnderTimed(canvas: Canvas, dst: RectF) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (lastDrawAt == 0L) 0L else minOf(now - lastDrawAt, 100L)
        lastDrawAt = now
        // Eases are tuned per 60 Hz frame: scaled by the real time between draws, so they run at the same pace
        // on the A57's 120 Hz screen, on 60 Hz, and through a dropped frame.
        frameK = if (dt <= 0L) 1f else (dt / 16.667f).coerceIn(0.25f, 4f)
        drawEggsBehind(canvas, dst, now)
        // Zoom out behind the car while driving, back in when parked (eased; drawn from the next frame on).
        val zoomWant = if (chasing && showRoad) DriveCar.CHASE_ZOOM else 1f
        if (zoom != zoomWant) {
            zoom = if (moving()) (zoom + (zoomWant - zoom) * fk(0.04f)).let { if (Math.abs(it - zoomWant) < 0.003f) zoomWant else it } else zoomWant
            postInvalidateOnAnimation()
        }
        if (easePinch(fk(0.12f), roadNowCached?.fromMap == true)) postInvalidateOnAnimation()
        val gr = ground
        if (gr != null && showRoad) {
            // On the road while the engine runs or the car moves, at every angle. Parked, in a bay instead: it
            // slides away behind as the car drives out, and the road takes over.
            val n = frameCount
            val frame = Car3D.frameAt(pos, n)
            val want = if (powered && (rpm != null || speedKmh > 0)) 1f else 0f
            roadShown = if (moving()) (roadShown + (want - roadShown) * fk(0.08f)).let { if (Math.abs(it - want) < 0.01f) want else it } else want
            val parkWant = if (powered) 1f else 0f
            parkShown = if (moving()) (parkShown + (parkWant - parkShown) * fk(0.08f)).let { if (Math.abs(it - parkWant) < 0.01f) parkWant else it } else parkWant
            val off = bayOffset.coerceAtLeast(0f)
            // The speed comes every second or so: the road speeds up and slows down smoothly in between.
            speedShown = if (moving()) speedShown + (speedKmh - speedShown) * fk(0.06f) else speedKmh.toFloat()
            if (speedKmh > 0 && off < DriveCar.BAY_FADE) bayOffset = if (moving()) off + DriveCar.roadMove(speedShown, dt) else DriveCar.BAY_FADE
            val bay = DriveCar.bayAlpha(bayOffset.coerceAtLeast(0f)) * parkShown
            if (roadShown > 0f) {
                if (moving()) travelled += DriveCar.roadMove(speedShown, dt)
                if (Math.abs(speedShown - speedKmh) > 0.2f) postInvalidateOnAnimation()
                if (roadShown * (1f - bay) > 0.01f) { val t0 = System.nanoTime(); drawRoad(canvas, dst, gr, frame, roadShown * (1f - bay)); perfNs[0] += System.nanoTime() - t0 }
            }
            if (roadShown * (1f - bay) > 0.01f && benchSkip and SKIP_SIGNS == 0) drawSignals(canvas, dst, frame, roadShown * (1f - bay))
            if (roadShown * (1f - bay) > 0.01f && benchSkip and SKIP_SIGNS == 0) drawSigns(canvas, dst, frame, roadShown * (1f - bay))
            if (roadShown * (1f - bay) > 0.01f && benchSkip and SKIP_TREES == 0) drawTrees(canvas, dst, frame, roadShown * (1f - bay))
            if (roadShown * (1f - bay) > 0.01f && benchSkip and SKIP_PLACES == 0) drawPlaces(canvas, dst, frame, roadShown * (1f - bay))
            // The town round the car: on the road, and parked in the bay too.
            val town = maxOf(roadShown * (1f - bay), parkShown)
            if (town > 0.01f && benchSkip and SKIP_BUILDINGS == 0) { val t0 = System.nanoTime(); drawBuildings(canvas, dst, frame, town); perfNs[1] += System.nanoTime() - t0 }
            if (bay > 0.01f) drawBay(canvas, dst, gr, frame, bay)
            drawScene(canvas, dst, gr, frame, roadShown * (1f - bay), parkShown)
        }
        drawGlow(canvas, dst)
    }

    private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = com.daand.drivemusic.drive.DriveCar3DViewColors.ROAD }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = EDGE_COLOR }
    /** The edge line of the roads around: drawn as a wider fill under their tarmac. */
    private val aroundEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = EDGE_COLOR }
    /** Lane lines of the roads around: the route's dash colour, fainter. */
    private val aroundLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT; color = DASH_COLOR; alpha = 120; strokeWidth = 2.5f * d }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT; color = DASH_COLOR }
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt(), 0), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
    }
    private val roadPath = android.graphics.Path()
    // Reused every frame by drawOver (no new collections while the car is animating).
    private val shownLabels = HashMap<String, DriveCar.Label>()
    private val hiddenDoors = ArrayList<String>()
    private val placed = ArrayList<RectF>()
    private val pinOrder: List<String> by lazy { listOf(DriveCar.ROOF, DriveCar.BONNET, DriveCar.REAR) + DriveCar.DOORS }

    /** The road around the car in model units (see [roadGeometry]): rebuilt when the road source has news. */
    private class RoadGeo(val centreM: FloatArray, val layout: com.daand.drivemusic.drive.RoadLayout,
                          val surface: FloatArray, val edges: List<FloatArray>, val solid: List<FloatArray>, val sides: List<FloatArray>,
                          val buildings: List<com.daand.drivemusic.drive.Buildings3D.Block> = emptyList(),
                          /** Roundabouts' edges (both sides of each ring), so a ring reads as a roundabout. */
                          val ringEdges: List<FloatArray> = emptyList(),
                          val pose: com.daand.drivemusic.drive.MapRoad.Pose = com.daand.drivemusic.drive.MapRoad.Pose.NONE,
                          /** Every road round the car (model units, moved on to now), drawn under the rest. */
                          val network: List<FloatArray> = emptyList(),
                          /** Car park areas round the car (model units, moved on to now), drawn under the roads. */
                          val parking: List<FloatArray> = emptyList(),
                          /** Water, green areas and woods (model units, moved on to now), drawn under everything. */
                          val land: com.daand.drivemusic.roads.LandAround = com.daand.drivemusic.roads.LandAround.NONE,
                          /** Road markings (model units, moved on to now), by paint. */
                          val marks: com.daand.drivemusic.roads.MarksAround = com.daand.drivemusic.roads.MarksAround.NONE,
                          /** The roads around made wider by an edge line (drawn under them), their solid lane lines and their dashes. */
                          val aroundEdges: List<FloatArray> = emptyList(), val aroundSolid: List<FloatArray> = emptyList(),
                          val aroundDashes: List<FloatArray> = emptyList())

    private fun roadGeometry(now: Long): RoadGeo {
        roadGeo?.let { if (now - roadGeoAt < ROAD_EVERY_MS) return it }
        val since = if (roadGeoAt == 0L) ROAD_EVERY_MS else minOf(now - roadGeoAt, 500L)
        val share = 1f - Math.pow((1f - ROAD_EASE).toDouble(), since / 100.0).toFloat()
        val r = runCatching { roadAround?.invoke() }.getOrNull()
        roadNowCached = r
        // Eased towards the new shape (the map comes once a second, the steering in steps): the road flows, never jumps.
        val target = r?.centre ?: straightRoad
        // First carried along by what moved under the car since last time (the map's dead reckoning), so the easing
        // only smooths real changes (a new route ahead, the map coming or going) and never trails the car in a bend.
        val eased = easedCentre?.takeIf { it.size == target.size }
            ?.let { prev -> r?.step?.let { com.daand.drivemusic.drive.RoadShape.follow(prev, it) } ?: prev }
        // On the map the route is drawn exactly where the map has it: everything round it (the roads around, side
        // roads, markings, car parks, buildings) comes straight from the map, so easing the route alone put it beside
        // its own street - a ghost road, over 2 m off in 11% of the demo's frames, up to 12.7 m (9 Dec 2026). The
        // map's picture is already smooth (the glide between fixes); only the gyro's guess, off the map, is eased.
        val centre = if (eased == null || !moving() || r?.fromMap == true) target.copyOf()
            else com.daand.drivemusic.drive.RoadShape.ease(eased, target, share)
        easedCentre = centre
        val lay = r?.layout ?: com.daand.drivemusic.drive.RoadLayout.TWO_WAY
        val rs = com.daand.drivemusic.drive.RoadShape
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        fun units(a: FloatArray) = FloatArray(a.size) { a[it] / u }
        val rib = rs.ribbon(centre, lay.leftEdge, -lay.rightEdge)
        val left = units(rib.left); val right = units(rib.right)
        val surface = FloatArray(left.size + right.size)
        System.arraycopy(left, 0, surface, 0, left.size)
        for (k in 0 until right.size / 2) { val from = right.size / 2 - 1 - k; surface[left.size + 2 * k] = right[2 * from]; surface[left.size + 2 * k + 1] = right[2 * from + 1] }
        val solid = lay.lines.filter { !it.dashed }.map { units(rs.ribbon(centre, it.offset, 0f).left) }
        val ringEdges = ArrayList<FloatArray>()
        val sides = r?.sideRoads.orEmpty().map { sr ->
            val sb = rs.ribbon(sr.centre, sr.halfWidth, sr.halfWidth)
            val l = units(sb.left); val rr = units(sb.right)
            if (sr.ring) { ringEdges += l; ringEdges += rr }
            FloatArray(l.size + rr.size).also { out ->
                System.arraycopy(l, 0, out, 0, l.size)
                for (k in 0 until rr.size / 2) { val from = rr.size / 2 - 1 - k; out[l.size + 2 * k] = rr[2 * from]; out[l.size + 2 * k + 1] = rr[2 * from + 1] }
            }
        }
        travelledAtGeo = travelled
        // Every road round the car: its outlines (fixed per GPS fix) moved on by the pose, into buffers kept while the
        // fix's picture lasts (rebuilt 30 times a second: no new arrays each time).
        // Only the pieces that can show: the 300 m are there so the road is never missing, but past ~160 m (the
        // drawn route ends at 120 m) nothing is visible.
        val pose = r?.pose ?: com.daand.drivemusic.drive.MapRoad.Pose.NONE
        return RoadGeo(centre, lay, surface, listOf(left, right), solid, sides, r?.buildings.orEmpty(), ringEdges,
            pose, networkPosed.update(r?.network.orEmpty(), pose, u), parkingPosed.update(r?.parking.orEmpty(), pose, u, PARKING_DRAW_M),
            r?.land?.takeIf { it.count > 0 }?.let { l ->
                com.daand.drivemusic.roads.LandAround(landPosed[0].update(l.water, pose, u, LAND_DRAW_M),
                    landPosed[1].update(l.green, pose, u, LAND_DRAW_M), landPosed[2].update(l.wood, pose, u, LAND_DRAW_M))
            } ?: com.daand.drivemusic.roads.LandAround.NONE,
            r?.marks?.takeIf { !it.isEmpty }?.let { m ->
                // Paint and cycle paths far off are a few pixels in the fade: drawn nearer than the roads (less to fill).
                com.daand.drivemusic.roads.MarksAround(markPosed[0].update(m.white, pose, u, MARKS_DRAW_M), markPosed[1].update(m.cycle, pose, u, MARKS_DRAW_M),
                    markPosed[2].update(m.cycleShared, pose, u, MARKS_DRAW_M), markPosed[3].update(m.bus, pose, u, MARKS_DRAW_M), markPosed[4].update(m.shoulder, pose, u),
                    markPosed[5].update(m.cyclePath, pose, u, CYCLE_DRAW_M), markPosed[6].update(m.sidewalk, pose, u, SIDEWALK_DRAW_M))
            } ?: com.daand.drivemusic.roads.MarksAround.NONE,
            aroundEdges = aroundEdgePosed.update(r?.networkEdges.orEmpty(), pose, u),
            aroundSolid = aroundSolidPosed.update(r?.networkSolid.orEmpty(), pose, u, MARKS_DRAW_M),
            aroundDashes = aroundDashPosed.update(r?.networkDashes.orEmpty(), pose, u, MARKS_DRAW_M))
            .also { roadGeo = it; roadGeoAt = now }
    }
    private val straightRoad by lazy { com.daand.drivemusic.drive.RoadShape.build(null) }
    private val networkPosed = Posed()
    private val aroundEdgePosed = Posed()
    private val aroundSolidPosed = Posed()
    private val aroundDashPosed = Posed()
    private val parkingPosed = Posed()
    private val landPosed = Array(3) { Posed() }
    private val markPosed = Array(7) { Posed() }

    /**
     * Outlines placed once per GPS fix (x y pairs, metres, the picture's frame), moved on by the pose every time the road
     * is asked (30 times a second) into buffers kept while the fix's picture lasts: no new arrays each time. Only those
     * within [NETWORK_DRAW_M] (a bounding circle per outline, checked after the pose).
     */
    private class Posed {
        private var src: List<FloatArray>? = null
        private var buf: List<FloatArray> = emptyList()
        private var bounds = FloatArray(0)
        private val shown = ArrayList<FloatArray>()

        fun update(from: List<FloatArray>, pose: com.daand.drivemusic.drive.MapRoad.Pose, u: Float, within: Float = NETWORK_DRAW_M): List<FloatArray> {
            if (from !== src) {
                src = from; buf = from.map { FloatArray(it.size) }
                bounds = FloatArray(from.size * 3).also { b ->
                    for (k in from.indices) {
                        val a = from[k]; var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
                        for (i in 0 until a.size / 2) { minX = minOf(minX, a[2 * i]); maxX = maxOf(maxX, a[2 * i]); minY = minOf(minY, a[2 * i + 1]); maxY = maxOf(maxY, a[2 * i + 1]) }
                        b[3 * k] = (minX + maxX) / 2; b[3 * k + 1] = (minY + maxY) / 2
                        b[3 * k + 2] = kotlin.math.hypot(maxX - minX, maxY - minY) / 2
                    }
                }
            }
            shown.clear()
            for (k in from.indices) {
                val bx = bounds[3 * k]; val by = bounds[3 * k + 1]
                if (kotlin.math.hypot(pose.x(bx, by), pose.y(bx, by)) - bounds[3 * k + 2] > within) continue
                val a = from[k]; val b = buf[k]
                for (i in 0 until a.size / 2) {
                    b[2 * i] = pose.x(a[2 * i], a[2 * i + 1]) / u; b[2 * i + 1] = pose.y(a[2 * i], a[2 * i + 1]) / u
                }
                shown += b
            }
            return shown
        }
    }

    /** A polyline on the ground (model units, x y pairs) in [frame]'s perspective, broken where it passes the camera. */
    /** A ground polyline appended to [into] (many lines, one draw: the edges, the lane lines' dashes). */
    private fun lineInto(dst: RectF, g: DriveCar.Ground, frame: Int, pts: FloatArray, into: android.graphics.Path) {
        var open = false
        for (i in 0 until pts.size / 2) {
            if (!g.project(frame, pts[2 * i], pts[2 * i + 1], gp)) { open = false; continue }
            val x = dst.left + gp.x * dst.width(); val y = dst.top + gp.y * dst.height()
            if (open) into.lineTo(x, y) else { into.moveTo(x, y); open = true }
        }
    }
    private val linesPath = android.graphics.Path()

    /**
     * The road in [frame]'s perspective: where it goes (straight, or bending with the car and the map), its
     * surface and side roads, edges, lane lines (dashes moving with the car), darker when wet; fading out away
     * from the car.
     */
    private val groundPaints by lazy { arrayOf(roadPaint, aroundEdgePaint, aroundLinePaint, parkingPaint, parkingEdge, waterPaint, waterEdge, greenPaint, woodPaint, cyclePathPaint, sidewalkPaint, markPaint, cyclePaint, cycleSharedPaint, busPaint) }

    private fun drawRoad(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, alpha: Float) {
        val geo = roadGeometry(android.os.SystemClock.uptimeMillis())
        // The road is worked out 30 times a second; in between it moves on with the car every frame (a 120 Hz screen
        // otherwise showed it stepping forward - owner, 9 Dec 2026: "the roads look very jumpy").
        g.shiftY = signalMoved()
        try { drawRoadShifted(canvas, dst, g, frame, alpha, geo) } finally { g.shiftY = 0f }
    }

    private fun drawRoadShifted(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, alpha: Float, geo: RoadGeo) {
        // Only the fade oval's box (the mask below clears everything outside it): far less to fill per frame. Taller
        // than the bay's and solid further out: the road ahead used to fade from just past the car's nose, and in
        // perspective 40-120 m ahead is a thin band under the horizon - it hardly showed (owner, 9 Dec 2026: "the road
        // ahead does not render much").
        val ocx = dst.centerX(); val ocy = dst.bottom - dst.height() * 0.15f
        val orx = dst.width() * 0.62f / zoomNow; val ory = dst.height() * ROAD_FADE_RY / zoomNow
        val skip = benchSkip
        val aa = skip and SKIP_AA == 0
        if (groundPaints[0].isAntiAlias != aa) for (pt in groundPaints) pt.isAntiAlias = aa
        // What can be seen at all: the fade's oval (nothing shows outside it), within the view. Ground pieces wholly
        // outside it are not built into the paths (owner, 9 Dec 2026: "have it not render things that cant be seen").
        seenOval[0] = ocx; seenOval[1] = ocy; seenOval[2] = if (skip and SKIP_FADE != 0) 0f else orx; seenOval[3] = ory
        if (skip and SKIP_FADE != 0) seen.set(0f, 0f, width.toFloat(), height.toFloat())
        else seen.set(maxOf(0f, ocx - orx), maxOf(0f, ocy - ory), minOf(width.toFloat(), ocx + orx), minOf(height.toFloat(), ocy + ory))
        // The fade towards the view's edges is in each paint (an oval gradient of its own colour), not an offscreen
        // layer masked afterwards: that layer was a whole extra pass every frame (the bench: p90 77 -> 61 ms).
        fadeOn = skip and SKIP_FADE == 0; fadeAlpha = alpha
        fadeM.setScale(orx, ory); fadeM.postTranslate(ocx, ocy)
        // Water, green areas and woods flat on the ground, under everything (the land map): water with a faint lighter
        // edge, green and wood plain fills. One path and one draw per kind.
        if (skip and SKIP_LAND == 0 && geo.land.count > 0) {
            if (unionGround(g, frame, dst, geo.land.water)) { drawFaded(canvas, unionPath, waterPaint); drawFaded(canvas, unionPath, waterEdge) }
            if (unionGround(g, frame, dst, geo.land.green)) drawFaded(canvas, unionPath, greenPaint)
            if (unionGround(g, frame, dst, geo.land.wood)) drawFaded(canvas, unionPath, woodPaint)
        }
        // Car parks next (above the land): a slightly lighter, flat tarmac with a faint edge. One path for all of
        // them, filled and outlined: with the roads within 300 m drawn, a draw per piece came to 100+ a frame - and the
        // phone's GPU work grows with them (owner, 9 Dec 2026: "major performance issue" in the view from behind).
        if (skip and SKIP_PARKING == 0 && unionGround(g, frame, dst, geo.parking)) { drawFaded(canvas, unionPath, parkingPaint); drawFaded(canvas, unionPath, parkingEdge) }
        // Cycle paths beside the roads (the cycle-path map), under the roads where they cross.
        if (skip and SKIP_CYCLE == 0) fillGround(canvas, g, frame, dst, geo.marks.cyclePath, cyclePathPaint)
        // Sidewalks (the sidewalk map): pale strips over the cycle paths, under the roads.
        if (skip and SKIP_SIDEWALK == 0) fillGround(canvas, g, frame, dst, geo.marks.sidewalk, sidewalkPaint)
        // The roads around, the side roads and hard shoulders: all plain tarmac, so one path and one draw.
        // First the same roads a touch wider in the edge colour: the tarmac on top then leaves an outline only round the
        // outside of all of them together (an edge line never runs across a junction or between two carriageways that touch).
        if (skip and SKIP_AROUND == 0 && unionGround(g, frame, dst, geo.aroundEdges)) drawFaded(canvas, unionPath, aroundEdgePaint)
        if (skip and SKIP_AROUND == 0 && unionGround(g, frame, dst, geo.network, geo.sides, geo.marks.shoulder)) drawFaded(canvas, unionPath, roadPaint)
        // Lane lines of the roads around (the opposite carriageway, crossing roads): faint, under the route's tarmac,
        // so the route's own surface covers them wherever it runs over the same road. One path, one draw.
        if (skip and SKIP_AROUND == 0 && (geo.aroundSolid.isNotEmpty() || geo.aroundDashes.isNotEmpty())) {
            linesPath.reset()
            for (sl in geo.aroundSolid) lineInto(dst, g, frame, sl, linesPath)
            for (dash in geo.aroundDashes) lineInto(dst, g, frame, dash, linesPath)
            if (!linesPath.isEmpty) drawFaded(canvas, linesPath, aroundLinePaint)
        }
        groundPath(g, frame, dst, geo.surface)?.let {
            drawFaded(canvas, it, roadPaint)
            // Rain: the tarmac darker and glossier (the lamps' reflections come with the scene).
            if (wet > 0.01f) { wetPaint.alpha = (wet * 0.38f * 255).toInt(); drawFaded(canvas, it, wetPaint) }
        }
        // Coloured lanes (the road map's tags): red cycle lanes, softer suggestion lanes, darker bus lanes.
        if (skip and SKIP_MARKS == 0) {
            fillGround(canvas, g, frame, dst, geo.marks.bus, busPaint)
            fillGround(canvas, g, frame, dst, geo.marks.cycle, cyclePaint)
            fillGround(canvas, g, frame, dst, geo.marks.cycleShared, cycleSharedPaint)
        }
        // A live traffic jam on the road ahead: the car's half of the road tinted where the queue stands.
        roadNowCached?.jam?.let { j ->
            if (j.fromM.isNaN()) return@let
            val band = com.daand.drivemusic.drive.RoadShape.band(geo.centreM, maxOf(j.fromM, 0f), j.toM,
                geo.layout.mineLeft, geo.layout.rightEdge) ?: return@let
            for (k in band.indices) band[k] /= DriveCar.METRES_PER_UNIT.toFloat()
            jamPaint.color = if (j.kind == com.daand.drivemusic.traffic.Jam.SLOW) Style.AMBER else Style.DANGER
            jamPaint.alpha = 85
            groundPath(g, frame, dst, band)?.let { drawFaded(canvas, it, jamPaint) }
        }
        val rb = rainbowNow()
        edgePaint.color = rb ?: EDGE_COLOR; dashPaint.color = rb ?: DASH_COLOR
        edgePaint.strokeWidth = 2f * d
        // Every edge in one path, every lane line and dash in another: one draw each instead of dozens.
        linesPath.reset()
        for (e in geo.edges) lineInto(dst, g, frame, e, linesPath)
        for (e in geo.ringEdges) lineInto(dst, g, frame, e, linesPath)
        if (!linesPath.isEmpty) drawFaded(canvas, linesPath, edgePaint)
        dashPaint.strokeWidth = 3f * d; dashPaint.style = Paint.Style.STROKE
        linesPath.reset()
        for (sl in geo.solid) lineInto(dst, g, frame, sl, linesPath)
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        for (ln in geo.layout.lines) if (ln.dashed) {
            // The dashes' phase as of when the road was worked out: the ground shift moves them on from there.
            for (dash in com.daand.drivemusic.drive.RoadShape.dashes(geo.centreM, travelledAtGeo * u, offsetX = ln.offset)) {
                for (k in dash.indices) dash[k] /= u
                lineInto(dst, g, frame, dash, linesPath)
            }
        }
        if (!linesPath.isEmpty) drawFaded(canvas, linesPath, dashPaint)
        // White paint the map knows: lane arrows, zebras, shark's teeth, stop lines.
        markPaint.color = rb ?: MARK_COLOR
        if (skip and SKIP_MARKS == 0) fillGround(canvas, g, frame, dst, geo.marks.white, markPaint)
        // Traffic lights ahead (the traffic-lights map): the painted stop line across the car's half of the road.
        roadNowCached?.signals?.let { list ->
            val on = signalMoved()
            for (s in list) {
                val a = signalFade(s.aheadM - on * u)
                if (a <= 0.01f) continue
                for (k in 0 until 8) stopTmp[k] = s.stopLine[k] / u      // moved on by the ground shift
                stopPaint.alpha = (a * 235).toInt()
                groundPath(g, frame, dst, stopTmp)?.let { drawFaded(canvas, it, stopPaint) }
            }
        }
    }

    private var fadeOn = true
    private var fadeAlpha = 1f
    private val fadeM = android.graphics.Matrix()
    private class Fade { var color = 0; var stop = -1f; var shader: RadialGradient? = null }
    private val fades = HashMap<Paint, Fade>()

    /**
     * [path] in [paint], fading out towards the oval set in [fadeM] (solid to [solid] of the way out): the paint gets
     * an oval gradient of its own colour for this draw, its alpha times [fadeAlpha] (the road coming and going).
     */
    private fun drawFaded(canvas: Canvas, path: android.graphics.Path, paint: Paint, solid: Float = ROAD_FADE_SOLID) {
        val a0 = paint.alpha
        paint.alpha = (a0 * fadeAlpha).toInt()
        if (fadeOn) paint.shader = fadeShader(paint, paint.color, solid)
        canvas.drawPath(path, paint)
        paint.shader = null
        paint.alpha = a0
    }

    /** [paint]'s oval gradient: [color] solid to [solid] of the way out to the oval in [fadeM], then clear. */
    private fun fadeShader(paint: Paint, color: Int, solid: Float): Shader {
        val f = fades.getOrPut(paint) { Fade() }
        val c = color or 0xFF000000.toInt()
        if (f.shader == null || f.color != c || f.stop != solid) {
            f.shader = RadialGradient(0f, 0f, 1f, intArrayOf(c, c, c and 0x00FFFFFF), floatArrayOf(0f, solid, 1f), Shader.TileMode.CLAMP)
            f.color = c; f.stop = solid
        }
        f.shader!!.setLocalMatrix(fadeM)
        return f.shader!!
    }
    private val stopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFEDEDED.toInt() }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MARK_COLOR }
    private val cyclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYCLE_COLOR }
    private val cycleSharedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYCLE_SHARED_COLOR }
    private val busPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BUS_COLOR }
    private val cyclePathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYCLE_PATH_COLOR }
    private val sidewalkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SIDEWALK_COLOR }
    private val marksPath = android.graphics.Path()

    /** Many small ground polygons in one path, one draw (arrows and teeth come by the hundred). */
    private fun fillGround(canvas: Canvas, g: DriveCar.Ground, frame: Int, dst: RectF, list: List<FloatArray>, paint: Paint) {
        if (list.isEmpty()) return
        marksPath.reset()
        for (pts in list) addGround(g, frame, dst, pts, marksPath)
        if (!marksPath.isEmpty) drawFaded(canvas, marksPath, paint)
    }
    private val unionPath = android.graphics.Path()

    /** One list into [unionPath] (no vararg array per frame); false when none shows. */
    private fun unionGround(g: DriveCar.Ground, frame: Int, dst: RectF, list: List<FloatArray>): Boolean {
        unionPath.reset()
        for (pts in list) addGround(g, frame, dst, pts, unionPath)
        return !unionPath.isEmpty
    }

    /** Every polygon of [lists] into [unionPath]; false when none shows. */
    private fun unionGround(g: DriveCar.Ground, frame: Int, dst: RectF, vararg lists: List<FloatArray>): Boolean {
        unionPath.reset()
        for (list in lists) for (pts in list) addGround(g, frame, dst, pts, unionPath)
        return !unionPath.isEmpty
    }

    /**
     * One ground polygon (model units) into [into] as a closed contour on screen: clipped in front of the camera,
     * points closer than about a pixel to the last one dropped (far roads come in by the thousand and shrink to
     * nothing on screen), and always wound the same way round - in one path, two overlapping pieces wound opposite
     * ways cancel out under the default fill rule and leave a hole where roads meet.
     */
    private fun addGround(g: DriveCar.Ground, frame: Int, dst: RectF, pts: FloatArray, into: android.graphics.Path) {
        if (!mayShow(g, frame, dst, pts)) return
        val need = pts.size + pts.size / 2 + 4
        if (clipBuf.size < need) clipBuf = FloatArray(need * 2)
        if (screenBuf.size < need) screenBuf = FloatArray(need * 2)
        val c = clipBuf
        val n = g.clipInto(frame, pts, c)
        if (n < 6) return
        val sc = screenBuf
        var m = 0
        val minStep = 0.8f * d
        for (i in 0 until n / 2) {
            if (!g.project(frame, c[2 * i], c[2 * i + 1], gp)) continue
            val x = dst.left + gp.x * dst.width(); val y = dst.top + gp.y * dst.height()
            if (m >= 2 && kotlin.math.abs(x - sc[m - 2]) < minStep && kotlin.math.abs(y - sc[m - 1]) < minStep) continue
            sc[m++] = x; sc[m++] = y
        }
        if (m < 6) return
        var area = 0f
        for (i in 0 until m / 2) {
            val j = (i + 1) % (m / 2)
            area += sc[2 * i] * sc[2 * j + 1] - sc[2 * j] * sc[2 * i + 1]
        }
        if (kotlin.math.abs(area) < 1f) return                   // under a pixel on screen
        if (area > 0) {
            into.moveTo(sc[0], sc[1])
            for (i in 1 until m / 2) into.lineTo(sc[2 * i], sc[2 * i + 1])
        } else {
            into.moveTo(sc[m - 2], sc[m - 1])
            for (i in m / 2 - 2 downTo 0) into.lineTo(sc[2 * i], sc[2 * i + 1])
        }
        into.close()
    }
    private var screenBuf = FloatArray(256)
    private val seen = RectF()
    /** The fade's oval (centre x, y, radii x, y; radius 0 = no oval): nothing shows outside it. */
    private val seenOval = FloatArray(4)

    /**
     * False when ground polygon [pts] is certainly outside [seen]: its bounding box's four corners, all in front of
     * the camera, land on screen in a box that misses it (the ground's perspective keeps a box's inside inside the
     * four corners' outline). Anything reaching behind the camera is kept - the clip deals with that.
     */
    private fun mayShow(g: DriveCar.Ground, frame: Int, dst: RectF, pts: FloatArray): Boolean {
        if (pts.size < 6) return false
        var minX = pts[0]; var maxX = pts[0]; var minY = pts[1]; var maxY = pts[1]
        var i = 2
        while (i < pts.size - 1) {
            val x = pts[i]; val y = pts[i + 1]
            if (x < minX) minX = x else if (x > maxX) maxX = x
            if (y < minY) minY = y else if (y > maxY) maxY = y
            i += 2
        }
        var sx0 = Float.MAX_VALUE; var sx1 = -Float.MAX_VALUE; var sy0 = Float.MAX_VALUE; var sy1 = -Float.MAX_VALUE
        for (k in 0 until 4) {
            val x = if (k and 1 == 0) minX else maxX; val y = if (k < 2) minY else maxY
            if (!g.project(frame, x, y, gp)) return true
            val px = dst.left + gp.x * dst.width(); val py = dst.top + gp.y * dst.height()
            if (px < sx0) sx0 = px; if (px > sx1) sx1 = px; if (py < sy0) sy0 = py; if (py > sy1) sy1 = py
        }
        if (sx1 < seen.left || sx0 > seen.right || sy1 < seen.top || sy0 > seen.bottom) return false
        // Tighter: the box's point nearest the oval's centre still outside the oval = fully faded away (the box's
        // corners beyond the oval are what the far roads near the horizon mostly are, seen from behind the car).
        val rx = seenOval[2]; val ry = seenOval[3]
        if (rx <= 0f || ry <= 0f) return true
        val nx = (seenOval[0].coerceIn(sx0, sx1) - seenOval[0]) / rx
        val ny = (seenOval[1].coerceIn(sy0, sy1) - seenOval[1]) / ry
        return nx * nx + ny * ny < 1f
    }
    private val waterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WATER_COLOR }
    private val waterEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WATER_EDGE_COLOR; style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GREEN_COLOR }
    private val woodPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WOOD_COLOR }
    private val parkingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PARKING_COLOR }
    private val parkingEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PARKING_EDGE_COLOR; style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val jamPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stopTmp = FloatArray(8)

    /**
     * Driven (model units) since the road was last asked (30x a second): traffic lights move on by it straight
     * ahead every frame, like the buildings, rather than stepping a metre at a time at speed.
     */
    private fun signalMoved() = (travelled - travelledAtGeo).coerceIn(0f, 4f / DriveCar.METRES_PER_UNIT.toFloat())

    /** A traffic light shows from [SIGNAL_SHOW_M] ahead, fading in over the 40 m before, and fades out just after it is passed. */
    private fun signalFade(aheadM: Float): Float =
        ((SIGNAL_SHOW_M - aheadM) / 40f).coerceIn(0f, 1f) * ((aheadM + com.daand.drivemusic.drive.MapRoad.SIGNAL_PASSED_M) / 4f).coerceIn(0f, 1f)

    // ---- Traffic lights standing by the road (where they are; red or green isn't known, so the lamps stay dark) ----
    private val polePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8C939C.toInt(); strokeCap = Paint.Cap.ROUND }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF15171A.toInt() }
    private val headEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF5A616B.toInt() }
    private val signalLampPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val headRect = RectF()
    private val sp0 = android.graphics.PointF()
    private val sp1 = android.graphics.PointF()
    private val sp2 = android.graphics.PointF()
    private val sp3 = android.graphics.PointF()

    /** A point (model units, z up) through camera [cam] into [out] (0..1 of the frame); false when it is too near or behind it. */
    private fun project3(cam: FloatArray, x: Float, y: Float, z: Float, out: android.graphics.PointF): Boolean {
        val w = cam[8] * x + cam[9] * y + cam[10] * z + cam[11]
        if (w < com.daand.drivemusic.drive.Buildings3D.MIN_W) return false
        out.set((cam[0] * x + cam[1] * y + cam[2] * z + cam[3]) / w, (cam[4] * x + cam[5] * y + cam[6] * z + cam[7]) / w)
        return true
    }

    /**
     * Each traffic light on the road ahead in [frame]'s perspective: a grey pole at the road's right edge with a
     * dark signal head on top, its three lamps faintly tinted (unlit: the live state is not public). Far ones
     * first; fading in from [SIGNAL_SHOW_M] like the stop line.
     */
    private fun drawSignals(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val list = roadNowCached?.signals
        if (list.isNullOrEmpty()) return
        val cam = camera?.of(frame) ?: return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        val on = signalMoved()
        for (i in list.indices.reversed()) {
            val s = list[i]
            val a = signalFade(s.aheadM - on * u) * alpha
            if (a <= 0.01f) continue
            val x = s.poleX / u; val y = s.poleY / u + on
            if (!project3(cam, x, y, 0f, sp0) || !project3(cam, x, y, POLE_M / u, sp1)) continue
            val bx = dst.left + sp0.x * dst.width(); val by = dst.top + sp0.y * dst.height()
            val tx = dst.left + sp1.x * dst.width(); val ty = dst.top + sp1.y * dst.height()
            val hPx = by - ty
            if (hPx < 3f * d) continue                       // a speck on the horizon: nothing to see yet
            polePaint.alpha = (a * 255).toInt(); polePaint.strokeWidth = (hPx * 0.035f).coerceIn(1f * d, 6f * d)
            canvas.drawLine(bx, by, tx, ty, polePaint)
            // The head: the top 1.1 m of the pole, about a third as wide as it is tall.
            val headH = hPx * HEAD_M / POLE_M; val headW = headH * 0.36f
            headRect.set(tx - headW / 2, ty, tx + headW / 2, ty + headH)
            val rr = headW * 0.25f
            headPaint.alpha = (a * 255).toInt()
            canvas.drawRoundRect(headRect, rr, rr, headPaint)
            headEdge.alpha = (a * 200).toInt(); headEdge.strokeWidth = (headW * 0.06f).coerceAtLeast(0.6f * d)
            canvas.drawRoundRect(headRect, rr, rr, headEdge)
            val lr = headW * 0.3f
            for (k in 0 until 3) {
                signalLampPaint.color = SIGNAL_LAMPS[k]
                signalLampPaint.alpha = (a * 60).toInt()   // faint: unlit lenses, not a state
                canvas.drawCircle(tx, ty + headH * (k + 0.5f) / 3f, lr, signalLampPaint)
            }
        }
    }

    // ---- Road signs by the road (NDW's sign database, municipality borders): drawn as Dutch signs face-on ----
    private val rsFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rsLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val rsText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM }
    private val rsPath = android.graphics.Path()
    private val rsRect = RectF()

    /** The signs on poles by the road's right edge, far to near, each facing the camera, fading like the lights. */
    private fun drawSigns(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val list = roadNowCached?.signs
        if (list.isNullOrEmpty()) return
        val cam = camera?.of(frame) ?: return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        val on = signalMoved()
        for (i in list.indices.reversed()) {
            val sg = list[i]
            val a = signFade(sg.aheadM - on * u) * alpha
            if (a <= 0.01f) continue
            val x = sg.poleX / u; val y = sg.poleY / u + on
            val centreM = SIGN_CENTRE_M + sg.level * SIGN_STACK_STEP_M
            if (!project3(cam, x, y, 0f, sp0) || !project3(cam, x, y, centreM / u, sp1)) continue
            val bx = dst.left + sp0.x * dst.width(); val by = dst.top + sp0.y * dst.height()
            val cx = dst.left + sp1.x * dst.width(); val cy = dst.top + sp1.y * dst.height()
            val ppm = (by - cy) / centreM                       // pixels per metre at the sign
            if (ppm * SIGN_SIZE_M < 4f * d) continue           // a speck on the horizon
            if (sg.level == 0) {
                polePaint.alpha = (a * 255).toInt(); polePaint.strokeWidth = (ppm * 0.07f).coerceIn(1f * d, 5f * d)
                canvas.drawLine(bx, by, cx, cy, polePaint)
            }
            drawSignFace(canvas, sg, cx, cy, ppm * SIGN_SIZE_M, a)
        }
    }

    private val trunkPath = android.graphics.Path()
    private val crownPath = android.graphics.Path()
    private val trunkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TRUNK_COLOR }
    private val crownPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CROWN_COLOR }

    /**
     * The trees beside the road, far to near, standing upright through the camera: a thin trunk (1.2 m) and a round
     * crown (radius 2.2 m, centred 3.5 m up). All trunks are one path, all crowns another, so a forest is two draws.
     * Trunks and crowns fade out by the buildings' oval, in two bands far to near. (No lighter top on the crowns: that would need a third path and
     * draw; the crown is one flat dark green.)
     */
    private fun drawTrees(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val list = roadNowCached?.trees ?: return
        if (list.isEmpty()) return
        val cam = camera?.of(frame) ?: return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        val on = signalMoved()
        val w = dst.width(); val h = dst.height()
        val viewW = width.toFloat(); val viewH = height.toFloat()
        // The buildings' oval: trunks and crowns both fade out with distance through it.
        fadeM.setScale(w * BUILDING_OVAL_RX / zoomNow, h * BUILDING_OVAL_RY / zoomNow)
        fadeM.postTranslate(dst.centerX(), dst.top + h * BUILDING_OVAL_Y)
        fadeOn = benchSkip and SKIP_FADE == 0; fadeAlpha = alpha
        // The list is far to near: two bands (far half, then near half), each trunks then crowns, so a near trunk
        // is never under a far crown. Two reused paths, no layer.
        val n = list.size / 2
        val mid = n / 2
        for (band in 0..1) {
            val from = if (band == 0) 0 else mid
            val to = if (band == 0) mid else n
            trunkPath.rewind(); crownPath.rewind()
            var any = false
            for (k in from until to) {
                val x = list[2 * k] / u; val y = list[2 * k + 1] / u + on
                if (!project3(cam, x, y, 0f, sp0) || !project3(cam, x, y, TREE_TRUNK_M / u, sp3) ||
                    !project3(cam, x, y, TREE_CROWN_M / u, sp1) || !project3(cam, x, y, (TREE_CROWN_M + TREE_CROWN_R_M) / u, sp2)) continue
                val bx = dst.left + sp0.x * w; val by = dst.top + sp0.y * h
                val ty = dst.top + sp3.y * h
                val cx = dst.left + sp1.x * w; val cy = dst.top + sp1.y * h
                val r = Math.abs(cy - (dst.top + sp2.y * h))              // the crown's radius in pixels
                // The view's own size, not [dst] (the car's picture, smaller than the view when zoomed out behind the car).
                if (r < 2f * d || r > viewH * TREE_MAX_CROWN) continue    // a speck on the horizon / a big crown close to the camera (costly, hides the view)
                if (cx + r < 0f || cx - r > viewW || cy + r < 0f || by - r > viewH) continue   // off the view
                val half = r / TREE_CROWN_R_M * TREE_TRUNK_W_M / 2
                trunkPath.moveTo(bx - half, by); trunkPath.lineTo(bx + half, by); trunkPath.lineTo(bx + half, ty); trunkPath.lineTo(bx - half, ty); trunkPath.close()
                crownPath.addCircle(cx, cy, r, android.graphics.Path.Direction.CW)
                any = true
            }
            if (!any) continue
            drawFaded(canvas, trunkPath, trunkPaint, 0.4f)
            drawFaded(canvas, crownPath, crownPaint, 0.4f)
        }
    }

    private val placeIcons = HashMap<Int, LineIcon>()
    private val placeChip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF16181B.toInt() }
    private val placeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF5A616B.toInt(); strokeWidth = 1f * d }
    private val placeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Style.TEXT2; textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM
        setShadowLayer(3f * d, 0f, 0f, Style.BG)
    }
    private val placeBoxes = Array(MAX_PLACE_LABELS) { RectF() }

    /** A place's icon: the fuel pump and the bolt have their own, every other kind of place the pin. */
    private fun placeIcon(category: Int): LineIcon = placeIcons.getOrPut(category) {
        LineIcon(when (category) {
            com.daand.drivemusic.roads.Place.FUEL -> LineIcon.Kind.FUEL
            com.daand.drivemusic.roads.Place.CHARGING -> LineIcon.Kind.BOLT
            else -> LineIcon.Kind.PIN
        }, Style.TEXT)
    }

    /**
     * Shops, fuel, charging points, food and pharmacies near the car as small dark round chips with an icon and the name
     * under them, standing upright at the place (through the camera, like the signs). Nearest first, at most
     * [MAX_PLACE_LABELS] a frame, none that would overlap an earlier one, only within [PLACES_DRAW_M], faded by the buildings' oval.
     */
    private fun drawPlaces(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val r = roadNowCached ?: return
        val list = r.places
        if (list.isEmpty() || r.placesNow.size < list.size * 2) return
        val cam = camera?.of(frame) ?: return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        val on = signalMoved()
        val w = dst.width(); val h = dst.height()
        val ocx = dst.centerX(); val ocy = dst.top + h * BUILDING_OVAL_Y
        val orx = w * BUILDING_OVAL_RX / zoomNow; val ory = h * BUILDING_OVAL_RY / zoomNow
        var shown = 0
        for (i in list.indices) {
            val x = r.placesNow[2 * i] / u; val y = r.placesNow[2 * i + 1] / u + on
            val distM = Math.hypot(x.toDouble(), y.toDouble()) * u
            if (distM > PLACES_DRAW_M || distM < 7.0) continue   // never on top of the car
            if (!project3(cam, x, y, 0f, sp0) || !project3(cam, x, y, PLACE_CHIP_M / u, sp1)) continue
            val by = dst.top + sp0.y * h
            val cx = dst.left + sp1.x * w; val cy = dst.top + sp1.y * h
            val ppm = (by - cy) / PLACE_CHIP_M
            val rad = (ppm * 0.9f).coerceIn(6f * d, 13f * d)
            if (ppm < 2.5f * d || cx + rad < 0f || cx - rad > width || cy + rad < 0f || cy - rad > height) continue
            val tx = (cx - ocx) / orx; val ty = (cy - ocy) / ory
            val a = (1f - (Math.sqrt((tx * tx + ty * ty).toDouble()).toFloat() - 0.4f) / 0.6f).coerceIn(0f, 1f) * alpha
            if (a < 0.05f) continue
            val name = list[i].name
            placeText.textSize = (ppm * 1.1f).coerceIn(8f * d, 11f * d)
            val half = maxOf(rad, placeText.measureText(name) / 2)
            val box = placeBoxes[shown]
            box.set(cx - half, cy - rad, cx + half, cy + rad + placeText.textSize * 1.3f)
            var clash = false
            for (k in 0 until shown) if (RectF.intersects(placeBoxes[k], box)) { clash = true; break }
            if (clash) continue
            val al = (a * 255).toInt()
            placeChip.alpha = (al * 0.88f).toInt(); canvas.drawCircle(cx, cy, rad, placeChip)
            placeRing.alpha = al; canvas.drawCircle(cx, cy, rad, placeRing)
            val ic = placeIcon(list[i].category)
            val s = (rad * 1.15f).toInt()
            ic.setBounds((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt())
            ic.alpha = al; ic.draw(canvas)
            placeText.alpha = al
            canvas.drawText(name, cx, cy + rad + placeText.textSize * 1.05f, placeText)
            if (++shown >= MAX_PLACE_LABELS) break
        }
    }

    private fun signFade(aheadM: Float): Float =
        ((SIGNAL_SHOW_M - aheadM) / 40f).coerceIn(0f, 1f) * ((aheadM + com.daand.drivemusic.drive.MapRoad.SIGNAL_PASSED_M) / 4f).coerceIn(0f, 1f)

    /** One sign's face, [size] px across (a round sign's diameter), centred on ([cx], [cy]). */
    private fun drawSignFace(canvas: Canvas, sg: com.daand.drivemusic.drive.RoadAround.Sign, cx: Float, cy: Float, size: Float, a: Float) {
        val r = size / 2
        val al = (a * 255).toInt()
        fun fill(c: Int) { rsFill.color = c; rsFill.alpha = al }
        fun line(c: Int, w: Float) { rsLine.color = c; rsLine.alpha = al; rsLine.strokeWidth = w }
        fun text(t: String, y: Float, maxW: Float, maxH: Float, c: Int) {
            rsText.color = c; rsText.alpha = al
            rsText.textSize = maxH
            val w = rsText.measureText(t)
            if (w > maxW) rsText.textSize = maxH * maxW / w
            if (rsText.textSize < 5f * d) return
            canvas.drawText(t, cx, y - (rsText.ascent() + rsText.descent()) / 2, rsText)
        }
        when (sg.code) {
            com.daand.drivemusic.roads.RoadSign.SPEED -> {
                fill(SIGN_WHITE); canvas.drawCircle(cx, cy, r, rsFill)
                line(SIGN_RED, r * 0.2f); canvas.drawCircle(cx, cy, r * 0.9f, rsLine)
                if (sg.value > 0) text(sg.value.toString(), cy, r * 1.25f, r * 0.85f, SIGN_BLACK)
            }
            com.daand.drivemusic.roads.RoadSign.PRIORITY, com.daand.drivemusic.roads.RoadSign.PRIORITY_END -> {
                diamond(cx, cy, r); fill(SIGN_WHITE); canvas.drawPath(rsPath, rsFill)
                diamond(cx, cy, r * 0.62f); fill(SIGN_YELLOW); canvas.drawPath(rsPath, rsFill)
                diamond(cx, cy, r); line(SIGN_EDGE, r * 0.05f); canvas.drawPath(rsPath, rsLine)
                if (sg.code == com.daand.drivemusic.roads.RoadSign.PRIORITY_END) {
                    line(SIGN_BLACK, r * 0.07f)
                    for (k in -2..2) { val o = k * r * 0.2f; canvas.drawLine(cx - r * 0.5f + o, cy + r * 0.5f + o, cx + r * 0.5f + o, cy - r * 0.5f + o, rsLine) }
                }
            }
            com.daand.drivemusic.roads.RoadSign.GIVE_WAY -> {
                rsPath.reset(); rsPath.moveTo(cx - r, cy - r * 0.75f); rsPath.lineTo(cx + r, cy - r * 0.75f); rsPath.lineTo(cx, cy + r); rsPath.close()
                fill(SIGN_WHITE); canvas.drawPath(rsPath, rsFill)
                line(SIGN_RED, r * 0.18f); canvas.drawPath(rsPath, rsLine)
            }
            com.daand.drivemusic.roads.RoadSign.STOP -> {
                rsPath.reset()
                for (k in 0 until 8) {
                    val ang = Math.toRadians(22.5 + 45.0 * k)
                    val px = cx + r * Math.cos(ang).toFloat(); val py = cy + r * Math.sin(ang).toFloat()
                    if (k == 0) rsPath.moveTo(px, py) else rsPath.lineTo(px, py)
                }
                rsPath.close()
                fill(SIGN_RED); canvas.drawPath(rsPath, rsFill)
                line(SIGN_WHITE, r * 0.06f); canvas.drawPath(rsPath, rsLine)
                text("STOP", cy, r * 1.4f, r * 0.55f, SIGN_WHITE)
            }
            com.daand.drivemusic.roads.RoadSign.NO_ENTRY -> {
                fill(SIGN_RED); canvas.drawCircle(cx, cy, r, rsFill)
                fill(SIGN_WHITE); rsRect.set(cx - r * 0.7f, cy - r * 0.16f, cx + r * 0.7f, cy + r * 0.16f); canvas.drawRect(rsRect, rsFill)
            }
            com.daand.drivemusic.roads.RoadSign.NO_PARKING -> {
                fill(SIGN_BLUE); canvas.drawCircle(cx, cy, r, rsFill)
                line(SIGN_RED, r * 0.2f); canvas.drawCircle(cx, cy, r * 0.9f, rsLine)
                canvas.drawLine(cx - r * 0.64f, cy - r * 0.64f, cx + r * 0.64f, cy + r * 0.64f, rsLine)
            }
            com.daand.drivemusic.roads.RoadSign.PARKING -> {
                rsRect.set(cx - r, cy - r, cx + r, cy + r)
                fill(SIGN_BLUE); canvas.drawRoundRect(rsRect, r * 0.15f, r * 0.15f, rsFill)
                line(SIGN_WHITE, r * 0.06f); rsRect.inset(r * 0.08f, r * 0.08f); canvas.drawRoundRect(rsRect, r * 0.1f, r * 0.1f, rsLine)
                text("P", cy, r * 1.2f, r * 1.3f, SIGN_WHITE)
            }
            com.daand.drivemusic.roads.RoadSign.TOWN, com.daand.drivemusic.roads.RoadSign.TOWN_END, com.daand.drivemusic.roads.RoadSign.BORDER -> {
                // A place-name plate: white on blue, a little more than twice as wide as a round sign.
                val w = r * 2.6f; val h = r * (if (sg.code == com.daand.drivemusic.roads.RoadSign.BORDER) 1.05f else 0.85f)
                rsRect.set(cx - w, cy - h, cx + w, cy + h)
                fill(SIGN_BLUE); canvas.drawRoundRect(rsRect, r * 0.12f, r * 0.12f, rsFill)
                line(SIGN_WHITE, r * 0.06f); rsRect.inset(r * 0.1f, r * 0.1f); canvas.drawRoundRect(rsRect, r * 0.08f, r * 0.08f, rsLine)
                val name = sg.text.orEmpty()
                if (sg.code == com.daand.drivemusic.roads.RoadSign.BORDER) {
                    text("Gemeente", cy - h * 0.42f, w * 1.7f, h * 0.42f, SIGN_WHITE)
                    if (name.isNotEmpty()) text(name, cy + h * 0.25f, w * 1.8f, h * 0.62f, SIGN_WHITE)
                } else {
                    if (name.isNotEmpty()) text(name, cy, w * 1.8f, h * 0.9f, SIGN_WHITE)
                    if (sg.code == com.daand.drivemusic.roads.RoadSign.TOWN_END) {
                        line(SIGN_RED, r * 0.16f); canvas.drawLine(cx - w * 0.85f, cy + h * 0.7f, cx + w * 0.85f, cy - h * 0.7f, rsLine)
                    }
                }
            }
        }
    }

    private fun diamond(cx: Float, cy: Float, r: Float) {
        rsPath.reset(); rsPath.moveTo(cx, cy - r); rsPath.lineTo(cx + r, cy); rsPath.lineTo(cx, cy + r); rsPath.lineTo(cx - r, cy); rsPath.close()
    }

    private val wetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF07090C.toInt() }

    // ---- 3D buildings along the real road (the buildings map) ----
    private val buildingMesh = com.daand.drivemusic.drive.Buildings3D.Mesh()
    private val buildingPaint = Paint()
    private val buildingLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x40D8DEE6 }
    private val BUILDING_LINE_ALPHA = 0x40
    private var buildingVerts = FloatArray(0)
    private var buildingLines = FloatArray(0)
    /** Buildings shown (0..1): they rise out of the ground when the map has them, and sink when it doesn't. */
    private var buildingsShown = 0f
    private var lastBuildings: List<com.daand.drivemusic.drive.Buildings3D.Block> = emptyList()
    /** The pose that goes with [lastBuildings]: while they sink away they stay where they were, not jump. */
    private var lastPose = com.daand.drivemusic.drive.MapRoad.Pose.NONE
    /** What the car had travelled (model units) when the road was last asked: buildings move on smoothly from there. */
    private var travelledAtGeo = 0f

    /**
     * The buildings round the car in [frame]'s perspective: flat-shaded blocks, painted far to near in one
     * drawVertices, with thin outlines; buildings over the car's picture only when they stand behind it; the
     * same fade oval as the road (a taller one: buildings rise above it).
     */
    private fun drawBuildings(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val cam = camera?.of(frame) ?: return
        val r = roadGeometry(android.os.SystemClock.uptimeMillis())
        val list = r?.buildings.orEmpty()
        if (list.isNotEmpty()) { lastBuildings = list; lastPose = r?.pose ?: com.daand.drivemusic.drive.MapRoad.Pose.NONE }
        val want = if (list.isNotEmpty()) 1f else 0f
        buildingsShown = if (moving()) (buildingsShown + (want - buildingsShown) * fk(0.05f)).let { if (Math.abs(it - want) < 0.01f) want else it } else want
        if (buildingsShown < 0.01f || lastBuildings.isEmpty()) return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        // Where the road says the car is (the pose), plus what it drove since that was asked, straight on.
        val pose = lastPose
        val e = (travelled - travelledAtGeo) * u
        val ox = pose.ox - e * kotlin.math.sin(pose.turn); val oy = pose.oy - e * kotlin.math.cos(pose.turn)
        buildingMesh.build(lastBuildings, -oy, cam, u, BUILDING_WALL, BUILDING_ROOF, pose.turn, ox)
        val n = buildingMesh.vertCount
        if (n == 0) return
        if (buildingVerts.size < n * 2) buildingVerts = FloatArray(buildingMesh.verts.size)
        val sv = buildingMesh.verts
        for (i in 0 until n) {
            buildingVerts[2 * i] = dst.left + sv[2 * i] * dst.width()
            buildingVerts[2 * i + 1] = dst.top + sv[2 * i + 1] * dst.height()
        }
        // Their own fade oval: higher and wider than the road's (buildings stand up above the car).
        val ocx = dst.centerX(); val ocy = dst.top + dst.height() * BUILDING_OVAL_Y
        val orx = dst.width() * BUILDING_OVAL_RX / zoomNow; val ory = dst.height() * BUILDING_OVAL_RY / zoomNow
        // Faded by a white oval gradient the vertex colours are multiplied with (texture coordinates = the points
        // themselves), not by an offscreen layer masked afterwards - that was a whole extra pass per frame.
        fadeM.setScale(orx, ory); fadeM.postTranslate(ocx, ocy)
        val ba = (alpha * buildingsShown * 255).toInt().coerceIn(0, 255)
        val faded = benchSkip and SKIP_FADE == 0
        buildingPaint.alpha = ba
        buildingPaint.shader = if (faded) fadeShader(buildingPaint, 0xFFFFFFFF.toInt(), 0.4f) else null
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, n * 2, buildingVerts, 0, if (faded) buildingVerts else null, 0,
            buildingMesh.colors, 0, null, 0, 0, buildingPaint)
        buildingPaint.shader = null
        val ln = buildingMesh.lineCount
        if (ln > 0) {
            if (buildingLines.size < ln) buildingLines = FloatArray(buildingMesh.lines.size)
            val sl = buildingMesh.lines
            for (i in 0 until ln / 2) {
                buildingLines[2 * i] = dst.left + sl[2 * i] * dst.width()
                buildingLines[2 * i + 1] = dst.top + sl[2 * i + 1] * dst.height()
            }
            buildingLine.strokeWidth = 1f * d
            buildingLine.alpha = (BUILDING_LINE_ALPHA * ba / 255)
            if (faded) buildingLine.shader = fadeShader(buildingLine, buildingLine.color, 0.4f)
            canvas.drawLines(buildingLines, 0, ln, buildingLine)
            buildingLine.shader = null
        }
    }

    private val bayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BAY_LINE_COLOR }
    private val bayGround = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1E2227.toInt() }
    private val gp = android.graphics.PointF()
    private val bayQuad = FloatArray(8)

    /**
     * The parking bay on the ground in [frame]'s perspective: a patch of tarmac and the painted lines, cut where
     * they would pass the camera, fading out towards the view's edges like the road.
     */
    private fun drawBay(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, alpha: Float) {
        val ocx = dst.centerX(); val ocy = dst.bottom - dst.height() * 0.15f
        val orx = dst.width() * 0.62f / zoomNow; val ory = dst.height() * 0.75f / zoomNow
        val layer = canvas.saveLayerAlpha(maxOf(0f, ocx - orx), maxOf(0f, ocy - ory), minOf(width.toFloat(), ocx + orx),
            minOf(height.toFloat(), ocy + ory), (alpha * 255).toInt())
        val off = bayOffset.coerceAtLeast(0f)
        // The tarmac round the bays (it moves with them, so the ground itself is seen to slide away).
        groundPath(g, frame, dst, floatArrayOf(-1.9f, DriveCar.BAY_FRONT - 0.5f + off, 1.9f, DriveCar.BAY_FRONT - 0.5f + off,
            1.9f, DriveCar.BAY_BACK + 0.6f + off, -1.9f, DriveCar.BAY_BACK + 0.6f + off))?.let { canvas.drawPath(it, bayGround) }
        bayPaint.color = rainbowNow() ?: BAY_LINE_COLOR
        val hw = DriveCar.BAY_LINE / 2
        for (l in DriveCar.bayLines(off)) {
            // Each line as a strip on the ground, so it narrows into the distance like a painted line does.
            val dx = l[2] - l[0]; val dy = l[3] - l[1]
            val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat().takeIf { it > 0f } ?: continue
            val nx = -dy / len * hw; val ny = dx / len * hw
            bayQuad[0] = l[0] + nx; bayQuad[1] = l[1] + ny; bayQuad[2] = l[2] + nx; bayQuad[3] = l[3] + ny
            bayQuad[4] = l[2] - nx; bayQuad[5] = l[3] - ny; bayQuad[6] = l[0] - nx; bayQuad[7] = l[1] - ny
            groundPath(g, frame, dst, bayQuad)?.let { canvas.drawPath(it, bayPaint) }
        }
        canvas.save()
        canvas.translate(ocx, ocy)
        canvas.scale(orx, ory)
        canvas.drawRect(-20f, -20f, 20f, 20f, maskPaint)
        canvas.restore()
        canvas.restoreToCount(layer)
    }


    // ---- The road scene: what the car is doing, drawn on the ground at every angle ----
    private val sceneAdd = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
    }
    private val sceneNorm = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sceneLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    /** Per colour: light along a strip (unit x: dark under the bumper, bright just ahead, fading out) times a soft tent across it (unit y -1..1). */
    private val sceneShaders = HashMap<Int, Shader>()
    private val triPts = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f)
    private val triDst = FloatArray(6)
    private val gradMatrix = android.graphics.Matrix()
    private val pA = android.graphics.PointF()
    private val pB = android.graphics.PointF()
    private val pC = android.graphics.PointF()
    private val stripTmp = FloatArray(8)
    private val lowQ = arrayOf(DriveCar.lowBeamQuad(1), DriveCar.lowBeamQuad(-1))
    private val highQ = arrayOf(DriveCar.highBeamQuad(1), DriveCar.highBeamQuad(-1))
    private val fogQ = DriveCar.fogQuad()
    private val poolQ = DriveCar.reversePoolQuad()
    private val lampX = floatArrayOf(DriveCar.HEADLIGHT_X, -DriveCar.HEADLIGHT_X)

    private fun sceneShader(color: Int): Shader = sceneShaders.getOrPut(color) {
        fun a(f: Float) = (color and 0xFFFFFF) or ((f * 255).toInt() shl 24)
        val along = android.graphics.LinearGradient(0f, 0f, 1f, 0f, intArrayOf(a(0f), a(1f), a(0.62f), a(0.2f), a(0f)),
            floatArrayOf(0f, 0.05f, 0.35f, 0.7f, 1f), Shader.TileMode.CLAMP)
        val tent = android.graphics.LinearGradient(0f, -1f, 0f, 1f, intArrayOf(0, 0x26000000, 0x99000000.toInt(), -0x1000000, 0x99000000.toInt(), 0x26000000, 0),
            floatArrayOf(0f, 0.12f, 0.3f, 0.5f, 0.7f, 0.88f, 1f), Shader.TileMode.CLAMP)
        android.graphics.ComposeShader(along, tent, android.graphics.PorterDuff.Mode.DST_IN)
    }

    /**
     * Light on the ground along the middle of trapezoid [q] (see [DriveCar.beamQuad]): one soft strip, as wide as the
     * trapezoid is on average, brightest just past its start and fading to nothing at the far end, drawn as one
     * gradient mapped onto the ground by three projected points. Cut where the ground would pass the camera, so
     * the light has faded before the cut.
     */
    private fun fillGround(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, q: FloatArray, color: Int, strength: Float, paint: Paint) {
        if (strength < 0.012f) return
        val ax = (q[0] + q[2]) / 2; val ay = (q[1] + q[3]) / 2; val bx = (q[4] + q[6]) / 2; val by = (q[5] + q[7]) / 2
        val half = (Math.abs(q[0] - q[2]) + Math.abs(q[4] - q[6])) / 4
        val lim = DriveCar.Ground.MIN_W * 1.3f
        val wa = g.w(frame, ax, ay); val wb = g.w(frame, bx, by)
        if (wa < lim) return
        val t = if (wb >= lim) 1f else (wa - lim) / (wa - wb)
        if (t < 0.05f) return
        val ex = ax + (bx - ax) * t; val ey = ay + (by - ay) * t
        val len = Math.hypot((bx - ax).toDouble(), (by - ay).toDouble()).toFloat()
        if (len < 1e-4f) return
        val nx = -(by - ay) / len * half; val ny = (bx - ax) / len * half
        if (!g.project(frame, ax, ay, pA) || !g.project(frame, ex, ey, pB) || !g.project(frame, ax + nx, ay + ny, pC)) return
        triDst[0] = dst.left + pA.x * dst.width(); triDst[1] = dst.top + pA.y * dst.height()
        triDst[2] = dst.left + pB.x * dst.width(); triDst[3] = dst.top + pB.y * dst.height()
        triDst[4] = dst.left + pC.x * dst.width(); triDst[5] = dst.top + pC.y * dst.height()
        val det = (triDst[2] - triDst[0]) * (triDst[5] - triDst[1]) - (triDst[4] - triDst[0]) * (triDst[3] - triDst[1])
        if (Math.abs(det) < 4f) return
        gradMatrix.setPolyToPoly(triPts, 0, triDst, 0, 3)
        val sh = sceneShader(color)
        sh.setLocalMatrix(gradMatrix)
        paint.shader = sh
        paint.alpha = (strength.coerceIn(0f, 1f) * 255).toInt()
        // The area to fill: the strip a good deal wider than its soft edges, so they are never cut.
        stripTmp[0] = ax + nx * 1.7f; stripTmp[1] = ay + ny * 1.7f; stripTmp[2] = ex + nx * 1.7f; stripTmp[3] = ey + ny * 1.7f
        stripTmp[4] = ex - nx * 1.7f; stripTmp[5] = ey - ny * 1.7f; stripTmp[6] = ax - nx * 1.7f; stripTmp[7] = ay - ny * 1.7f
        groundPath(g, frame, dst, stripTmp)?.let { canvas.drawPath(it, paint) }
        paint.shader = null
    }

    private fun cone(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, q: FloatArray, color: Int, strength: Float) =
        fillGround(canvas, dst, g, frame, q, color, strength, sceneAdd)

    private fun drawScene(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, roadK: Float, sceneA: Float) {
        val lowS = lowGround * (1f - 0.5f * high)
        val wetK = wet * roadK
        val hint = hintShown * roadK
        if (sceneA < 0.01f || (lowS < 0.01f && high < 0.01f && fogGround < 0.01f && rev < 0.01f && wetK < 0.01f && hint < 0.01f)) return
        val ocx = dst.centerX(); val ocy = dst.bottom - dst.height() * 0.15f
        val orx = dst.width() * 0.62f / zoomNow; val ory = dst.height() * 0.75f / zoomNow
        // An offscreen layer only while the scene fades in or out (its alpha over everything at once); fully shown,
        // the light pools and streaks fade on their own gradients near the car and need no extra pass per frame.
        val layered = sceneA < 0.99f
        val layer = if (!layered) canvas.save() else canvas.saveLayerAlpha(maxOf(0f, ocx - orx), maxOf(0f, ocy - ory),
            minOf(width.toFloat(), ocx + orx), minOf(height.toFloat(), ocy + ory), (sceneA * 255).toInt())
        // Headlights.
        if (lowS > 0.01f) for (q in lowQ) cone(canvas, dst, g, frame, q, 0xFFFFD9A0.toInt(), lowS)
        if (high > 0.01f) for (q in highQ) cone(canvas, dst, g, frame, q, 0xFFEAF1FF.toInt(), high * 0.9f)
        if (fogGround > 0.01f) cone(canvas, dst, g, frame, fogQ, 0xFFFFE9B8.toInt(), fogGround * 0.8f)
        // Rain: the lamps mirrored in the wet road, streaking towards the camera.
        if (wetK > 0.01f) {
            val head = maxOf(lowS, high, fogGround * 0.6f)
            for (x in lampX) {
                streak(canvas, dst, g, frame, x, DriveCar.FRONT_Y - 0.02f, DriveCar.FRONT_Y - 1.0f, 0.05f, 0xFFFFE6C0.toInt(), wetK * head * 0.5f)
                streak(canvas, dst, g, frame, x, DriveCar.FRONT_Y - 0.02f, DriveCar.FRONT_Y - 1.0f, 0.11f, 0xFFFFE6C0.toInt(), wetK * head * 0.22f)
            }
            val tail = maxOf(lights * 0.5f, brake)
            for (x in lampX) {
                streak(canvas, dst, g, frame, x * 1.2f, DriveCar.REAR_Y + 0.02f, DriveCar.REAR_Y + 0.9f, 0.045f, 0xFFFF3A2A.toInt(), wetK * tail * 0.5f)
                streak(canvas, dst, g, frame, x * 1.2f, DriveCar.REAR_Y + 0.02f, DriveCar.REAR_Y + 0.9f, 0.1f, 0xFFFF3A2A.toInt(), wetK * tail * 0.2f)
            }
        }
        // Reversing: a white pool behind and guide lines (bent with the steering when it is wired up).
        if (rev > 0.01f) {
            cone(canvas, dst, g, frame, poolQ, 0xFFEAF2FF.toInt(), rev * 0.8f)
            drawGuides(canvas, dst, g, frame, rev)
        }
        if (hint > 0.01f) drawHint(canvas, dst, g, frame, hint)
        if (layered) {
            canvas.save()
            canvas.translate(ocx, ocy)
            canvas.scale(orx, ory)
            canvas.drawRect(-20f, -20f, 20f, 20f, maskPaint)
            canvas.restore()
        }
        canvas.restoreToCount(layer)
    }

    private fun streak(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, x: Float, y0: Float, y1: Float, hw: Float, color: Int, strength: Float) {
        stripTmp[0] = x + hw; stripTmp[1] = y0; stripTmp[2] = x - hw; stripTmp[3] = y0
        stripTmp[4] = x - hw; stripTmp[5] = y1; stripTmp[6] = x + hw; stripTmp[7] = y1
        fillGround(canvas, dst, g, frame, stripTmp, color, strength, sceneAdd)
    }

    private fun drawGuides(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, k: Float) {
        val lines = DriveCar.reverseGuides(steeringDeg)
        val n = lines[0].size / 2
        sceneLine.color = 0xFFFFFFFF.toInt(); sceneLine.strokeWidth = 2.2f * d
        for (line in lines) {
            var px = 0f; var py = 0f; var have = false
            for (i in 0 until n) {
                if (!g.project(frame, line[2 * i], line[2 * i + 1], gp)) { have = false; continue }
                val x = dst.left + gp.x * dst.width(); val y = dst.top + gp.y * dst.height()
                if (have) { sceneLine.alpha = (k * (0.62f - 0.4f * i / (n - 1)) * 255).toInt(); canvas.drawLine(px, py, x, y, sceneLine) }
                px = x; py = y; have = true
            }
        }
        // Distance ticks across at 1, 2 and 3 m.
        sceneLine.strokeWidth = 1.6f * d
        for (i in intArrayOf(n / 3, 2 * n / 3, n - 1)) {
            if (!g.project(frame, lines[0][2 * i], lines[0][2 * i + 1], gp)) continue
            val x0 = dst.left + gp.x * dst.width(); val y0 = dst.top + gp.y * dst.height()
            if (!g.project(frame, lines[1][2 * i], lines[1][2 * i + 1], gp)) continue
            sceneLine.alpha = (k * (0.5f - 0.3f * i / (n - 1)) * 255).toInt()
            canvas.drawLine(x0, y0, dst.left + gp.x * dst.width(), dst.top + gp.y * dst.height(), sceneLine)
        }
    }

    /** The indicator's hint: chevrons running into the next lane above [DriveCar.LANE_HINT_KMH], else a turn arrow. */
    private fun drawHint(canvas: Canvas, dst: RectF, g: DriveCar.Ground, frame: Int, k: Float) {
        val now = System.currentTimeMillis()
        val lit = (now / DriveCar.BLINK_MS) % 2 == 0L
        val side = hintSide
        sceneNorm.color = DriveCar.AMBER
        if (!hintTurn) {
            val cx = DriveCar.laneX(side); val hw = 0.4f
            val env = if (moving()) DriveCar.blinkPulse(now) else if (lit) 1f else 0.15f
            stripTmp[0] = cx + hw; stripTmp[1] = 0.6f; stripTmp[2] = cx - hw; stripTmp[3] = 0.6f
            stripTmp[4] = cx - hw; stripTmp[5] = -1.7f; stripTmp[6] = cx + hw; stripTmp[7] = -1.7f
            fillGround(canvas, dst, g, frame, stripTmp, DriveCar.AMBER, k * env * 0.3f, sceneAdd)
            val phase = if (lit) DriveCar.blinkPhase(now) * 2f else 2f
            for (i in 0 until CHEVRONS) {
                val a = if (moving()) (if (lit) 0.12f + 0.88f * DriveCar.chevronAlpha(i, CHEVRONS, phase) else 0f) else (if (lit) 0.8f else 0.12f)
                val far = 1f - 0.55f * i / CHEVRONS
                sceneNorm.alpha = (k * a * far * 0.85f * 255).toInt().coerceIn(0, 255)
                if (sceneNorm.alpha > 2) groundPath(g, frame, dst, DriveCar.chevron(side, i, CHEVRONS))?.let { canvas.drawPath(it, sceneNorm) }
            }
        } else {
            val env = if (moving()) 0.12f + 0.88f * DriveCar.blinkPulse(now) else if (lit) 1f else 0.15f
            val arrow = DriveCar.turnArrow(side)
            val n = arrow.shaft.size / 2
            sceneLine.color = DriveCar.AMBER; sceneLine.strokeWidth = 4f * d
            for (i in 1 until n) {
                if (!g.project(frame, arrow.shaft[2 * i - 2], arrow.shaft[2 * i - 1], gp)) continue
                val x0 = dst.left + gp.x * dst.width(); val y0 = dst.top + gp.y * dst.height()
                if (!g.project(frame, arrow.shaft[2 * i], arrow.shaft[2 * i + 1], gp)) continue
                sceneLine.alpha = (k * env * (0.85f - 0.4f * i / n) * 255).toInt().coerceIn(0, 255)
                canvas.drawLine(x0, y0, dst.left + gp.x * dst.width(), dst.top + gp.y * dst.height(), sceneLine)
            }
            sceneNorm.alpha = (k * env * 0.8f * 255).toInt().coerceIn(0, 255)
            groundPath(g, frame, dst, arrow.head)?.let { canvas.drawPath(it, sceneNorm) }
        }
    }

    /** A ground polygon (model x, y pairs) as a path on screen, cut in front of the camera; null if all behind. */
    private var clipBuf = FloatArray(256)
    private fun groundPath(g: DriveCar.Ground, frame: Int, dst: RectF, pts: FloatArray): android.graphics.Path? {
        val need = pts.size + pts.size / 2 + 4
        if (clipBuf.size < need) clipBuf = FloatArray(need * 2)
        val c = clipBuf
        val n = g.clipInto(frame, pts, c)
        if (n < 6) return null
        roadPath.reset()
        for (i in 0 until n / 2) {
            if (!g.project(frame, c[2 * i], c[2 * i + 1], gp)) continue
            val x = dst.left + gp.x * dst.width(); val y = dst.top + gp.y * dst.height()
            if (roadPath.isEmpty) roadPath.moveTo(x, y) else roadPath.lineTo(x, y)
        }
        roadPath.close()
        return roadPath
    }

    /** The open doors, bonnet and tailgate (see [CarDoors]), easing open and shut. */
    private fun updateDoors(b: com.daand.drivemusic.obd.Body?) {
        val d = doors ?: return
        val open = CarDoors.openParts(b).filterTo(HashSet()) { it in d.parts }
        if (open == doorTarget) return
        val opened = CarDoors.ORDER.firstOrNull { it in open && it !in doorTarget }
        doorTarget = open
        if (opened != null) {
            // Turn to where it shows best (the driver's door: the usual front three-quarter view).
            showcase = opened; showcaseAt = android.os.SystemClock.uptimeMillis()
            d.parts[opened]?.show?.takeIf { it >= 0 }?.let { glideTo(it) }
            autoSpin = false
        } else if (showcase !in open) showcase = null
        invalidate()
    }

    private fun sprite(file: String): android.graphics.Bitmap? {
        sprites.get(file)?.let { return it }
        if (file in missing) return null
        val bm = runCatching { context.assets.open("car3d/doors/$file.webp").use { android.graphics.BitmapFactory.decodeStream(it) } }.getOrNull()
        if (bm == null) { missing += file; return null }
        sprites.put(file, bm)
        return bm
    }

    override fun drawOnCar(canvas: Canvas, dst: RectF, frame: Int) {
        val d = doors ?: return
        if (doorTarget.isEmpty() && doorShown.isEmpty()) return
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (lastDoorAt == 0L || now - lastDoorAt > 100L) 16L else now - lastDoorAt
        lastDoorAt = now
        var swinging = false
        for (part in CarDoors.ORDER) {
            val target = if (part in doorTarget) 1f else 0f
            var p = doorShown[part] ?: 0f
            // The part just opened waits until the car has turned to show it (at most a second and a half).
            val waiting = part == showcase && target == 1f && p == 0f && frame != d.parts[part]?.show && now - showcaseAt < 1_500L
            p = when {
                waiting -> 0f
                !Motion.enabled -> target
                p < target -> minOf(target, p + dt / CarDoors.SWING_MS.toFloat())
                else -> maxOf(target, p - dt / CarDoors.SWING_MS.toFloat())
            }
            if (p != target) swinging = true
            if (p <= 0f && target == 0f) { doorShown.remove(part); continue }
            doorShown[part] = p
            for (draw in d.pick(part, frame, CarDoors.ease(p))) {
                val bm = sprite(draw.file) ?: continue
                spriteRect.set(dst.left + draw.box[0] * dst.width(), dst.top + draw.box[1] * dst.height(),
                    dst.left + (draw.box[0] + draw.box[2]) * dst.width(), dst.top + (draw.box[1] + draw.box[3]) * dst.height())
                spritePaint.alpha = (draw.alpha * 255).toInt().coerceIn(0, 255)
                canvas.drawBitmap(bm, null, spriteRect, spritePaint)
            }
        }
        if (swinging) postInvalidateOnAnimation()
    }

    private var glowShaderColor = 0
    /** Lamp gradients drawn once on a unit circle per colour pair and brightness step, then scaled into place. */
    private val lampShaders = HashMap<Triple<Int, Int, Int>, Shader>()

    // ---- The street the car is on, small and grey under the car (owner, 9 Dec 2026: to compare real drives) ----
    private var streetShown = 0f
    private var streetLabel = ""
    private val streetText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Style.TEXT2; textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setShadowLayer(4f * resources.displayMetrics.density, 0f, 0f, Style.BG)
    }

    /**
     * The map's name for the street under the car, centred at the bottom of the car's picture. A new name fades the
     * old one out first, then in (no flicker of a junction's side road: it is the matched road's own name).
     */
    private fun drawStreetName(canvas: Canvas, dst: RectF) {
        val name = roadNowCached?.takeIf { it.fromMap && roadShown > 0.5f }?.streetName
        val target = if (name != null && name == streetLabel) 1f else 0f
        if (name != null && name != streetLabel && streetShown <= 0.02f) streetLabel = name
        streetShown = if (Motion.enabled) (streetShown + (target - streetShown) * fk(0.15f)).let { if (Math.abs(it - target) < 0.02f) target else it }
            else { if (name != null) streetLabel = name; if (name != null) 1f else 0f }
        if (streetShown != target || (name != null && name != streetLabel)) invalidate()
        if (streetShown <= 0.01f || streetLabel.isEmpty()) return
        streetText.textSize = 13f * resources.displayMetrics.scaledDensity
        streetText.alpha = (streetShown * 230).toInt()
        val maxW = dst.width() * 0.8f
        if (streetFitFor != streetLabel || streetFitW != maxW) {
            streetFit = android.text.TextUtils.ellipsize(streetLabel, android.text.TextPaint(streetText), maxW,
                android.text.TextUtils.TruncateAt.END).toString()
            streetFitFor = streetLabel; streetFitW = maxW
        }
        canvas.drawText(streetFit, dst.centerX(), minOf(dst.bottom, height.toFloat()) - 10f * d, streetText)
    }
    private var streetFit = ""
    private var streetFitFor = ""
    private var streetFitW = 0f

    // ---- The speed limit from the road map: a round Dutch road sign in the corner ----
    private var limitShown = 0f
    private var limitKmh = 0
    private val signFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF4F4F2.toInt() }
    private val signRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = SIGN_RED }
    private val signText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF16181B.toInt(); textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /** The map's limit for the road the car is on, top left; fades in and out with the map. Over it: a red ring that fills. */
    private fun drawSpeedLimit(canvas: Canvas) {
        val want = roadNowCached?.speedLimitKmh?.takeIf { it in 5..130 && roadShown > 0.5f } ?: 0
        if (want > 0) limitKmh = want
        val target = if (want > 0) 1f else 0f
        limitShown = if (Motion.enabled) (limitShown + (target - limitShown) * fk(0.12f)).let { if (Math.abs(it - target) < 0.02f) target else it } else target
        if (limitShown != target) invalidate()
        if (limitShown <= 0.01f || limitKmh <= 0) return
        val r = 22f * d
        val cx = 16f * d + r; val cy = 16f * d + r
        val a = (limitShown * 255).toInt()
        val over = speedKmh > limitKmh + 4
        signFill.alpha = a
        canvas.drawCircle(cx, cy, r, signFill)
        signRing.alpha = a
        signRing.strokeWidth = (if (over) 6.5f else 4.5f) * d
        canvas.drawCircle(cx, cy, r - signRing.strokeWidth / 2, signRing)
        signText.alpha = a
        signText.textSize = (if (limitKmh >= 100) 15f else 18f) * resources.displayMetrics.scaledDensity
        canvas.drawText(limitKmh.toString(), cx, cy - (signText.ascent() + signText.descent()) / 2, signText)
    }

    // ---- The next traffic light: a small chip under the speed limit, "120 m" ----
    private var chipShown = 0f
    private var chipM = 0
    private var chipLabel = ""
    private val chipBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE61A1D21.toInt() }
    private val chipIcon = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFE6E8EB.toInt() }
    private val chipText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE6E8EB.toInt(); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val chipRect = RectF()

    /**
     * How far the next traffic light on the road is, top left under the speed limit sign: a line-drawn traffic
     * light and the distance (rounded to 10 m, to 50 m further out). Fades in and out with the map.
     */
    private fun drawSignalChip(canvas: Canvas) {
        val next = roadNowCached?.nextSignal?.takeIf { roadShown > 0.5f && it.aheadM in 0f..SIGNAL_SHOW_M }
        if (next != null) DriveCar.signalDistance(next.aheadM).let { if (it != chipM) { chipM = it; chipLabel = "$it m" } }
        val target = if (next != null) 1f else 0f
        chipShown = if (Motion.enabled) (chipShown + (target - chipShown) * fk(0.12f)).let { if (Math.abs(it - target) < 0.02f) target else it } else target
        if (chipShown != target) invalidate()
        if (chipShown <= 0.01f) return
        val a = (chipShown * 255).toInt()
        // Under the speed sign, sliding up into its place as the sign fades out (not jumping).
        val top = 16f * d + 52f * d * limitShown
        val label = chipLabel
        chipText.textSize = 15f * resources.displayMetrics.scaledDensity
        val h = 32f * d
        val w = 12f * d + 10f * d + 8f * d + chipText.measureText(label) + 12f * d
        chipRect.set(16f * d, top, 16f * d + w, top + h)
        chipBg.alpha = (chipShown * 0xE6).toInt()
        canvas.drawRoundRect(chipRect, h / 2, h / 2, chipBg)
        // The icon: a rounded box with three lamps, line-drawn like the app's other icons.
        val ix = chipRect.left + 12f * d; val iy = top + 7f * d
        chipIcon.alpha = a; chipIcon.strokeWidth = 1.5f * d
        chipRect.set(ix, iy, ix + 10f * d, iy + 18f * d)
        canvas.drawRoundRect(chipRect, 3f * d, 3f * d, chipIcon)
        for (k in 0 until 3) canvas.drawCircle(ix + 5f * d, iy + (3.5f + 5.5f * k) * d, 1.6f * d, chipIcon)
        chipText.alpha = a
        canvas.drawText(label, ix + 10f * d + 8f * d, top + h / 2 - (chipText.ascent() + chipText.descent()) / 2, chipText)
    }

    // ---- A live traffic jam ahead (NDW): a chip under the others, "Jam in 2.4 km · +14 min" ----
    private var jamShown = 0f
    private var jamLabel = ""
    private var jamKey = ""
    private var jamColor = Style.DANGER
    private val jamDot = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawJamChip(canvas: Canvas) {
        val j = roadNowCached?.jam?.takeIf { roadShown > 0.5f }
        if (j != null) {
            val tj = com.daand.drivemusic.traffic.TrafficJams
            val delay = if (j.delayS >= 60) " · +${Math.round(j.delayS / 60f)} min" else ""
            // Rounded calmly (the label changes every 100 m at most, not every frame).
            val label = if (j.inJam) (if (dutch) "File · nog ${tj.distance(j.lengthM.toFloat(), true)}" else "Jam · ${tj.distance(j.lengthM.toFloat(), false)} to go")
                else (if (dutch) "File over ${tj.distance(j.aheadM, true)}" else "Jam in ${tj.distance(j.aheadM, false)}") + delay
            if (label != jamKey) { jamKey = label; jamLabel = label }
            jamColor = if (j.kind == com.daand.drivemusic.traffic.Jam.SLOW) Style.AMBER else Style.DANGER
        }
        val target = if (j != null) 1f else 0f
        jamShown = if (Motion.enabled) (jamShown + (target - jamShown) * fk(0.12f)).let { if (Math.abs(it - target) < 0.02f) target else it } else target
        if (jamShown != target) invalidate()
        if (jamShown <= 0.01f) return
        val a = (jamShown * 255).toInt()
        // Under the speed sign and the traffic-light chip, moving up as they go.
        val top = 16f * d + 52f * d * limitShown + 40f * d * chipShown
        chipText.textSize = 15f * resources.displayMetrics.scaledDensity
        val h = 32f * d
        val w = 12f * d + 10f * d + 8f * d + chipText.measureText(jamLabel) + 12f * d
        chipRect.set(16f * d, top, 16f * d + w, top + h)
        chipBg.alpha = (jamShown * 0xE6).toInt()
        canvas.drawRoundRect(chipRect, h / 2, h / 2, chipBg)
        // The icon: a short queue, three cars nose to tail (the status colour: red standing, amber slow).
        jamDot.color = jamColor; jamDot.alpha = a
        val ix = chipRect.left + 12f * d; val cy = top + h / 2
        for (k in 0 until 3) {
            chipRect.set(ix, cy - 8f * d + k * 6f * d, ix + 10f * d, cy - 4f * d + k * 6f * d)
            canvas.drawRoundRect(chipRect, 1.5f * d, 1.5f * d, jamDot)
        }
        chipText.alpha = a
        canvas.drawText(jamLabel, ix + 10f * d + 8f * d, top + h / 2 - (chipText.ascent() + chipText.descent()) / 2, chipText)
    }

    // ---- A garage near with live free spaces (RDW): a chip under the others, "P Forum · 11 free" ----
    private var garageShown = 0f
    private var garageLabel = ""
    private var garageColor = Style.GREEN
    private val garageSign = Paint(Paint.ANTI_ALIAS_FLAG)
    private val garageP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM }

    private fun drawGarageChip(canvas: Canvas) {
        val gn = roadNowCached?.garage?.takeIf { roadShown > 0.5f }
        if (gn != null) {
            garageLabel = gn.label(dutch)
            garageColor = when { gn.noRoom -> Style.DANGER; gn.nearlyFull -> Style.AMBER; else -> Style.GREEN }
        }
        val target = if (gn != null) 1f else 0f
        garageShown = if (Motion.enabled) (garageShown + (target - garageShown) * fk(0.12f)).let { if (Math.abs(it - target) < 0.02f) target else it } else target
        if (garageShown != target) invalidate()
        if (garageShown <= 0.01f) return
        val a = (garageShown * 255).toInt()
        // Under the speed sign, the traffic-light chip and the jam chip, moving up as they go.
        val top = 16f * d + 52f * d * limitShown + 40f * d * chipShown + 40f * d * jamShown
        chipText.textSize = 15f * resources.displayMetrics.scaledDensity
        val h = 32f * d
        // At most just over half the view wide (it ran into the fuel chip on the right): a long garage name is cut
        // with an ellipsis, the free spaces after it always kept.
        val maxText = width * 0.56f - (12f + 16f + 8f + 12f) * d
        val label = fitLabel(garageLabel, maxText)
        val w = 12f * d + 16f * d + 8f * d + chipText.measureText(label) + 12f * d
        chipRect.set(16f * d, top, 16f * d + w, top + h)
        chipBg.alpha = (garageShown * 0xE6).toInt()
        canvas.drawRoundRect(chipRect, h / 2, h / 2, chipBg)
        // The icon: a small parking sign, "P" in a rounded square in the status colour (green room, amber nearly full, red full).
        val ix = chipRect.left + 12f * d; val cy = top + h / 2
        garageSign.color = garageColor; garageSign.alpha = a
        chipRect.set(ix, cy - 8f * d, ix + 16f * d, cy + 8f * d)
        canvas.drawRoundRect(chipRect, 3f * d, 3f * d, garageSign)
        garageP.color = Style.BG; garageP.alpha = a; garageP.textSize = 12f * resources.displayMetrics.scaledDensity
        canvas.drawText("P", ix + 8f * d, cy - (garageP.ascent() + garageP.descent()) / 2, garageP)
        chipText.alpha = a
        canvas.drawText(label, ix + 16f * d + 8f * d, cy - (chipText.ascent() + chipText.descent()) / 2, chipText)
    }

    /** [text] within [maxW] in [chipText]: the part before the last " · " shortened with an ellipsis, the rest kept. */
    private fun fitLabel(text: String, maxW: Float): String {
        if (maxW <= 0f || chipText.measureText(text) <= maxW) return text
        val cut = text.lastIndexOf(" · ")
        val tail = if (cut > 0) text.substring(cut) else ""
        val head = if (cut > 0) text.substring(0, cut) else text
        val room = maxW - chipText.measureText(tail) - chipText.measureText("…")
        if (room <= 0f) return text
        val n = chipText.breakText(head, true, room, null)
        return head.substring(0, n).trimEnd() + "…" + tail
    }

    // ---- The easter eggs ([EasterEggs]): snow / fireworks by the date, rainbow road, Turbo's warp. Standing still only ----
    private var scene = EasterEggs.Scene.NONE
    private var sceneAt = 0L
    private var rainbowUntil = 0L
    private var warpUntil = 0L
    private val eggPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val eggTmp = FloatArray(4)
    private fun standing() = speedKmh == 0 && moving()

    /** Rainbow road: the ground under the car cycles through the colours for a while. False (nothing) when moving. */
    fun rainbow(): Boolean {
        if (!standing()) return false
        rainbowUntil = android.os.SystemClock.uptimeMillis() + EasterEggs.RAINBOW_MS; invalidate()
        return true
    }
    /** Turbo: stars streak past behind the car for a while (parked). */
    fun warp() { warpUntil = android.os.SystemClock.uptimeMillis() + EasterEggs.TURBO_MS; invalidate() }

    /** The rainbow colour now, or null when the rainbow road isn't on. */
    private fun rainbowNow(): Int? {
        val now = android.os.SystemClock.uptimeMillis()
        if (now >= rainbowUntil || !standing()) return null
        return EasterEggs.rainbow((now % 4_000L) / 4_000f)
    }

    private fun drawEggsBehind(canvas: Canvas, dst: RectF, now: Long) {
        if (now - sceneAt > 60_000L || sceneAt == 0L) { scene = EasterEggs.scene(java.util.Calendar.getInstance()); sceneAt = now }
        if (!standing()) return
        var busy = now < rainbowUntil
        if (scene == EasterEggs.Scene.FIREWORKS) {
            busy = true
            val w = width.toFloat(); val h = height.toFloat()
            for (b in 0 until EasterEggs.BURSTS) {
                eggPaint.color = EasterEggs.burstColor(b, now)
                for (k in 0 until EasterEggs.SPARKS) {
                    EasterEggs.spark(b, k, now, eggTmp)
                    if (eggTmp[2] <= 0.02f) continue
                    eggPaint.alpha = (eggTmp[2].coerceAtMost(1f) * 230).toInt()
                    canvas.drawCircle(eggTmp[0] * w, eggTmp[1] * h, 1.8f * d, eggPaint)
                }
            }
        }
        if (now < warpUntil) {
            busy = true
            // Stars streaking out from far behind the car, faster the further out (as if it were leaving them behind).
            val cx = dst.centerX(); val cy = dst.top + dst.height() * 0.42f
            val reach = maxOf(width, height) * 0.75f
            val fade = ((warpUntil - now) / 1_500f).coerceIn(0f, 1f) * ((now - (warpUntil - EasterEggs.TURBO_MS)) / 600f).coerceIn(0f, 1f)
            eggPaint.strokeWidth = 2f * d
            for (i in 0 until 60) {
                val a = EasterEggs.rnd(i, 21) * 6.2832f
                val life = 700f + 500f * EasterEggs.rnd(i, 22)
                val t = ((now / life) + EasterEggs.rnd(i, 23)) % 1f
                val r0 = reach * t * t; val r1 = reach * minOf(1f, t + 0.12f).let { it * it }
                val ca = kotlin.math.cos(a); val sa = kotlin.math.sin(a)
                eggPaint.color = if (i % 5 == 0) 0xFF7FB4FF.toInt() else 0xFFFFFFFF.toInt()
                eggPaint.alpha = (fade * t * 220).toInt()
                canvas.drawLine(cx + ca * r0, cy + sa * r0 * 0.6f, cx + ca * r1, cy + sa * r1 * 0.6f, eggPaint)
            }
        }
        if (busy) postInvalidateDelayed(16L)
    }

    /** December: snow drifting down over the whole view (over the car too). */
    private fun drawSnow(canvas: Canvas) {
        if (scene != EasterEggs.Scene.SNOW || !standing()) return
        val now = android.os.SystemClock.uptimeMillis()
        val w = width.toFloat(); val h = height.toFloat()
        eggPaint.color = 0xFFFFFFFF.toInt()
        for (i in 0 until EasterEggs.FLAKES) {
            EasterEggs.flake(i, now, eggTmp)
            eggPaint.alpha = (eggTmp[3] * 255).toInt()
            canvas.drawCircle(eggTmp[0] * w, eggTmp[1] * h, eggTmp[2] * d, eggPaint)
        }
        postInvalidateDelayed(16L)
    }

    private fun drawGlow(canvas: Canvas, dst: RectF) {
        val glowColor = rainbowNow() ?: glowColor
        if (glowColor == 0) return
        // Under the wheels (the frames keep a margin of shadow below the car), not cut off by the view's edge.
        val cx = dst.centerX(); val cy = dst.bottom - dst.height() * 0.2f
        val rx = dst.width() * 0.42f; val ry = dst.height() * 0.12f
        // The same colour as last time: keep its gradient (a new one every frame while driving is wasted work).
        if (glowShaderColor != glowColor || glowPaint.shader == null) {
            glowPaint.shader = RadialGradient(0f, 0f, 1f, intArrayOf((glowColor and 0xFFFFFF) or (0x88 shl 24), (glowColor and 0xFFFFFF) or (0x33 shl 24), 0),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            glowShaderColor = glowColor
        }
        canvas.save()
        canvas.translate(cx, cy); canvas.scale(rx, ry)
        canvas.drawCircle(0f, 0f, 1f, glowPaint)
        canvas.restore()
    }

    override val pinchEnabled get() = showRoad
    override val birdsAllowed get() = roadNowCached?.fromMap == true
    private val birdsEye = com.daand.drivemusic.drive.BirdsEye()

    override fun drawOver(canvas: Canvas, dst: RectF, pos: Float) {
        drawOverCar(canvas, dst, pos)
        // Pinched past the 3D view's limit: the flat map fades in over the whole scene.
        val b = birdsAmount
        val r = roadNowCached
        if (b > 0.01f && r != null) {
            roadGeometry(android.os.SystemClock.uptimeMillis())
            birdsEye.draw(canvas, width.toFloat(), height.toFloat(), b, Style.BG, Style.TEXT, roadNowCached ?: r,
                signalMoved() * DriveCar.METRES_PER_UNIT.toFloat(), d, b)
            drawChips(canvas, dst)
        }
    }

    private fun drawChips(canvas: Canvas, dst: RectF) {
        if (showRoad) { drawSpeedLimit(canvas); drawSignalChip(canvas); drawJamChip(canvas); drawGarageChip(canvas); drawStreetName(canvas, dst) }
    }

    private fun drawOverCar(canvas: Canvas, dst: RectF, pos: Float) {
        drawSnow(canvas)
        if (birdsAmount <= 0.01f || roadNowCached == null) drawChips(canvas, dst)   // else drawn over the bird's-eye map in drawOver
        if (anchors.isEmpty()) return
        var settling = false
        // Lamps first (under the labels). Power on: taillights, then the headlights sweep up after them.
        val now = System.currentTimeMillis()
        fun ease(cur: Float, target: Float, step: Float): Float {
            if (!Motion.enabled) return target
            val st = step * frameK
            val v = if (cur < target) minOf(target, cur + st) else maxOf(target, cur - st)
            if (v != target) settling = true
            return v
        }
        power = ease(power, if (powered) 1f else 0f, 0.035f)
        val b = body
        // The lamps from the body computer when it answers (taught 4 Dec: side lights, low and high beam,
        // fogs); otherwise lit while the car is powered.
        val known = b?.sideLights != null
        val lit = b != null && (b.sideLights == true || b.dipped || b.highBeam == true || b.frontFog == true || b.rearFog == true)
        lights = ease(lights, if (known) (if (lit) 1f else 0f) else power, 0.06f)
        val beamTarget = when {
            !known -> ((lights - 0.35f) / 0.65f).coerceIn(0f, 1f)
            b?.highBeam == true || b?.dipped == true -> 1f
            b?.sideLights == true || b?.frontFog == true -> 0.3f   // the small parking lamps in the headlight units
            else -> 0f
        }
        beam = ease(beam, beamTarget, 0.06f)
        high = ease(high, if (b?.highBeam == true) 1f else 0f, 0.08f)
        wet = ease(wet, if (b?.wipers == true) 1f else 0f, 0.03f)
        rev = ease(rev, if (b?.reverse == true) 1f else 0f, 0.1f)
        lowGround = ease(lowGround, if (b?.dipped == true || b?.highBeam == true) 1f else 0f, 0.06f)
        fogGround = ease(fogGround, if (b?.frontFog == true) 1f else 0f, 0.08f)
        val hintOn = blinkers.left != blinkers.right
        if (hintOn) {
            hintSide = if (blinkers.left) 1 else -1
            val sideRoad = roadNowCached?.sideRoadThatWay(blinkers.left, DriveCar.TURN_MAP_AHEAD_M)
            hintTurn = DriveCar.indicatorHint(blinkers.left, blinkers.right, speedKmh, sideRoad) == DriveCar.IndicatorHint.TURN
        }
        hintShown = ease(hintShown, if (hintOn) 1f else 0f, 0.12f)
        if (moving() && hintShown > 0f) settling = true   // the chevrons run ahead
        val braking = b?.brake ?: (now < brakeUntil)
        brake = ease(brake, if (braking) 1f else 0f, 0.15f)
        if (b?.brake == null && now < brakeUntil) settling = true
        val red = 0xFFFF8070.toInt(); val deepRed = 0xFFFF2A1A.toInt()
        if (lights > 0f || brake > 0f || b?.reverse == true) {
            val tail = (lights / 0.6f).coerceAtMost(1f)
            // High beam: a wider, whiter glow than low beam.
            for (k in DriveCar.HEADLIGHTS) anchors[k]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                lamp(canvas, dst, sp, DriveCar.lampLevel(sp, beam), 0.09f * (1 + 0.4f * high),
                    if (high > 0.5f) 0xFFFFFFFF.toInt() else 0xFFFFF6E8.toInt(), if (high > 0.5f) 0xFFE8F0FF.toInt() else 0xFFFFD9A0.toInt())
            }
            for (k in DriveCar.TAILLIGHTS) anchors[k]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f) * maxOf(tail * 0.55f, brake), 0.05f * (1 + 0.45f * brake), red, deepRed)
                if (b?.reverse == true) lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f) * 0.8f, 0.035f, 0xFFFFFFFF.toInt(), 0xFFE8F0FF.toInt())
            }
            if (brake > 0f) anchors[DriveCar.HIGH_BRAKE]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f) * brake, 0.04f, red, deepRed)
            }
        }
        // Indicators: amber, blinking at the car's own pace (about 85 a minute), front and back of that side.
        if (blinkers.left || blinkers.right) {
            val lit = (now / 350) % 2 == 0L
            if (lit) for ((side, on) in listOf(DriveCar.LEFT_LAMPS to blinkers.left, DriveCar.RIGHT_LAMPS to blinkers.right)) if (on)
                for (k in side) anchors[k]?.let { DriveCar.spotAt(it, pos) }?.let { sp ->
                    lamp(canvas, dst, sp, DriveCar.lampLevel(sp, 1f), 0.055f, 0xFFFFE0A0.toInt(), DriveCar.AMBER)
                }
            // Not every frame: a redraw at the next on/off switch is enough (and lets the screen settle in between).
            postInvalidateDelayed(350 - now % 350)
        }
        // The road moving, the engine trembling, the road fading in or out: draw again next frame.
        if (moving() && ((roadShown > 0f && speedKmh > 0) || (powered && rpm != null) || (roadShown > 0f && roadShown < 1f) ||
                (parkShown > 0f && parkShown < 1f) || (speedKmh > 0 && bayOffset in 0f..DriveCar.BAY_FADE - 0.001f))) settling = true
        // Open doors: an amber glow on the door; a door out of sight (the other side) is named on the roof instead.
        shownLabels.clear(); shownLabels.putAll(labels); hiddenDoors.clear(); placed.clear()
        for (k in DriveCar.DOORS) {
            if (k !in labels) continue
            val sp = anchors[k]?.let { DriveCar.spotAt(it, pos) }
            if (sp == null || !sp.seen) { shownLabels.remove(k); hiddenDoors += labels.getValue(k).text; continue }
            // The door itself swings open on the car: no marker needed (only without the door pictures).
            if (doors?.parts?.keys?.any { CarDoors.spotOf(it) == k } != true) lamp(canvas, dst, sp, 0.75f, 0.07f, 0xFFFFE0A0.toInt(), DriveCar.AMBER)
        }
        if (hiddenDoors.isNotEmpty()) shownLabels[DriveCar.ROOF] = DriveCar.Label(hiddenDoors.joinToString(" · "), DriveCar.AMBER)
        if (shownLabels.isEmpty() || labelAlpha <= 0f) { if (settling) postInvalidateOnAnimation(); return }
        // Roof first (top middle), then the sides: later labels move down out of the way of earlier ones.
        for (key in pinOrder) {
            val label = shownLabels[key] ?: continue
            val spot = anchors[key]?.let { DriveCar.spotAt(it, pos) } ?: continue
            val target = if (spot.seen) 1f else 0f
            val a0 = shown[key] ?: target
            val a = if (Motion.enabled) a0 + (target - a0) * fk(0.35f) else target
            shown[key] = if (Math.abs(a - target) < 0.02f) target else a.also { settling = true }
            if (a < 0.02f) continue
            val px = dst.left + spot.x * dst.width(); val py = dst.top + spot.y * dst.height()
            val tw = text.measureText(label.text)
            val padH = 11 * d; val h = 28 * d
            val w = tw + 2 * padH
            val r = when (key) {
                DriveCar.ROOF -> RectF(px - w / 2, py - h - 18 * d, px + w / 2, py - 18 * d)
                else -> if (spot.x < 0.5f) RectF(px - 28 * d - w, py - h - 14 * d, px - 28 * d, py - 14 * d)
                        else RectF(px + 28 * d, py - h - 14 * d, px + 28 * d + w, py - 14 * d)
            }
            // Keep it on screen and clear of the labels already drawn.
            r.offset(maxOf(0f, 4 * d - r.left) - maxOf(0f, r.right - (width - 4 * d)), maxOf(0f, 2 * d - r.top))
            for (o in placed) if (RectF.intersects(o, r)) r.offset(0f, o.bottom - r.top + 4 * d)
            placed += r
            val alpha = (a * labelAlpha * 255).toInt()
            // Like Tesla's callouts: just the words and a hairline down to the spot - no bubble. A soft shadow
            // keeps the words readable where they cross the car or the road.
            line.color = Style.TEXT2; line.alpha = (alpha * 0.6f).toInt()
            canvas.drawLine(px, py, px.coerceIn(r.left + padH, r.right - padH), r.bottom - 4 * d, line)
            dot.color = label.color ?: Style.TEXT; dot.alpha = alpha; canvas.drawCircle(px, py, 2.4f * d, dot)
            text.setShadowLayer(6 * d, 0f, 0f, Style.BG)
            text.color = label.color ?: Style.TEXT; text.alpha = alpha
            canvas.drawText(label.text, r.left + padH, r.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
        if (settling) postInvalidateOnAnimation()
    }

    /** What the car looks like now, to carry on exactly so on the next screen (see [Handoff]). */
    fun handoffState(rect: RectF?) = Handoff(rect, pos, power, lights, roadShown, travelled, System.currentTimeMillis())

    /** Carry on from [h]: turned the same way, lamps as lit as they were. */
    fun takeOver(h: Handoff) {
        position = h.pos; power = h.power; lights = h.lights; roadShown = h.road; travelled = h.travelled
        invalidate()
    }

    /**
     * The car between the home screen and Drive Mode: where its picture was on the screen and how it looked.
     * Same process, so a plain object; only used within [Handoff.FRESH_MS] of being made.
     */
    data class Handoff(val rect: RectF?, val pos: Float, val power: Float, val lights: Float, val road: Float,
                       val travelled: Float, val at: Long) {
        fun fresh(now: Long = System.currentTimeMillis()) = now - at < FRESH_MS
        companion object { const val FRESH_MS = 3_000L }
    }

    companion object {
        /** Roads round the car further than this (metres) are not drawn: they would sit past the fade, the route ends at 120 m. */
        const val NETWORK_DRAW_M = 160f

        /**
         * For the road bench only (androidTest): layers left out, to time what each costs on the device. Never set by
         * the app itself. Bits: [SKIP_PARKING] .. [SKIP_SIDEWALK].
         */
        @Volatile @JvmStatic var benchSkip = 0
        /** Test bench only: the camera stays in front while driving (as when you hold the car), zoom as driving. */
        @Volatile @JvmStatic var benchFrontView = false
        const val SKIP_PARKING = 1
        const val SKIP_CYCLE = 2
        const val SKIP_AROUND = 4
        const val SKIP_MARKS = 8
        const val SKIP_BUILDINGS = 16
        const val SKIP_SIGNS = 32
        /** No fade oval: no offscreen layer for the road. */
        const val SKIP_FADE = 64
        /** The ground's fills without anti-aliasing. */
        const val SKIP_AA = 128
        /** Water, green areas and woods. */
        const val SKIP_LAND = 256
        /** Trees beside the road. */
        const val SKIP_TREES = 512
        /** Sidewalks. */
        const val SKIP_SIDEWALK = 1024
        /** Shops and other places (labels). */
        const val SKIP_PLACES = 2048
        /** Place labels: at most this many a frame, only this near (metres), the chip this high above the ground. */
        const val MAX_PLACE_LABELS = 12
        const val PLACES_DRAW_M = 90f
        const val PLACE_CHIP_M = 2.6f
        /** Every bit above (the bench's "all left out"). */
        const val SKIP_ALL = 0xFFFF
        /** Car parks, road paint and cycle paths are drawn this near (smaller things: far off they are specks in the fade). */
        const val PARKING_DRAW_M = 120f
        const val MARKS_DRAW_M = 90f
        /** Water, green and woods are big flat pieces: drawn this near. */
        const val LAND_DRAW_M = 150f
        const val CYCLE_DRAW_M = 110f
        /** Sidewalks are drawn this near. */
        const val SIDEWALK_DRAW_M = 90f
        /** The road's fade oval: its height (of the view, at zoom 1) and how much of it stays solid before fading. */
        const val ROAD_FADE_RY = 1.0f
        const val ROAD_FADE_SOLID = 0.6f
        /** Car parks: a touch lighter than the road (0xFF24282E), so the roads through them still read. */
        /** The land map's colours: dark and quiet, under the road's tarmac. Water has a faint lighter edge. */
        private const val WATER_COLOR = com.daand.drivemusic.drive.DriveCar3DViewColors.WATER
        private const val WATER_EDGE_COLOR = 0xFF1C2E3C.toInt()
        private const val GREEN_COLOR = com.daand.drivemusic.drive.DriveCar3DViewColors.GREEN
        private const val WOOD_COLOR = com.daand.drivemusic.drive.DriveCar3DViewColors.WOOD
        private const val PARKING_COLOR = com.daand.drivemusic.drive.DriveCar3DViewColors.PARKING
        /** Road paint: a little below the stop line's white, so it sits in the dark scene. */
        private const val MARK_COLOR = 0xFFCFD2D6.toInt()
        private const val CYCLE_COLOR = 0xFF6E2F2B.toInt()
        private const val CYCLE_SHARED_COLOR = 0xFF4A2F2D.toInt()
        private const val BUS_COLOR = 0xFF3E2D2C.toInt()
        /** Dutch fietspaden: red-brown asphalt, a little darker than a cycle lane painted on the road. */
        private const val CYCLE_PATH_COLOR = 0xFF55302C.toInt()
        private const val SIDEWALK_COLOR = 0xFF2C3036.toInt()
        private const val PARKING_EDGE_COLOR = 0x55D8DCE2
        private const val CHEVRONS = 4
        /** The painted lines' colours (the rainbow road borrows them for a while). */
        private const val BAY_LINE_COLOR = 0xFFD8DCE2.toInt()
        private const val EDGE_COLOR = 0xFF7A808A.toInt()
        private const val DASH_COLOR = 0xFFE6E6E6.toInt()
        /** How often the road's shape is asked for again (it follows the car's turning about 10 times a second). */
        /** The road asked for about 30 times a second: the map, the buildings and the bend move smoothly. */
        const val ROAD_EVERY_MS = 33L
        /** The red of a Dutch speed-limit sign's ring (a road sign, not a status colour). */
        const val SIGN_RED = 0xFFD6252B.toInt()
        /** Traffic lights are shown from this far ahead along the road (and the chip counts down from here). */
        const val SIGNAL_SHOW_M = 150f
        /** The pole, and the signal head at its top, in metres. */
        const val POLE_M = 3.4f
        /** A road sign's middle stands this high on its pole; a second sign this much above it. */
        /** A tree: trunk height, crown centre height, crown radius, trunk width (metres). */
        const val TREE_TRUNK_M = 1.2f
        const val TREE_CROWN_M = 3.5f
        const val TREE_CROWN_R_M = 2.2f
        /** A crown bigger than this share of the picture's height is left out: a tree right by the camera (bench, 10 Dec: the big near crowns were most of the trees' cost and hid the road). */
        const val TREE_MAX_CROWN = 0.25f   // of the view's height
        const val TREE_TRUNK_W_M = 0.3f
        private const val CROWN_COLOR = 0xFF1E3324.toInt()
        private const val TRUNK_COLOR = 0xFF2A2622.toInt()
        const val SIGN_CENTRE_M = 2.4f
        const val SIGN_STACK_STEP_M = 0.8f
        /** A round sign's diameter (an A1 is 0.6-0.9 m; a little big, so it reads on a phone). */
        const val SIGN_SIZE_M = 0.75f
        const val SIGN_WHITE = 0xFFF2F3F4.toInt()
        const val SIGN_BLUE = 0xFF1F4E9E.toInt()
        const val SIGN_YELLOW = 0xFFF2C21B.toInt()
        const val SIGN_BLACK = 0xFF16181B.toInt()
        const val SIGN_EDGE = 0xFF9AA0A8.toInt()
        const val HEAD_M = 1.1f
        /** The three lamps, top to bottom; drawn faint (unlit). */
        val SIGNAL_LAMPS = intArrayOf(0xFFE5483F.toInt(), 0xFFE8A93A.toInt(), 0xFF3FCB6A.toInt())
        /** Share of the way to the new road shape per 100 ms (about half a second to settle), whatever the rate. */
        const val ROAD_EASE = 0.3f
        /** The buildings' colours: cool dark grey walls, lighter roofs (shaded per wall by the light). */
        const val BUILDING_WALL = com.daand.drivemusic.drive.DriveCar3DViewColors.BUILDING
        const val BUILDING_ROOF = 0xFF7A838E.toInt()
        const val BUILDING_OVAL_Y = 0.55f
        const val BUILDING_OVAL_RX = 0.95f
        const val BUILDING_OVAL_RY = 1.6f
        /** Home -> Drive Mode (set by the home screen just before it opens Drive Mode). */
        @Volatile var toDriveMode: Handoff? = null
        /** Drive Mode -> home (set by Drive Mode as it flies the car back). */
        @Volatile var toHome: Handoff? = null
    }

    /** One lamp's glow, added onto the car: a bright core in [core], a halo in [halo], [size] of the car's width. */
    private fun lamp(canvas: Canvas, dst: RectF, sp: DriveCar.Spot, level: Float, size: Float, core: Int, halo: Int) {
        if (level < 0.02f) return
        val x = dst.left + sp.x * dst.width(); val y = dst.top + sp.y * dst.height()
        val r = dst.width() * size * (0.55f + 0.45f * sp.facing)
        fun a(c: Int, f: Float) = (c and 0xFFFFFF) or ((f * 255).toInt().coerceIn(0, 255) shl 24)
        val step = (level.coerceIn(0f, 1f) * 32).toInt()
        val lv = step / 32f
        val key = Triple(core, halo, step)
        lampPaint.shader = lampShaders.getOrPut(key) {
            RadialGradient(0f, 0f, 1f, intArrayOf(a(core, lv), a(halo, 0.55f * lv), a(halo, 0.18f * lv), 0),
                floatArrayOf(0f, 0.18f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.save()
        canvas.translate(x, y); canvas.scale(r, r)
        canvas.drawCircle(0f, 0f, 1f, lampPaint)
        canvas.restore()
    }
}
