package com.daand.drivemusic.obd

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
            s.checkEngine?.let { put("mil", it) }; s.runtimeS?.let { put("runtime", it) }
            s.litresPerHour?.let { put("lph", it) }; saved.rangeKm?.let { put("range", it) }
            if (saved.changes.isNotEmpty()) put("changes", JSONArray(saved.changes))
            saved.changesSince?.let { put("changesSince", it) }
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
        ), int("range"), list("changes"), if (o.has("changesSince")) o.getLong("changesSince") else null)
    }.getOrNull()

    fun save(ctx: Context, saved: Saved) {
        val f = File(ctx.filesDir, FILE)
        val tmp = File(ctx.filesDir, "$FILE.tmp")
        tmp.writeText(toJson(saved))
        tmp.renameTo(f)
    }

    fun load(ctx: Context): Saved? = File(ctx.filesDir, FILE).takeIf { it.exists() }?.let { runCatching { fromJson(it.readText()) }.getOrNull() }

    /** "just now", "12 min ago", "3 h ago", "2 days ago". */
    fun ago(ms: Long, dutch: Boolean = false): String {
        val min = ms / 60_000
        return when {
            min < 1 -> if (dutch) "zojuist" else "just now"
            min < 60 -> if (dutch) "$min min geleden" else "$min min ago"
            min < 48 * 60 -> if (dutch) "${min / 60} uur geleden" else "${min / 60} h ago"
            else -> (min / (24 * 60)).let { if (dutch) "$it dagen geleden" else "$it days ago" }
        }
    }

    /**
     * What changed between two readings (normally the end of the drive before and the end of this one), one
     * short phrase each; empty when nothing worth mentioning changed. Pure, unit tested.
     */
    fun changes(old: CarSnapshot, new: CarSnapshot): List<String> {
        val out = mutableListOf<String>()
        fun state(s: CarSnapshot) = if ((s.rpm ?: 0) > 400) "charging" else "engine off"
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
        codes("fault code", old.codes, new.codes)
        codes("pending code", old.pendingCodes, new.pendingCodes)
        codes("permanent code", old.permanentCodes, new.permanentCodes)
        val or = old.readiness; val nr = new.readiness
        if (or != null && nr != null && or.first != nr.first) out += "emissions self-tests ${or.first} → ${nr.first} of ${nr.second} complete"
        val oa = old.ambientC; val na = new.ambientC
        if (oa != null && na != null && Math.abs(na - oa) >= 3) out += "outside $oa → $na °C"
        return out
    }

    /** The drive-log line for [Saved.changes], or null when there's no reading from before. */
    fun logLine(saved: Saved, now: Long = saved.snapshot.at): String? {
        val since = saved.changesSince ?: return null
        val gap = ago(now - since).removeSuffix(" ago")
        return "STATS: since the drive before ($gap earlier): " +
            if (saved.changes.isEmpty()) "no changes" else saved.changes.joinToString(", ")
    }

    /** The few numbers people look for first, as (label, value). */
    fun glance(saved: Saved, dutch: Boolean = false): List<Pair<String, String>> {
        val s = saved.snapshot
        val running = (s.rpm ?: 0) > 400
        return listOfNotNull(
            s.volts?.let { (if (dutch) "Accu" else "Battery") to "%.2f V".format(Locale.ROOT, it) +
                if (running) (if (dutch) " (motor liep: laden)" else " (engine running: charging)") else (if (dutch) " (motor uit)" else " (engine off)") },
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
