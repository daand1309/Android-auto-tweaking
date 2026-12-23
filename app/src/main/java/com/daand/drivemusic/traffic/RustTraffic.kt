package com.daand.drivemusic.traffic

import com.daand.drivemusic.RustEngine
import com.daand.drivemusic.quietly
import com.daand.drivemusic.roads.RoadAhead

/**
 * The traffic logic in Rust (rust/engine/src/traffic) run beside Kotlin's for now: the same input to both, Kotlin's answer
 * the one used, [line] says how often Rust's differed. Downloading stays in Kotlin.
 */
class RustTraffic(private val engine: Boolean) {
    /** The queues whose file Rust holds; null while it reads a new one. */
    private var held: List<Jam>? = null
    @Volatile private var broken = false
    private var lists = 0
    private var looks = 0
    private val differ = sortedMapOf<String, Int>()

    /** A file of queues was read: [file] as downloaded, [kotlin] what Kotlin made of it at [nowMs]. */
    fun list(file: ByteArray, nowMs: Long, kotlin: List<Jam>) {
        synchronized(this) { held = null }
        compare("jam list", look = false) {
            val rust = RustEngine.trafficParse(file, nowMs)
            synchronized(this) { held = kotlin }
            sameList(kotlin, rust)
        }
    }

    /** Kotlin looked for a jam ahead in [jams] on the road in [r] and found [kotlin]. */
    @Synchronized fun look(jams: List<Jam>, r: RoadAhead.Result, kotlin: JamAhead?) {
        if (jams !== held) return   // too old to show, or a new file is being read: Rust holds other queues
        compare("jam ahead", look = true) {
            val numbers = doubleArrayOf(r.originLat, r.originLon, r.headingDeg, r.carOffsetM.toDouble(), r.carIndex.toDouble(),
                r.roadClass.toDouble(), if (r.link) 1.0 else 0.0)
            val centre = FloatArray(2 * r.centre.size) { val p = r.centre[it / 2]; if (it % 2 == 0) p.x else p.y }
            sameJam(kotlin, RustEngine.trafficAhead(numbers, centre))
        }
    }

    /** A garage's answer was read. */
    fun answer(bytes: ByteArray, kotlin: GarageFeed.Live?) = compare("garage answer", look = false) {
        val k = kotlin?.run { longArrayOf(if (open) 1 else 0, if (full) 1 else 0, capacity.toLong(), free.toLong(), updatedS) }
        RustEngine.trafficGarage(bytes).contentEquals(k ?: LongArray(0))
    }

    /** Kotlin chose [kotlin] among the garages near, of which [got] was fetched (nearest first). */
    internal fun pick(got: List<GarageFeed.Got?>, nowMs: Long, nowS: Long, kotlin: GarageNear?) = compare("garage picked", look = true) {
        val near = LongArray(3 * got.size)
        got.forEachIndexed { i, g -> if (g != null) { near[3 * i] = 1; near[3 * i + 1] = g.atMs; near[3 * i + 2] = g.live.updatedS } }
        val i = RustEngine.trafficPick(near, nowMs, nowS)
        if (kotlin == null) i == -1 else got.getOrNull(i)?.live === kotlin.live
    }

    /** For the drive log, and counting starts again: counts, never places or names. */
    @Synchronized fun line(): String? {
        val stopped = broken
        broken = false   // also when it failed before anything was counted
        if (lists + looks == 0) return if (stopped) "ENGINE: traffic not compared, Rust stopped" else null
        val s = "ENGINE: traffic compared, $lists lists and $looks looks, " + (if (differ.isEmpty()) "0 differ" else
            "${differ.values.sum()} differ (${differ.entries.joinToString { "${it.key} ${it.value}x" }})") +
            (if (stopped) ", then Rust stopped" else "")
        lists = 0; looks = 0; differ.clear()
        return s
    }

    /** A failure stops Rust (until the next drive's [line]), never Kotlin. */
    private fun compare(part: String, look: Boolean, same: () -> Boolean) {
        if (!engine || broken) return
        quietly("the traffic logic in Rust") {
            val ok = same()
            synchronized(this) {
                if (look) looks++ else lists++
                if (!ok) differ.merge(part, 1, Int::plus)
            }
        } ?: run { broken = true }
    }

    private fun sameList(kotlin: List<Jam>, rust: IntArray): Boolean {
        var at = 0
        fun next() = rust[at++]
        if (next() != kotlin.size) return false
        return kotlin.all { j ->
            // (A length may be a metre out: the two round a line's own length from different maths libraries.)
            next() == j.kind && next() == j.delayS && Math.abs(next() - j.lengthM) <= 1 && next() == j.latE6.size &&
                j.latE6.all { next() == it } && j.lonE6.all { next() == it }
        }
    }

    private fun sameJam(k: JamAhead?, r: DoubleArray): Boolean {
        if (k == null || r.isEmpty()) return k == null && r.isEmpty()
        fun near(a: Float, b: Double) = if (a.isNaN()) b.isNaN() else Math.abs(a - b) <= 0.01
        return near(k.aheadM, r[0]) && Math.abs(k.lengthM - r[1]) <= 1 && k.delayS.toDouble() == r[2] && k.kind.toDouble() == r[3] &&
            near(k.fromM, r[4]) && near(k.toM, r[5])
    }

    companion object {
        /** The one the app's feeds and map use. */
        val beside by lazy { RustTraffic(RustEngine.version != null) }
    }
}
