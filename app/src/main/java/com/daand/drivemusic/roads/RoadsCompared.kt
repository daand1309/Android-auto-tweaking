package com.daand.drivemusic.roads

import com.daand.drivemusic.Quietly
import com.daand.drivemusic.quietly
import java.util.concurrent.ConcurrentSkipListMap

/**
 * The road engine in Rust, whose picture is the one drawn since 23 Dec 2026, with Kotlin's beside it on the same fixes: that one
 * takes over the moment Rust fails, and [line] says how often the two differed. All on the map's worker thread but [line].
 */
class RoadsCompared(private val open: () -> RustRoads?) : AutoCloseable {
    private var rust: RustRoads? = null
    @Volatile private var opened = false
    @Volatile private var broken = false
    @Volatile private var fixes = 0
    @Volatile private var kotlinNs = 0L
    @Volatile private var rustNs = 0L
    private val differ = ConcurrentSkipListMap<String, Int>()

    /**
     * The same fix to Rust's engine and to Kotlin's ([tracker]). Rust's picture is the answer, also when that is "not on a mapped
     * road" (null); Kotlin's when Rust did not start or failed, now or earlier this time.
     */
    fun both(tracker: RoadTracker, kotlin: () -> RoadAhead.Result?, rusts: (RustRoads) -> RoadAhead.Result?): RoadAhead.Result? {
        // (Opened before Kotlin's turn: what that learns from this fix, Rust learns by itself.)
        if (!opened) { opened = true; rust = quietly("starting the road engine in Rust", open) }
        val r = rust?.takeIf { !broken }
        val t0 = System.nanoTime()
        val spare = quietly("map matching") { kotlin() }
        val t1 = System.nanoTime()
        if (r == null) return spare
        val answer = try { rusts(r) } catch (e: Throwable) { Quietly.failed("the road engine in Rust", e); broken = true; return spare }
        kotlinNs += t1 - t0; rustNs += System.nanoTime() - t1; fixes++
        quietly("comparing the roads") { RustRoads.difference(tracker, spare, r, answer)?.let { differ.merge(it, 1, Int::plus) } }
        return answer
    }

    /** For the drive log: counts, never places. */
    fun line(): String? {
        val n = fixes
        if (n == 0) return if (opened) "ENGINE: roads by Kotlin, Rust did not start" else null
        fun ms(ns: Long) = "%.1f ms".format(ns / 1e6 / n)
        val parts = differ.toMap()
        return "ENGINE: roads by Rust, $n fixes, " + (if (parts.isEmpty()) "0 differ" else
            "${parts.values.sum()} differ (${parts.entries.joinToString { "${it.key} ${it.value}x" }})") + " from Kotlin's" +
            (if (broken) ", then Rust stopped and Kotlin took over" else "") + "; Kotlin ${ms(kotlinNs)}, Rust ${ms(rustNs)} each"
    }

    override fun close() { rust?.close() }
}
