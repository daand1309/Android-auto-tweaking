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
    /** [camera]: the first car picture's 3 x 4 camera. Never 0. */
    @JvmStatic external fun sceneNew(camera: FloatArray): Long
    @JvmStatic external fun sceneFree(scene: Long)
    @JvmStatic external fun sceneView(scene: Long, width: Int, height: Int)
    /** The colours outside and how far off each goes into the haze ([com.daand.drivemusic.drive.Ink]), and where the sun stands (degrees). */
    @JvmStatic external fun sceneLight(scene: Long, colours: IntArray, reach: FloatArray, background: Int, azimuth: Float, elevation: Float)
    /** The camera: turned to car picture [turn] (fractions too), that picture at x, y (px); closely when a finger [held] the car. [shown]: how much of the world. */
    @JvmStatic external fun sceneEye(scene: Long, turn: Float, x: Float, y: Float, width: Float, height: Float, held: Boolean, shown: Float)
    /** The map picture lies at this pose at [at] (s); [picture]: a new one, which is the scene's from then on, or 0. */
    @JvmStatic external fun scenePose(scene: Long, picture: Long, ox: Float, oy: Float, turn: Float, at: Double, speedMs: Float)
    /** Starts a frame; the car picture it wants. */
    @JvmStatic external fun sceneBegin(scene: Long, at: Double): Int
    /** Draws it, with the car picture in [texture] (0 = none). */
    @JvmStatic external fun sceneDraw(scene: Long, texture: Int)

    /** [data] ([com.daand.drivemusic.drive.ScenePicture]) made ready to draw, on any thread; its "ahead" points to [headingDeg]. */
    @JvmStatic external fun pictureNew(data: FloatArray, headingDeg: Double): Long
    /** For a picture the scene never got. */
    @JvmStatic external fun pictureFree(picture: Long)
}
