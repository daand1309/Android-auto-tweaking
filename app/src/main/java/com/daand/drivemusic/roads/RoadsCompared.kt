package com.daand.drivemusic.roads

import com.daand.drivemusic.quietly
import java.util.concurrent.ConcurrentSkipListMap

/**
 * The road engine in Rust run beside Kotlin's for now, on the owner's own drives: its picture is only compared, and [line]
 * says how often it differed. All on the map's worker thread but [line].
 */
class RoadsCompared(private val open: () -> RustRoads?) : AutoCloseable {
    private var rust: RustRoads? = null
    @Volatile private var opened = false
    @Volatile private var broken = false
    @Volatile private var fixes = 0
    @Volatile private var kotlinNs = 0L
    @Volatile private var rustNs = 0L
    private val differ = ConcurrentSkipListMap<String, Int>()

    /** The same fix to Kotlin's engine ([tracker]) and to Rust's; Kotlin's picture is the answer. */
    fun both(tracker: RoadTracker, kotlin: () -> RoadAhead.Result?, rusts: (RustRoads) -> RoadAhead.Result?): RoadAhead.Result? {
        // (Opened before Kotlin's turn: what that learns from this fix, Rust learns by itself.)
        if (!opened) { opened = true; rust = quietly("starting the road engine in Rust", open) }
        val r = rust?.takeIf { !broken }
        val t0 = System.nanoTime()
        val answer = quietly("map matching") { kotlin() }
        val t1 = System.nanoTime()
        if (r != null) quietly("the road engine in Rust") {
            val other = rusts(r)
            kotlinNs += t1 - t0; rustNs += System.nanoTime() - t1; fixes++
            RustRoads.difference(tracker, answer, r, other)?.let { differ.merge(it, 1, Int::plus) }
            true   // (only a failure stops it, not two pictures that are the same)
        } ?: run { broken = true }
        return answer
    }

    /** For the drive log: counts, never places. */
    fun line(): String? {
        val n = fixes
        if (n == 0) return if (opened) "ENGINE: roads not compared, Rust did not start" else null
        fun ms(ns: Long) = "%.1f ms".format(ns / 1e6 / n)
        val parts = differ.toMap()
        return "ENGINE: roads compared, $n fixes, " + (if (parts.isEmpty()) "0 differ" else
            "${parts.values.sum()} differ (${parts.entries.joinToString { "${it.key} ${it.value}x" }})") +
            (if (broken) ", then Rust stopped" else "") + "; Kotlin ${ms(kotlinNs)}, Rust ${ms(rustNs)} each"
    }

    override fun close() { rust?.close() }
}
