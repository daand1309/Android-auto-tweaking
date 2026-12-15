package com.daand.drivemusic.roads

import java.io.File
import kotlin.math.cos
import kotlin.math.hypot

/** A public garage or P+R that publishes live free spaces (RDW open parking data): where its car entrance is. */
class Garage(val id: String, val latE6: Int, val lonE6: Int, val capacity: Int, val name: String)

/**
 * The garages list (`garages-nl.txt`, built by tools/roads/build_garages.py, a few dozen KB):
 * ```
 * DMGA<TAB>1<TAB>yyyymmdd<TAB>count
 * id<TAB>latE6<TAB>lonE6<TAB>capacity<TAB>name
 * ```
 * Only ids, entrances, capacities and short names: nothing personal.
 */
class GaragePack(val buildDate: Int, val garages: List<Garage>) {

    /** The garages whose entrance is within [radiusM] of the point, nearest first, at most [max]. */
    fun near(latDeg: Double, lonDeg: Double, radiusM: Double, max: Int): List<Pair<Garage, Double>> {
        val kx = LocalFrame.M_PER_DEG * cos(Math.toRadians(latDeg)) / 1e6
        val ky = LocalFrame.M_PER_DEG / 1e6
        val la = latDeg * 1e6; val lo = lonDeg * 1e6
        return garages.asSequence()
            .map { it to hypot((it.lonE6 - lo) * kx, (it.latE6 - la) * ky) }
            .filter { it.second <= radiusM }
            .sortedBy { it.second }
            .take(max)
            .toList()
    }

    companion object {
        private val ID = Regex("[0-9a-fA-F-]{8,64}")
        private const val MAX_BYTES = 2L * 1024 * 1024

        /** The list from its text, or null if it isn't one. Broken lines are skipped. */
        fun parse(text: String): GaragePack? {
            val lines = text.split('\n')
            val head = lines.firstOrNull()?.split('\t') ?: return null
            if (head.size < 4 || head[0] != "DMGA" || head[1] != "1") return null
            val date = head[2].toIntOrNull() ?: return null
            val list = lines.drop(1).mapNotNull { ln ->
                val p = ln.split('\t')
                if (p.size != 5 || !ID.matches(p[0])) return@mapNotNull null
                val la = p[1].toIntOrNull() ?: return@mapNotNull null
                val lo = p[2].toIntOrNull() ?: return@mapNotNull null
                if (la !in 50_000_000..54_000_000 || lo !in 3_000_000..8_000_000) return@mapNotNull null
                Garage(p[0], la, lo, p[3].toIntOrNull()?.coerceAtLeast(0) ?: 0, p[4].trim().take(40))
            }
            return GaragePack(date, list)
        }

        fun open(file: File): GaragePack? = try {
            if (file.length() > MAX_BYTES) null else parse(file.readText())?.takeIf { it.garages.isNotEmpty() }
        } catch (e: Exception) { null }

        fun peek(file: File): Pair<Int, Long>? = try {
            file.bufferedReader().use { r ->
                val h = r.readLine()?.split('\t') ?: return null
                if (h.size < 4 || h[0] != "DMGA" || h[1] != "1") null else h[2].toIntOrNull()?.let { it to file.length() }
            }
        } catch (e: Exception) { null }
    }
}
