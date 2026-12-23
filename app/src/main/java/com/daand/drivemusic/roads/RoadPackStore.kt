package com.daand.drivemusic.roads

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.daand.drivemusic.DriveLog
import com.daand.drivemusic.Prefs
import com.daand.drivemusic.Updater
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Where an offline map pack (the road map, the buildings map) lives and how it gets onto the phone.
 *
 * The pack (`roads-nl.bin`, ~40 MB) is published by the "Road map" workflow as the assets of the `roads`
 * GitHub prerelease, next to a `.sha256`. Downloading it:
 *  - HTTPS only, and only to GitHub hosts ([Updater.isAllowedHost]; every redirect hop is checked too),
 *  - only on an unmetered network (Wi-Fi) unless the owner asks for it ([download] with allowMetered),
 *  - streamed to `roads-nl.bin.part`, SHA-256 checked against the published file, then it must open as a
 *    pack, and only then is it moved over the old one (atomic rename). A failure leaves the old pack alone.
 *  - [maybeUpdate] looks for a newer one at most once a month (a few hundred bytes: the .sha256 file).
 *
 * Everything runs on a background thread; [onChange] is called from it whenever [status] changed.
 * Nothing here involves the phone's position.
 */
abstract class MapPackStore<T : Any>(
    /** The file name, here and in the `roads` release. */
    val packName: String,
    /** For the log: "road map", "buildings map". */
    private val what: String,
    private val tag: String = "ROADS",
) {
    open val packUrl get() = URL_BASE + packName
    val shaUrl get() = "$packUrl.sha256"

    /** Build date and size of a pack file without opening it, or null if it is not one. */
    protected abstract fun peek(f: File): Pair<Int, Long>?
    /** Opens a pack file for reading; null if it is not a readable one. */
    protected abstract fun openPack(f: File): T?
    /** Does the owner use this map (else [maybeUpdate] leaves it be)? */
    protected abstract fun wanted(p: Prefs): Boolean
    protected abstract fun checkedAt(p: Prefs): Long
    protected abstract fun setCheckedAt(p: Prefs, at: Long)
    /**
     * A small pack fetched by itself (on Wi-Fi) once the owner uses it, rather than waiting for the download
     * button: [maybeUpdate] then also does the first download.
     */
    protected open val autoInstall: Boolean = false
    /** After a download (the road map switches its feature on, unless the owner chose). */
    protected open fun arrived(ctx: Context) {}
    /** The SHA-256 of a file that never changes (someone else's, at a fixed version); null = the `.sha256` beside it says. */
    protected open val pinned: String? = null
    /** Where it may come from, every redirect included. */
    protected open fun allowed(url: String) = Updater.isAllowedHost(url)

    companion object {
        const val URL_BASE = "https://github.com/${Updater.REPO}/releases/download/roads/"
        private const val MAX_BYTES = 700L * 1024 * 1024
        private const val CHECK_EVERY_MS = 30L * 24 * 3600 * 1000
        /** A first fetch that failed (not published yet, offline, server) is tried again after this long. */
        const val RETRY_MS = 10L * 60 * 1000

        /** Is a monthly check due? (A clock that went backwards counts as due.) */
        fun due(lastCheckedAt: Long, now: Long): Boolean = lastCheckedAt <= 0 || now < lastCheckedAt || now - lastCheckedAt >= CHECK_EVERY_MS
    }

    enum class Why { NEEDS_WIFI, OFFLINE, NO_SPACE, NOT_PUBLISHED, SERVER, BAD_CHECKSUM, DAMAGED }

    sealed class Status {
        object None : Status()
        class Downloading(val percent: Int) : Status()
        /** [buildDate] is yyyymmdd. */
        class Ready(val buildDate: Int, val sizeBytes: Long) : Status()
        /** [needsUnmetered]: waiting for Wi-Fi; tapping download again uses mobile data. */
        class Failed(val why: Why) : Status() { val needsUnmetered get() = why == Why.NEEDS_WIFI }
    }

    /** Set to refresh a screen when [status] changes. Called on a background thread; keep it light. */
    @Volatile var onChange: (() -> Unit)? = null

    @Volatile private var transient: Status? = null   // Downloading or Failed; null = look at the file
    @Volatile private var failedAt = 0L
    private val running = AtomicBoolean(false)
    private var cached: T? = null
    private var cachedStamp = 0L

    fun file(ctx: Context) = File(ctx.applicationContext.filesDir, packName)
    private fun shaFile(ctx: Context) = File(ctx.applicationContext.filesDir, "$packName.sha256")
    private fun partFile(ctx: Context) = File(ctx.applicationContext.filesDir, "$packName.part")

    fun status(ctx: Context): Status = transient ?: installed(ctx) ?: Status.None

    /** The pack on the phone, if it is a readable one. */
    fun installed(ctx: Context): Status.Ready? =
        peek(file(ctx))?.let { Status.Ready(it.first, it.second) }

    /** The pack for drawing, opened once and kept; null if there is none. A new download replaces it by itself. */
    @Synchronized
    fun open(ctx: Context): T? {
        val f = file(ctx)
        if (!f.exists()) { cached = null; return null }
        val stamp = f.lastModified() xor (f.length() shl 20)
        if (cached == null || stamp != cachedStamp) {
            cached = openPack(f)
            cachedStamp = stamp
        }
        return cached
    }

    /**
     * Downloads (or updates) the road map on a background thread. Returns false if one is already running.
     * On a metered connection it stops with [Why.NEEDS_WIFI] unless [allowMetered].
     */
    fun download(ctx: Context, allowMetered: Boolean = false): Boolean {
        val app = ctx.applicationContext
        if (!running.compareAndSet(false, true)) return false
        Thread({
            try { run(app, allowMetered, onlyIfNewer = false) } finally { running.set(false) }
        }, "map-pack").start()
        return true
    }

    /**
     * Once a month, if the owner uses the real road and the phone is on Wi-Fi: has a newer pack been published?
     * If so it is downloaded. Cheap to call often (it returns at once when it is not due). With [autoInstall] it
     * also fetches the pack the first time (once per app start if that fails).
     */
    fun maybeUpdate(ctx: Context, now: Long = System.currentTimeMillis()) {
        val app = ctx.applicationContext
        val prefs = Prefs(app)
        if (!wanted(prefs)) return
        // A failed first fetch is tried again after RETRY_MS (it used to wait for the next app start: a map published
        // after the app update, or a moment offline, then stayed missing all day).
        if (installed(app) == null) { if (!autoInstall || (transient is Status.Failed && now - failedAt < RETRY_MS)) return }
        else if (!due(checkedAt(prefs), now)) return
        if (!isUnmetered(app) || !running.compareAndSet(false, true)) return
        Thread({
            try { run(app, allowMetered = false, onlyIfNewer = true) } finally { running.set(false) }
        }, "map-pack").start()
    }

    private fun set(s: Status?) { transient = s; if (s is Status.Failed) failedAt = System.currentTimeMillis(); onChange?.invoke() }

    private fun run(ctx: Context, allowMetered: Boolean, onlyIfNewer: Boolean) {
        val prefs = Prefs(ctx)
        val part = partFile(ctx)
        try {
            if (!allowMetered && !isUnmetered(ctx)) {
                if (!onlyIfNewer) set(Status.Failed(Why.NEEDS_WIFI))
                return
            }
            set(Status.Downloading(0))
            val expected = pinned ?: Updater.parseSha256File(getText(shaUrl) ?: throw Fail(Why.NOT_PUBLISHED))
                ?: throw Fail(Why.SERVER)
            // (Cut off halfway from here on: again in a day, not in a month.)
            setCheckedAt(prefs, System.currentTimeMillis() - CHECK_EVERY_MS + 24L * 3600 * 1000)
            val have = shaFile(ctx).takeIf { it.exists() }?.readText()?.let { Updater.parseSha256File(it) }
            if (have == expected && installed(ctx) != null) {
                DriveLog.log("$tag: the $what is up to date")
                setCheckedAt(prefs, System.currentTimeMillis())
                set(null)
                return
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val conn = connect(packUrl)
            try {
                val total = conn.contentLengthLong
                if (total > MAX_BYTES) throw Fail(Why.SERVER)
                if (total > 0 && ctx.filesDir.usableSpace < total * 2) throw Fail(Why.NO_SPACE)
                var done = 0L
                var shown = -1
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            done += n
                            if (done > MAX_BYTES) throw Fail(Why.SERVER)
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                            val pct = if (total > 0) (done * 100 / total).toInt() else 0
                            if (pct / 2 != shown) { shown = pct / 2; set(Status.Downloading(pct)) }   // every 2 %
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != expected) throw Fail(Why.BAD_CHECKSUM)
            setCheckedAt(prefs, System.currentTimeMillis())       // all of it came in: nothing to gain by fetching the same again
            if (openPack(part) == null) throw Fail(Why.DAMAGED)   // a pack this app version can read
            // The old pack stays until here; moving over it is one atomic step.
            Files.move(part.toPath(), file(ctx).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            shaFile(ctx).writeText(expected)
            arrived(ctx)
            DriveLog.log("$tag: $what installed (${installed(ctx)?.sizeBytes?.div(1024)} KB)")
            set(null)
        } catch (e: Fail) {
            part.delete()
            DriveLog.log("$tag: download stopped: ${e.why}")
            set(Status.Failed(e.why))
        } catch (e: IOException) {
            part.delete()
            DriveLog.log("$tag: download failed: ${e.javaClass.simpleName}")
            set(Status.Failed(Why.OFFLINE))
        } catch (e: Exception) {
            part.delete()
            DriveLog.log("$tag: download failed: ${e.javaClass.simpleName}")
            set(Status.Failed(Why.SERVER))
        }
    }

    private class Fail(val why: Why) : Exception(why.name)

    fun isUnmetered(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** GET with manual redirects: each hop must be HTTPS to a GitHub host. */
    private fun connect(url: String): HttpURLConnection {
        var u = url
        repeat(6) {
            if (!allowed(u)) throw Fail(Why.SERVER)
            val c = (URL(u).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000; readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "DriveMusic-RoadMap")
            }
            when (c.responseCode) {
                200 -> return c
                301, 302, 303, 307, 308 -> {
                    val next = c.getHeaderField("Location")
                    c.disconnect()
                    u = URL(URL(u), next ?: throw Fail(Why.SERVER)).toString()
                }
                404 -> { c.disconnect(); throw Fail(Why.NOT_PUBLISHED) }
                else -> { c.disconnect(); throw Fail(Why.SERVER) }
            }
        }
        throw Fail(Why.SERVER)
    }

    private fun getText(url: String): String? {
        val c = try { connect(url) } catch (e: Fail) { if (e.why == Why.NOT_PUBLISHED) return null else throw e }
        try {
            return c.inputStream.use { input ->
                val buf = ByteArray(10_000)   // a checksum file is ~90 bytes; never read more than this
                String(buf, 0, input.read(buf).coerceAtLeast(0), Charsets.UTF_8)
            }
        } finally {
            c.disconnect()
        }
    }
}

/** The road map (`roads-nl.bin`, ~30 MB): the real road around the car. */
object RoadPackStore : MapPackStore<RoadPack>("roads-nl.bin", "road map") {
    val PACK_URL get() = packUrl
    val SHA_URL get() = shaUrl
    override fun peek(f: File) = RoadPack.peek(f)
    override fun openPack(f: File) = RoadPack.open(f)
    override fun wanted(p: Prefs) = p.realRoad
    override fun checkedAt(p: Prefs) = p.roadCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.roadCheckedAt = at }
    override fun arrived(ctx: Context) { Prefs(ctx).let { if (!it.realRoadChosen) it.realRoad = true } }   // first download: switch it on
}

/** The buildings map (`buildings-nl.bin`): footprints and heights for the 3D buildings along the real road. */
object BuildingPackStore : MapPackStore<BuildingPack>("buildings-nl.bin", "buildings map") {
    override fun peek(f: File) = BuildingPack.peek(f)
    override fun openPack(f: File) = BuildingPack.open(f)
    override fun wanted(p: Prefs) = p.realRoad && p.buildings3d
    override fun checkedAt(p: Prefs) = p.buildingsCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.buildingsCheckedAt = at }
}

/** The traffic-lights map (`signals-nl.bin`, a few hundred KB): where the lights on the road ahead stand. */
object SignalPackStore : MapPackStore<SignalPack>("signals-nl.bin", "traffic-lights map") {
    override fun peek(f: File) = SignalPack.peek(f)
    override fun openPack(f: File) = SignalPack.open(f)
    override fun wanted(p: Prefs) = p.realRoad && p.trafficLights
    override fun checkedAt(p: Prefs) = p.signalsCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.signalsCheckedAt = at }
    override val autoInstall = true
}

/** The car parks map (`parking-nl.bin`, the buildings pack's format, height 0): car park areas drawn on the ground. */
object ParkingPackStore : MapPackStore<BuildingPack>("parking-nl.bin", "car parks map") {
    override fun peek(f: File) = BuildingPack.peek(f)
    override fun openPack(f: File) = BuildingPack.open(f)
    override fun wanted(p: Prefs) = p.realRoad && p.parking
    override fun checkedAt(p: Prefs) = p.parkingCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.parkingCheckedAt = at }
    override val autoInstall = true
}

/** The water and green map (`land-nl.bin`, the buildings pack's format, height byte = kind): lakes, parks and woods on the ground. */
object LandPackStore : MapPackStore<BuildingPack>("land-nl.bin", "water and green map") {
    override fun peek(f: File) = BuildingPack.peek(f)
    override fun openPack(f: File) = BuildingPack.open(f)
    override fun wanted(p: Prefs) = p.realRoad && p.landAreas
    override fun checkedAt(p: Prefs) = p.landCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.landCheckedAt = at }
    override val autoInstall = true
}

/** The cycle-path map (`cycleways-nl.bin`, "DMCP": the road pack's layout): fietspaden drawn beside the roads. */
object CyclePackStore : MapPackStore<RoadPack>("cycleways-nl.bin", "cycle-path map") {
    override fun peek(f: File) = RoadPack.peek(f, RoadPack.CYCLE_MAGIC)
    override fun openPack(f: File) = RoadPack.open(f, magic = RoadPack.CYCLE_MAGIC)
    override fun wanted(p: Prefs) = p.realRoad && p.cyclePaths
    override fun checkedAt(p: Prefs) = p.cyclesCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.cyclesCheckedAt = at }
    override val autoInstall = true
}

/** The sidewalk map (`sidewalks-nl.bin`, "DMSW": the road pack's layout): stoepen drawn as pale strips beside the roads. */
object SidewalkPackStore : MapPackStore<RoadPack>("sidewalks-nl.bin", "sidewalk map") {
    override fun peek(f: File) = RoadPack.peek(f, RoadPack.SIDEWALK_MAGIC)
    override fun openPack(f: File) = RoadPack.open(f, magic = RoadPack.SIDEWALK_MAGIC)
    override fun wanted(p: Prefs) = p.realRoad && p.sidewalks
    override fun checkedAt(p: Prefs) = p.sidewalksCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.sidewalksCheckedAt = at }
    override val autoInstall = true
}

/** The road surfaces map (`surfaces-nl.bin`, "DMSF"): the real outline of what is paved. Only the Rust scene reads it (rust/engine/src/surface.rs). */
object SurfacePackStore : MapPackStore<File>("surfaces-nl.bin", "road surfaces map") {
    override fun peek(f: File): Pair<Int, Long>? = try {
        val b = java.nio.ByteBuffer.wrap(ByteArray(12).also { head -> java.io.RandomAccessFile(f, "r").use { it.readFully(head) } }).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) == 0x46534D44 && b.getInt(4) == 1) b.getInt(8) to f.length() else null   // "DMSF" version 1
    } catch (e: Exception) { null }
    override fun openPack(f: File) = f.takeIf { peek(it) != null }
    override fun wanted(p: Prefs) = p.realRoad && p.roadSurfaces && p.rustScene
    override fun checkedAt(p: Prefs) = p.surfacesCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.surfacesCheckedAt = at }
    override val autoInstall = true
}

/** The road-markings map (`markings-nl.bin`, "DMMK"): zebra crossings, give-way and stop lines from OSM. */
object MarkingPackStore : MapPackStore<SignalPack>("markings-nl.bin", "road-markings map") {
    override fun peek(f: File) = RoadMarks.peek(f)
    override fun openPack(f: File) = RoadMarks.open(f)
    override fun wanted(p: Prefs) = p.realRoad && p.roadMarkings
    override fun checkedAt(p: Prefs) = p.markingsCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.markingsCheckedAt = at }
    override val autoInstall = true
}

/** The tree map (`trees-nl.bin`, "DMTR"): single trees and tree rows from OSM, drawn upright beside the road. */
object TreePackStore : MapPackStore<SignalPack>("trees-nl.bin", "tree map") {
    override fun peek(f: File) = TreePack.peek(f)
    override fun openPack(f: File) = TreePack.open(f)
    override fun wanted(p: Prefs) = p.realRoad && p.trees
    override fun checkedAt(p: Prefs) = p.treesCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.treesCheckedAt = at }
    override val autoInstall = true
}

/** The places map (`places-nl.bin`, "DMPL"): named shops, fuel, charging, food and pharmacies from OSM, drawn as small labels. */
object PlacePackStore : MapPackStore<PlacePack>("places-nl.bin", "places map") {
    override fun peek(f: File) = PlacePack.peek(f)
    override fun openPack(f: File) = PlacePack.open(f)
    override fun wanted(p: Prefs) = p.realRoad && p.places
    override fun checkedAt(p: Prefs) = p.placesCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.placesCheckedAt = at }
    override val autoInstall = true
}

/** Road signs and municipality borders (`signs-nl.bin`: NDW's traffic-sign database, PDOK's borders). */
object SignPackStore : MapPackStore<SignPack>("signs-nl.bin", "traffic-signs map") {
    override fun peek(f: File) = SignPack.peek(f)
    override fun openPack(f: File) = SignPack.open(f)
    override fun wanted(p: Prefs) = p.realRoad && p.roadSigns
    override fun checkedAt(p: Prefs) = p.signsCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.signsCheckedAt = at }
    override val autoInstall = true
}

/** The garages list (`garages-nl.txt`, small): which garages publish live free spaces, and where. */
object GaragePackStore : MapPackStore<GaragePack>("garages-nl.txt", "garages list") {
    override fun peek(f: File) = GaragePack.peek(f)
    override fun openPack(f: File) = GaragePack.open(f)
    override fun wanted(p: Prefs) = p.realRoad && p.parking
    override fun checkedAt(p: Prefs) = p.garagesCheckedAt
    override fun setCheckedAt(p: Prefs, at: Long) { p.garagesCheckedAt = at }
    override val autoInstall = true
}
