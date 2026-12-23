package com.daand.drivemusic.obd

import java.util.Locale

/**
 * The car explorer: finds which computers are on the car's network and what each one shares, by asking
 * read questions only (see [ReadOnly]): identification (UDS 22 F1xx, KWP 1A xx), Mitsubishi's own
 * read-by-local-id (21 xx), standard info (09 04/0A). The answers go into a report to study, so values
 * can be added to the app later. Pure parts here (parsing, judging, report), unit tested; the questions
 * themselves are sent by [ObdSession.explore].
 */
object Explorer {
    /**
     * 11-bit diagnostic request ids to try (the functional broadcast 7DF is left out). From 400, not 700:
     * Mitsubishi's body computers sit lower - on the Outlander PHEV the ETACS is 620/504, keyless 600/500,
     * steering angle 622/484, climate 688/511 (AEVA forum, see docs/ASX_CAR_RESEARCH.md). Never 600: the immobiliser
     * is left alone for good (owner).
     */
    val CANDIDATE_IDS: List<Int> = (0x400..0x7F7).filter { it != 0x7DF && it != 0x600 }

    /** Hear replies from 400-7FF (filter 400, mask 400: only that bit has to match). */
    const val LISTEN_FILTER = "ATCF400"
    const val LISTEN_MASK = "ATCM400"

    /** Identification ids worth reading. Never F190 (VIN) or F18C (serial number): personal. */
    val IDENT_DIDS = listOf(0xF187 to "part number", 0xF188 to "software number", 0xF191 to "hardware number",
        0xF195 to "software version", 0xF197 to "system name", 0xF18A to "supplier")
    val SKIPPED_DIDS = setOf(0xF190, 0xF18C)

    /**
     * Battery guard: the scan stops by itself below this (ignition on, engine off, lights/fan/screen
     * drawing; same scale as the low-battery warning). The owner's battery runs low on short winter trips.
     */
    const val STOP_VOLTS = 11.5
    fun batteryTooLow(volts: Double?): Boolean = volts != null && volts < STOP_VOLTS

    /** The probe that reveals a computer: any answer, even "not supported", means it's there. */
    const val PROBE = "22F187"

    data class Ecu(
        val requestId: Int,
        val responseId: Int,
        val speaksUds: Boolean,
        val ident: List<Pair<String, String>> = emptyList(),
        /** Mitsubishi local ids (21 xx) that answered, with their data bytes (after the 61 xx echo). */
        val localIds: Map<Int, List<Int>> = emptyMap(),
        /** Its stored fault codes (null = it didn't answer the question). */
        val codes: List<String>? = null,
        /** Why it said no to 21 xx questions: refusal code -> how many times (tells e.g. "needs a session"). */
        val refusals: Map<Int, Int> = emptyMap(),
    )

    data class Report(
        val at: Long,
        val standard: List<Pair<String, String>>,
        val ecus: List<Ecu>,
        val questions: Int,
        val stoppedEarly: String? = null,
        /** Battery voltage at the start, the lowest seen, and at the end (adapter reading). */
        val voltsStart: Double? = null,
        val voltsMin: Double? = null,
        val voltsEnd: Double? = null,
    )

    /**
     * Answer lines with headers on ("7E8 06 62 F1 87 41 42", or without spaces) -> payload per responding
     * id, ISO-TP reassembled (single frame 0x0N, first frame 0x1N + length, consecutive frames 0x2N).
     */
    fun parse(lines: List<String>): Map<Int, List<Int>> {
        val frames = LinkedHashMap<Int, MutableList<List<Int>>>()
        for (raw in lines) {
            val l = raw.replace(" ", "").uppercase(Locale.US)
            if (l.length < 5 || l.length % 2 == 0 || !l.all { it in '0'..'9' || it in 'A'..'F' }) continue
            val id = l.substring(0, 3).toInt(16)
            val bytes = l.substring(3).chunked(2).map { it.toInt(16) }
            frames.getOrPut(id) { ArrayList() } += bytes
        }
        return frames.mapNotNull { (id, fs) -> isoTp(fs)?.let { id to it } }.toMap()
    }

    private fun isoTp(frames: List<List<Int>>): List<Int>? {
        val first = frames.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return when (first[0] shr 4) {
            0 -> first.drop(1).take(first[0] and 0x0F)
            1 -> {
                if (first.size < 2) return null
                val len = ((first[0] and 0x0F) shl 8) or first[1]
                val out = ArrayList(first.drop(2))
                for (f in frames.drop(1)) if (f.isNotEmpty() && f[0] shr 4 == 2) out += f.drop(1)
                out.take(len)
            }
            else -> null
        }
    }

    sealed class Answer {
        data class Positive(val data: List<Int>) : Answer()
        data class Negative(val code: Int) : Answer()
        object None : Answer()
    }

    /** What a computer said to [service] (positive = service + 0x40; 7F = "no, because <code>"). */
    fun judge(payload: List<Int>?, service: Int): Answer = when {
        payload.isNullOrEmpty() -> Answer.None
        payload[0] == service + 0x40 -> Answer.Positive(payload.drop(1))
        payload[0] == 0x7F && payload.size >= 3 && payload[1] == service -> Answer.Negative(payload[2])
        else -> Answer.None
    }

    /** Read fault codes: UDS (19 02, all status bits) and KWP2000 (18, status 02, all groups). */
    const val CODES_UDS = "1902FF"
    const val CODES_KWP = "1802FF00"

    /** Code letters by the top two bits: P powertrain, C chassis, B body, U network. */
    fun dtc(hi: Int, lo: Int): String =
        "PCBU"[hi shr 6] + "%X%X%02X".format((hi shr 4) and 3, hi and 0xF, lo)

    /**
     * Fault codes from a positive answer's data (service byte removed). UDS 59 02: availability mask, then
     * 4 bytes per code (2 code bytes, failure type, status). KWP 58: count, then 3 bytes per code (2 code
     * bytes, status). Codes whose status shows nothing (all zero) are left out.
     */
    fun codes(data: List<Int>, uds: Boolean): List<String> = if (uds) {
        data.drop(2).chunked(4).filter { it.size == 4 && it[3] != 0 }.map { dtc(it[0], it[1]) }.distinct()
    } else {
        data.drop(1).chunked(3).filter { it.size == 3 && (it[0] != 0 || it[1] != 0) }.map { dtc(it[0], it[1]) }.distinct()
    }

    /** The refusal codes the report explains. */
    fun refusal(code: Int): String = when (code) {
        0x11 -> "service not supported"
        0x12 -> "not supported in this form"
        0x22 -> "conditions not correct"
        0x31 -> "out of range (no such id)"
        0x33 -> "security access needed"
        0x7E, 0x7F -> "not in this session (needs a diagnostic session)"
        else -> "code %02X".format(code)
    }

    /** "Service not supported" - the computer is there but doesn't speak this kind of question. */
    const val NRC_SERVICE_NOT_SUPPORTED = 0x11

    /** Readable text from answer bytes; anything that looks like a VIN is hidden. */
    fun text(bytes: List<Int>): String {
        val s = bytes.map { if (it in 0x20..0x7E) it.toChar() else ' ' }.joinToString("").trim().replace(Regex("\\s+"), " ")
        return redact(s)
    }

    private val VIN = Regex("""[A-HJ-NPR-Z0-9]{17}""")
    fun redact(s: String): String = VIN.replace(s, "<VIN hidden>")

    /**
     * The bytes as hex, for the report. A run of 17+ bytes that spells a VIN in ASCII is hidden too: a
     * computer can keep a copy of the VIN inside a data block, and hex would carry it past [redact].
     */
    fun hex(bytes: List<Int>, max: Int = 48): String {
        val vinChar = { b: Int -> b in 0x30..0x39 || (b in 0x41..0x5A && b != 0x49 && b != 0x4F && b != 0x51) }
        val hidden = BooleanArray(bytes.size)
        var i = 0
        while (i < bytes.size) {
            var j = i
            while (j < bytes.size && vinChar(bytes[j])) j++
            if (j - i >= 17) for (k in i until j) hidden[k] = true
            i = maxOf(j, i + 1)
        }
        val out = ArrayList<String>()
        for (k in 0 until minOf(bytes.size, max)) {
            if (!hidden[k]) out += "%02X".format(bytes[k])
            else if (k == 0 || !hidden[k - 1]) out += "<VIN hidden>"
        }
        return out.joinToString(" ") + if (bytes.size > max) " …(${bytes.size} bytes)" else ""
    }

    /** Name a well-known request id, as a hint (the report shows what each computer itself says). */
    fun guess(requestId: Int): String = when (requestId) {
        0x7E0 -> "engine"
        0x7E1 -> "gearbox"
        0x620, 0x504 -> "body computer ETACS, per Outlander PHEV"
        0x600, 0x500 -> "immobiliser (keyless on the Outlander PHEV)"
        0x622, 0x484 -> "steering angle, per Outlander PHEV"
        0x688, 0x511 -> "climate, per Outlander PHEV"
        else -> ""
    }

    /**
     * Mitsubishi part numbers start with a type code: a computer that tells its part number names itself.
     * 1860 engine ECU, 8637 ETACS (body computer, e.g. 8637A826), 7820 climate control (the owner's ASX:
     * 7820A403, made by Mitsubishi Heavy Industries), 8100 instrument cluster. See docs/ASX_CAR_RESEARCH.md.
     */
    private val PART_TYPES = mapOf("1860" to "engine computer", "8637" to "body computer (ETACS)",
        "7820" to "climate control", "8100" to "dashboard (instrument cluster)",
        // 8638A053 "control unit, DC/DC converter" (2015 ASX 1.6, owner's find): keeps the voltage steady for the
        // radio and electronics while Auto Stop & Go restarts the engine.
        "8638" to "DC/DC converter (Stop & Go)",
        // 8750A203, Mitsubishi Electric, type "V-0MW0USB" (2012 ASX, owner's find): likely the USB/audio box.
        "8750" to "USB/audio box (likely)",
        // 1640A020 labelled "AS&G ECU" (owner's find): the Auto Stop & Go computer of the ClearTec ASX.
        "1640" to "Auto Stop & Go computer")
    private val PART = Regex("""\b(\d{4})[A-Z]\d{3}\b""")
    fun nameFromParts(texts: List<String>): String? =
        texts.firstNotNullOfOrNull { t -> PART.findAll(t).firstNotNullOfOrNull { PART_TYPES[it.groupValues[1]] } }

    /** The report to share: one block per computer. No VIN, no serial numbers. */
    fun text(r: Report, dateText: String): String = buildString {
        append("Bijrijder car explorer - ").append(dateText).append('\n')
        append("${r.ecus.size} computer(s) answered, ${r.questions} read questions asked").append('\n')
        r.stoppedEarly?.let { append("Stopped early: ").append(it).append('\n') }
        if (r.voltsStart != null) append("Battery: %.1f V at the start, lowest %.1f V, %.1f V at the end".format(Locale.US,
            r.voltsStart, r.voltsMin ?: r.voltsStart, r.voltsEnd ?: r.voltsMin ?: r.voltsStart)).append('\n')
        if (r.standard.isNotEmpty()) {
            append("\nStandard info:\n")
            r.standard.forEach { (k, v) -> append("  ").append(k).append(": ").append(v).append('\n') }
        }
        for (e in r.ecus) {
            append("\nComputer %03X -> %03X".format(e.requestId, e.responseId))
            val named = nameFromParts(e.ident.map { it.second })
            if (named != null) append(" = ").append(named)
            else guess(e.requestId).takeIf { it.isNotEmpty() }?.let { append(" (").append(it).append("?)") }
            append(if (e.speaksUds) " - UDS" else " - KWP").append('\n')
            e.ident.forEach { (k, v) -> append("  ").append(k).append(": ").append(v).append('\n') }
            when {
                e.codes == null -> {}
                e.codes.isEmpty() -> append("  fault codes: none\n")
                else -> append("  fault codes: ").append(e.codes.joinToString(" ")).append('\n')
            }
            if (e.refusals.isNotEmpty()) append("  21xx refused: ").append(e.refusals.entries.sortedByDescending { it.value }
                .joinToString(", ") { "${it.value}x ${refusal(it.key)}" }).append('\n')
            if (e.localIds.isNotEmpty()) {
                append("  21xx answered: ").append(e.localIds.keys.sorted().joinToString(" ") { "%02X".format(it) }).append('\n')
                e.localIds.toSortedMap().forEach { (id, d) -> append("  21%02X: ".format(id)).append(hex(d)).append('\n') }
            }
        }
    }
}
