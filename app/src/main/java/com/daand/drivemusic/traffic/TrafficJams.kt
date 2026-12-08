package com.daand.drivemusic.traffic

import com.daand.drivemusic.roads.LocalFrame
import com.daand.drivemusic.roads.RoadAhead
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Live traffic jams from NDW (the Dutch national road data portal, open data): its "current situation" feed
 * (actueel_beeld.xml.gz, DATEX II, refreshed every minute) lists every queue on the roads it covers (motorways and
 * main roads) with the queue drawn as a line in the direction of traffic, tail first, its length and the delay.
 *
 * The whole country's file is fetched ([TrafficFeed]): the car's position never leaves the phone.
 */
class Jam(
    /** The queue, tail to head (the direction of traffic), 1e-6 degrees. */
    val latE6: IntArray, val lonE6: IntArray,
    val kind: Int,
    /** Delay through it (seconds), 0 = not given. */
    val delayS: Int,
    /** Queue length (metres) as NDW gives it, else the line's own length. */
    val lengthM: Int,
) {
    val minLat = latE6.min(); val maxLat = latE6.max(); val minLon = lonE6.min(); val maxLon = lonE6.max()

    companion object {
        /** Standing still. */
        const val STOPPED = 0
        /** Stop-and-go. */
        const val QUEUING = 1
        /** Slow or heavy traffic. */
        const val SLOW = 2
    }
}

/**
 * A jam on the car's road: [aheadM] along the road to its tail (0 when the car is in it), how much of it is left
 * from there ([lengthM]), its delay and kind. [fromM]..[toM]: the part of the drawn road ahead it covers (metres
 * from the car, NaN when it is further than the road drawn).
 */
class JamAhead(val aheadM: Float, val lengthM: Int, val delayS: Int, val kind: Int, val fromM: Float, val toM: Float) {
    val inJam get() = aheadM <= 0f
}

object TrafficJams {
    /** A queue's line and the car's road: on the same road within this (NDW's lines may run between the carriageways). */
    const val ON_ROAD_M = 25.0
    /** ... and running the same way within this. */
    const val SAME_WAY_DEG = 40.0
    /** Jams further than this along the road are not mentioned. */
    const val AHEAD_MAX_M = 10_000.0
    /** Beyond the drawn road: the tail must lie about straight ahead (within this share of the distance sideways). */
    const val CONE = 0.15
    const val CONE_MIN_M = 40.0
    /** Before the tail / past the head of a queue's line by this much still counts (GPS, the line's own ends). */
    const val END_SLACK_M = 3.0
    /** The drawn road is checked against the queues this often (metres). */
    const val SAMPLE_M = 5f

    // ---- Parsing (plain text: the feed is ~4 MB of XML, a few dozen queues in it) ----

    private val RECORD = Regex("""<(?:\w+:)?situationRecord\b[^>]*?type="(?:\w+:)?AbnormalTraffic"[^>]*>(.*?)</(?:\w+:)?situationRecord>""", RegexOption.DOT_MATCHES_ALL)
    private val POS_LIST = Regex("""<(?:\w+:)?posList[^>]*>([^<]*)<""")
    private val TYPE = Regex("""<(?:\w+:)?abnormalTrafficType>\s*(\w+)\s*<""")
    private val DELAY = Regex("""<(?:\w+:)?delayTimeValue>\s*([0-9.]+)\s*<""")
    private val QUEUE = Regex("""<(?:\w+:)?queueLength>\s*([0-9.]+)\s*<""")
    private val END = Regex("""<(?:\w+:)?overallEndTime>\s*([^<\s]+)\s*<""")

    /** The queues in a DATEX II situation publication ([nowMs]: ones that already ended are left out). */
    fun parse(xml: CharSequence, nowMs: Long = System.currentTimeMillis()): List<Jam> {
        val out = ArrayList<Jam>()
        for (m in RECORD.findAll(xml)) {
            val body = m.groupValues[1]
            val end = END.find(body)?.groupValues?.get(1)?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
            if (end != null && end < nowMs) continue
            val nums = POS_LIST.find(body)?.groupValues?.get(1)?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toDoubleOrNull() } ?: continue
            if (nums.size < 4 || nums.size % 2 != 0) continue
            val n = nums.size / 2
            val lat = IntArray(n) { Math.round(nums[2 * it] * 1e6).toInt() }
            val lon = IntArray(n) { Math.round(nums[2 * it + 1] * 1e6).toInt() }
            if (lat.any { it !in 50_000_000..54_500_000 } || lon.any { it !in 2_500_000..8_000_000 }) continue
            val kind = when (TYPE.find(body)?.groupValues?.get(1)) {
                "stationaryTraffic" -> Jam.STOPPED
                "queuingTraffic" -> Jam.QUEUING
                else -> Jam.SLOW
            }
            val delay = DELAY.find(body)?.groupValues?.get(1)?.toDoubleOrNull()?.toInt() ?: 0
            val queue = QUEUE.find(body)?.groupValues?.get(1)?.toDoubleOrNull()?.toInt()
            out += Jam(lat, lon, kind, delay, queue ?: lineLength(lat, lon).toInt())
        }
        return out
    }

    private fun lineLength(lat: IntArray, lon: IntArray): Double {
        val f = LocalFrame(lat[0] / 1e6, lon[0] / 1e6)
        var s = 0.0
        for (i in 1 until lat.size) s += hypot(f.eastE6(lon[i]) - f.eastE6(lon[i - 1]), f.northE6(lat[i]) - f.northE6(lat[i - 1]))
        return s
    }

    // ---- On the car's road ----

    /**
     * The nearest jam on the road ahead of the car in [r] (the road map's picture of the road round the car), or null.
     * Along the drawn road (~150 m) the queue's line must run with it; beyond, on the main roads NDW covers, the
     * queue's tail must lie about straight ahead and the queue run the car's way.
     */
    fun ahead(jams: List<Jam>, r: RoadAhead.Result): JamAhead? {
        if (jams.isEmpty() || r.originLat.isNaN()) return null
        val f = LocalFrame(r.originLat, r.originLon)
        val th = Math.toRadians(r.headingDeg)
        val sn = sin(th); val cs = cos(th)
        val shift = r.carOffsetM
        // Car frame as RoadAhead draws it: x = the car's left, y negative = ahead.
        fun cx(e: Double, n: Double) = -e * cs + n * sn + shift
        fun cy(e: Double, n: Double) = -(e * sn + n * cs)
        val dLat = (AHEAD_MAX_M + 2000) / LocalFrame.M_PER_DEG * 1e6
        val dLon = dLat / cos(Math.toRadians(r.originLat))
        val la = r.originLat * 1e6; val lo = r.originLon * 1e6

        // The drawn road ahead: from the car outwards, with the distance along it.
        val path = r.centre.subList(r.carIndex.coerceIn(0, r.centre.size - 1), r.centre.size)
        val along = FloatArray(path.size)
        for (i in 1 until path.size) along[i] = along[i - 1] + hypot(path[i].x - path[i - 1].x, path[i].y - path[i - 1].y)
        val pathEnd = along.lastOrNull() ?: 0f
        val bigRoad = r.roadClass <= 3 || r.link   // motorway .. secondary: what NDW reports on

        var best: JamAhead? = null
        for (j in jams) {
            if (j.maxLat < la - dLat || j.minLat > la + dLat || j.maxLon < lo - dLon || j.minLon > lo + dLon) continue
            val n = j.latE6.size
            val xs = DoubleArray(n); val ys = DoubleArray(n)
            for (i in 0 until n) {
                val e = f.eastE6(j.lonE6[i]); val no = f.northE6(j.latE6[i])
                xs[i] = cx(e, no); ys[i] = cy(e, no)
            }
            var found: JamAhead? = null
            // 1. On the drawn road: the stretch of it the queue runs along.
            if (path.size >= 2) {
                var from = Float.NaN; var to = Float.NaN
                // Every few metres along it (a straight road has points only at its ends).
                var seg = 1
                var at = 0f
                while (at <= pathEnd) {
                    while (seg < path.size - 1 && along[seg] < at) seg++
                    val dx = (path[seg].x - path[seg - 1].x).toDouble(); val dy = (path[seg].y - path[seg - 1].y).toDouble()
                    val (px, py) = pointAt(path, along, at)
                    if (near(xs, ys, px, py, dx, dy) != null) { if (from.isNaN()) from = at; to = at }
                    else if (!from.isNaN()) break
                    at += SAMPLE_M
                }
                if (!from.isNaN()) {
                    // How much is left of it from where it starts on the road (the car's spot when it is in it).
                    val at = if (from <= 1f) 0f else from
                    val (px, py) = if (at == 0f) path[0].x.toDouble() to path[0].y.toDouble() else pointAt(path, along, at)
                    val lengthLeft = max(1.0, lineLen(xs, ys) - alongLine(xs, ys, px, py))
                    found = JamAhead(at, lengthLeft.toInt(), j.delayS, j.kind, from, min(to, pathEnd))
                }
            }
            // 2. Further on, along a main road: the tail about straight ahead, the queue running the car's way.
            if (found == null && bigRoad) {
                val tx = xs[0]; val ty = ys[0]
                val dist = -ty
                if (dist > pathEnd && dist <= AHEAD_MAX_M && abs(tx) <= max(CONE_MIN_M, CONE * dist)) {
                    val k = 1.coerceAtMost(n - 1)
                    val dx = xs[k] - xs[0]; val dy = ys[k] - ys[0]
                    val l = hypot(dx, dy)
                    if (l > 0 && -dy / l >= cos(Math.toRadians(45.0)))
                        found = JamAhead(hypot(tx, ty).toFloat(), j.lengthM, j.delayS, j.kind, Float.NaN, Float.NaN)
                }
            }
            if (found != null && (best == null || found.aheadM < best.aheadM)) best = found
        }
        return best
    }

    /** Distance from (x, y) to the nearest stretch of the line running the way ([dx], [dy]), or null when none is near. */
    private fun near(xs: DoubleArray, ys: DoubleArray, x: Double, y: Double, dx: Double, dy: Double): Double? {
        val dl = hypot(dx, dy)
        if (dl < 1e-6) return null
        var best: Double? = null
        val minCos = cos(Math.toRadians(SAME_WAY_DEG))
        for (i in 1 until xs.size) {
            val vx = xs[i] - xs[i - 1]; val vy = ys[i] - ys[i - 1]
            val l2 = vx * vx + vy * vy
            if (l2 < 1e-6) continue
            if ((vx * dx + vy * dy) / (Math.sqrt(l2) * dl) < minCos) continue
            val raw = ((x - xs[i - 1]) * vx + (y - ys[i - 1]) * vy) / l2
            // Not before the queue's tail or past its head (the sideways tolerance is not a lengthways one).
            val slack = END_SLACK_M / Math.sqrt(l2)
            if ((i == 1 && raw < -slack) || (i == xs.size - 1 && raw > 1 + slack)) continue
            val t = raw.coerceIn(0.0, 1.0)
            val d = hypot(x - xs[i - 1] - vx * t, y - ys[i - 1] - vy * t)
            if (d <= ON_ROAD_M && (best == null || d < best)) best = d
        }
        return best
    }

    /** How far along the line (from its tail) the point nearest (x, y) is. */
    private fun alongLine(xs: DoubleArray, ys: DoubleArray, x: Double, y: Double): Double {
        var best = Double.MAX_VALUE; var at = 0.0; var s = 0.0
        for (i in 1 until xs.size) {
            val vx = xs[i] - xs[i - 1]; val vy = ys[i] - ys[i - 1]
            val l2 = vx * vx + vy * vy
            val t = if (l2 < 1e-9) 0.0 else (((x - xs[i - 1]) * vx + (y - ys[i - 1]) * vy) / l2).coerceIn(0.0, 1.0)
            val d = hypot(x - xs[i - 1] - vx * t, y - ys[i - 1] - vy * t)
            if (d < best) { best = d; at = s + Math.sqrt(l2) * t }
            s += Math.sqrt(l2)
        }
        return at
    }

    private fun lineLen(xs: DoubleArray, ys: DoubleArray): Double {
        var s = 0.0
        for (i in 1 until xs.size) s += hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        return s
    }

    private fun pointAt(path: List<RoadAhead.Pt>, along: FloatArray, s: Float): Pair<Double, Double> {
        for (i in 1 until path.size) if (along[i] >= s) {
            val seg = along[i] - along[i - 1]
            val t = if (seg <= 0f) 0f else (s - along[i - 1]) / seg
            return (path[i - 1].x + (path[i].x - path[i - 1].x) * t).toDouble() to (path[i - 1].y + (path[i].y - path[i - 1].y) * t).toDouble()
        }
        return path.last().x.toDouble() to path.last().y.toDouble()
    }

    /** "2.4 km" / "800 m" (Dutch: "2,4 km"), rounded calmly. */
    fun distance(m: Float, dutch: Boolean): String = when {
        m < 1000f -> "${(Math.round(m / 100f) * 100).coerceAtLeast(100)} m"
        m < 10_000f -> String.format(if (dutch) java.util.Locale("nl") else java.util.Locale.UK, "%.1f km", m / 1000f)
        else -> "${Math.round(m / 1000f)} km"
    }
}
