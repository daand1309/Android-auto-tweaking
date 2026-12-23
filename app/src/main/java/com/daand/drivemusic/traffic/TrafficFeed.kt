package com.daand.drivemusic.traffic

import android.os.SystemClock
import com.daand.drivemusic.DriveLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Fetches NDW's live traffic situation ([TrafficJams]) every [EVERY_MS] while Drive Mode shows the real road.
 * The whole of the Netherlands in one file (~350 KB, ~10 MB an hour of driving): nothing about the car is sent.
 */
object TrafficFeed {
    const val URL_NDW = "https://opendata.ndw.nu/actueel_beeld.xml.gz"
    const val EVERY_MS = 120_000L
    /** Older than this (no network for a while): not shown, a jam may have cleared. */
    const val STALE_MS = 10 * 60_000L
    private const val MAX_BYTES = 40L * 1024 * 1024

    @Volatile private var jams: List<Jam> = emptyList()
    @Volatile private var fetchedAt = 0L
    private var modifiedSince: String? = null
    /** One scope for the feed: [start] makes it, [stop] cancels it (the loop ends; a fetch already on the wire finishes and is dropped). */
    private var scope: CoroutineScope? = null
    private var logged = false

    /** The queues now (empty when the feed is off, not fetched yet, or too old). */
    fun current(): List<Jam> = if (fresh()) jams else emptyList()

    /** The country's jams are known right now (an empty list then really means none). */
    fun fresh() = fetchedAt > 0 && SystemClock.elapsedRealtime() - fetchedAt < STALE_MS

    @Synchronized fun start() {
        if (scope != null) return
        logged = false   // one line in the log per drive
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
        sc.launch {
            while (isActive) {
                runCatching { load() }.onFailure { if (!logged) { logged = true; DriveLog.log("TRAFFIC: fetch failed: ${it.javaClass.simpleName}") } }
                delay(EVERY_MS)
            }
        }
    }

    @Synchronized fun stop() {
        scope?.cancel()
        scope = null
    }

    private fun load() {
        val c = (URL(URL_NDW).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000
            setRequestProperty("User-Agent", "DriveMusic-Traffic")
            modifiedSince?.let { setRequestProperty("If-Modified-Since", it) }
        }
        try {
            if (c.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED) { fetchedAt = SystemClock.elapsedRealtime(); return }
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val file = GZIPInputStream(c.inputStream).use { input ->
                val out = java.io.ByteArrayOutputStream(1 shl 22)
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw java.io.IOException("too big")
                }
                out.toByteArray()
            }
            val now = System.currentTimeMillis()
            val list = TrafficJams.parse(String(file, Charsets.UTF_8), now)
            jams = list; fetchedAt = SystemClock.elapsedRealtime()
            RustTraffic.beside.list(file, now, list)
            modifiedSince = c.getHeaderField("Last-Modified")
            if (!logged) { logged = true; DriveLog.log("TRAFFIC: ${list.size} queues in the Netherlands now") }
        } finally {
            c.disconnect()
        }
    }
}
