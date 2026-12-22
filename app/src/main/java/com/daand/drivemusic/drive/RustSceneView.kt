package com.daand.drivemusic.drive

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.SystemClock
import android.view.Choreographer
import com.daand.drivemusic.Car3D
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView
import com.daand.drivemusic.RustEngine
import com.daand.drivemusic.Style
import com.daand.drivemusic.roads.RoadAhead
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Drive Mode's road and car drawn by Rust (rust/render) on a thread of its own - the trial of stage 2, for now in the demo
 * only. The main thread only says where the car is ([Now], when it gets to it); the drawing carries on at the screen's
 * pace in between. [car] lies over it, invisible: fingers and the camera's turns still go through it.
 */
@SuppressLint("ViewConstructor")
internal class RustSceneView(context: Context, private val car: DriveCar3DView, private val road: () -> Placed?,
                             private val failed: (String) -> Unit) : GLSurfaceView(context), GLSurfaceView.Renderer {
    /** A map picture and how it lies under the car now. */
    class Placed(val picture: RoadAhead.Result, val pose: MapRoad.Pose, val speedMs: Float)
    private class Now(val placed: Placed?, val at: Double, val turn: Float, val zoom: Float, val held: Boolean)

    /** Counted on the drawing thread; read by the demo's badge and its line in the log. */
    val fps = FpsMeter("its own thread")
    @Volatile private var now: Now? = null
    private var feeding = false
    private val feed = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!feeding) return
            now = Now(road(), seconds(), car.position, car.sceneZoom(), car.held)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
    private fun seconds() = SystemClock.elapsedRealtimeNanos() / 1e9

    // The drawing thread's own.
    private var scene = 0L
    private var drawn: Now? = null
    private val textures = IntArray(Car3D.FRAMES)
    private var pic = floatArrayOf(0f, 0f)
    private var broken = false
    private var query = 0
    private var asked = false
    private val decoded = ConcurrentLinkedQueue<Pair<Int, Bitmap>>()
    @Volatile private var loading = 0   // which round of decoding is wanted; an older one stops

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(this)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO   // the car view over it speaks for both
    }

    override fun onResume() { super.onResume(); if (!feeding) { feeding = true; Choreographer.getInstance().postFrameCallback(feed) } }
    override fun onPause() { feeding = false; super.onPause() }

    override fun onDetachedFromWindow() {
        feeding = false
        super.onDetachedFromWindow()   // waits for the drawing thread to end
        loading++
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
        textures.fill(0); drawn = null; decoded.clear()
        scene = RustEngine.sceneNew(car.camera!!.of(0)!!, intArrayOf(Style.BG, DriveCar3DViewColors.ROAD, DriveCar3DView.EDGE_COLOR,
            DriveCar3DView.DASH_COLOR, (DriveCar3DView.DASH_COLOR and 0xFFFFFF) or (120 shl 24)))
        val first = car.decode(DriveCar.CHASE_FRAME)!!
        pic = floatArrayOf(first.width.toFloat(), first.height.toFloat())
        asked = false
        query = if ("GL_EXT_disjoint_timer_query" in GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty())
            IntArray(1).also { GLES30.glGenQueries(1, it, 0) }[0] else 0
        upload(DriveCar.CHASE_FRAME, first)
        val round = ++loading
        kotlin.concurrent.thread(name = "rust-scene-car", isDaemon = true) {
            for (d in 1..Car3D.FRAMES / 2) for (k in setOf(DriveCar.CHASE_FRAME + d, DriveCar.CHASE_FRAME - d)) {
                if (round != loading) return@thread
                val f = Math.floorMod(k, Car3D.FRAMES)
                if (d < Car3D.FRAMES / 2 || k > 0) car.decode(f)?.let { decoded += f to it }
            }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) = guarded("sizing") {
        if (android.os.Build.VERSION.SDK_INT >= 30) holder.surface.setFrameRate(60f, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
        RustEngine.sceneView(scene, width, height, car.topInset, car.bottomRoom, pic[0], pic[1])
    }

    override fun onDrawFrame(gl: GL10?) = guarded("drawing") {
        val t0 = android.os.Debug.threadCpuTimeNanos()   // not the clock: that also counts waiting for the screen
        val n = now
        val p = n?.placed
        fps.frame(SystemClock.uptimeMillis(), n?.held == true, (p?.speedMs ?: 0f) > 0.5f)
        if (n != null && n !== drawn) {
            RustEngine.sceneEye(scene, n.turn, n.zoom, n.held)
            if (p != null) {
                val data = if (p.picture !== drawn?.placed?.picture) SceneStrokes.of(p.picture) else null
                RustEngine.scenePose(scene, data, p.pose.ox, p.pose.oy, p.pose.turn, n.at, p.speedMs)
            }
            drawn = n
        }
        decoded.poll()?.let { (f, b) -> upload(f, b) }
        val f = RustEngine.sceneBegin(scene, seconds())
        timed { RustEngine.sceneDraw(scene, nearest(f)) }
        fps.cost(android.os.Debug.threadCpuTimeNanos() - t0)
    }

    /** Asks the graphics chip how long [draw] keeps it busy, one frame at a time (GL_EXT_disjoint_timer_query, where the phone has it). */
    private inline fun timed(draw: () -> Unit) {
        if (query == 0) return draw()
        val out = IntArray(1)
        if (asked) {
            GLES30.glGetQueryObjectuiv(query, GLES30.GL_QUERY_RESULT_AVAILABLE, out, 0)
            if (out[0] == 0) return draw()
            GLES30.glGetQueryObjectuiv(query, GLES30.GL_QUERY_RESULT, out, 0)
            if (out[0] > 0) fps.gpu(out[0].toLong())
        }
        GLES30.glBeginQuery(TIME_ELAPSED, query)
        draw()
        GLES30.glEndQuery(TIME_ELAPSED)
        asked = true
    }

    private fun nearest(f: Int): Int {
        for (d in 0..Car3D.FRAMES / 2) for (k in intArrayOf(f + d, f - d)) textures[Math.floorMod(k, Car3D.FRAMES)].let { if (it != 0) return it }
        return 0
    }

    private fun upload(f: Int, b: Bitmap) {
        val id = IntArray(1)
        GLES30.glGenTextures(1, id, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0)
        for (side in intArrayOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, side, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        textures[f] = id[0]
        b.recycle()
    }

    private companion object { const val TIME_ELAPSED = 0x88BF   /* GL_TIME_ELAPSED_EXT */ }
}
