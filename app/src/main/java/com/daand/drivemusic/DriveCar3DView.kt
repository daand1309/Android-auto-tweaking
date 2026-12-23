package com.daand.drivemusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import com.daand.drivemusic.drive.scene.*
import com.daand.drivemusic.obd.CarSnapshot

/**
 * The 3D car for Drive Mode's Car tab (see [DriveCar]): live values pinned to the bonnet, roof and tailgate
 * that follow the car as it turns (and fade when the car hides that spot), a glow under the car in the colour
 * of how it is, and the front three-quarter pose held still while you drive.
 */
class DriveCar3DView(context: Context) : Car3DView(context) {
    private val anchorsJson = runCatching { context.assets.open("car3d/anchors.json").use { it.reader().readText() } }.getOrDefault("")
    internal val anchors: Map<String, List<DriveCar.Spot>> = DriveCar.parseAnchors(anchorsJson)
    private val ground: DriveCar.Ground? = DriveCar.Ground.parse(anchorsJson)
    internal val camera: DriveCar.Camera? = DriveCar.Camera.parse(anchorsJson)
    /**
     * Where the road goes and what it looks like (Drive Mode sets it: the phone's motion sensors, the steering
     * angle, the map). Null, or null back: the straight two-lane road. Asked at most every [ROAD_EVERY_MS].
     */
    var roadAround: (() -> com.daand.drivemusic.drive.RoadAround?)? = null
    /** The last road asked for (for the indicator hint: side roads from the map). */
    internal var roadNow: com.daand.drivemusic.drive.RoadAround? = null
    /** The parking bay: how far it has slid back since driving off (model units; [DriveCar.BAY_FADE] = gone). */
    internal var bayOffset = -1f
    internal var parkShown = 0f
    /** Drive Mode: the car stands on a road that moves with your speed while you drive (room kept below it). */
    var showRoad = false
        set(v) { field = v; frame() }
    internal var roadShown = 0f
    /** Which tab the scene stands behind: 0 = Car, 1 = Music (the car higher, the dark below it taller), between them in a swipe. */
    var behindMusic = 0f
        set(v) { if (field != v) { field = v; frame() } }
    /** The dark under Music's words, in the song's own colour. */
    var musicInk = 0xFF220D30.toInt()
        set(v) { field = v; invalidate() }
    /** The world round the car (sky, road, words' dark): fades in as the car arrives from the home screen. */
    var worldShown = 1f
        set(v) { field = v; invalidate() }
    private val wide get() = width > height
    /** At the top of the home screen: parked on a plain road, its foot running into the page ([Style.BG]). */
    var atHome = false
        set(v) { field = v; showRoad = v; showLabels = !v; topInset = 0; frame() }
    /** The car's place in the screen: the horizon at a third of the height, the wheels at two thirds. */
    private fun frame() {
        val room = if (!showRoad || ground == null) 0f else if (atHome) 0.16f else if (wide) 0.20f else roomFor(CAR_ROOM, bannerShown).let { it + (roomFor(MUSIC_ROOM, songShown) - it) * behindMusic }
        if (room != bottomRoom) bottomRoom = room
    }
    /** Where the Music tab's song starts (px from the top; 0 = not known): the car stands above it. */
    var songTop = 0f
        set(v) { if (v != field) { field = v; invalidate() } }
    /** The top of the warning under the car (px from the top), while there is one. */
    var bannerTop = Float.MAX_VALUE
        set(v) { if (v != field) { field = v; invalidate() } }
    /** The two, eased: a warning slides in, a title grows to two lines. */
    private var songShown = 0f
    private var bannerShown = 0f
    private var framedZoom = 0f
    /** (On the way from or to Home the picture's size is between the two: worked out again when it is there.) */
    private var framedFlown = 0f
    private val pictureNow = RectF()
    /** The share of the height kept below the car: at least [least], more when what starts at [top] needs it. */
    private fun roomFor(least: Float, top: Float): Float {
        if (top <= 0f || top >= height) return least
        pictureRect(pictureNow)
        // The wheels stand a fifth of the picture's height above its foot.
        val foot = top - 8f * d + WHEELS_UP * pictureNow.height()
        return (1f - foot / height).coerceIn(least, ROOM_MAX)
    }
    private fun eased(now: Float, to: Float) =
        if (now <= 0f || !flowing()) to else (now + (to - now) * fk(0.15f)).let { if (Math.abs(it - to) < d) to else it }
    /** No room between the wheels and the warning for the street name (large text on a small screen). */
    internal fun noRoomUnder(dst: RectF) = (bannerTop - 8f * d < dst.bottom - WHEELS_UP * dst.height() + 20f * d)
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); frame() }
    private fun restZoom() = if (!showRoad || atHome && !wide) 1f else if (wide) DriveCar.WIDE_ZOOM else if (chasing) DriveCar.CHASE_ZOOM else 1f
    /** The world and the car are drawn by Rust under this view ([com.daand.drivemusic.drive.RustSceneView]): it only draws what lies over them. */
    var rustScene = false
        set(v) { field = v; invalidate() }
    /** Where the car's picture belongs now (for [rustScene]). */
    internal fun scenePlace(out: RectF) = pictureRect(out)
    /** One frame on, for [rustScene]. */
    internal fun sceneStep() { light = com.daand.drivemusic.drive.Outside.light(); step(android.os.SystemClock.uptimeMillis()); lamps.ease(); doorsLayer.step(Car3D.frameAt(pos, frameCount)); if (birdsAmount > 0.01f) invalidate() }
    /** Where the lamps are in every picture, as Rust takes it. */
    internal fun sceneSpots() = DriveCar.LAMPS.flatMap { anchors[it].orEmpty() }.flatMap { listOf(it.x, it.y, if (it.seen) 1f else 0f, it.facing) }.toFloatArray()
    private val place = RectF()
    override fun onDraw(canvas: Canvas) {
        if (!rustScene) return super.onDraw(canvas)
        roadNow = runCatching { roadAround?.invoke() }.getOrNull()
        pictureRect(place)
        if (!atHome) eggs.drawBehind(canvas, place, android.os.SystemClock.uptimeMillis())
        drawOver(canvas, place, pos)
    }
    /** The light outside, and which way the car is heading (degrees, for the sun; null = not known). */
    internal var light = com.daand.drivemusic.drive.Daylight.NIGHT; private set
    internal var headingDeg: (() -> Double?)? = null
    /** Following the car from behind (driving) rather than the front view in the bay. */
    private var chasing = false
    /** How far the road has moved under the car (model units), and when the last frame was drawn. */
    internal var travelled = 0f
    private var lastDrawAt = 0L
    /** 60 Hz frames passed since the last draw (see [drawUnder]); [fk] turns a per-frame ease share into this draw's. */
    internal var frameK = 1f
    internal fun fk(share: Float): Float = 1f - Math.pow((1f - share).toDouble(), frameK.toDouble()).toFloat()
    internal var speedKmh = 0
    internal var dutch = false
    internal var speedShown = 0f
    internal var rpm: Int? = null
    /** Labels shown (0..1): Drive Mode lets them fade in once the car has arrived from the home screen. */
    var labelAlpha = 1f
        set(v) { field = v; invalidate() }
    internal var labels: Map<String, DriveCar.Label> = emptyMap()
    internal var glowColor = 0
    internal var stillSince = 0L
    private var lastSpeed: Int? = null
    private var speedSeenAt = 0L
    private var lastRpm: Int? = null
    private var rpmSeenAt = 0L
    /** Live values pinned to the car (Drive Mode); the home screen shows the car clean (only what's open). */
    var showLabels = true
    /** Lamps: powered (target) and the shown level easing towards it; braking until [brakeUntil]. */
    internal var powered = false
    internal var power = 0f
    internal var brakeUntil = 0L
    internal var brake = 0f
    private var lastKmh: Int? = null
    /** Doors and lamps from the body computer (null = not known: lamps follow [powered] instead). */
    internal var body: com.daand.drivemusic.obd.Body? = null
    internal val blinkers = com.daand.drivemusic.obd.Body.Blinkers()
    /** Lamps shown (0..1), easing towards on / off. */
    internal var lights = 0f
    /** How bright the headlights are (side lights only: a dim parking glow) and how far towards high beam. */
    internal var beam = 0f
    internal var high = 0f
    private var lastKmhAt = 0L
    /** The road scene (eased 0..1): wet road, reversing, the indicator's hint, the headlight cones on the ground. */
    internal var wet = 0f
    internal var rev = 0f
    internal var hintShown = 0f
    internal var hintSide = 1
    internal var hintTurn = false
    internal var lowGround = 0f
    internal var fogGround = 0f
    /** Steering wheel angle in degrees (left = +, null = straight): bends the reversing guide lines once wired up. */
    var steeringDeg: Float? = null
        set(v) { if (v != field) { field = v; if (rev > 0f) invalidate() } }
    internal val d = resources.displayMetrics.density
    internal val kit = SceneKit(d)
    internal val eggs = EggsLayer(this)
    internal val doorsLayer = DoorsLayer(this)
    internal val lamps = LampsLayer(this)
    internal val chips = ChipsLayer(this)
    internal val callouts = LabelsLayer(this)
    private val sky = SkyLayer(this)
    internal val road = RoadLayer(this)
    internal val signals = SignalsLayer(this)
    internal val signs = SignsLayer(this)
    internal val places = PlacesLayer(this)
    internal val buildings = BuildingsLayer(this)
    internal val bayLayer = BayLayer(this)
    internal val groundFx = GroundFxLayer(this)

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
        // The whole cache while the engine runs (the swing round to the chase view needs its 37 pictures; a quarter turn
        // is only kept after a minute parked with the engine off).
        val engineOn = s != null && com.daand.drivemusic.obd.LastReading.worthKeeping(s)
        cacheSmall(!engineOn && now - stillSince > 60_000L)
        chasing = DriveCar.chase(chasing, speedNow, newRpm != null, now - stillSince, body?.driverOpen == true)
        autoSpin = false
        // The pictures for the swing round behind the car are decoded before it starts, not as it goes.
        if (engineOn && showRoad && !benchFrontView && !rustScene) warm(DriveCar.CHASE_FRAME)
        if (doorsLayer.doorTarget.isEmpty()) glideTo(if (chasing && !benchFrontView) DriveCar.CHASE_FRAME else if (atHome) DriveCar.HOME_FRAME else DriveCar.PARKED_FRAME, if (benchFrontView) 0L else DriveCar.SWING_MS)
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
        doorsLayer.update(b)
        blinkers.update(b, now)
        if (blinkers.left || blinkers.right) invalidate()
        if (s != null && DriveCar.braking(lastKmh, s.speedKmh, s.at - lastKmhAt)) brakeUntil = now + DriveCar.BRAKE_HOLD_MS
        if (s?.speedKmh != null && s.at != lastKmhAt) { lastKmh = s.speedKmh; lastKmhAt = s.at }
        if (nowPowered != powered) { powered = nowPowered; invalidate() }
        if (now < brakeUntil || brake > 0f) invalidate()
        // On the move the numbers stand under the car: only what is open is pinned to it.
        val l = if (showLabels && !chasing) DriveCar.labels(s, rangeKm, resting, dutch, b) else DriveCar.openLabels(b, dutch)
        if (showRoad && com.daand.drivemusic.drive.Outside.light() !== light) invalidate()   // the day goes on
        val g = DriveCar.glow(s, b)
        if (l != labels || g != glowColor) { labels = l; glowColor = g; invalidate() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Drive Mode gives it a share of the screen: take exactly that.
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY)
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * What tells where the car is - the road under it, the camera, their fades - moves on every frame unless the app's own
     * switch is off. Not stopped when Android reports animations off, as it did on the owner's phone: the scene then stood
     * still between readings (11-13 fps; 59 with a finger on the car, which makes the phone redraw).
     */
    internal fun flowing() = Motion.enabled

    /** Endless decoration (the engine trembling, chevrons, easter eggs): the phone's "remove animations" stops that too. */
    internal fun moving() = Motion.enabled && android.animation.ValueAnimator.areAnimatorsEnabled()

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
        try { drawUnderTimed(canvas, dst) } finally { val dt = System.nanoTime() - t0; perfNs[2] += dt; perfNs[3]++; fps.cost(dt) }
    }

    /** The frames this view really draws, told apart by a finger on the car (the demo shows it and logs it at the end). */
    internal val fps = com.daand.drivemusic.drive.FpsMeter()
    private var ticking = false
    private val tick = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isAttachedToWindow || !com.daand.drivemusic.drive.DemoDrive.active) { ticking = false; return }
            fps.tick(android.os.SystemClock.uptimeMillis(), held)
            android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** The bay the car is parked in, and the road over it (0..1). */
    internal val bayNow get() = DriveCar.bayAlpha(bayOffset.coerceAtLeast(0f)) * parkShown * worldShown
    internal val roadOver get() = roadShown * (1f - bayNow) * worldShown

    /** One frame on ([now], uptime): what eases eases, and asks for the next frame while it isn't there yet. */
    internal fun step(now: Long) {
        fun again() { if (!rustScene) postInvalidateOnAnimation() }
        val dt = if (lastDrawAt == 0L) 0L else minOf(now - lastDrawAt, 100L)
        lastDrawAt = now
        // Eases are tuned per 60 Hz frame: scaled by the real time between draws, so they run at the same pace
        // on the A57's 120 Hz screen, on 60 Hz, and through a dropped frame.
        frameK = if (dt <= 0L) 1f else (dt / 16.667f).coerceIn(0.25f, 4f)
        // Zoom out behind the car while driving, back in when parked (eased; drawn from the next frame on).
        val zoomWant = restZoom()
        if (zoom != zoomWant) {
            zoom = if (flowing()) (zoom + (zoomWant - zoom) * fk(0.04f)).let { if (Math.abs(it - zoomWant) < 0.003f) zoomWant else it } else zoomWant
            again()
        }
        if (easePinch(fk(0.12f), roadNow?.fromMap == true)) again()
        val banner = if (bannerTop == Float.MAX_VALUE) height.toFloat() else bannerTop
        if (songShown != songTop || bannerShown != banner || framedZoom != zoomNow || framedFlown != flown) {
            if (songShown != songTop || bannerShown != banner) again()
            songShown = eased(songShown, songTop); bannerShown = eased(bannerShown, banner); framedZoom = zoomNow; framedFlown = flown
            frame()
        }
        if (ground == null || !showRoad) return
        val want = if (atHome || powered && (rpm != null || speedKmh > 0)) 1f else 0f
        roadShown = if (flowing() && !atHome) (roadShown + (want - roadShown) * fk(0.08f)).let { if (Math.abs(it - want) < 0.01f) want else it } else want
        val parkWant = if (powered && !atHome) 1f else 0f
        parkShown = if (flowing()) (parkShown + (parkWant - parkShown) * fk(0.08f)).let { if (Math.abs(it - parkWant) < 0.01f) parkWant else it } else parkWant
        if (roadShown != want || parkShown != parkWant) again()   // (not left to the zoom, which happens to ease longer)
        val off = bayOffset.coerceAtLeast(0f)
        // The speed comes every second or so: the road speeds up and slows down smoothly in between.
        speedShown = if (flowing()) speedShown + (speedKmh - speedShown) * fk(0.06f) else speedKmh.toFloat()
        if (speedKmh > 0 && off < DriveCar.BAY_FADE) bayOffset = if (flowing()) off + DriveCar.roadMove(speedShown, dt) else DriveCar.BAY_FADE
        if (roadShown > 0f) {
            if (flowing()) travelled += DriveCar.roadMove(speedShown, dt)
            if (Math.abs(speedShown - speedKmh) > 0.2f) again()
        }
    }

    private fun drawUnderTimed(canvas: Canvas, dst: RectF) {
        val now = android.os.SystemClock.uptimeMillis()
        fps.frame(now, held, speedShown > 0.5f)
        light = com.daand.drivemusic.drive.Outside.light()
        step(now)
        val gr = ground
        if (showRoad) sky.draw(canvas, dst, Car3D.frameAt(pos, frameCount), worldShown)
        eggs.drawBehind(canvas, dst, now)
        if (gr != null && showRoad) {
            // On the road while the engine runs or the car moves, at every angle. Parked, in a bay instead: it
            // slides away behind as the car drives out, and the road takes over.
            val frame = Car3D.frameAt(pos, frameCount)
            val bay = bayNow; val road = roadOver
            // The town round the car, its roads too: driving, and parked in the bay when the map knows where that is.
            val town = maxOf(road, parkShown * worldShown)
            // Driving: a frame on every screen refresh. Without this the scene drew only when an OBD reading or an ease
            // asked for it - 28-45 frames a second on the phone's own log (19 Dec 2026), the road stepping forward at
            // the reading rate. Stops by itself when the car does.
            if (roadShown > 0f && flowing() && isShown && (speedKmh > 0 || speedShown > 0.5f)) {
                postInvalidateOnAnimation()
                // The same wish as the window's (DriveModeActivity.sixtyHz), for this view.
                if (android.os.Build.VERSION.SDK_INT >= 35 && requestedFrameRate != 60f) requestedFrameRate = 60f
                if (com.daand.drivemusic.drive.DemoDrive.active && !ticking) { ticking = true; android.view.Choreographer.getInstance().postFrameCallback(tick) }
            }
            val ground = if (roadNow?.fromMap == true) town else road
            if (ground > 0.01f) { val t0 = System.nanoTime(); this.road.drawRoad(canvas, dst, gr, frame, ground); perfNs[0] += System.nanoTime() - t0 }
            if (town > 0.01f) { val t0 = System.nanoTime(); buildings.draw(canvas, dst, frame, town); perfNs[1] += System.nanoTime() - t0 }
            if (road > 0.01f && benchSkip and SKIP_PLACES == 0) places.draw(canvas, dst, frame, road)
            if (road > 0.01f && benchSkip and SKIP_SIGNS == 0) { signals.draw(canvas, dst, frame, road); signs.draw(canvas, dst, frame, road) }
            if (bay > 0.01f) bayLayer.draw(canvas, dst, gr, frame, bay)
            groundFx.draw(canvas, dst, gr, frame, road, parkShown * worldShown)
        }
        lamps.drawGlow(canvas, dst)
    }

    /**
     * Driven (model units) since the road was last asked (30x a second): traffic lights move on by it straight
     * ahead every frame, like the buildings, rather than stepping a metre at a time at speed.
     */
    internal fun signalMoved() = (travelled - travelledAtGeo).coerceIn(0f, 4f / DriveCar.METRES_PER_UNIT.toFloat())

    /** What the car had travelled (model units) when the road was last asked: buildings move on smoothly from there. */
    internal var travelledAtGeo = 0f

    override fun drawOnCar(canvas: Canvas, dst: RectF, frame: Int) = doorsLayer.draw(canvas, dst, frame)

    /** Rainbow road: the ground under the car cycles through the colours for a while. False (nothing) when moving. */
    fun rainbow(): Boolean = eggs.rainbow()
    /** Turbo: stars streak past behind the car for a while (parked). */
    fun warp() = eggs.warp()

    override val pinchEnabled get() = showRoad && !atHome
    override val birdsAllowed get() = roadNow?.fromMap == true
    private val birdsEye = com.daand.drivemusic.drive.BirdsEye()

    override fun drawOver(canvas: Canvas, dst: RectF, pos: Float) {
        drawOverCar(canvas, dst, pos)
        // Pinched past the 3D view's limit: the flat map fades in over the whole scene.
        val b = birdsAmount
        val r = roadNow
        if (b > 0.01f && r != null) {
            road.geometry(android.os.SystemClock.uptimeMillis())
            birdsEye.draw(canvas, width.toFloat(), height.toFloat(), b, Style.BG, Style.TEXT, roadNow ?: r,
                signalMoved() * DriveCar.METRES_PER_UNIT.toFloat(), d, b)
            drawInk(canvas)
            chips.draw(canvas, dst)
        }
    }

    /** The dark behind the words, over the scene: taller on Music, and in the song's colour there. */
    private fun drawInk(canvas: Canvas) {
        if (!showRoad) return
        val m = behindMusic
        if (atHome) sky.drawInk(canvas, height * 0.4f, Style.BG, worldShown, 255)
        else sky.drawInk(canvas, height * (if (wide) 0.55f + 0.35f * m else 0.42f + 0.18f * m),
            com.daand.drivemusic.drive.Daylight.mix(com.daand.drivemusic.drive.Outside.INK, musicInk, m), worldShown)
    }

    private fun drawOverCar(canvas: Canvas, dst: RectF, pos: Float) {
        if (!atHome) eggs.drawSnow(canvas)
        if (birdsAmount <= 0.01f || roadNow == null) { drawInk(canvas); if (worldShown > 0.9f) chips.draw(canvas, dst) }   // else over the bird's-eye map in drawOver
        if (anchors.isEmpty()) return
        // Lamps first (under the labels), then the callouts over them.
        callouts.draw(canvas, dst, pos, !rustScene && lamps.draw(canvas, dst, pos))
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
        /** The share of the height below the car, at least on each tab, and at most (the car stays clear of the speed). */
        private const val CAR_ROOM = 0.33f
        private const val MUSIC_ROOM = 0.45f
        private const val ROOM_MAX = 0.62f
        /** How far above the foot of the car's picture its wheels stand. */
        private const val WHEELS_UP = 0.2f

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
        /** The ground without the haze over it. */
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
        internal const val CHEVRONS = 4
        /** How often the road's shape is asked for again (it follows the car's turning about 10 times a second). */
        /** The road asked for about 30 times a second: the map, the buildings and the bend move smoothly. */
        const val ROAD_EVERY_MS = 16L
        /** The red of a Dutch speed-limit sign's ring (a road sign, not a status colour). */
        const val SIGN_RED = 0xFFD6252B.toInt()
        /** Traffic lights are shown from this far ahead along the road (and the chip counts down from here). */
        const val SIGNAL_SHOW_M = 150f
        /** The pole, and the signal head at its top, in metres. */
        const val POLE_M = 3.4f
        /** A road sign's middle stands this high on its pole; a second sign this much above it. */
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
        /** Home -> Drive Mode (set by the home screen just before it opens Drive Mode). */
        @Volatile var toDriveMode: Handoff? = null
        /** Drive Mode -> home (set by Drive Mode as it flies the car back). */
        @Volatile var toHome: Handoff? = null
    }

}
