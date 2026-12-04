package com.daand.drivemusic.obd

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** One reading of the body computer: data block id (21 xx) -> its bytes (without the echoed id). */
typealias Sample = Map<Int, List<Int>>

/**
 * "Teach the car": find which bits in the body computer's data follow the doors, lights and pedals.
 *
 * Parked, ignition on, the app reads the body computer's data blocks (Mitsubishi 21 xx, read questions
 * only) while you do one thing at a time - open the driver's door, switch the side lights on - and
 * compares each reading with the one before. Bits that flicker by themselves while nothing changes are
 * left out. The result (step -> bits) is kept on the phone and can be shared. Pure, unit tested; the
 * reading itself is [ObdSession.teachSweep].
 */
object Teach {
    /** The body computer (ETACS) on the 2011 ASX: asked on 620, answers on 504 (car explorer, 3 Dec). */
    const val BODY_REQUEST = 0x620
    const val BODY_REPLY = 0x504
    /** The data blocks it answered in the explorer report (21 xx). */
    val BODY_IDS = listOf(0x01, 0x02, 0x03, 0x22, 0x23, 0x26, 0x50, 0x51, 0x52, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58,
        0x59, 0x5B, 0x5D, 0x5E, 0x5F, 0x60, 0x61, 0x62, 0x63, 0x64, 0x6C, 0x6D, 0x6F, 0x70, 0x71, 0x72, 0x73, 0x78,
        0x79, 0x7A, 0x7B, 0x7C, 0x7D, 0x7E, 0x7F, 0xB0, 0xB1, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xC0, 0xE0, 0xE1, 0xE4,
        0xE5, 0xEB)

    /**
     * A computer on the car's network that a teach step can read: asked on [request], it answers on [reply]. [ids] are
     * its 21 xx data blocks; empty = not known yet, [ObdSession.discoverBlocks] finds them (read questions only).
     */
    data class Computer(val name: String, val request: Int, val reply: Int, val ids: List<Int> = emptyList())

    val BODY = Computer("body computer", BODY_REQUEST, BODY_REPLY, BODY_IDS)
    /** Instrument cluster / combination meter (explorer, 3 Dec): 23 blocks, 21 70 and 21 A1..EF. */
    val CLUSTER = Computer("instrument cluster", 0x6A0, 0x514)
    /** Steering angle sensor (explorer, 3 Dec): 3 blocks, ids not in the report - found by [ObdSession.discoverBlocks]. */
    val STEERING = Computer("steering angle sensor", 0x622, 0x484)

    /** One bit: block 21 [id], byte [byte] (0 = first data byte), bit [bit] (0 = lowest). */
    data class Bit(val id: Int, val byte: Int, val bit: Int) {
        override fun toString() = "21%02X byte %d bit %d".format(Locale.ROOT, id, byte, bit)
    }

    /** A bit that changed: [on] = it went 0 -> 1. */
    data class Change(val bit: Bit, val on: Boolean) {
        override fun toString() = "$bit ${if (on) "0→1" else "1→0"}"
    }

    /**
     * A thing to do. [key] names it in the saved map; [title] in the report. [prep]: first set the car up like this
     * (read, and that's what the step is compared with) - so fog lights are found apart from the headlights they
     * need. [after]: back to everything off once the step is undone (read again, as the start of the next step).
     * Plain words, one action per line: the first wording ("dipped", "switch them off") was hard to follow.
     */
    data class Step(val key: String, val title: String, val action: String, val undo: String,
                    val prep: String? = null, val after: String? = null, val computer: Computer = BODY)

    val STEPS = listOf(
        Step("door_driver", "Driver's door (bestuurdersdeur)", "Open the driver's door (bestuurdersdeur).", "Close the driver's door."),
        Step("door_passenger", "Front passenger door (passagiersdeur voor)", "Open the front passenger door (passagiersdeur voor).",
            "Close the front passenger door."),
        Step("door_rear_left", "Rear left door (achterdeur links)", "Open the rear left door (achterdeur links).", "Close the rear left door."),
        Step("door_rear_right", "Rear right door (achterdeur rechts)", "Open the rear right door (achterdeur rechts).", "Close the rear right door."),
        Step("tailgate", "Tailgate (achterklep)", "Open the tailgate (achterklep).", "Close the tailgate (achterklep)."),
        Step("bonnet", "Bonnet (motorkap)", "Pull the bonnet lever, open the bonnet (motorkap), and close the driver's door again.",
            "Close the bonnet (motorkap)."),
        Step("side_lights", "Side lights (stadslichten)",
            "Turn the light switch on the stalk to the first click: the small side lights (stadslichten).",
            "Turn the light switch back to OFF (uit)."),
        Step("dipped", "Headlights, low beam (dimlicht)", "Turn the light switch on the stalk to the headlights: low beam (dimlicht).",
            "Turn the light switch back to OFF (uit)."),
        // The automatic lights (owner's question, 4 Dec): the switch's AUTO position, then the lamps the light
        // sensor (behind the rear-view mirror) switches on - two different things to find.
        Step("lights_auto", "Light switch on AUTO (automatisch licht)", "Turn the light switch on the stalk to AUTO.",
            "Turn the light switch back to OFF (uit)."),
        Step("auto_lamps", "Lights switched on by AUTO (licht gaat vanzelf aan)",
            "Cover the light sensor: hold your hand or a cloth flat against the windscreen behind the rear-view mirror until the headlights come on by themselves (5-10 seconds).",
            "Take your hand away and wait until the headlights go off by themselves.",
            prep = "Turn the light switch to AUTO.", after = "Turn the light switch back to OFF (uit)."),
        Step("main_beam", "High beam (grootlicht)", "Push the stalk away from you: high beam (grootlicht).",
            "Pull the stalk back: low beam (dimlicht) again.",
            prep = "Turn the headlights on: low beam (dimlicht).", after = "Turn the light switch back to OFF (uit)."),
        Step("fog_front", "Front fog lights (mistlampen voor)", "Switch the front fog lights (mistlampen voor) on.",
            "Switch the front fog lights off. Keep the low beam (dimlicht) on.",
            prep = "Turn the headlights on: low beam (dimlicht).", after = "Now turn the light switch back to OFF (uit)."),
        Step("fog_rear", "Rear fog light (mistachterlicht)", "Switch the rear fog light (mistachterlicht) on.",
            "Switch the rear fog light off. Keep the low beam (dimlicht) on.",
            prep = "Turn the headlights on: low beam (dimlicht).", after = "Now turn the light switch back to OFF (uit)."),
        Step("indicator_left", "Indicator left (richtingaanwijzer links)", "Indicator stalk down: indicate LEFT (richtingaanwijzer links).",
            "Indicator stalk back to the middle."),
        Step("indicator_right", "Indicator right (richtingaanwijzer rechts)", "Indicator stalk up: indicate RIGHT (richtingaanwijzer rechts).",
            "Indicator stalk back to the middle."),
        Step("hazards", "Hazard lights (alarmlichten)", "Press the hazard button, the red triangle (alarmlichten).",
            "Press the hazard button again: off."),
        Step("brake", "Brake pedal (rempedaal)", "Press the brake pedal (rempedaal) and keep it down.", "Let go of the brake pedal."),
        Step("handbrake", "Handbrake (handrem)", "Keep the brake pressed and put the handbrake (handrem) down.",
            "Pull the handbrake (handrem) up again.",
            prep = "Press the brake pedal (rempedaal) and keep it down.", after = "Let go of the brake pedal."),
        // The handbrake isn't on the body computer (4 Dec): read the instrument cluster instead. "On" = handbrake up.
        Step("handbrake_cluster", "Handbrake (handrem), instrument cluster", "Pull the handbrake (handrem) up.",
            "Put the handbrake (handrem) down.", computer = CLUSTER),
        Step("reverse", "Reverse gear (achteruit)", "Press the clutch (koppeling) and put it in reverse (achteruit).",
            "Back to neutral (neutraal), and let go of the clutch."),
        Step("wipers", "Front wipers (ruitenwissers)", "Switch the front wipers (ruitenwissers) on, slowest setting.",
            "Switch the wipers off and wait until they have stopped."),
        Step("lock", "Central locking (centrale vergrendeling)",
            "With all doors shut, press the lock button on the driver's door (centrale vergrendeling).", "Press the unlock button (ontgrendelen)."),
    )

    /** The steps that read [c]. */
    fun stepsFor(c: Computer): List<Step> = STEPS.filter { it.computer.request == c.request }

    /** The data blocks a taught step's bits sit in (read only those when watching live). */
    fun idsOf(map: Map<String, Result>, key: String): List<Int> =
        map[key]?.found?.filter { c -> map[key]!!.stuck.none { it.bit == c.bit } }?.map { it.bit.id }?.distinct()?.sorted().orEmpty()

    /** Blocks found by discovery, per request id ("622" -> [..]): so the search runs once. */
    fun blocksToJson(m: Map<Int, List<Int>>): String = JSONObject().apply {
        for ((k, v) in m) put("%03X".format(Locale.ROOT, k), JSONArray(v))
    }.toString()

    fun blocksFromJson(text: String): Map<Int, List<Int>> = runCatching {
        val o = JSONObject(text)
        o.keys().asSequence().associate { k -> k.toInt(16) to (0 until o.getJSONArray(k).length()).map { o.getJSONArray(k).getInt(it) } }
    }.getOrDefault(emptyMap())

    /** Every bit that differs between [a] and [b] (blocks both have; a block that changed length: all its bits). */
    fun changes(a: Sample, b: Sample): List<Change> {
        val out = ArrayList<Change>()
        for (id in a.keys.intersect(b.keys).sorted()) {
            val x = a.getValue(id); val y = b.getValue(id)
            for (i in 0 until minOf(x.size, y.size)) {
                val d = x[i] xor y[i]
                if (d == 0) continue
                for (bit in 7 downTo 0) if (d shr bit and 1 == 1) out += Change(Bit(id, i, bit), y[i] shr bit and 1 == 1)
            }
        }
        return out
    }

    /** Bits that changed between readings taken while nothing was touched: counters, clocks, sensors. */
    fun noisy(samples: List<Sample>): Set<Bit> =
        samples.zipWithNext().flatMap { (a, b) -> changes(a, b).map { it.bit } }.toSet()

    /** What doing a step changed, leaving out the [noisy] bits. */
    fun stepChanges(rest: Sample, done: Sample, noisy: Set<Bit>): List<Change> = changes(rest, done).filter { it.bit !in noisy }

    /** Of the bits a step changed, those that didn't go back when it was undone (a toggle, or noise we missed). */
    fun stuck(found: List<Change>, rest: Sample, undone: Sample): List<Change> {
        val back = changes(rest, undone).map { it.bit }.toSet()
        return found.filter { it.bit in back }
    }

    /** One taught step: the bits it changed, and which of them didn't go back. */
    data class Result(val found: List<Change>, val stuck: List<Change> = emptyList())

    fun toJson(map: Map<String, Result>): String = JSONObject().apply {
        for ((k, r) in map) put(k, JSONObject().apply {
            put("found", JSONArray(r.found.map { enc(it) })); put("stuck", JSONArray(r.stuck.map { enc(it) }))
        })
    }.toString()

    fun fromJson(text: String): Map<String, Result> = runCatching {
        val o = JSONObject(text)
        o.keys().asSequence().associateWith { k ->
            val r = o.getJSONObject(k)
            fun list(n: String) = r.optJSONArray(n)?.let { a -> (0 until a.length()).mapNotNull { dec(a.getString(it)) } } ?: emptyList()
            Result(list("found"), list("stuck"))
        }
    }.getOrDefault(emptyMap())

    /** "53:0:3:1" = block 21 53, byte 0, bit 3, went on. */
    private fun enc(c: Change) = "%02X:%d:%d:%d".format(Locale.ROOT, c.bit.id, c.bit.byte, c.bit.bit, if (c.on) 1 else 0)
    private fun dec(s: String): Change? = s.split(":").takeIf { it.size == 4 }?.let { p ->
        runCatching { Change(Bit(p[0].toInt(16), p[1].toInt(), p[2].toInt()), p[3] == "1") }.getOrNull()
    }

    /** The shareable report: one line per step (bits only - nothing personal is in them). */
    fun report(map: Map<String, Result>, noisy: Int, date: String): String = buildString {
        append("Drive Music - taught the car (body computer %03X -> %03X) - %s\n".format(Locale.ROOT, BODY_REQUEST, BODY_REPLY, date))
        append("$noisy bit(s) changed by themselves and were left out\n\n")
        for (st in STEPS) {
            val r = map[st.key] ?: continue
            append(st.title).append(if (st.computer === BODY) "" else " [%03X -> %03X]".format(Locale.ROOT, st.computer.request, st.computer.reply)).append(": ")
            append(if (r.found.isEmpty()) "no change seen" else r.found.joinToString(", "))
            if (r.stuck.isNotEmpty()) append("  (didn't go back: ${r.stuck.joinToString(", ") { it.bit.toString() }})")
            append('\n')
        }
    }

    /**
     * A bit taught for [key] is on in [sample]: true / false, or null when it wasn't taught (or the block
     * wasn't read). Several bits (dipped beam lights more than one lamp): any of them in its "done" state.
     */
    fun isOn(map: Map<String, Result>, key: String, sample: Sample): Boolean? {
        val bits = map[key]?.found?.filter { c -> map[key]!!.stuck.none { it.bit == c.bit } }.orEmpty()
        if (bits.isEmpty()) return null
        var known = false
        for (c in bits) {
            val v = sample[c.bit.id]?.getOrNull(c.bit.byte) ?: continue
            known = true
            if ((v shr c.bit.bit and 1 == 1) == c.on) return true
        }
        return if (known) false else null
    }
}
