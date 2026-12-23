package com.daand.drivemusic.obd

import com.daand.drivemusic.FakeElm
import com.daand.drivemusic.HostileAdapterTest
import com.daand.drivemusic.roads.RoadEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.IOException
import kotlin.random.Random

/**
 * The car reading in Rust against the one in Kotlin, the way the app compares them on the road ([CarCompared]): a car that answers
 * like the ASX, adapters that garble it or talk nonsense, and whole drives. (Plain JUnit: see RustRoadsTest.)
 */
class RustCarTest {
    companion object {
        @JvmStatic @BeforeClass fun load() = System.load(System.getProperty("bijrijder.library")!!)
    }

    /** Answers like the ASX behind a Vgate adapter; [trouble]: how often (in 100) an answer comes out wrong. */
    private class Asx(private val rnd: Random, private val trouble: Int = 0) : ObdLink {
        private val supported = Pids.ALL.map { it.pid }.filter { rnd.nextInt(10) < 9 }.toSet() + listOf(0x01, 0x0C, 0x0D, 0x20, 0x40, 0x51, 0x60, 0x80, 0xA0, 0x1C, 0x9D) -
            (if (rnd.nextBoolean()) setOf(0x42) else emptySet())
        private val codes = List(rnd.nextInt(4)) { rnd.nextInt(0x3FFF) }
        private val combines = rnd.nextInt(5) > 0
        private var headers = false
        private var listens = 0

        private fun hex(b: List<Int>) = b.joinToString("") { "%02X".format(it) }
        private fun answer(from: Int, b: List<Int>): String {
            // One CAN frame, or several with a length and "0:", "1:" in front; with headers on, as they went over the wire.
            if (headers) {
                val id = "%03X".format(from)
                if (b.size <= 7) return "$id%02X".format(b.size) + hex(b) + "\r\r"
                return (listOf("${id}1%03X".format(b.size) + hex(b.take(6))) +
                    b.drop(6).chunked(7).mapIndexed { i, f -> "${id}2%X".format((i + 1) % 16) + hex(f) }).joinToString("\r") + "\r\r"
            }
            if (b.size <= 7) return hex(b) + "\r\r"
            return (listOf("%03X".format(b.size), "0:" + hex(b.take(6))) + b.drop(6).chunked(7).mapIndexed { i, f -> "%X:".format((i + 1) % 16) + hex(f + List(7 - f.size) { 0 }) })
                .joinToString("\r") + "\r\r"
        }
        private fun data(pid: Int): List<Int> = when {
            pid == 0x01 -> listOf((if (codes.isEmpty()) 0 else 0x80) + codes.size, rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))
            pid % 0x20 == 0 -> (0 until 4).map { b -> (0 until 8).sumOf { bit -> if (pid + b * 8 + bit + 1 in supported) 0x80 shr bit else 0 } }
            pid == 0x0C -> listOf(rnd.nextInt(0x40), rnd.nextInt(256))
            pid == 0x51 -> listOf(1)
            else -> List(Pids.lengthOf(pid) ?: 1) { rnd.nextInt(256) }
        }
        private fun truth(cmd: String): String {
            fun n(at: Int) = cmd.substring(at, at + 2).toInt(16)
            fun list(first: Int) = answer(0x7E8, listOf(first, codes.size) + codes.flatMap { listOf(it shr 8, it and 0xFF) })
            when {
                cmd == "ATZ" -> { headers = false; return "\r\rELM327 v2.3\r\r" }
                cmd == "ATDP" -> return "AUTO, ISO 15765-4 (CAN 11/500)\r\r"
                cmd == "ATRV" -> return "1${rnd.nextInt(1, 5)}.${rnd.nextInt(10)}V\r\r"
                cmd == "ATH1" -> headers = true
                cmd == "ATH0" -> headers = false
                cmd.startsWith("ATCRA") -> listens = cmd.drop(5).toInt(16)
                cmd == "ATAR" -> listens = 0
            }
            return when {
                cmd.startsWith("AT") -> "OK\r\r"
                cmd == "0902" -> answer(0x7E8, listOf(0x49, 0x02, 0x01) + List(17) { 'A'.code + rnd.nextInt(8) })
                cmd == "0621" -> answer(0x7E8, listOf(0x46, 0x21, 0x81, 0x0B, 0, rnd.nextInt(256), 0, 0, 0, 0xFF))
                cmd == "03" -> list(0x43)
                cmd == "07" -> list(0x47)
                cmd == "0A" -> list(0x4A)
                cmd == "020200" -> answer(0x7E8, listOf(0x42, 0x02, 0) + (codes.firstOrNull() ?: 0).let { listOf(it shr 8, it and 0xFF) })
                cmd.startsWith("02") -> answer(0x7E8, listOf(0x42, n(2), 0) + data(n(2)))
                cmd.startsWith("21") && listens != 0 && rnd.nextInt(8) > 0 -> answer(listens, listOf(0x61, n(2)) + List(rnd.nextInt(3, 12)) { rnd.nextInt(256) })
                cmd.startsWith("01") -> {
                    val pids = cmd.drop(2).chunked(2).map { it.toInt(16) }.filter { it % 0x20 == 0 || it in supported }
                    if (pids.isEmpty() || (cmd.length > 4 && !combines)) "NO DATA\r\r" else (if (cmd == "0100") "SEARCHING...\r" else "") +
                        answer(0x7E8, listOf(0x41) + pids.flatMap { listOf(it) + data(it) })
                }
                else -> "NO DATA\r\r"
            }
        }
        override fun send(cmd: String, timeoutMs: Long): String {
            require(ReadOnly.allowed(cmd)) { "refused" }
            val a = truth(cmd)
            if (rnd.nextInt(100) >= trouble) return a
            return when (rnd.nextInt(9)) {
                0 -> "NO DATA\r\r"
                1 -> a.take(rnd.nextInt(a.length + 1))
                2 -> a.replaceRange(rnd.nextInt(a.length).let { it..it }, "%X".format(rnd.nextInt(16)))
                3 -> a.lines().joinToString(" ")
                4 -> a.chunked(2).joinToString(" ").lowercase()
                5 -> a.split('\r').shuffled(rnd).joinToString("\r")
                6 -> a + a
                7 -> "STOPPED\r\r"
                else -> throw if (rnd.nextInt(4) == 0) InterruptedException() else IOException("dropped")
            }
        }
        override fun close() {}
    }

    /** What the app does on the road, in some order. Which of it was reached is counted, so that nothing passes by not happening. */
    private fun use(link: ObdLink, rnd: Random, seen: MutableMap<String, Int>): String {
        fun saw(what: String, yes: Boolean) { if (yes) seen.merge(what, 1, Int::plus) }
        val gears = GearCoach(); val stored = CodeTracker(); val pending = CodeTracker()
        val told = listOf("P0420", CarAlerts.MIL, CarAlerts.pendingKey("P0171")).filter { rnd.nextInt(4) == 0 }.toSet()
        val alerts = CarAlerts(30, told, stored, pending); val trip = Trip()
        var clock = 0L
        val compared = CarCompared(30, told, stored, pending, gears)
        val session = ObdSession(link, 1.6, now = { clock += rnd.nextInt(700); clock }, rust = compared)
        /** (A question that failed ends the round, as in the app.) */
        fun <T> now(what: () -> T): T? = try { what() } catch (e: IOException) { saw("failures", true); null } catch (e: InterruptedException) { saw("stops", true); null }
        try {
            if (now { session.startCore() ?: "" } != "") return compared.line()!!
            saw("connected", true); saw("combined questions", session.batching); saw("chassis numbers", session.vin != null)
            var last: CarSnapshot? = null
            for (i in 0 until 8) {
                val s = now { session.read(last, i % 3 == 0, i % 6 == 0) }?.let { it.copy(at = i * 5_000L) }
                saw("readings", s != null); saw("fault codes", s?.codes.orEmpty().isNotEmpty()); saw("fuel use", (s?.litresPerHour ?: 0.0) > 0)
                saw("rubbish kept out", s != null && s.extra.size < 5)
                if (s != null) {
                    last = s
                    trip.add(s); gears.add(s, true)
                    val said = alerts.check(s)
                    saw("alerts", said.isNotEmpty())
                    compared.reading(s, said, alerts, trip, gears)
                }
                if (i == 0) { now { session.startExtras() }; saw("fuel types", session.fuel != null) }
                saw("freeze frames", now { session.readFreezeIfDue() } == true)
                when (rnd.nextInt(5)) {
                    0 -> saw("quick answers", now { session.readQuick() }.orEmpty().isNotEmpty())
                    1 -> now { session.resetAdapter() }
                    2 -> now { saw("catalysts", session.recheckCatalyst() != null) }
                    3 -> { val steering = rnd.nextBoolean()
                        now { session.readBurst(System.currentTimeMillis() + 451, { rnd.nextInt(3) == 0 }, !steering || rnd.nextBoolean(), ObdSession.Extras(
                            0x10.takeIf { steering }, listOf(0xAD, 0xBF).filter { rnd.nextBoolean() }, listOf(0x71).filter { rnd.nextBoolean() },
                            onSteering = { saw("steering", true) }, onCluster = { saw("cluster", true) })) { saw("doors", it.isNotEmpty()) } } }
                    else -> now { session.adapterVolts() }
                }
            }
            return compared.line()!!
        } finally { compared.close(); Thread.interrupted() }
    }

    private fun manySessions(what: String, n: Int, link: (Random) -> ObdLink, vararg must: String) {
        val seen = sortedMapOf<String, Int>()
        val wrong = (1..n).mapNotNull { seed -> use(link(Random(seed)), Random(seed + 1_000_000), seen).takeIf { "0 differ" !in it || "stopped" in it }?.let { "$seed: $it" } }
        println("RUSTCAR $what: $n sessions, ${wrong.size} differ; seen $seen")
        assertEquals("the two differ with $what", emptyList<String>(), wrong.take(8))
        for (m in must) assertTrue("$what: never saw $m", (seen[m] ?: 0) > 0)
    }

    @Test fun aCarThatAnswers() = manySessions("a car that answers", 1_500, { Asx(it) }, "combined questions", "chassis numbers", "readings", "fault codes",
        "fuel use", "alerts", "fuel types", "freeze frames", "quick answers", "catalysts", "steering", "cluster", "doors")
    @Test fun aPoorAdapter() = manySessions("a poor adapter", 3_000, { Asx(it, 5) }, "failures", "stops", "readings", "freeze frames")
    @Test fun aBadAdapter() = manySessions("a bad adapter", 3_000, { Asx(it, 40) }, "failures", "stops", "readings")
    @Test fun aHostileAdapter() = manySessions("a hostile adapter", 3_000, { HostileAdapterTest.Hostile(it) }, "failures", "readings", "rubbish kept out")
    @Test fun theOldFakeAdapter() = manySessions("the plain fake adapter", 20, { FakeElm(FakeElm.ASX) }, "readings", "fault codes")

    /** The lines for the drive log, but for the names of values, which only Kotlin has. */
    @Test fun theLogSaysTheSame() {
        var lines = 0
        for (seed in 1..400) {
            val kotlin = ArrayList<String>(); val rust = ArrayList<String>()
            fun line(link: ObdLink) = object : RustCar.Line {
                override fun send(cmd: String, timeoutMs: Long) = link.send(cmd, timeoutMs)
                override fun now() = 0L
                override fun heard() {}
                override fun log(line: String) { rust += line }
                override fun got(from: Int, blocks: ByteArray) {}
                override fun more(ms: Long) = false
            }
            val session = ObdSession(Asx(Random(seed)), log = { kotlin += it }, now = { 0L })
            RustCar(1.6).use { car ->
                val l = line(Asx(Random(seed)))
                assertEquals(session.startCore() == null, car.start(l))
                session.startExtras(); car.extras(l)
                session.read(null, full = true, readCodes = true); car.read(l, null, full = true, readCodes = true, at = 0)
                session.readFreezeIfDue(); car.freezeIfDue(l)
            }
            fun List<String>.known() = map { if ("implausible" in it) "implausible" + it.substringAfter("(PID").take(3) else it }
            assertEquals("seed $seed", kotlin.known(), rust.known())
            lines += kotlin.size
        }
        println("RUSTCAR log: $lines lines the same")
    }

    /** Whole drives, reading by reading: the trip, its score, the car's health, the alerts and the gears. */
    @Test fun drives() {
        val seen = sortedMapOf<String, Int>()
        for (seed in 1..400) {
            val rnd = Random(seed)
            fun codes() = List(rnd.nextInt(3)) { listOf("P0420", "P0171", "P0301", "U0100").random(rnd) }.distinct()
            val gears = GearCoach("42:30,43:31,70:40"); val stored = CodeTracker("5|P0420:1:3:0"); val pending = CodeTracker()
            val told = setOf("P0171").filter { rnd.nextBoolean() }.toSet()
            val alerts = CarAlerts(30, told, stored, pending); val trip = Trip()
            val compared = CarCompared(30, told, stored, pending, gears)
            var at = 1_766_000_000_000L; var speed = 0.0; var target = 0.0; var coolant = rnd.nextInt(-10, 95).toDouble(); var runtime = rnd.nextInt(0, 200)
            var volts = 14.0; var ambient = rnd.nextInt(-15, 30); var fuel = rnd.nextInt(5, 100); var readAt: Long? = null; var c = codes(); var p = codes()
            val gear = listOf(8.0, 14.9, 21.0, 28.1, 35.3)
            repeat(rnd.nextInt(100, 1500)) { i ->
                val dt = when (rnd.nextInt(300)) { 0 -> 40_000L; 1 -> -3_000L; 2 -> 0L; else -> rnd.nextLong(1000, 5200) }
                at += dt; runtime += (dt / 1000).toInt()
                if (rnd.nextInt(25) == 0) target = listOf(0, 0, 30, 50, 80, 120).random(rnd).toDouble()
                speed += (target - speed).coerceIn(-20.0, 15.0) * rnd.nextDouble()
                coolant += rnd.nextDouble() * if (coolant < 88) 0.8 else -0.3
                if (seed % 20 == 0 && i > 200) coolant = 112.0
                if (seed % 20 == 1) { coolant = coolant.coerceAtMost(60.0); if (target < 50) target = 50.0 }   // a thermostat stuck open
                if (rnd.nextInt(200) == 0) volts = rnd.nextDouble(11.0, 14.8)
                if (rnd.nextInt(60) == 0) { readAt = at; c = codes(); p = codes() }
                if (rnd.nextInt(300) == 0) ambient = rnd.nextInt(-5, 6)
                if (rnd.nextInt(100) == 0) fuel--
                val on = i > 10
                val v = if (rnd.nextInt(150) == 0) rnd.nextInt(0, 250) else speed.toInt()
                val rpm = if (!on) 0 else if (v < 8) rnd.nextInt(650, 900) else (v / gear[(v / 25).coerceAtMost(4)] * 1000).toInt() + if (rnd.nextInt(40) == 0) 2500 else 0
                fun <T> maybe(x: T): T? = if (rnd.nextInt(60) == 0) null else x
                val s = CarSnapshot(at, maybe(if (rnd.nextInt(200) == 0) 180 else coolant.toInt()), maybe(rpm), maybe(v), maybe(fuel), maybe(volts), maybe(ambient).takeIf { seed % 3 > 0 },
                    maybe(c.isNotEmpty()), c, maybe(runtime).takeIf { seed % 4 > 0 }, mapOf(0x03 to rnd.nextInt(1, 3).toDouble(), 0x07 to rnd.nextInt(-10, 10) / 1.28, 0x0F to 2.0),
                    p, emptyList(), null, maybe(if (on) rnd.nextDouble(0.5, 20.0) else 0.0), readAt, readAt, maybe(c.size))
                trip.add(s); gears.add(s, true)
                val said = alerts.check(s)
                said.forEach { seen.merge(it.kind.name, 1, Int::plus) }
                compared.reading(s, said, alerts, trip, gears)
            }
            trip.score()?.let { seen.merge("scores", 1, Int::plus) }
            if (trip.hardBrakes > 0) seen.merge("hard stops", 1, Int::plus)
            if (trip.speeds.size > 200) seen.merge("long drives", 1, Int::plus)
            trip.health.sample()?.let { h -> if (h.idleSpread != null) seen.merge("steady idles", 1, Int::plus); if (h.warmupMin != null) seen.merge("warm-ups", 1, Int::plus) }
            // (line() speaks up after questions only.)
            val differ = CarCompared::class.java.getDeclaredField("differ").apply { isAccessible = true }.get(compared)
            assertEquals("seed $seed", "{}", differ.toString())
            compared.close()
        }
        println("RUSTCAR drives: seen $seen")
        for (k in CarAlerts.Kind.values().take(10)) assertTrue("never $k", k.name in seen)
        for (k in listOf("scores", "hard stops", "steady idles", "warm-ups")) assertTrue("never $k", k in seen)
    }

    @Test fun theGearAdvice() {
        val seen = sortedMapOf<String, Int>()
        for (seed in 1..600) {
            val rnd = Random(seed)
            val kotlin = GearAdvisor()
            val learned = if (rnd.nextBoolean()) emptyList() else listOf(8.2, 14.7, 21.3, 28.0, 35.0)
            kotlin.learned(learned)
            RustCar.Gears().use { rust ->
                var at = 0L; var v = 40.0; var to = 50.0; var gear = 3
                fun place(kinds: IntRange) = RoadEvents.Slow(rnd.nextInt(-5, 400).toFloat(), rnd.nextInt(5, 130), kinds.random(rnd))
                var coming = RoadEvents.Coming.NONE
                repeat(500) {
                    at += rnd.nextLong(150, 2200)
                    if (rnd.nextInt(20) == 0) to = rnd.nextInt(0, 130).toDouble()
                    if (rnd.nextInt(15) == 0) gear = rnd.nextInt(1, 6)
                    if (rnd.nextInt(15) == 0) coming = RoadEvents.Coming(List(rnd.nextInt(4)) { place(0..4) }.sortedBy { it.aheadM }, if (rnd.nextInt(3) == 0) place(0..0) else null)
                    v += (to - v) * 0.15
                    val rpm = (v / GearAdvisor.ASX_GEARS[gear - 1] * 1000 * rnd.nextDouble(0.97, 1.03)).toInt().coerceIn(0, 7000)
                    val style = DriveStyle.values()[(seed + at.toInt() / 100_000) % 3]
                    val r = GearAdvisor.Reading(at, v.toInt(), rpm, if (rnd.nextInt(20) == 0) null else rnd.nextDouble(0.0, 100.0), rnd.nextInt(8) > 0, rnd.nextInt(8) == 0, coming)
                    val k = kotlin.advise(r, style, dutch = false); val a = rust.advise(learned, r, style)
                    assertEquals("seed $seed at $at", listOf(k.kind, k.gear, k.to), listOf(a.kind, a.gear, a.to))
                    // What for: Kotlin has it in words only.
                    val sub = when (a.why) { 1 -> "in "; 2 -> "slowing"; 3 -> "${a.kmh}"; else -> "" }
                    assertTrue("seed $seed: '${k.sub}' is not $sub", sub in k.sub)
                    assertEquals("seed $seed: '${k.sub}'", a.stay, "stay in gear" in k.sub)
                    seen.merge(k.kind.name, 1, Int::plus)
                }
            }
        }
        println("RUSTCAR gears: seen $seen")
        for (k in GearAdvisor.Kind.values()) assertTrue("never $k", k.name in seen)
    }

    @Test fun theDoorsAndLamps() {
        val rnd = Random(7)
        repeat(20_000) {
            val blocks = (Body.IDS + 0x71).filter { rnd.nextInt(5) > 0 }.associateWith { List(rnd.nextInt(0, 7)) { rnd.nextInt(256) } }
            assertEquals(Body.decode(blocks, 5), RustCar.body(blocks, 5))
        }
    }

    /** The comparison notices: another question, another answer, and it says which part. */
    @Test fun aDifferenceShows() {
        fun compared() = CarCompared(30, emptySet(), CodeTracker(), CodeTracker(), GearCoach())
        val a = compared()
        val session = ObdSession(FakeElm(FakeElm.ASX), rust = a)
        val tape = a.connect(FakeElm(FakeElm.ASX), { 0L }, 1.6)
        a.both(session, tape, { r, line -> r.volts(line) }) { tape.send("ATDP", 600); null }
        assertTrue(a.line(), "1 differ (the questions 1x), then Rust stopped" in a.line()!!)
        val b = compared()
        val tapeB = b.connect(FakeElm(mapOf("ATRV" to "12.4V\r\r")), { 0L }, 1.6)
        b.both(session, tapeB, { r, line -> r.volts(line) }) { tapeB.send("ATRV", 600); 12.5 }
        assertTrue(b.line(), "1 differ (an answer 1x)" in b.line()!! && "stopped" !in b.line()!!)
        val dropped = object : ObdLink { override fun send(cmd: String, timeoutMs: Long) = throw IOException("dropped"); override fun close() {} }
        fun failing(rusts: (RustCar, RustCar.Line) -> Unit) = compared().also { c ->
            val t = c.connect(dropped, { 0L }, 1.6)
            assertTrue(runCatching { c.both(session, t, rusts) { t.send("ATRV", 600); Unit } }.exceptionOrNull() is IOException)
        }.line()!!
        assertTrue("the adapter failed, for both", "0 differ" in failing { _, line -> line.send("ATRV", 600) })
        assertTrue("Rust failed by itself", "1 differ (a failure 1x), then Rust stopped" in failing { _, line -> runCatching { line.send("ATRV", 600) }; error("own") })
        val s = CarSnapshot(1, coolantC = 80, codes = listOf("P0420"))
        assertEquals(listOf(null, "the main numbers", "the fault codes", "the values"),
            listOf(s, s.copy(coolantC = 81), s.copy(codes = emptyList()), s.copy(extra = mapOf(5 to 1.0))).map { CarCompared.difference(s, it) })
    }
}
