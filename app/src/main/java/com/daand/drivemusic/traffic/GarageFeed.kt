package com.daand.drivemusic.traffic

import android.os.SystemClock
import com.daand.drivemusic.DriveLog
import com.daand.drivemusic.roads.Garage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Live free spaces of the garages near the car (RDW open parking data, SPDP v2), while Drive Mode shows the real road.
 *
 * The map worker says which garages are near ([want], at most [MAX_GARAGES]); every [EVERY_MS] (and at once when a new
 * one comes near) each is asked for its live status: `https://npropendata.rdw.nl/parkingdata/v2/dynamic/<id>`. Only
 * the garage ids are sent, nothing about the car - but asking for the garages near you does tell the RDW which town
 * you are in (said in the setting's text).
 */
object GarageFeed {
    const val URL_BASE = "https://npropendata.rdw.nl/parkingdata/v2/dynamic/"
    const val EVERY_MS = 120_000L
    /** Fetched longer ago than this (no network): not shown. */
    const val STALE_MS = 10 * 60_000L
    /** The garage's own update older than this: its feed is stuck, not shown. */
    const val OLD_DATA_S = 3600L
    const val MAX_GARAGES = 3
    private const val MAX_BYTES = 64 * 1024

    /** A garage's status as it published it. [updatedS] is its own time stamp (unix seconds). */
    class Live(val open: Boolean, val full: Boolean, val capacity: Int, val free: Int, val updatedS: Long)

    /** A status as fetched at [atMs] (elapsed realtime). */
    internal class Got(val live: Live, val atMs: Long) {
        /** The status, unless it is too old by now. */
        fun fresh(nowMs: Long, nowS: Long): Live? = live.takeUnless { nowMs - atMs > STALE_MS || nowS - it.updatedS > OLD_DATA_S }
    }

    private val got = java.util.concurrent.ConcurrentHashMap<String, Got>()
    @Volatile private var wanted: List<String> = emptyList()
    /** One scope for the feed: [start] makes it, [stop] cancels it. */
    private var scope: CoroutineScope? = null
    /** A new garage came near: fetch now (and restart the [EVERY_MS] rhythm from there). */
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private var logged = false

    /** The garage's live status, or null when unknown, too old, or the feed is off. */
    fun live(id: String, nowMs: Long = SystemClock.elapsedRealtime(), nowS: Long = System.currentTimeMillis() / 1000): Live? =
        got[id]?.fresh(nowMs, nowS)

    /** What was fetched last for [id], however old. */
    internal fun got(id: String): Got? = got[id]

    /** The garages near the car now (nearest first); a new one is fetched at once. Cheap: call on every fix. */
    fun want(near: List<Garage>) {
        val ids = near.take(MAX_GARAGES).map { it.id }
        if (ids == wanted) return
        val fresh = ids.any { it !in wanted }
        wanted = ids
        if (fresh && scope != null) kick.trySend(Unit)
    }

    @Synchronized fun start() {
        if (scope != null) return
        logged = false
        kick.tryReceive()
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        sc.launch {
            kick.receive()   // nothing is fetched until a garage comes near
            while (isActive) {
                for (id in wanted) {
                    if (!isActive) break   // stopped: no more fetches
                    runCatching { load(id) }.onFailure {
                        if (!logged) { logged = true; DriveLog.log("PARKING: garage spaces fetch failed: ${it.javaClass.simpleName}") }
                    }
                }
                withTimeoutOrNull(EVERY_MS) { kick.receive() }
            }
        }
    }

    @Synchronized fun stop() {
        scope?.cancel()
        scope = null
        wanted = emptyList()
    }

    private fun load(id: String) {
        if (!id.matches(Regex("[0-9a-fA-F-]{8,64}"))) return
        val c = (URL(URL_BASE + id).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("User-Agent", "DriveMusic-Parking")
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val bytes = c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream(4096)
                val buf = ByteArray(4096)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw java.io.IOException("too big")
                }
                out.toByteArray()
            }
            val live = parse(String(bytes, Charsets.UTF_8))
            live?.let { got[id] = Got(it, SystemClock.elapsedRealtime()) }
            RustTraffic.beside.answer(bytes, live)
        } finally {
            c.disconnect()
        }
    }

    /** A dynamic-data answer: `parkingFacilityDynamicInformation.facilityActualStatus`; null if it isn't one. */
    fun parse(text: String): Live? = runCatching {
        val s = JSONObject(text).getJSONObject("parkingFacilityDynamicInformation").getJSONObject("facilityActualStatus")
        if (!s.has("vacantSpaces") || !s.has("lastUpdated")) return null
        val cap = s.optInt("parkingCapacity", 0).coerceAtLeast(0)
        val free = s.getInt("vacantSpaces").coerceIn(0, if (cap > 0) cap else Int.MAX_VALUE)
        Live(s.optBoolean("open", true), s.optBoolean("full", false) || (cap > 0 && free == 0), cap, free, s.getLong("lastUpdated"))
    }.getOrNull()

    /** For tests: as if [live] had just been fetched for [id]. */
    internal fun put(id: String, live: Live, atMs: Long) { got[id] = Got(live, atMs) }
}
