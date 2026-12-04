package com.daand.drivemusic.obd

import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/**
 * "Teach the steering wheel": find which field of the steering angle sensor's data (622 -> 484, 21 xx) is the
 * wheel angle, from a recording made while the owner follows a fixed pattern parked: straight, turn fully left,
 * back to straight, turn fully right, back to straight. Pure, unit tested; the recording itself is
 * [ObdManager.teachRecord].
 *
 * Every candidate field (each byte offset of each block, 8 and 16 bit, big and little endian, signed and
 * unsigned) is scored on how well it follows the pattern: quiet at the end of every straight step and the same
 * value each time, a large excursion one way in the left step and the other way in the right step, reached
 * steadily (not jumping about). A counter that only ever goes up fails the "same value each time" test.
 *
 * Unverified hypothesis (Mitsubishi i-MiEV CAN 0x236, a 2007 Outlander on header 7B6): 16-bit big endian,
 * centred on 0x1000, 0.5 degree per bit, positive = left, about +-540 degrees. When the winner has that
 * shape, those numbers are used; otherwise the scale assumes lock to lock = +-540 degrees (about 3.0 turns,
 * an assumption for the ASX).
 */
object SteeringDecode {
    /** The five steps, in order. */
    enum class Phase(val key: String, val title: String, val todo: String) {
        STRAIGHT1("straight1", "Wheel straight", "Point the front wheels straight ahead (the wheel centred) and keep still."),
        LEFT("left", "Turn fully left", "Turn the steering wheel slowly all the way to the left stop (links), hold it there a second."),
        STRAIGHT2("straight2", "Back to straight", "Bring the wheel back to straight ahead and keep still."),
        RIGHT("right", "Turn fully right", "Turn the steering wheel slowly all the way to the right stop (rechts), hold it there a second."),
        STRAIGHT3("straight3", "Back to straight", "Bring the wheel back to straight ahead and keep still."),
    }

    /** One recording: for each [Phase] (in order) the readings of the steering sensor's blocks, in time order. */
    class Recording(val phases: List<List<Sample>>) {
        init { require(phases.size == Phase.values().size) { "five steps expected" } }
        fun count() = phases.sumOf { it.size }
    }

    /** A number inside a block: [offset] (0 = first data byte), [width] 1 or 2 bytes. */
    data class Field(val block: Int, val offset: Int, val width: Int, val bigEndian: Boolean, val signed: Boolean) {
        fun read(bytes: List<Int>): Int? {
            if (offset < 0 || offset + width > bytes.size) return null
            var v = if (width == 1) bytes[offset] else if (bigEndian) bytes[offset] * 256 + bytes[offset + 1] else bytes[offset + 1] * 256 + bytes[offset]
            if (signed) { val half = 1 shl (8 * width - 1); if (v >= half) v -= half * 2 }
            return v
        }
        override fun toString() = "21%02X byte %d, %d-bit %s%s".format(Locale.ROOT, block, offset, width * 8,
            if (width == 1) "" else if (bigEndian) "big-endian " else "little-endian ", if (signed) "signed" else "unsigned")
    }

    /** How a raw value becomes degrees: left positive, 0 = straight. */
    data class Mapping(val field: Field, val centre: Int, val sign: Int, val scale: Float,
                       /** True: the i-MiEV shape (centre 0x1000, 0.5 deg/bit) fit; false: scale assumes +-540 degrees lock to lock. */
                       val hypothesis: Boolean) {
        fun angle(bytes: List<Int>): Float? = field.read(bytes)?.let { sign * (it - centre) * scale }
        fun angle(sample: Sample): Float? = sample[field.block]?.let { angle(it) }
    }

    /** One scored candidate: [excLeft] / [excRight] are the furthest raw excursions from [centre] in each step. */
    data class Candidate(val field: Field, val centre: Int, val excLeft: Int, val excRight: Int, val noise: Int, val score: Double)

    class Result(val mapping: Mapping?, val ranked: List<Candidate>, val why: String, val counts: List<Int>)

    private const val MIN_READINGS = 3
    /** The wheel must move at least this much raw (8-bit / 16-bit fields) to count as the angle. */
    private const val MIN_EXC_8 = 20
    private const val MIN_EXC_16 = 40
    private const val MIN_SCORE = 4.0
    private const val MAX_NOISE_SHARE = 0.15
    private const val MAX_AWAY_SHARE = 0.2

    /** i-MiEV shape: 0x1000 centre, +-1080 raw lock to lock. */
    private const val HYP_CENTRE = 0x1000
    private const val HYP_CENTRE_TOL = 256
    private const val HYP_SCALE = 0.5f
    /** Assumed full lock on the ASX: about 3.0 turns lock to lock = +-540 degrees. */
    const val ASSUMED_LOCK_DEG = 540f

    private fun fieldsOf(rec: Recording): List<Field> {
        val sizes = HashMap<Int, Int>()
        for (ph in rec.phases) for (s in ph) for ((id, b) in s) sizes[id] = maxOf(sizes[id] ?: 0, b.size)
        val out = ArrayList<Field>()
        for ((id, n) in sizes.toSortedMap()) for (off in 0 until n) {
            for (signed in listOf(false, true)) out += Field(id, off, 1, true, signed)
            if (off + 1 < n) for (be in listOf(true, false)) for (signed in listOf(false, true)) out += Field(id, off, 2, be, signed)
        }
        return out
    }

    private fun median(v: List<Int>): Int = v.sorted().let { it[it.size / 2] }
    private fun tail(v: List<Int>): List<Int> = v.takeLast(maxOf(MIN_READINGS, v.size * 2 / 5))

    /** Score one field against the recording; null when it can't fit the pattern at all. */
    private fun score(f: Field, rec: Recording): Candidate? {
        val series = rec.phases.map { ph -> ph.mapNotNull { s -> s[f.block]?.let { f.read(it) } } }
        if (series.any { it.size < MIN_READINGS }) return null
        val tails = listOf(0, 2, 4).map { tail(series[it]) }
        val centre = median(tails.flatten())
        val noise = maxOf(tails.maxOf { it.max() - it.min() }, tails.map { median(it) }.let { it.max() - it.min() })
        fun extreme(s: List<Int>) = s.maxByOrNull { abs(it - centre) }!!
        val excL = extreme(series[1]) - centre
        val excR = extreme(series[3]) - centre
        if (excL == 0 || excR == 0 || (excL > 0) == (excR > 0)) return null
        val minExc = minOf(abs(excL), abs(excR)); val maxExc = maxOf(abs(excL), abs(excR))
        if (minExc < (if (f.width == 1) MIN_EXC_8 else MIN_EXC_16)) return null
        if (minExc < maxExc * 0.25) return null
        if (noise > minExc * MAX_NOISE_SHARE) return null
        // Reached steadily: on the way to the extreme, few readings go back the other way.
        var toward = 0; var away = 0
        val tol = maxOf(2, noise)
        for ((s, exc) in listOf(series[1] to excL, series[3] to excR)) {
            val dir = if (exc > 0) 1 else -1
            val end = s.indexOf(extreme(s))
            for (i in 1..end) {
                val d = (s[i] - s[i - 1]) * dir
                if (d > tol) toward++ else if (d < -tol) away++
            }
        }
        if (toward == 0 || away > (toward + away) * MAX_AWAY_SHARE) return null
        val sc = minExc.toDouble() / (noise + 1) * (1.0 - away.toDouble() / (toward + away))
        return if (sc >= MIN_SCORE) Candidate(f, centre, excL, excR, noise, sc) else null
    }

    fun decode(rec: Recording): Result {
        val counts = rec.phases.map { it.size }
        if (counts.any { it < MIN_READINGS }) return Result(null, emptyList(), "too few readings in a step (need $MIN_READINGS or more each)", counts)
        val sorted = fieldsOf(rec).mapNotNull { score(it, rec) }.sortedWith(
            compareByDescending<Candidate> { it.score }
                .thenByDescending { it.field.width }.thenByDescending { it.field.bigEndian }.thenBy { it.field.signed }
                .thenBy { it.field.block }.thenBy { it.field.offset })
        // A 16-bit field whose other byte hardly moves is the same thing as the one byte that does: take the plain byte.
        val top = sorted.firstOrNull()
        val plain = if (top != null && top.field.width == 2) sorted.firstOrNull { c ->
            c.field.width == 1 && c.field.block == top.field.block && c.field.offset in top.field.offset..top.field.offset + 1 &&
                c.score >= top.score * 0.5
        } else null
        val ranked = if (plain != null) listOf(plain) + sorted.filter { it !== plain } else sorted
        val best = ranked.firstOrNull() ?: return Result(null, emptyList(),
            "no field followed the pattern (still when straight, a big move one way for left and the other way for right)", counts)
        val sign = if (best.excLeft > 0) 1 else -1
        val f = best.field
        val avgExc = (abs(best.excLeft) + abs(best.excRight)) / 2f
        val hyp = f.width == 2 && f.bigEndian && !f.signed && abs(best.centre - HYP_CENTRE) <= HYP_CENTRE_TOL && avgExc in 400f..1600f
        val m = if (hyp) Mapping(f, HYP_CENTRE, sign, HYP_SCALE, true)
        else Mapping(f, best.centre, sign, ASSUMED_LOCK_DEG / avgExc, false)
        return Result(m, ranked, "", counts)
    }

    // --- Persistence --------------------------------------------------------------------------------

    fun toJson(m: Mapping): String = JSONObject().apply {
        put("block", m.field.block); put("offset", m.field.offset); put("width", m.field.width)
        put("be", m.field.bigEndian); put("signed", m.field.signed)
        put("centre", m.centre); put("sign", m.sign); put("scale", m.scale.toDouble()); put("hyp", m.hypothesis)
    }.toString()

    fun fromJson(text: String): Mapping? = runCatching {
        val o = JSONObject(text)
        val width = o.getInt("width")
        require(width == 1 || width == 2)
        val sign = o.getInt("sign")
        require(sign == 1 || sign == -1)
        val scale = o.getDouble("scale").toFloat()
        require(scale > 0f && scale.isFinite())
        Mapping(Field(o.getInt("block"), o.getInt("offset"), width, o.getBoolean("be"), o.getBoolean("signed")),
            o.getInt("centre"), sign, scale, o.optBoolean("hyp"))
    }.getOrNull()

    /** The shareable report: what was found and how sure. No VIN, nothing personal - bytes and numbers only. */
    fun report(r: Result, date: String): String = buildString {
        append("Drive Music - taught the steering wheel (sensor %03X -> %03X) - %s\n".format(Locale.ROOT, Teach.STEERING.request, Teach.STEERING.reply, date))
        append("readings per step (straight, left, straight, right, straight): ${r.counts.joinToString(", ")}\n\n")
        val m = r.mapping
        if (m == null) { append("Nothing found: ${r.why}\n"); return@buildString }
        append("Angle field: ${m.field}\n")
        append("Straight = %d, left is %s, %s\n".format(Locale.ROOT, m.centre, if (m.sign > 0) "higher" else "lower",
            if (m.hypothesis) "0.5 degree per step (fits the i-MiEV pattern: centre 0x1000, lock about +-540 degrees)"
            else "%.4f degree per step - assumes full lock = +-%.0f degrees (about 3.0 turns lock to lock; an assumption, not measured)".format(Locale.ROOT, m.scale, ASSUMED_LOCK_DEG)))
        val c = r.ranked.first()
        append("Turned left: %+d, right: %+d (raw, from straight); wobble while still: %d\n".format(Locale.ROOT, c.excLeft, c.excRight, c.noise))
        if (r.ranked.size > 1) {
            append("\nOther fields that fit:\n")
            for (o in r.ranked.drop(1).take(3)) append("  ${o.field} (centre ${o.centre}, left %+d, right %+d)\n".format(Locale.ROOT, o.excLeft, o.excRight))
        }
    }
}
