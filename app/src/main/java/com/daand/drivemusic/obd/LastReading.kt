package com.daand.drivemusic.obd

import com.daand.drivemusic.AtomicText
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * The car's last answered reading, kept on the phone so the Car stats page can show the battery, fuel, engine
 * temperature and every other value after the drive - not only while the adapter is connected.
 *
 * Saved during drives (at most every [SAVE_EVERY_MS]) and once more when the drive ends. Only values the car
 * reported: no VIN, no position. One small file in the app's own storage.
 */
object LastReading {
    const val SAVE_EVERY_MS = 30_000L
    private const val FILE = "last_reading.json"
    /** The reading this drive is compared with (the end of the drive before). */
    private const val BASELINE = "last_reading_before.json"
    /**
     * A saved reading this recent when a drive starts means the same drive carries on (the monitor was
     * restarted, or a quick stop): it keeps comparing with the drive before, not with its own first half.
     */
    const val SAME_DRIVE_MS = 5 * 60_000L

    /**
     * [changes]: what differs from the drive before (see [changes]), and [changesSince] when that drive's
     * reading was taken - kept with the reading so the page can show them too.
     */
    data class Saved(val snapshot: CarSnapshot, val rangeKm: Int? = null,
                     val changes: List<String> = emptyList(), val changesSince: Long? = null)

    /** A reading worth keeping: the engine computer actually answered (not a quiet round after the ignition went off). */
    fun worthKeeping(s: CarSnapshot): Boolean = s.rpm != null || s.coolantC != null || s.speedKmh != null

    fun toJson(saved: Saved): String {
        val s = saved.snapshot
        return JSONObject().apply {
            put("at", s.at)
            s.coolantC?.let { put("coolant", it) }; s.rpm?.let { put("rpm", it) }; s.speedKmh?.let { put("speed", it) }
            s.fuelPct?.let { put("fuel", it) }; s.volts?.let { put("volts", it) }; s.ambientC?.let { put("ambient", it) }
            s.checkEngine?.let { put("mil", it) }; s.codeCount?.let { put("count", it) }; s.runtimeS?.let { put("runtime", it) }
            s.litresPerHour?.let { put("lph", it) }; saved.rangeKm?.let { put("range", it) }
            if (saved.changes.isNotEmpty()) put("changes", JSONArray(saved.changes))
            saved.changesSince?.let { put("changesSince", it) }
            s.storedReadAt?.let { put("storedReadAt", it) }; s.codesReadAt?.let { put("codesReadAt", it) }
            s.readiness?.let { put("ready", JSONArray(listOf(it.first, it.second))) }
            put("codes", JSONArray(s.codes)); put("pending", JSONArray(s.pendingCodes)); put("permanent", JSONArray(s.permanentCodes))
            put("extra", JSONObject().apply { s.extra.forEach { (pid, v) -> put("%02X".format(Locale.ROOT, pid), v) } })
        }.toString()
    }

    fun fromJson(text: String): Saved? = runCatching {
        val o = JSONObject(text)
        fun int(k: String) = if (o.has(k)) o.getInt(k) else null
        fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        val extra = o.optJSONObject("extra")?.let { e -> e.keys().asSequence().associate { it.toInt(16) to e.getDouble(it) } } ?: emptyMap()
        Saved(CarSnapshot(
            at = o.getLong("at"), coolantC = int("coolant"), rpm = int("rpm"), speedKmh = int("speed"), fuelPct = int("fuel"),
            volts = if (o.has("volts")) o.getDouble("volts") else null, ambientC = int("ambient"),
            checkEngine = if (o.has("mil")) o.getBoolean("mil") else null, codes = list("codes"), runtimeS = int("runtime"),
            extra = extra, pendingCodes = list("pending"), permanentCodes = list("permanent"),
            readiness = o.optJSONArray("ready")?.let { it.getInt(0) to it.getInt(1) },
            litresPerHour = if (o.has("lph")) o.getDouble("lph") else null,
            storedReadAt = if (o.has("storedReadAt")) o.getLong("storedReadAt") else null,
            codesReadAt = if (o.has("codesReadAt")) o.getLong("codesReadAt") else null, codeCount = int("count"),
        ), int("range"), list("changes"), if (o.has("changesSince")) o.getLong("changesSince") else null)
    }.getOrNull()

    @Synchronized private fun write(ctx: Context, name: String, saved: Saved) {
        val f = File(ctx.filesDir, name)
        AtomicText.write(f, toJson(saved))
    }

    @Synchronized fun save(ctx: Context, saved: Saved) {
        write(ctx, FILE, saved)
        cache = saved; cacheStamp = File(ctx.filesDir, FILE).lastModified()
    }

    @Volatile private var cache: Saved? = null
    @Volatile private var cacheStamp = 0L

    /** The saved reading; read from the file only when it changed (the home screen asks on every redraw). */
    @Synchronized fun load(ctx: Context): Saved? {
        val f = File(ctx.filesDir, FILE)
        if (!AtomicText.exists(f)) return null
        val stamp = f.lastModified()
        cache?.takeIf { stamp == cacheStamp }?.let { return it }
        return runCatching { fromJson(AtomicText.read(f)) }.getOrNull().also { cache = it; cacheStamp = stamp }
    }

    /**
     * What a drive whose first reading is at [firstAt] compares with: normally the reading saved at the end of
     * the drive before (kept as the baseline from now on). When that is under [SAME_DRIVE_MS] old the same drive
     * carries on, and the baseline it already had stays.
     */
    @Synchronized fun baselineFor(ctx: Context, firstAt: Long): Saved? {
        val last = load(ctx) ?: return null
        val base = File(ctx.filesDir, BASELINE)
        if (firstAt - last.snapshot.at < SAME_DRIVE_MS)
            return base.takeIf { it.exists() }?.let { runCatching { fromJson(AtomicText.read(it)) }.getOrNull() }
        write(ctx, BASELINE, last)
        return last
    }

    /** "just now", "12 min ago", "3 h ago", "2 days ago". */
    fun ago(ms: Long, dutch: Boolean = false): String =
        if (ms < 60_000) (if (dutch) "zojuist" else "just now") else gap(ms, dutch) + if (dutch) " geleden" else " ago"

    /** A length of time: "under a minute", "12 min", "3 h", "2 days". */
    fun gap(ms: Long, dutch: Boolean = false): String {
        val min = ms / 60_000
        return when {
            min < 1 -> if (dutch) "minder dan een minuut" else "under a minute"
            min < 60 -> "$min min"
            min < 48 * 60 -> if (dutch) "${min / 60} uur" else "${min / 60} h"
            else -> (min / (24 * 60)).let { if (dutch) "$it dagen" else "$it days" }
        }
    }

    /**
     * What changed between two readings (normally the end of the drive before and the end of this one), one
     * short phrase each; empty when nothing worth mentioning changed. Pure, unit tested.
     */
    fun changes(old: CarSnapshot, new: CarSnapshot): List<String> {
        val out = mutableListOf<String>()
        fun state(s: CarSnapshot) = engineText(s.rpm, s.volts ?: 0.0, false)
        val ov = old.volts; val nv = new.volts
        if (ov != null && nv != null && (Math.abs(nv - ov) >= 0.05 || state(old) != state(new))) out +=
            if (state(old) == state(new)) "battery %.2f → %.2f V (%s)".format(Locale.ROOT, ov, nv, state(new))
            else "battery %.2f V (%s) → %.2f V (%s)".format(Locale.ROOT, ov, state(old), nv, state(new))
        val of = old.fuelPct; val nf = new.fuelPct
        if (of != null && nf != null && of != nf) out += "fuel $of → $nf%" + if (nf - of >= 10) " (filled up)" else ""
        if (old.checkEngine != null && new.checkEngine != null && old.checkEngine != new.checkEngine)
            out += if (new.checkEngine == true) "check-engine light came ON" else "check-engine light went off"
        fun codes(label: String, a: List<String>, b: List<String>) {
            (b - a.toSet()).takeIf { it.isNotEmpty() }?.let { out += "new $label ${it.joinToString()}" }
            (a - b.toSet()).takeIf { it.isNotEmpty() }?.let { out += "$label gone ${it.joinToString()}" }
        }
        // Only lists both drives actually read: a read that timed out leaves an empty list, not "gone".
        if (old.storedReadAt != null && new.storedReadAt != null) codes("fault code", old.codes, new.codes)
        if (old.codesReadAt != null && new.codesReadAt != null) {
            codes("pending code", old.pendingCodes, new.pendingCodes)
            codes("permanent code", old.permanentCodes, new.permanentCodes)
        }
        val or = old.readiness; val nr = new.readiness
        if (or != null && nr != null && or.first != nr.first) out += "emissions self-tests ${or.first} → ${nr.first} of ${nr.second} complete"
        val oa = old.ambientC; val na = new.ambientC
        if (oa != null && na != null && Math.abs(na - oa) >= 3) out += "outside $oa → $na °C"
        return out
    }

    /** The drive-log line for [Saved.changes], or null when there's no reading from before. */
    fun logLine(saved: Saved, now: Long = saved.snapshot.at): String? {
        val since = saved.changesSince ?: return null
        return "STATS: since the drive before (${gap(now - since)} earlier): " +
            if (saved.changes.isEmpty()) "no changes" else saved.changes.joinToString(", ")
    }

    /** What the engine was doing at a battery reading - no more than is known: at 12.3 V a running engine isn't charging. */
    fun engineText(rpm: Int?, volts: Double, dutch: Boolean): String {
        val alternator = volts >= 13.0
        return when {
            rpm == null -> if (dutch) "motor onbekend" else "engine not known"
            rpm > 400 -> if (alternator) (if (dutch) "laden" else "charging") else (if (dutch) "motor liep" else "engine running")
            else -> if (alternator) (if (dutch) "motor net uit" else "engine just switched off") else (if (dutch) "motor uit" else "engine off")
        }
    }

    /** The few numbers people look for first, as (label, value). */
    fun glance(saved: Saved, dutch: Boolean = false): List<Pair<String, String>> {
        val s = saved.snapshot
        return listOfNotNull(
            s.volts?.let { (if (dutch) "Accu" else "Battery") to "%.2f V (%s)".format(Locale.ROOT, it, engineText(s.rpm, it, dutch)) },
            s.fuelPct?.let { (if (dutch) "Brandstof" else "Fuel") to "$it%" + (saved.rangeKm?.let { r -> " · ≈ $r km" } ?: "") },
            s.coolantC?.let { (if (dutch) "Motortemperatuur" else "Engine temperature") to "$it °C" },
            s.ambientC?.let { (if (dutch) "Buiten" else "Outside") to "$it °C" },
            (if (dutch) "Motorstoringslampje" else "Check-engine light") to when (s.checkEngine) {
                true -> if (dutch) "AAN" else "ON"; false -> if (dutch) "uit ✓" else "off ✓"; null -> if (dutch) "onbekend" else "unknown"
            },
            (if (dutch) "Storingscodes" else "Fault codes") to (s.codes + s.pendingCodes).distinct()
                .ifEmpty { null }?.joinToString() .orEmpty().ifEmpty { if (dutch) "geen ✓" else "none ✓" },
        )
    }
}
