package com.daand.drivemusic.obd

import org.json.JSONObject
import java.util.Locale
import kotlin.math.sqrt

/**
 * Early-warning health numbers for one drive, measured only in comparable conditions so drives can be
 * compared with each other:
 * - long-term fuel trim (warm engine): how much the engine computer corrects the fuel mixture;
 * - charging voltage (engine 1200-3500 rpm): how well the alternator charges;
 * - idle steadiness (warm, standing still, foot off): the spread of the idle revs;
 * - warm-up time (cold start, engine running): minutes from ≤35 °C to 80 °C;
 * - coolant on the road (warm, ≥60 km/h): how hot it runs while cruising.
 */
data class HealthSample(
    val ltft: Double? = null,
    val chargeV: Double? = null,
    val idleRpm: Double? = null,
    val idleSpread: Double? = null,
    val warmupMin: Double? = null,
    val cruiseCoolant: Double? = null,
    val ambient: Int? = null,
    /** Coolant at a cold start: close to the outside temperature (for fair warm-up comparisons). */
    val warmStartC: Int? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        ltft?.let { put("ltft", it) }; chargeV?.let { put("v", it) }; idleRpm?.let { put("idle", it) }
        idleSpread?.let { put(IDLE_KEY, it) }; warmupMin?.let { put("warm", it) }; cruiseCoolant?.let { put("cool", it) }
        ambient?.let { put("amb", it) }; warmStartC?.let { put("ws", it) }
    }

    val isEmpty get() = listOf(ltft, chargeV, idleSpread, warmupMin, cruiseCoolant).all { it == null }

    companion object {
        /**
         * "idleSd" until 23 Dec 2026: it counted the revs still falling at every stop and the foot on the pedal before moving
         * off, so the same healthy engine gave 15 rpm one drive and 55 the next. Not comparable, so left behind.
         */
        private const val IDLE_KEY = "idle2"

        fun fromJson(o: JSONObject?): HealthSample? {
            if (o == null) return null
            fun d(k: String, range: ClosedFloatingPointRange<Double>) =
                if (o.has(k)) o.optDouble(k).takeIf { it.isFinite() && it in range } else null
            return HealthSample(d("ltft", -50.0..50.0), d("v", 8.0..16.0), d("idle", 300.0..2000.0), d(IDLE_KEY, 0.0..500.0),
                d("warm", 0.0..120.0), d("cool", 40.0..130.0), if (o.has("amb")) o.optInt("amb").takeIf { it in -40..60 } else null,
                if (o.has("ws")) o.optInt("ws").takeIf { it in -40..60 } else null)
        }
    }
}

/**
 * Collects the [HealthSample] numbers during a drive. Built to shrug off bad readings (a corrupt byte,
 * a mis-split combined answer): medians instead of averages, plausible ranges, confirmation before a
 * reading counts as a cold start, and steadiness measured so one odd value or a step (A/C kicking in)
 * barely moves it. Pure, unit tested.
 */
class HealthStats {
    private val ltft = ArrayList<Double>()
    private var lastLtftAt: Long? = null
    private val charge = ArrayList<Double>()
    private val idleSteps = ArrayList<Double>()
    private val idleRevs = ArrayList<Double>()
    private var lastIdle: CarSnapshot? = null
    private var idleSince: Long? = null
    /** The newest idle reading, counted once the next one shows the car was not just moving off. */
    private var newestIdle: CarSnapshot? = null
    private val cruise = ArrayList<Double>()
    private var ambient: Int? = null
    private var prevCoolant: Int? = null
    private var ranSeconds = 0.0          // engine running, this drive (for the post-start recovery)
    private var startC: Int? = null          // confirmed by two readings in a row
    private var startDecided = false
    private var warmRunSeconds = 0.0
    private var warmupMin: Double? = null
    private var warmupDone = false

    fun add(s: CarSnapshot, dt: Double) {
        val c = s.coolantC?.takeIf { it in -40..CarAlerts.MAX_PLAUSIBLE_C }
        // Cold start? Only if two readings in a row agree: one corrupt low byte on a warm engine would
        // otherwise look like a 0-minute warm-up and skew what's "normal" for this car.
        if (!startDecided && c != null) {
            val p = prevCoolant
            if (p != null) { startDecided = true; if (Math.abs(c - p) <= 5) startC = minOf(c, p) }
        }
        val jump = prevCoolant?.let { p -> c != null && Math.abs(c - p) > 15 && dt in 0.0..15.0 } ?: false
        if (c != null) prevCoolant = c
        if (ambient == null) ambient = s.ambientC
        if (!s.engineRunning) { notIdling(); return }
        val rpm = s.rpm ?: 0
        val speed = s.speedKmh
        val warm = c != null && c >= WARM_C && !jump
        // Fuel trim is read with the slower full reads and kept in between: count each read once.
        // Fuel trim means something in closed loop (fuel system mode 2); unknown mode: as before.
        val closedLoop = s.extra[0x03]?.let { it == 2.0 } ?: true
        if (warm && closedLoop && lastLtftAt.let { it == null || s.at - it >= LTFT_GAP_MS }) s.extra[0x07]?.takeIf { it in -40.0..40.0 }?.let { ltft += it; lastLtftAt = s.at }
        // Charging is a driving number, taken only once the battery has recovered from the start. The
        // real ASX reads ~12.3 V for the first minutes of a cold start and ~12.3 V again at a standstill
        // with the lights, fan and A/C on; counting either dragged the median down until a healthy
        // alternator looked like a sagging one (a 96-reading loaded idle against 36 driving readings put
        // the median at 12.3 V). Same numbers, same rule as the WEAK_CHARGING alert.
        if (dt in 0.0..15.0) ranSeconds += dt
        val recoveredMs = if (startC != null && startC!! <= COLD_START_C) CarAlerts.COLD_POST_START_CHARGING_MS else CarAlerts.POST_START_CHARGING_MS
        if (ranSeconds * 1000 >= recoveredMs && rpm in 1200..3500 && (speed ?: 0) >= CarAlerts.MOVING_KMH)
            s.volts?.takeIf { it in 10.0..16.0 }?.let { charge += it }
        if (warm && speed == 0 && rpm in 500..MAX_IDLE_RPM) {
            newestIdle?.let { n ->
                val r = n.rpm ?: 0
                idleRevs += r.toDouble()
                // Change between neighbouring readings: a step (A/C on) or one bad value counts once and the
                // median ignores it; a genuinely shaky idle moves on every reading.
                lastIdle?.takeIf { n.at - it.at in 1..15_000 }?.rpm?.let { idleSteps += Math.abs(r - it).toDouble() }
                lastIdle = n
            }
            val since = idleSince ?: s.at
            idleSince = since
            // The first seconds of a stop the revs are still coming down.
            newestIdle = s.takeIf { s.at - since >= IDLE_SETTLE_MS }
        } else notIdling()
        if (warm && speed != null && speed >= 60) cruise += c!!.toDouble()
        val sc = startC
        if (!warmupDone && sc != null && sc <= COLD_START_C) {
            if (dt in 0.0..15.0) warmRunSeconds += dt
            if (c != null && c >= WARM_C && !jump) {
                warmupDone = true
                warmupMin = (warmRunSeconds / 60).takeIf { it in 2.0..60.0 }   // outside that: not a believable warm-up
            }
        }
    }

    private fun notIdling() { lastIdle = null; idleSince = null; newestIdle = null }

    fun sample(): HealthSample {
        fun med(l: List<Double>, min: Int) = if (l.size >= min) median(l) else null
        val steps = med(idleSteps, MIN_IDLE)
        return HealthSample(med(ltft, 3)?.round1(), med(charge, 5)?.round2(), steps?.let { median(idleRevs).round1() }, steps?.round1(),
            warmupMin?.round1(), med(cruise, 5)?.round1(), ambient, startC?.takeIf { warmupMin != null })
    }

    companion object {
        const val WARM_C = 80
        const val COLD_START_C = 35
        const val MIN_IDLE = 8
        const val IDLE_SETTLE_MS = 5_000L
        /** Above this someone is on the pedal (the ASX idles at 650-850, A/C on or off). */
        const val MAX_IDLE_RPM = 1000
        const val LTFT_GAP_MS = 20_000L
    }
}

internal fun median(l: List<Double>): Double {
    val s = l.sorted()
    return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
}
private fun Double.round1() = Math.round(this * 10) / 10.0
private fun Double.round2() = Math.round(this * 100) / 100.0

/**
 * Spots slow changes before they become fault codes, by comparing your last few drives with what's
 * normal for YOUR car (the drives before), plus a few absolute limits. Pure, unit tested.
 */
object CarTrends {
    /** [code]: the fault it would grow into, for its likely causes ([FaultCauses]) and the web search. */
    enum class Kind(val code: String) {
        LEAN("P0171"), RICH("P0172"), CHARGING("P0620"), ROUGH_IDLE("P0300"),
        SLOW_WARMUP(FaultCauses.THERMOSTAT), RUNNING_HOTTER(FaultCauses.HOT)
    }

    /** [now] = recent median, [usual] = your car's normal before (null if not known yet). */
    data class Finding(val kind: Kind, val now: Double, val usual: Double?)

    /** The same finding is told again at most every 2 weeks. */
    const val REMIND_AFTER_MS = 14 * 86_400_000L

    /** The last finding of each kind, for the greeting (it only has the kind names). */
    fun latest(history: List<HealthSample>, kinds: Collection<String>): List<Finding> =
        findings(history).filter { it.kind.name in kinds }

    private const val RECENT = 5
    private const val MIN_RECENT = 3
    private const val BASELINE = 15
    private const val MIN_BASELINE = 5

    /** At this much long-term correction, up or down, the engine computer stores P0171 / P0172 (workshop manual, 4A92). */
    const val TRIM_LIMIT = 12.5
    private const val TRIM_WARN = 9.0

    /** [first]: what the car did in the oldest drives still kept. Slow wear drags [usual] along with it, but not this. */
    private class Split(val recent: List<Double>, val baseline: List<Double>, val first: Double?) {
        val ok get() = recent.size >= MIN_RECENT
        val hasBaseline get() = baseline.size >= MIN_BASELINE
        val now get() = median(recent)
        val usual get() = if (hasBaseline) median(baseline) else null
        /** The normal to compare with where a higher ([up]) or a lower number is the bad one: the better of the two. */
        fun normal(up: Boolean) = listOfNotNull(usual, first).let { if (up) it.minOrNull() else it.maxOrNull() }
    }

    private fun split(samples: List<HealthSample>, pick: (HealthSample) -> Double?): Split {
        val values = samples.mapNotNull(pick)
        val recent = values.takeLast(RECENT)
        val baseline = values.dropLast(recent.size).takeLast(BASELINE)
        return Split(recent, baseline, values.take(BASELINE).takeIf { values.size >= RECENT + 2 * BASELINE }?.let(::median))
    }

    /** [history]: oldest first. */
    fun findings(history: List<HealthSample>): List<Finding> {
        val out = ArrayList<Finding>()
        // Fuel trim: well on the way to the car's own limit, or a big shift from your normal: an air leak or a sensor going off.
        val trim = split(history) { it.ltft }
        if (trim.ok) {
            val n = trim.now; val u = trim.normal(up = n > 0)
            val drift = if (u != null) n - u else 0.0
            if (n >= TRIM_WARN || (n >= 6 && drift >= 5)) out += Finding(Kind.LEAN, n, u)
            else if (n <= -TRIM_WARN || (n <= -6 && drift <= -5)) out += Finding(Kind.RICH, n, u)
        }
        // Charging: a healthy alternator gives ~13.8-14.6 V. Sagging is a tired alternator, regulator or belt.
        val v = split(history) { it.chargeV }
        if (v.ok) {
            // (Not against the oldest drives: every car charges at a few tenths more in winter than in summer.)
            val n = v.now; val u = v.usual
            // Some cars charge lower on purpose; what counts is a drop from THIS car's normal, or a clearly low value
            // (it may have got there too slowly for its normal to notice).
            // The ASX charges at ~13.3 V while driving (read by the engine computer; varies with load).
            if (n < 12.9 || (u != null && u - n >= 0.4 && n < 13.9)) out += Finding(Kind.CHARGING, n, u)
        }
        // Idle getting shaky: often spark plugs or an ignition coil, before a misfire code appears.
        val idle = split(history) { it.idleSpread }
        if (idle.ok) {
            val n = idle.now; val u = idle.normal(up = true)
            if (n >= 60 || (u != null && n >= 35 && n >= u * 1.8)) out += Finding(Kind.ROUGH_IDLE, n, u)
        }
        // Warm-up slower than it used to be (in similar weather): thermostat starting to stick open.
        val warmSamples = history.filter { it.warmupMin != null }
        val w = split(warmSamples) { it.warmupMin }
        if (w.ok && w.hasBaseline) {
            // Colder weather makes any engine slower to warm up: compare like with like. The outside
            // sensor if the car shares it, else the coolant temperature at the cold start.
            fun colder(pick: (HealthSample) -> Int?): Boolean {
                val r = warmSamples.takeLast(w.recent.size).mapNotNull { pick(it)?.toDouble() }
                val b = warmSamples.dropLast(w.recent.size).takeLast(BASELINE).mapNotNull { pick(it)?.toDouble() }
                return r.size >= 2 && b.size >= 2 && median(r) < median(b) - 5
            }
            val colderNow = colder { it.ambient } || colder { it.warmStartC }
            val n = w.now; val u = w.usual!!
            if (!colderNow && n >= 12 && n >= u * 1.6) out += Finding(Kind.SLOW_WARMUP, n, u)
        }
        // Running hotter on the road than it used to: coolant level, radiator, fan.
        val hot = split(history) { it.cruiseCoolant }
        if (hot.ok && hot.hasBaseline) {
            val n = hot.now; val u = hot.normal(up = true)!!
            if (n >= 98 && n - u >= 6) out += Finding(Kind.RUNNING_HOTTER, n, u)
        }
        return out
    }

    /** Weeks until the fuel correction reaches the engine computer's limit at the pace of the last drives, if it clearly climbs. */
    fun trimWeeks(trips: List<TripRecord>): Pair<Kind, Int>? {
        val p = trips.mapNotNull { t -> t.health?.ltft?.let { t.at to it } }
        return Forecast.weeks(p, TRIM_LIMIT)?.let { Kind.LEAN to it }
            ?: Forecast.weeks(p.map { (at, v) -> at to -v }, TRIM_LIMIT)?.let { Kind.RICH to it }
    }

    private fun f0(x: Double) = Math.round(x).toString()
    private fun f1(x: Double) = "%.1f".format(Locale.ROOT, x)
    private fun pct(x: Double) = (if (x > 0) "+" else "") + f0(x) + "%"

    /** Spoken / shown text: what it is, what it usually means, what to do. */
    fun message(f: Finding, dutch: Boolean, butler: Boolean): String {
        val sir = if (butler && !dutch) ", sir" else ""
        val was = { unit: (Double) -> String -> f.usual?.let { if (dutch) " (normaal ${unit(it)})" else " (usually ${unit(it)})" } ?: "" }
        return when (f.kind) {
            Kind.LEAN -> if (dutch)
                "Vroege waarschuwing: de motor spuit de laatste ritten extra brandstof bij, ${pct(f.now)}${was(::pct)}. Vaak een luchtlek of te weinig benzinedruk. Nog geen storingslampje, maar laat het bij de volgende beurt nakijken."
            else "An early heads-up$sir: lately the engine has been adding extra fuel, ${pct(f.now)}${was(::pct)}. That often means an air leak or too little fuel pressure. No warning light yet, but worth a look at the next service."
            Kind.RICH -> if (dutch)
                "Vroege waarschuwing: de motor haalt de laatste ritten brandstof terug, ${pct(f.now)}${was(::pct)}. Vaak een lekkende injector of een lambdasonde die slijt. Laat het bij de volgende beurt nakijken."
            else "An early heads-up$sir: lately the engine has been taking fuel away, ${pct(f.now)}${was(::pct)}. Often a leaking injector or an ageing oxygen sensor. Worth a look at the next service."
            Kind.CHARGING -> if (dutch)
                "Vroege waarschuwing: de laadspanning is gezakt naar ${f1(f.now)} volt${was { f1(it) + " volt" }}. De dynamo of de V-snaar raakt mogelijk vermoeid."
            else "An early heads-up$sir: the charging voltage has dropped to ${f1(f.now)} volts${was { f1(it) + " volts" }}. The alternator or its belt may be getting tired."
            Kind.ROUGH_IDLE -> if (dutch)
                "Vroege waarschuwing: het stationair toerental is onrustiger dan normaal. Vaak bougies of een bobine die het begint op te geven, nog voordat er een storingscode komt."
            else "An early heads-up$sir: the idle has become less steady than usual. Often spark plugs or an ignition coil starting to fail, before any fault code shows up."
            Kind.SLOW_WARMUP -> if (dutch)
                "Vroege waarschuwing: de motor doet er langer over om warm te worden, ${f0(f.now)} minuten${was { f0(it) + " minuten" }}. De thermostaat blijft mogelijk deels open staan."
            else "An early heads-up$sir: the engine takes longer to warm up, ${f0(f.now)} minutes${was { f0(it) + " minutes" }}. The thermostat may be starting to stick open."
            Kind.RUNNING_HOTTER -> if (dutch)
                "Vroege waarschuwing: de motor wordt onderweg warmer dan normaal, ${f0(f.now)} graden${was { f0(it) + " graden" }}. Controleer het koelvloeistofniveau; radiator of ventilator verdienen een blik."
            else "An early heads-up$sir: the engine runs hotter on the road than it used to, ${f0(f.now)} degrees${was { f0(it) + " degrees" }}. Check the coolant level; the radiator or fan may need a look."
        }
    }

    /** For the Car data page: each tracked number now vs your normal. */
    fun overview(history: List<HealthSample>, dutch: Boolean): List<Pair<String, String>> {
        val rows = ArrayList<Pair<String, String>>()
        fun row(en: String, nl: String, pick: (HealthSample) -> Double?, fmt: (Double) -> String) {
            val s = split(history, pick)
            if (s.recent.isEmpty()) return
            val usual = s.usual?.let { (if (dutch) "normaal " else "usually ") + fmt(it) }
            rows += (if (dutch) nl else en) to (fmt(s.now) + (usual?.let { " · $it" } ?: ""))
        }
        row("Fuel trim (long-term)", "Brandstofcorrectie (lang)", { it.ltft }, ::pct)
        row("Charging voltage", "Laadspanning", { it.chargeV }) { f1(it) + " V" }
        row("Idle wobble", "Onrust stationair", { it.idleSpread }) { f0(it) + " rpm" }
        row("Warm-up time", "Opwarmtijd", { it.warmupMin }) { f0(it) + " min" }
        row("Engine temp on the road", "Motortemp. onderweg", { it.cruiseCoolant }) { f0(it) + " °C" }
        return rows
    }
}
