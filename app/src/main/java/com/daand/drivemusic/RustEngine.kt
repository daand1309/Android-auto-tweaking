package com.daand.drivemusic

/** The Rust engine (rust/bridge, libbijrijder.so). Not there or broken: the app carries on in Kotlin. */
object RustEngine {
    /** Its version, or null when it didn't load. */
    val version: String?
    /** One line for the drive log: which engine this log is about. */
    val state: String

    init {
        val r = runCatching { System.loadLibrary("bijrijder"); nativeVersion() }
        version = r.getOrNull()
        state = "ENGINE: Rust " + (version?.let { "$it loaded" } ?: "not loaded - ${r.exceptionOrNull()?.javaClass?.simpleName}")
    }

    @JvmStatic private external fun nativeVersion(): String

    // Drive Mode's scene (drive/RustSceneView, rust/render): all on the drawing thread, except sceneFree (after it ended).
    /** [camera]: the first car picture's 3 x 4 camera; [palette]: ARGB, the background first. Never 0. */
    @JvmStatic external fun sceneNew(camera: FloatArray, palette: IntArray): Long
    @JvmStatic external fun sceneFree(scene: Long)
    @JvmStatic external fun sceneView(scene: Long, width: Int, height: Int, top: Int, bottomShare: Float, picWidth: Float, picHeight: Float)
    /** The camera: turned to car picture [turn] (fractions too), zoomed to [zoom]; closely when a finger [held] the car. */
    @JvmStatic external fun sceneEye(scene: Long, turn: Float, zoom: Float, held: Boolean)
    /** The map picture lies at this pose at [at] (s); [strokes] ([com.daand.drivemusic.drive.SceneStrokes]) only when it is a new one. */
    @JvmStatic external fun scenePose(scene: Long, strokes: FloatArray?, ox: Float, oy: Float, turn: Float, at: Double, speedMs: Float)
    /** Starts a frame; the car picture it wants. */
    @JvmStatic external fun sceneBegin(scene: Long, at: Double): Int
    /** Draws it, with the car picture in [texture] (0 = none). */
    @JvmStatic external fun sceneDraw(scene: Long, texture: Int)
}
