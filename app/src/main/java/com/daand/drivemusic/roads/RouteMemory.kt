package com.daand.drivemusic.roads

import com.daand.drivemusic.AtomicText
import android.content.Context
import java.io.File
import kotlin.math.roundToInt

/**
 * What the owner usually does at junctions they drive through: per junction (its point on the map) and per
 * direction they arrive from, which way they went out. The road ahead uses it as the likeliest way on
 * ([RoadAhead]'s route prediction): the indicator and a turn already starting still come first.
 *
 * The owner chose this (8 Dec 2026: "this app is made by you and not by a third party"). Kept tidy anyway:
 * only junction points and directions with fading counts (no times, no trips, no order), in the app's own
 * files only (the app is excluded from Android backups), never logged or sent; a setting turns it off and
 * "Forget" wipes it.
 *
 * A junction is keyed by its map coordinates and the ways by their compass direction (the map's way numbers
 * change every monthly rebuild; where a junction is and where its roads go does not). Arrival in 30 degree
 * steps, the way out in 10 degree steps. Every new pass fades the old counts ([DECAY]): habits that change
 * are followed within a few drives.
 */
class RouteMemory(private val file: File?) {
    private class Key(val latE6: Int, val lonE6: Int, val inBucket: Int) {
        override fun equals(other: Any?) = other is Key && other.latE6 == latE6 && other.lonE6 == lonE6 && other.inBucket == inBucket
        override fun hashCode() = (latE6 * 31 + lonE6) * 31 + inBucket
    }

    // Access order: the least recently driven junctions go first when it is full.
    private val map = object : LinkedHashMap<Key, FloatArray>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, FloatArray>?) = size > MAX_JUNCTIONS
    }
    private var loaded = file == null
    @Volatile private var dirty = false

    /** Junction-and-direction entries remembered. */
    val size: Int @Synchronized get() { load(); return map.size }

    /** The car arrived at the junction at ([latE6], [lonE6]) heading [inDeg] and left it heading [outDeg]. */
    @Synchronized
    fun record(latE6: Int, lonE6: Int, inDeg: Double, outDeg: Double) {
        load()
        val w = map.getOrPut(Key(latE6, lonE6, inBucket(inDeg))) { FloatArray(OUT_BUCKETS) }
        for (i in w.indices) w[i] *= DECAY
        w[outBucket(outDeg)] += 1f
        dirty = true
    }

    /**
     * How often (0..1) the owner left this junction, arriving heading [inDeg], in direction [outDeg] (within about
     * 10 degrees); null when it hasn't been driven often enough to say ([MIN_SEEN]).
     */
    @Synchronized
    fun share(latE6: Int, lonE6: Int, inDeg: Double, outDeg: Double): Float? {
        load()
        // The arrival's own 30 degree step and the neighbouring one it is nearer to (no edge effects at the boundary).
        val f = norm(inDeg) / IN_STEP
        val a = map[Key(latE6, lonE6, inBucket(inDeg))]
        val near = Math.floorMod(if (f - Math.floor(f) < 0.5) Math.floor(f).toInt() - 1 else Math.floor(f).toInt() + 1, IN_BUCKETS)
        val b = map[Key(latE6, lonE6, near)].takeIf { near != inBucket(inDeg) }
        if (a == null && b == null) return null
        var total = 0f; var hit = 0f
        val o = outBucket(outDeg)
        for (w in arrayOf(a, b)) {
            if (w == null) continue
            total += w.sum()
            hit += w[o] + w[(o + 1) % OUT_BUCKETS] + w[(o + OUT_BUCKETS - 1) % OUT_BUCKETS]
        }
        return if (total < MIN_SEEN) null else (hit / total).coerceIn(0f, 1f)
    }

    @Synchronized
    fun clear() {
        map.clear(); loaded = true; dirty = false
        file?.let { com.daand.drivemusic.AtomicText.delete(it) }
    }

    /** Writes the memory if it changed (atomic: a new file renamed over the old). Background thread. */
    @Synchronized
    fun save() {
        val f = file ?: return
        if (!dirty) return
        val text = text()
        runCatching {
            AtomicText.write(f, text)
            dirty = false
        }
    }

    /** The whole memory as its file has it. */
    @Synchronized
    fun text(): String {
        load()
        val sb = StringBuilder()
        sb.append(HEADER).append('\n')
        for ((k, w) in map) {
            sb.append(k.latE6).append(' ').append(k.lonE6).append(' ').append(k.inBucket)
            for (i in w.indices) if (w[i] >= 0.01f) sb.append(' ').append(i).append(':').append((w[i] * 100).roundToInt())
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val f = file ?: return
        if (!com.daand.drivemusic.AtomicText.exists(f)) return
        runCatching {
            val lines = AtomicText.read(f).lines()
            if (lines.firstOrNull() != HEADER) return
            for (line in lines.drop(1)) {
                val p = line.split(' ')
                if (p.size < 4) continue
                val k = Key(p[0].toInt(), p[1].toInt(), p[2].toInt().coerceIn(0, IN_BUCKETS - 1))
                val w = FloatArray(OUT_BUCKETS)
                for (x in p.drop(3)) { val (i, v) = x.split(':'); w[i.toInt().coerceIn(0, OUT_BUCKETS - 1)] = v.toInt() / 100f }
                map[k] = w
            }
        }
    }

    companion object {
        const val IN_STEP = 30.0
        const val IN_BUCKETS = 12
        const val OUT_STEP = 10.0
        const val OUT_BUCKETS = 36
        /** Each new pass keeps this much of the old counts. */
        const val DECAY = 0.8f
        /** Driven through at least about twice before it says anything. */
        const val MIN_SEEN = 1.7f
        const val MAX_JUNCTIONS = 20_000
        private const val HEADER = "DMRM 1"
        const val FILE_NAME = "route-memory.txt"

        private fun norm(d: Double) = ((d % 360.0) + 360.0) % 360.0
        fun inBucket(deg: Double) = (norm(deg) / IN_STEP).toInt().coerceIn(0, IN_BUCKETS - 1)
        fun outBucket(deg: Double) = (norm(deg) / OUT_STEP).roundToInt() % OUT_BUCKETS

        @Volatile private var shared: RouteMemory? = null
        /** The app's one memory (the file in its own storage). */
        fun get(ctx: Context): RouteMemory = shared ?: synchronized(this) {
            shared ?: RouteMemory(File(ctx.applicationContext.filesDir, FILE_NAME)).also { shared = it }
        }
    }
}
