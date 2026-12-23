package com.daand.drivemusic.drive

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.SystemClock
import android.view.Choreographer
import com.daand.drivemusic.Car3D
import com.daand.drivemusic.CarDoors
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView
import com.daand.drivemusic.RustEngine
import com.daand.drivemusic.Style
import com.daand.drivemusic.drive.scene.LampsLayer
import com.daand.drivemusic.drive.scene.SceneBoards
import com.daand.drivemusic.roads.RoadAhead
import com.daand.drivemusic.traffic.JamAhead
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10

/**
 * Drive Mode's world and car drawn by Rust (rust/render) on a thread of its own. The main thread only says where the car is ([Now], when it gets to it); the drawing carries on at the screen's
 * pace in between, and rests while nothing on it changes. [car] lies over it: fingers and the camera's turns still go through it. It draws the scene itself until the first
 * whole frame of this one is there, and again when this one fails.
 */
@SuppressLint("ViewConstructor")
internal class RustSceneView(context: Context, private val car: DriveCar3DView, private val road: () -> Placed?,
                             private val failed: (String) -> Unit) : GLSurfaceView(context), GLSurfaceView.Renderer {
    /** A map picture and how it lies under the car now. */
    class Placed(val picture: RoadAhead.Result, val pose: MapRoad.Pose, val speedMs: Float, val jam: JamAhead? = null)
    private class Now(val placed: Placed?, val at: Double, val turn: Float, val place: RectF, val held: Boolean, val shown: Float, val light: Daylight,
                      val doing: FloatArray, val marks: CarMarks, val doors: Map<String, Float>) {
        /** Would a frame of this look other than one of [o]? (A centimetre of road is not worth one.) */
        fun differs(o: Now): Boolean {
            val a = placed; val b = o.placed
            return turn != o.turn || place != o.place || held != o.held || shown != o.shown || light !== o.light || doors != o.doors || !doing.contentEquals(o.doing) ||
                !marks.data.contentEquals(o.marks.data) || !marks.colours.contentEquals(o.marks.colours) || a?.picture !== b?.picture ||
                a != null && b != null && (Math.abs(a.pose.ox - b.pose.ox) + Math.abs(a.pose.oy - b.pose.oy) > 0.01f || Math.abs(a.pose.turn - b.pose.turn) > 0.001f)
        }
        /** The road goes by, or the engine trembles: every frame is another one, whether or not the main thread has news. */
        val flows get() = (placed?.speedMs ?: 0f) > 0.5f || doing[LampsLayer.TREMBLES] != 0f
    }
    /** [of] made ready by Rust ([RustEngine.pictureNew]): whoever takes it out of [ready] hands it on or frees it. */
    private class Ready(val of: RoadAhead.Result, val id: Long)

    /** Counted on the drawing thread; read by the demo's badge and its line in the log. */
    val fps = FpsMeter("its own thread")
    @Volatile private var now: Now? = null
    private var feeding = false
    private var resumed = false
    private var seen = false
    /** What the last frame asked for was of, and until when (s) to go on drawing: Rust's own eases take a moment longer. */
    private var asked = null as Now?
    private var until = 0.0
    /** A whole frame is on the screen: the car, and the map if there is one. */
    @Volatile private var whole = false
    private val feed = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!feeding) return
            val p = road()
            if (p != null && p.picture !== wanted) prepare(p)
            car.sceneStep(p?.picture)
            val n = Now(p, seconds(), car.position, RectF().also(car::scenePlace), car.held, car.worldShown, car.light, car.lamps.numbers(map = p != null), CarMarks(car), car.doorsLayer.shown())
            now = n
            if (asked?.let(n::differs) != false || decoded.isNotEmpty() || boards.changes.isNotEmpty()) { asked = n; until = n.at + EASE_S }
            val mode = if (n.flows) RENDERMODE_CONTINUOUSLY else RENDERMODE_WHEN_DIRTY
            if (renderMode != mode) renderMode = mode
            if (n.at < until) requestRender()
            // (Not while the screen still fades in: a surface doesn't fade with it.)
            if (whole && !car.rustScene && (parent as? android.view.View)?.alpha == 1f) car.rustScene = true
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
    private fun feedIfSeen() {
        if (feeding == (resumed && seen)) return
        feeding = !feeding
        if (feeding) { asked = null; Choreographer.getInstance().postFrameCallback(feed) } else renderMode = RENDERMODE_WHEN_DIRTY
    }
    /** (The Go and Radio tabs have the sky behind them.) */
    override fun onVisibilityAggregated(isVisible: Boolean) { super.onVisibilityAggregated(isVisible); seen = isVisible; feedIfSeen() }

    // A new map picture is made ready on a thread of its own: neither the main thread nor the drawing waits for it.
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "rust-scene-picture").apply { isDaemon = true } }
    private val ready = AtomicReference<Ready?>()
    @Volatile private var wanted: RoadAhead.Result? = null
    @Volatile private var closed = false
    /** Signs, traffic lights and names (that thread's own, but for the drawings it hands over). */
    private val boards = SceneBoards(resources.displayMetrics.density)

    private val prefs = com.daand.drivemusic.Prefs(context)
    /** The real road surfaces (that thread's own); 0 without that map: the roads are drawn by their width then. */
    private var surfaces = 0L
    init {
        worker.execute {
            guarded("the road surfaces") { if (prefs.roadSurfaces) com.daand.drivemusic.roads.SurfacePackStore.open(context)?.let { surfaces = RustEngine.surfacesNew(it.path) } }
        }
    }

    private fun prepare(p: Placed) {
        wanted = p.picture
        val asked = SystemClock.uptimeMillis()
        worker.execute {
            guarded("a map picture") {
                val r = p.picture
                swap(Ready(r, RustEngine.pictureNew(ScenePicture.of(r, p.jam, prefs) + boards.of(r), r.headingDeg, surfaces, r.originLat, r.originLon, r.carOffsetM)))
                fps.picture(SystemClock.uptimeMillis() - asked)
                if (closed) swap(null)
            }
        }
    }
    private fun swap(new: Ready?) { ready.getAndSet(new)?.let { RustEngine.pictureFree(it.id) } }

    private fun seconds() = SystemClock.elapsedRealtimeNanos() / 1e9

    // The drawing thread's own.
    private var scene = 0L
    private var drawn: Now? = null
    private val textures = IntArray(Car3D.FRAMES)
    /** Pictures of open doors, while one is open. */
    private val sprites = HashMap<String, Int>()
    private val drawings = HashMap<Int, Int>()
    /** The map picture the scene has, and the light. */
    private var has: RoadAhead.Result? = null
    private var lit: Daylight? = null
    @Volatile private var broken = false
    private var query = 0
    private var timing = false
    private val decoded = ConcurrentLinkedQueue<Pair<Int, Bitmap>>()
    @Volatile private var loading = 0   // which round of decoding is wanted; an older one stops

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(::chooseConfig)
        preserveEGLContextOnPause = true
        setRenderer(this)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO   // the car view over it speaks for both
    }

    override fun onResume() { super.onResume(); resumed = true; feedIfSeen() }
    override fun onPause() { resumed = false; feedIfSeen(); super.onPause() }

    override fun onDetachedFromWindow() {
        feeding = false
        super.onDetachedFromWindow()   // waits for the drawing thread to end
        loading++
        closed = true; worker.execute { RustEngine.surfacesFree(surfaces); surfaces = 0L }; worker.shutdown(); swap(null)
        if (scene != 0L) { RustEngine.sceneFree(scene); scene = 0L }
    }

    /** Whatever goes wrong in here ends the trial, not the drive: the old scene takes over. */
    private inline fun guarded(what: String, block: () -> Unit) {
        if (broken) return
        try { block() } catch (e: Throwable) { broken = true; post { failed("$what - ${e.javaClass.simpleName}") } }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = guarded("starting") {
        // Also after Android threw the drawing context away: everything in it is gone, so all of it again.
        if (scene != 0L) RustEngine.sceneFree(scene)
        textures.fill(0); sprites.clear(); drawings.clear(); worker.execute(boards::forget); drawn = null; decoded.clear(); has = null; lit = null; wanted = null
        scene = RustEngine.sceneNew(car.camera!!.of(0)!!)
        RustEngine.sceneSpots(scene, car.sceneSpots())
        // The car as it stands first, then outwards: most drives open parked, seen from the front.
        val from = Car3D.frameAt(car.position, Car3D.FRAMES)
        val first = car.decode(from)!!
        timing = false
        query = if ("GL_EXT_disjoint_timer_query" in GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty())
            IntArray(1).also { GLES30.glGenQueries(1, it, 0) }[0] else 0
        textures[from] = upload(first); first.recycle()
        val round = ++loading
        kotlin.concurrent.thread(name = "rust-scene-car", isDaemon = true) {
            for (d in 1..Car3D.FRAMES / 2) for (f in setOf(Math.floorMod(from + d, Car3D.FRAMES), Math.floorMod(from - d, Car3D.FRAMES))) {
                if (round != loading) return@thread
                car.decode(f)?.let { decoded += f to it }
            }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) = guarded("sizing") {
        if (android.os.Build.VERSION.SDK_INT >= 30) holder.surface.setFrameRate(60f, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
        RustEngine.sceneView(scene, width, height)
    }

    override fun onDrawFrame(gl: GL10?) = guarded("drawing") {
        val t0 = android.os.Debug.threadCpuTimeNanos()   // not the clock: that also counts waiting for the screen
        val n = now
        val p = n?.placed
        fps.frame(SystemClock.uptimeMillis(), n?.held == true, (p?.speedMs ?: 0f) > 0.5f)
        if (n != null && n !== drawn) {
            RustEngine.sceneEye(scene, n.turn, n.place.left, n.place.top, n.place.width(), n.place.height(), n.held, n.shown)
            if (n.light !== lit) { lit = n.light; RustEngine.sceneLight(scene, Ink.colours(n.light), Ink.REACH, Style.BG, n.light.azimuth, n.light.elevation) }
            RustEngine.sceneCar(scene, n.doing, n.marks.data, n.marks.colours)
            if (p != null) {
                val new = ready.get()?.takeIf { it.of === p.picture && ready.compareAndSet(it, null) }
                if (new != null) has = new.of
                // (Until the new one is ready the scene carries on with the last.)
                if (has === p.picture) RustEngine.scenePose(scene, new?.id ?: 0L, p.pose.ox, p.pose.oy, p.pose.turn, n.at, p.speedMs)
            }
            drawn = n
        }
        decoded.poll()?.let { (f, b) -> textures[f] = upload(b); b.recycle() }
        repeat(2) { boards.changes.poll()?.let(::change) }   // (two a frame: none is held up)
        val f = nearest(RustEngine.sceneBegin(scene, seconds()))
        val doors = openParts(n?.doors.orEmpty(), f)
        val ids = IntArray(1 + doors.size); val places = FloatArray(5 * ids.size)
        ids[0] = textures[f]; places[2] = 1f; places[3] = 1f; places[4] = 1f
        doors.forEachIndexed { i, p -> ids[i + 1] = p.first; p.second.box.copyInto(places, 5 * i + 5); places[5 * i + 9] = p.second.alpha }
        timed { RustEngine.sceneDraw(scene, ids, places) }
        if (n != null && (p == null || has === p.picture)) whole = true
        fps.cost(android.os.Debug.threadCpuTimeNanos() - t0)
    }

    /** Asks the graphics chip how long [draw] keeps it busy, one frame at a time (GL_EXT_disjoint_timer_query, where the phone has it). */
    private inline fun timed(draw: () -> Unit) {
        if (query == 0) return draw()
        val out = IntArray(1)
        if (timing) {
            GLES30.glGetQueryObjectuiv(query, GLES30.GL_QUERY_RESULT_AVAILABLE, out, 0)
            if (out[0] == 0) return draw()
            GLES30.glGetQueryObjectuiv(query, GLES30.GL_QUERY_RESULT, out, 0)
            if (out[0] > 0) fps.gpu(out[0].toLong())
        }
        GLES30.glBeginQuery(TIME_ELAPSED, query)
        draw()
        GLES30.glEndQuery(TIME_ELAPSED)
        timing = true
    }

    private fun change(c: SceneBoards.Drawing) {
        val id = c.bitmap?.let(::upload) ?: 0
        if (c.bitmap != null) {
            // Smaller ones too: from far off a sign is a few pixels, and would sparkle.
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            c.bitmap.recycle()
            drawings[c.key] = id
        } else drawings.remove(c.key)?.let { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
        RustEngine.sceneDrawing(scene, c.key, id)
    }

    /** The open doors as the car's picture [f] has them, each with its texture. */
    private fun openParts(open: Map<String, Float>, f: Int): List<Pair<Int, CarDoors.Draw>> {
        if (open.isEmpty()) {
            if (sprites.isNotEmpty()) { GLES30.glDeleteTextures(sprites.size, sprites.values.toIntArray(), 0); sprites.clear() }
            return emptyList()
        }
        return CarDoors.ORDER.flatMap { p -> open[p]?.let { car.doorsLayer.doors?.pick(p, f, CarDoors.ease(it)) }.orEmpty() }
            .map { sprites.getOrPut(it.file) { car.doorsLayer.sprite(it.file)?.let(::upload) ?: 0 } to it }
    }

    /** The picture nearest to [f] that is on the graphics chip already. */
    private fun nearest(f: Int): Int {
        for (d in 0..Car3D.FRAMES / 2) for (k in intArrayOf(f + d, f - d)) Math.floorMod(k, Car3D.FRAMES).let { if (textures[it] != 0) return it }
        return f
    }

    private fun upload(b: Bitmap): Int {
        val id = IntArray(1)
        GLES30.glGenTextures(1, id, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0)
        for (side in intArrayOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, side, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        return id[0]
    }

    /** Every edge smoothed by four samples a pixel (cheap on a phone's chip), and depth; without the samples if it can't. */
    private fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        for ((samples, depth) in listOf(4 to 24, 4 to 16, 0 to 24, 0 to 16)) {
            val want = intArrayOf(EGL10.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT */, EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, depth, EGL10.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL10.EGL_SAMPLES, samples, EGL10.EGL_NONE)
            val found = arrayOfNulls<EGLConfig>(64); val n = IntArray(1)
            if (!egl.eglChooseConfig(display, want, found, found.size, n)) continue
            fun of(c: EGLConfig, what: Int) = IntArray(1).also { egl.eglGetConfigAttrib(display, c, what, it) }[0]
            // Deeper colours come first in the list; the surface has 8 bits, without see-through.
            val fits = found.take(n[0]).filterNotNull().filter { of(it, EGL10.EGL_RED_SIZE) == 8 }
            return fits.firstOrNull { of(it, EGL10.EGL_ALPHA_SIZE) == 0 } ?: fits.firstOrNull() ?: continue
        }
        throw IllegalArgumentException("no config")
    }

    private companion object {
        const val TIME_ELAPSED = 0x88BF   /* GL_TIME_ELAPSED_EXT */
        const val EASE_S = 0.6
    }
}
