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
}
