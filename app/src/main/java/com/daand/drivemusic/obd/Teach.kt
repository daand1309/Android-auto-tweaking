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

    /** One bit: block 21 [id], byte [byte] (0 = first data byte), bit [bit] (0 = lowest). */
    data class Bit(val id: Int, val byte: Int, val bit: Int) {
        override fun toString() = "21%02X byte %d bit %d".format(Locale.ROOT, id, byte, bit)
    }

    /** A bit that changed: [on] = it went 0 -> 1. */
    data class Change(val bit: Bit, val on: Boolean) {
        override fun toString() = "$bit ${if (on) "0→1" else "1→0"}"
    }

    /** A thing to do. [key] names it in the saved map. */
    data class Step(val key: String, val en: String, val nl: String, val undoEn: String, val undoNl: String)

    val STEPS = listOf(
        Step("door_driver", "Open the driver's door", "Open de bestuurdersdeur", "Close the driver's door", "Sluit de bestuurdersdeur"),
        Step("door_passenger", "Open the front passenger door", "Open de voorste passagiersdeur", "Close it", "Sluit hem"),
        Step("door_rear_left", "Open the rear left door", "Open de achterdeur links", "Close it", "Sluit hem"),
        Step("door_rear_right", "Open the rear right door", "Open de achterdeur rechts", "Close it", "Sluit hem"),
        Step("tailgate", "Open the tailgate", "Open de achterklep", "Close the tailgate", "Sluit de achterklep"),
        Step("bonnet", "Open the bonnet", "Open de motorkap", "Close the bonnet", "Sluit de motorkap"),
        Step("side_lights", "Switch the side lights on", "Zet de stadslichten aan", "Switch them off", "Zet ze uit"),
        Step("dipped", "Switch the dipped headlights on", "Zet het dimlicht aan", "Switch them off", "Zet het uit"),
        Step("main_beam", "Dipped on, then main beam on", "Dimlicht aan, dan grootlicht aan", "Main beam and lights off", "Grootlicht en lichten uit"),
        Step("fog_front", "Switch the front fog lights on", "Zet de mistlampen voor aan", "Switch them off", "Zet ze uit"),
        Step("fog_rear", "Switch the rear fog light on", "Zet de mistachterlamp aan", "Switch it off", "Zet hem uit"),
        Step("indicator_left", "Indicate left", "Richtingaanwijzer links", "Indicator off", "Richtingaanwijzer uit"),
        Step("indicator_right", "Indicate right", "Richtingaanwijzer rechts", "Indicator off", "Richtingaanwijzer uit"),
        Step("hazards", "Switch the hazard lights on", "Zet de alarmlichten aan", "Switch them off", "Zet ze uit"),
        Step("brake", "Press the brake pedal and hold it", "Trap het rempedaal in en houd vast", "Let go of the brake", "Laat de rem los"),
        Step("handbrake", "Release the handbrake (foot on the brake)", "Haal de handrem eraf (voet op de rem)", "Pull the handbrake up", "Trek de handrem aan"),
        Step("reverse", "Clutch down, select reverse", "Koppeling in, achteruit inschakelen", "Back to neutral", "Terug naar neutraal"),
        Step("wipers", "Switch the front wipers on (slow)", "Zet de ruitenwissers aan (langzaam)", "Switch them off", "Zet ze uit"),
        Step("seat_belt", "Fasten the driver's seat belt", "Doe de gordel van de bestuurder om", "Unfasten it", "Maak hem los"),
        Step("lock", "Lock the car from inside (central locking)", "Vergrendel de auto van binnen (centrale vergrendeling)", "Unlock it", "Ontgrendel hem"),
    )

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
            append(st.en).append(": ")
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
