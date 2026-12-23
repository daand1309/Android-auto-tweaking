package com.daand.drivemusic.obd

/**
 * Everything the app is keeping an eye on, for the "Possible issues" page behind the Fault box on
 * Home: confirmed fault codes, codes seen but not confirmed yet (one bad read is ignored), early
 * "pending" codes, and slow trends from your drives. Read-only: nothing here is ever cleared in the
 * car. Pure, unit tested.
 */
object WatchList {
    enum class Level { FAULT, CHECKING, EARLY, TREND, GONE }

    /** The fewest sightings worth a line: one read can be garbled, and then the code is not real. */
    const val MIN_SHOWN_HITS = 2

    /** [topic]: the code its causes ([FaultCauses]) and the web search go by, also where the car has no code for it. */
    data class Issue(val level: Level, val code: String?, val title: String, val detail: String, val topic: String? = code)

    /** The code this car stores for a worn catalyst. */
    private const val CATALYST = "P0421"

    /** The catalyst test this close to its limit is worth a line. */
    const val CATALYST_NEAR = 0.85

    /** [carCount] = how many codes the car itself says it has stored (PID 01), null if unknown. */
    fun build(stored: CodeTracker, pending: CodeTracker, carReportsNow: List<String>, carCount: Int?,
              trends: List<CarTrends.Finding>, dutch: Boolean,
              /** The catalytic converter's own self-test (mode 06), latest result. */
              catalyst: OnBoardTests.Catalyst? = null,
              /** Codes the car keeps as "permanent" until its own test has passed. */
              permanent: List<String> = emptyList(),
              batteryWeak: Boolean = false,
              /** The engine warning light: while it is on, "no codes" is not to be believed. */
              lightOn: Boolean = false,
              /** [CarTrends.trimWeeks], and the same for the catalyst's own test. */
              trimWeeks: Pair<CarTrends.Kind, Int>? = null, catalystWeeks: Int? = null): List<Issue> {
        fun what(c: String) = TroubleCodes.explanation(c, dutch).what
        fun seen(t: CodeTracker, c: String) = t.lastSeen(c)?.let {
            java.text.SimpleDateFormat("d MMM", if (dutch) java.util.Locale("nl") else java.util.Locale.ENGLISH).format(java.util.Date(it))
        }
        fun soon(weeks: Int) = if (dutch) "In dit tempo haalt het over ongeveer $weeks ${if (weeks == 1) "week" else "weken"} de grens voor een storingscode."
            else "At this pace it reaches the limit for a fault code in about $weeks ${if (weeks == 1) "week" else "weeks"}."
        val out = mutableListOf<Issue>()
        // What the car reports right now is first-hand, but only a believable list counts as confirmed:
        // one garbled answer can carry six invented codes (CarAlerts.MAX_PLAUSIBLE_CODES). The voice takes
        // the same line, so the page and the greeting agree about what is real.
        // Exactly the voice's rule (CarAlerts.countAgrees): the car's own believable count must cover the
        // list. Without it a code is only confirmed by coming back in several reads (the tracker below).
        val countAgrees = carCount != null && carCount <= CarAlerts.MAX_PLAUSIBLE_CODES && carReportsNow.size <= carCount
        val believableNow = if (countAgrees) carReportsNow else emptyList()
        // The car itself says it has none any more (repaired, or it never came back): not a fault, however often it was read before.
        val carSaysNone = carCount == 0 && carReportsNow.isEmpty() && !lightOn
        val faults = if (carSaysNone) emptyList() else (believableNow + stored.codes().filter { stored.confirmed(it) }).distinct()
        faults.forEach { c ->
            val last = seen(stored, c)
            out += Issue(Level.FAULT, c, "$c: ${what(c)}",
                if (dutch) "Bevestigde storing${last?.let { ", laatst gezien $it" } ?: ""} · ${TroubleCodes.explanation(c, true).advice}"
                else "Confirmed fault${last?.let { ", last seen $it" } ?: ""} · ${TroubleCodes.explanation(c, false).advice}")
        }
        // A code one garbled answer invented has exactly one sighting. The line under it says "one bad
        // read doesn't count", so the page must not count it either: two sightings is the lowest honest
        // evidence, and below that the code is not shown at all.
        val listed = faults.toMutableSet()
        if (!carSaysNone) stored.codes().filter { it !in listed && stored.hits(it) >= MIN_SHOWN_HITS }.forEach { c ->
            val n = stored.hits(c)
            listed += c
            out += Issue(Level.CHECKING, c, "$c: ${what(c)}",
                if (dutch) "$n× gezien, nog niet bevestigd - één foute meting telt niet"
                else "Seen $n times, not confirmed yet - one bad read doesn't count")
        }
        // Not again when the same code is already listed (a code can show up in both reads), and a pending
        // code needs the two sightings the tracker asks for before it is worth a line.
        pending.codes().filter { it !in listed && pending.hits(it) >= MIN_SHOWN_HITS }.forEach { c ->
            listed += c
            out += Issue(Level.EARLY, c, "$c: ${what(c)}",
                if (dutch) "Vroege waarschuwing: de auto twijfelt nog (nog geen lampje)"
                else "Early warning: the car isn't sure yet (no warning light)")
        }
        // The car's own catalyst test, close to its limit (or over it): long before - or after - a P0421.
        catalyst?.takeIf { !it.passes || it.closeness >= CATALYST_NEAR }?.let { c ->
            val pct = Math.round(c.closeness * 100)
            out += Issue(Level.EARLY, null,
                when {
                    !c.passes && dutch -> "Katalysator: de eigen test van de auto faalt ($pct% van de grens)"
                    !c.passes -> "Catalytic converter: the car's own test fails ($pct% of its limit)"
                    dutch -> "Katalysator: de eigen test van de auto zit op $pct% van de grens"
                    else -> "Catalytic converter: the car's own test is at $pct% of its limit"
                },
                (if (dutch) "Boven 100% slaat de auto P0421 op. Laat hem bij de volgende beurt bekijken."
                else "Above 100% the car stores P0421. Worth a look at the next service.") + (catalystWeeks?.let { " " + soon(it) } ?: ""), CATALYST)
        }
        if (out.none { it.topic == CATALYST }) catalystWeeks?.let {
            out += Issue(Level.TREND, null, if (dutch) "Katalysator: de eigen test van de auto valt elke week slechter uit"
                else "Catalytic converter: the car's own test gets worse every week", soon(it), CATALYST)
        }
        trends.forEach { t ->
            out += Issue(Level.TREND, null, CarTrends.message(t, dutch, butler = false),
                (if (dutch) "Langzame verandering t.o.v. je eerdere ritten." else "A slow change compared with your earlier drives.") +
                    (trimWeeks?.takeIf { it.first == t.kind }?.let { " " + soon(it.second) } ?: ""), t.kind.code)
        }
        trimWeeks?.takeIf { (kind, _) -> trends.none { it.kind == kind } }?.let { (kind, weeks) ->
            val more = kind == CarTrends.Kind.LEAN
            out += Issue(Level.TREND, null,
                if (dutch) "Mengsel: de motor ${if (more) "spuit elke week iets meer brandstof bij" else "haalt elke week iets meer brandstof terug"}"
                else "Fuel mixture: every week the engine ${if (more) "adds" else "takes away"} a little more fuel", soon(weeks), kind.code)
        }
        if (batteryWeak) out += Issue(Level.TREND, null, if (dutch) "De accu wordt zwakker" else "The battery is getting weaker",
            if (dutch) "Zijn spanning voor of tijdens het starten zakt van week tot week." else "Its voltage before or while starting is dropping from week to week.",
            FaultCauses.BATTERY)
        // The end of the story, for the 30 days the app remembers a code: so you see that the repair worked, or that it comes and goes.
        // Only codes this engine can store: over a month of reads a garbled one turns up three times as well.
        if (carSaysNone) (stored.codes().filter { stored.hits(it) >= CodeTracker.MIN_HITS } + permanent.filter { stored.hits(it) > 0 }).distinct()
            .filter { it !in listed && FaultCauses.of(it, dutch) != null }.forEach { c ->
                val last = seen(stored, c)
                out += Issue(Level.GONE, c, "$c: ${what(c)}",
                    (if (dutch) "De auto meldt hem niet meer. Laatst gezien $last." else "The car no longer reports it. Last seen $last.") +
                        if (c !in permanent) "" else if (dutch) " Hij bewaart hem nog tot zijn eigen test goed is."
                        else " It keeps it on file until its own test has passed.")
            }
        return out
    }
}
