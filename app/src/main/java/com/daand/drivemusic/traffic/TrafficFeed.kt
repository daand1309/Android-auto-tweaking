package com.daand.drivemusic.traffic

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.daand.drivemusic.DriveLog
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
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    private var logged = false

    /** The queues now (empty when the feed is off, not fetched yet, or too old). */
    fun current(): List<Jam> = if (SystemClock.elapsedRealtime() - fetchedAt < STALE_MS) jams else emptyList()

    private val fetch = object : Runnable {
        override fun run() {
            runCatching { load() }.onFailure { if (!logged) { logged = true; DriveLog.log("TRAFFIC: fetch failed: ${it.javaClass.simpleName}") } }
            worker?.postDelayed(this, EVERY_MS)
        }
    }

    @Synchronized fun start() {
        if (thread != null) return
        logged = false   // one line in the log per drive
        thread = HandlerThread("traffic").also { it.start(); worker = Handler(it.looper) }
        worker?.post(fetch)
    }

    @Synchronized fun stop() {
        worker?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        thread = null; worker = null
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
            val text = GZIPInputStream(c.inputStream).use { input ->
                val out = java.io.ByteArrayOutputStream(1 shl 22)
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw java.io.IOException("too big")
                }
                out.toString("UTF-8")
            }
            val list = TrafficJams.parse(text)
            jams = list; fetchedAt = SystemClock.elapsedRealtime()
            modifiedSince = c.getHeaderField("Last-Modified")
            if (!logged) { logged = true; DriveLog.log("TRAFFIC: ${list.size} queues in the Netherlands now") }
        } finally {
            c.disconnect()
        }
    }
}
