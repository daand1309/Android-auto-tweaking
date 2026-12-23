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
    /** Where the lamps are in the car's pictures: [com.daand.drivemusic.DriveCar.LAMPS], each 72 times x, y, seen, facing. */
    @JvmStatic external fun sceneSpots(scene: Long, spots: FloatArray)
    /** The drawing of a board ([com.daand.drivemusic.drive.scene.SceneBoards]) is in [texture]; 0 = gone. */
    @JvmStatic external fun sceneDrawing(scene: Long, key: Int, texture: Int)
    /** What the car does ([com.daand.drivemusic.drive.scene.LampsLayer.numbers]) and what lies round it ([com.daand.drivemusic.drive.CarMarks]). */
    @JvmStatic external fun sceneCar(scene: Long, doing: FloatArray, marks: FloatArray, colours: IntArray)
    /** Starts a frame; the car picture it wants. */
    @JvmStatic external fun sceneBegin(scene: Long, at: Double): Int
    /** Draws it, with the car's [textures] over each other (0 = none): for each its left, top, width and height in the car's own picture (0..1) and how solid. */
    @JvmStatic external fun sceneDraw(scene: Long, textures: IntArray, places: FloatArray)

    /** [data] ([com.daand.drivemusic.drive.ScenePicture]) made ready to draw, on any thread; its "ahead" points to [headingDeg]. */
    @JvmStatic external fun pictureNew(data: FloatArray, headingDeg: Double, surfaces: Long, lat: Double, lon: Double, shiftM: Float): Long
    /** The road surfaces map, for one thread at a time; 0 when the file isn't one. */
    @JvmStatic external fun surfacesNew(path: String): Long
    @JvmStatic external fun surfacesFree(surfaces: Long)
    /** For a picture the scene never got. */
    @JvmStatic external fun pictureFree(picture: Long)

    // The road engine (roads/RustRoads, rust/engine): one thread at a time.
    /** On the maps at [paths]; [memory]: the usual ways' file, null = not to use them. 0 without a road map. */
    @JvmStatic external fun roadsNew(paths: Array<String?>, marks: Boolean, memory: String?): Long
    @JvmStatic external fun roadsFree(roads: Long)
    @JvmStatic external fun roadsFix(roads: Long, numbers: DoubleArray): ByteArray

    // The car reading (obd/RustCar, rust/engine/src/car): one thread at a time per number, and none after it was freed.
    @JvmStatic external fun carNew(engineLitres: Double): Long
    @JvmStatic external fun carFree(car: Long)
    @JvmStatic external fun carAsk(car: Long, line: com.daand.drivemusic.obd.RustCar.Line, what: Int, question: ByteArray): ByteArray
    @JvmStatic external fun driveNew(question: ByteArray): Long
    @JvmStatic external fun driveFree(drive: Long)
    @JvmStatic external fun driveAdd(drive: Long, reading: ByteArray): ByteArray
    @JvmStatic external fun gearsNew(): Long
    @JvmStatic external fun gearsFree(gears: Long)
    @JvmStatic external fun gearsAdvise(gears: Long, question: ByteArray): ByteArray
    @JvmStatic external fun bodyDecode(blocks: ByteArray): ByteArray

    // The live traffic jams and garage spaces (traffic/RustTraffic). The queues of the last file are kept for [trafficAhead].
    @JvmStatic external fun trafficParse(file: ByteArray, nowMs: Long): IntArray
    @JvmStatic external fun trafficAhead(numbers: DoubleArray, centre: FloatArray): DoubleArray
    @JvmStatic external fun trafficGarage(answer: ByteArray): LongArray
    @JvmStatic external fun trafficPick(near: LongArray, nowMs: Long, nowS: Long): Int

    // The drive's brain (brain/RustBrain, rust/engine/src/brain): [state] and [event] in, the commands and the new state out.
    @JvmStatic external fun brainOn(world: com.daand.drivemusic.brain.RustBrain, state: ByteArray, event: ByteArray): ByteArray
}
