package com.daand.drivemusic.traffic

import com.daand.drivemusic.RustEngine
import com.daand.drivemusic.roads.Garage
import com.daand.drivemusic.roads.LocalFrame
import com.daand.drivemusic.roads.MapMatcher
import com.daand.drivemusic.roads.RoadAhead
import com.daand.drivemusic.roads.TestScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Locale
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/**
 * The traffic logic in Rust against Kotlin's: the same input to both ([RustTraffic]). Robolectric for the real org.json.
 */
@RunWith(RobolectricTestRunner::class)
class RustTrafficTest {
    companion object {
        /** A library loads into one class loader only, and the other Rust tests have the plain one: load a copy of the file. */
        @JvmStatic @BeforeClass fun load() {
            val copy = File.createTempFile("bijrijder-traffic", ".so").apply { deleteOnExit() }
            File(System.getProperty("bijrijder.library")!!).copyTo(copy, overwrite = true)
            System.load(copy.path)
        }
    }

    private val random = Random(22)
    private val beside = RustTraffic(true)
    private val now = java.time.Instant.parse("2026-12-08T15:00:00Z").toEpochMilli()

    private fun <T> pick(vararg of: T): T = of[random.nextInt(of.size)]

    private fun same(input: () -> String) {
        val line = beside.line()!!
        assertTrue("$line for ${input()}", line.endsWith(", 0 differ"))
    }

    // ---- Queues ----

    private fun record(body: String, type: String = "AbnormalTraffic", p: String = "sit:") =
        "<${p}situationRecord xsi:type=\"$p$type\" id=\"x\" version=\"1\">$body</${p}situationRecord>"

    private fun queue(line: String, kind: String = "stationaryTraffic", delay: String = "822.0", length: String? = "2800", end: String? = null) = record(
        (end?.let { "<com:overallEndTime>$it</com:overallEndTime>" } ?: "") + "<sit:delayTimeValue>$delay</sit:delayTimeValue>" +
            "<loc:posList>$line</loc:posList><sit:abnormalTrafficType>$kind</sit:abnormalTrafficType>" +
            (length?.let { "<sit:queueLength>$it</sit:queueLength>" } ?: ""))

    private fun feed(records: List<String>) = "<?xml version=\"1.0\"?><d2:payload><sit:situation>${records.joinToString("\n")}</sit:situation></d2:payload>"

    private fun coordinate(base: Double): String = when (random.nextInt(150)) {
        0 -> pick("NaN", "Infinity", "-Infinity", "nan", "inf", "abc", "", "1e400", "-0.0", "+", ".", "5.")
        1 -> pick("4346.967296", "-4242.967296", "1e19", "9.3e18", "54.5000000", "54.5000005", "49.9999995", "2.4999995", "8.0000005")
        2 -> "%.6fd".format(Locale.ROOT, base)
        3 -> "+%.5f".format(Locale.ROOT, base)
        4 -> pick(" ", "\u000b", "\u00a0", "\u001c", "\u0085", "\u2028", "\u0001") + base
        5 -> base.toString() + pick("e0", "E+0", "f", "F", "D", "e", "e+", "..", "\u0001", "\u00a0")
        else -> "%.6f".format(Locale.ROOT, base + random.nextDouble() * 0.01)
    }

    private fun endTime() = pick(
        "2026-12-08T10:00:00Z", "2026-12-08T16:00:00Z", "2026-12-08T15:00:00Z", "2026-12-08T14:59:59.999999999Z",
        "2026-12-08T14:00:00.5+01:00", "2026-12-08T16:00:00-02:30:15", "2026-12-08t10:00:00z", "2026-12-07T24:00:00Z",
        "2026-12-07T24:00:01Z", "2016-12-31T23:59:60Z", "2016-12-31T22:59:60Z", "2025-02-29T00:00:00Z", "2024-02-29T00:00:00Z",
        "2026-13-01T00:00:00Z", "2026-12-08T10:00Z", "2026-12-08T10:00:00", "2026-12-08T10:00:00.Z", "2026-12-08T10:00:00.1234567890Z",
        "+10000-01-01T00:00:00Z", "-0001-01-01T00:00:00Z", "+2026-01-01T00:00:00Z", "10000-01-01T00:00:00Z", "-10000-01-01T00:00:00Z",
        "+1000000000-12-31T23:59:59Z", "+9999999999-01-01T00:00:00Z", "-999999999-01-01T00:00:00Z", "-0000-01-01T00:00:00Z",
        "2026-12-08T10:00:00+18:00", "2026-12-08T10:00:00+18:00:01", "2026-12-08T10:00:00+01", "2026-12-08T10:00:00+0100",
        "2026-12-08T10:00:00+01:60", "soon", "",
    )

    private fun amount() = pick("822.0", "0", "60", ".5", "5.", ".", "1.2.3", "99999999999", "1e3", "-4", " 7 ", "7 8", "")

    private fun randomRecord(): String {
        val points = (0 until pick(0, 1, 2, 2, 2, 2, 2, 3, 3, 3, 8, 8)).flatMap { listOf(coordinate(52.0), coordinate(5.0)) }.toMutableList()
        if (random.nextInt(8) == 0) points.add(coordinate(52.0))
        val gap = pick(" ", " ", " ", " ", " ", " ", " ", " ", "  ", "\n", "\t", "\u000b", "\u00a0")
        val p = pick("sit:", "sit:", "", "a_1:", "é:", ":", "a:b:")
        val parts = mutableListOf(
            "<loc:posList${pick("", " srsDimension=\"2\"", "Extra")}>${points.joinToString(gap)}</loc:posList>",
            "<${p}abnormalTrafficType>${pick("stationaryTraffic", "queuingTraffic", "slowTraffic", " queuingTraffic\n", "queuing Traffic", "")}</${p}abnormalTrafficType>",
        )
        if (random.nextBoolean()) parts.add("<com:overallEndTime>${endTime()}</com:overallEndTime>")
        if (random.nextBoolean()) parts.add("<sit:delayTimeValue>${amount()}</sit:delayTimeValue>")
        if (random.nextBoolean()) parts.add("<sit:queueLength>${amount()}</sit:queueLength>")
        parts.shuffle(random)
        if (random.nextInt(8) == 0) parts.add(pick(*parts.toTypedArray()))
        if (random.nextInt(10) == 0) parts.removeAt(0)
        return record(parts.joinToString(""), pick("AbnormalTraffic", "AbnormalTraffic", "AbnormalTraffic", "AbnormalTraffic", "Accident", "AbnormalTrafficX"), p)
    }

    private fun mutated(text: String): ByteArray {
        var b = text.toByteArray()
        repeat(pick(0, 0, 0, 0, 0, 0, 1, 1, 2, 6)) {
            if (b.isEmpty()) return b
            val at = random.nextInt(b.size); val to = minOf(b.size, at + 1 + random.nextInt(pick(4, 40, 300)))
            b = when (random.nextInt(6)) {
                0 -> b.copyOf(at)
                1 -> b.copyOf(at) + b.copyOfRange(to, b.size)
                2 -> b.copyOf(to) + b.copyOfRange(at, b.size)
                3 -> b.copyOf().also { it[at] = random.nextInt(256).toByte() }
                4 -> b.copyOf(at) + pick("<", ">", "/>", "\"", " ", "</sit:situationRecord>", "<situationRecord", " type=\"AbnormalTraffic\"", "é", "\u00a0",
                    "_", "x", ":", "<posList>", "<a:overallEndTime>", "\u000b").toByteArray() + b.copyOfRange(at, b.size)
                else -> b.copyOf(at) + b.copyOfRange(at, to) + b.copyOfRange(at, b.size)
            }
        }
        return b
    }

    @Test fun theFilesAreReadTheSame() {
        var jams = 0; var ended = 0; var none = 0
        fun both(file: ByteArray) {
            val text = String(file, Charsets.UTF_8)
            val list = TrafficJams.parse(text, now)
            jams += list.size
            ended += TrafficJams.parse(text, Long.MIN_VALUE).size - list.size
            if (list.isEmpty()) none++
            beside.list(file, now, list)
            same { text }
        }
        val good = "52.0 5.0 52.001 5.0"
        for (t in listOf("", "<", feed(listOf(queue("52.0 5.0"))), feed(listOf(queue("10.0 5.0 10.1 5.1"))), feed(listOf(queue("$good abc"))),
            feed(listOf(queue(good), queue(good, "slowTraffic", "60", null), queue(good, end = "2026-12-08T10:00:00Z"), record("<loc:posList>$good</loc:posList>", "Accident"))),
            "<situationRecord type=\"AbnormalTraffic\"/>" + queue(good), "<situationRecord <x type=\"a:AbnormalTraffic\"><posList>$good<</situationRecord>")) both(t.toByteArray())
        repeat(6000) { both(mutated(feed(List(pick(0, 1, 2, 2, 3, 3, 4)) { randomRecord() }))) }
        repeat(500) { both(ByteArray(random.nextInt(200)).also(random::nextBytes)) }
        assertTrue("$jams jams, $ended ended, $none empty", jams > 1500 && ended > 250 && none > 500)
    }

    // ---- The jam ahead ----

    private fun road(centre: List<RoadAhead.Pt>, carIndex: Int, roadClass: Int, link: Boolean, offset: Float, heading: Double, lat: Double, lon: Double) =
        RoadAhead.Result(centre = centre, carIndex = carIndex, roadClass = roadClass, link = link, roundabout = false, bridge = false, tunnel = false,
            oneway = false, lanesTotal = 2, lanesPerDirection = 1, laneWidthM = 3f, widthM = 6f, carOffsetM = offset, maxSpeedKmh = 80,
            headingDeg = heading, sideRoads = emptyList(), originLat = lat, originLon = lon)

    private fun randomRoad(): RoadAhead.Result {
        var x = 0f; var y = 40f; var bend = 0.0
        val centre = List(pick(1, 2, 3, 12, 30)) {
            val p = RoadAhead.Pt(x, y)
            val step = pick(0.0, 3.0, 10.0, 25.0, 100.0)
            bend += (random.nextDouble() - 0.5) * pick(0.0, 0.2, 1.0)
            x += (step * sin(bend)).toFloat(); y -= (step * cos(bend)).toFloat()
            p
        }
        val odd = if (random.nextInt(20) == 0) random.nextInt(4) else -1
        return road(centre, pick(0, 1, centre.size / 2, centre.size - 1, -3, centre.size + 3), random.nextInt(8), random.nextInt(5) == 0,
            if (odd == 0) Float.NaN else (random.nextFloat() - 0.5f) * 8f, if (odd == 1) Double.NaN else random.nextDouble() * 360,
            if (odd == 2) Double.NaN else 50.5 + random.nextDouble() * 3, if (odd == 3) Double.NaN else 3.5 + random.nextDouble() * 3)
    }

    /** A queue laid near the road [r], by the car's own frame: along it or far on, either way round. */
    private fun jamNear(r: RoadAhead.Result): String {
        val f = LocalFrame(r.originLat.takeIf { !it.isNaN() } ?: 52.0, r.originLon.takeIf { !it.isNaN() } ?: 5.0)
        val th = Math.toRadians(r.headingDeg.takeIf { !it.isNaN() } ?: 0.0)
        val side = pick(0.0, 4.0, -4.0, 20.0, 30.0, 200.0) + random.nextDouble()
        var car = if (random.nextBoolean()) {
            val from = random.nextInt(r.centre.size)
            r.centre.drop(from).take(2 + random.nextInt(6)).map { it.x + side to it.y.toDouble() }
        } else {
            val y = -pick(-100.0, 0.0, 60.0, 200.0, 900.0, 4000.0, 9900.0, 11_000.0) - random.nextDouble() * 50
            listOf(side to y, side + pick(0.0, 0.0, 40.0, 500.0) to y - pick(100.0, 20.0, -100.0, 0.0))
        }
        if (car.size < 2) car = car + (car[0].first to car[0].second - 40)
        if (random.nextInt(5) == 0) car = car.reversed()
        val line = car.joinToString(" ") { (x, y) ->
            val a = x - (r.carOffsetM.takeIf { !it.isNaN() } ?: 0f); val b = -y
            "%.6f %.6f".format(Locale.ROOT, f.lat(a * sin(th) + b * cos(th)), f.lon(-a * cos(th) + b * sin(th)))
        }
        return queue(line, length = pick(null, "150", "2800"), delay = pick("0", "90.9"))
    }

    @Test fun theJamAheadIsTheSame() {
        var on = 0; var beyond = 0; var inIt = 0; var none = 0
        fun both(records: List<String>, r: RoadAhead.Result) {
            val file = feed(records).toByteArray()
            val list = TrafficJams.parse(String(file), now)
            beside.list(file, now, list)
            val k = TrafficJams.ahead(list, r)
            when { k == null -> none++; k.inJam -> inIt++; k.fromM.isNaN() -> beyond++; else -> on++ }
            beside.look(list, r, k)
            same { "${r.centre.map { it.x to it.y }} car ${r.carIndex} class ${r.roadClass} link ${r.link} offset ${r.carOffsetM} " +
                "heading ${r.headingDeg} at ${r.originLat} ${r.originLon}: ${records.joinToString("")}" }
        }
        // The test scene's road, as the map sees it.
        repeat(600) {
            val east = random.nextBoolean()
            val bearing = if (east) 90.0 else 270.0
            val m = MapMatcher(TestScene.pack).update(TestScene.fix(-390.0 + random.nextInt(380), 0.0, bearing)) ?: return@repeat
            val r = RoadAhead.compute(TestScene.pack, m, bearing)
            both(List(1 + random.nextInt(3)) { jamNear(r) }, r)
        }
        repeat(4000) {
            val r = randomRoad()
            both(List(random.nextInt(5)) { jamNear(r) }, r)
        }
        assertTrue("$on on the road, $inIt in it, $beyond beyond, $none none", on > 300 && inIt > 300 && beyond > 100 && none > 1000)
        // No road drawn (Kotlin never looks then): nothing, and no crash.
        assertEquals(0, RustEngine.trafficAhead(doubleArrayOf(52.0, 5.0, 0.0, 0.0, 0.0, 2.0, 0.0), FloatArray(0)).size)
    }

    // ---- Garages ----

    private fun value(depth: Int = 0): String = when (random.nextInt(if (depth > 2) 4 else 6)) {
        0 -> pick("true", "false", "TRUE", "null", "NULL", "\"true\"", "'False'", "\"yes\"", "tru", "")
        1 -> pick("0", "11", "335", "-5", "012", "08", "0x1F", "0X", "+7", "0-5", "0+5", "2147483648", "4294967297", "9223372036854775807",
            "9223372036854775808", "-9223372036854775808", "11.9", "1e3", "1e400", "NaN", "Infinity", "-Infinity", "1796818560", "5d", "1_000")
        2 -> "\"" + pick("11", " 12.7 ", "4294967297", "NaN", "Infinity", "0x10", "1e400", "5f", "", "a\\nb", "\\u0031\\u0031", "\\u+031", "\\u12", "\\q", "é") + "\""
        3 -> pick("unquoted", "'single'", "\"a\"", "// c\n1", "/* c */ 2", "# c\n3", "/", "/*")
        4 -> (0 until random.nextInt(3)).joinToString(pick(",", ";", ",,"), "[", pick("]", ",]", "")) { value(depth + 1) }
        else -> (0 until random.nextInt(3)).joinToString(pick(",", ";"), "{", "}") { "\"k\":" + value(depth + 1) }
    }

    private fun randomAnswer(): String {
        // Mostly a clean answer, so that plenty are read; else anything.
        val wild = pick(0, 0, 4, 1)
        fun value(of: String) = if (random.nextInt(6) < wild) value() else of
        fun field(name: String, v: String) = pick("\"$name\"", "\"$name\"", "'$name'", name) + pick(":", ":", ":", "=", "=>", " : ", "/*x*/:") + v
        val status = mutableListOf(
            field("open", value(pick("true", "false"))), field("full", value(pick("true", "false"))),
            field("parkingCapacity", value(pick("335", "0"))), field("vacantSpaces", value(pick("11", "0", "900", "-3"))),
            field("lastUpdated", value(pick("1796818560", "1"))),
        )
        status.shuffle(random)
        repeat(pick(0, 0, 0, 0, 0, 0, 0, 1, 2)) { status.removeAt(0) }
        if (random.nextInt(8) == 0) status.add(field(pick("open", "vacantSpaces", "lastUpdated"), value()))
        if (random.nextInt(8) == 0) status.add(field("other", value()))
        val object_ = status.joinToString(pick(",", ",", ";", ", "), "{", pick("}", "}", "}", "}", "}", "}", "}", "}", ",}", ""))
        val inner = "{" + field("facilityActualStatus", pick(object_, object_, object_, object_, object_, object_, object_, object_, object_, "null", "[$object_]")) + pick("", ",\"name\":\"Forum\"") + "}"
        return pick("", "\ufeff", " ", "/* */", "#x\n") + "{" + field("parkingFacilityDynamicInformation", inner) + "}" + pick("", "", " trailing", "}", "<")
    }

    @Test fun theGaragesAnswerIsReadTheSame() {
        var read = 0; var refused = 0
        fun both(bytes: ByteArray) {
            val text = String(bytes, Charsets.UTF_8)
            val k = GarageFeed.parse(text)
            if (k == null) refused++ else read++
            beside.answer(bytes, k)
            same { text }
        }
        for (t in listOf("", "<html>busy</html>", "{\"parkingFacilityDynamicInformation\":{\"facilityActualStatus\":{\"open\":true}}}",
            "[".repeat(100), "{a:".repeat(100), "{\"a\":" + "[".repeat(60_000))) both(t.toByteArray())
        repeat(8000) { both(mutated(randomAnswer())) }
        repeat(500) { both(ByteArray(random.nextInt(200)).also(random::nextBytes)) }
        assertTrue("$read read, $refused refused", read > 2000 && refused > 2000)
    }

    @Test fun theSameGarageIsPicked() {
        var shown = 0; var nothing = 0
        repeat(3000) {
            val nowMs = 1_000_000L; val nowS = 1_796_818_560L
            val got = List(random.nextInt(4)) {
                if (random.nextInt(3) == 0) null else GarageFeed.Got(GarageFeed.Live(true, false, 100, 40,
                    pick(nowS, nowS - GarageFeed.OLD_DATA_S, nowS - GarageFeed.OLD_DATA_S - 1, nowS + 100, 0L, Long.MIN_VALUE, Long.MAX_VALUE)),
                    pick(nowMs, nowMs - GarageFeed.STALE_MS, nowMs - GarageFeed.STALE_MS - 1, 0L))
            }
            val near = got.indices.map { Garage("$it", 0, 0, 100, "g$it") to it.toDouble() }
            val k = GarageNear.pick(near) { got[it.toInt()]?.fresh(nowMs, nowS) }
            if (k == null) nothing++ else shown++
            beside.pick(got, nowMs, nowS, k)
            same { got.map { g -> g?.let { "${it.atMs} ${it.live.updatedS}" } }.toString() }
        }
        assertTrue("$shown shown, $nothing none", shown > 500 && nothing > 500)
    }

    @Test fun aDifferenceIsNoticed() {
        val file = feed(listOf(queue("52.0 5.0 52.001 5.0"))).toByteArray()
        val list = TrafficJams.parse(String(file), now)
        beside.list(file, now, emptyList())
        val r = road(listOf(RoadAhead.Pt(0f, 0f), RoadAhead.Pt(0f, -150f)), 0, 2, false, 0f, 0.0, 51.999, 5.0)
        beside.list(file, now, list)
        beside.look(list, r, null)
        beside.answer("{}".toByteArray(), GarageFeed.Live(true, false, 1, 1, 1))
        assertEquals("ENGINE: traffic compared, 3 lists and 1 looks, 3 differ (garage answer 1x, jam ahead 1x, jam list 1x)", beside.line())
        assertNull("counted afresh", beside.line())
        // Queues Rust doesn't hold are not compared.
        beside.look(emptyList(), r, null)
        assertNull(beside.line())
        RustTraffic(false).let { it.list(file, now, list); assertNull("no engine", it.line()) }
    }
}
