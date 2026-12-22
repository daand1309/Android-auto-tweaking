package com.daand.drivemusic.obd

import com.daand.drivemusic.RustEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The car reading in Rust (rust/engine/src/car), [ObdSession]'s twin: one conversation with the adapter. Rust decides what
 * to ask and what the answers mean; the asking goes through [Line], with [ReadOnly] still the last gate before the adapter.
 * Call it from one thread at a time, and [close] it. (rust/engine/src/car/wire.rs is the other end of the bytes.)
 */
class RustCar(engineLitres: Double) : AutoCloseable {
    /** What Rust asks of the outside; the names are its, too (rust/bridge/src/car.rs). */
    interface Line {
        fun send(cmd: String, timeoutMs: Long): String
        /** Monotonic milliseconds. */
        fun now(): Long
        /** The car itself (not just the adapter) answered. */
        fun heard()
        fun log(line: String)
        /** Blocks of another computer as they come in: [BODY], [STEERING] or [CLUSTER], for [blocks]. */
        fun got(from: Int, blocks: ByteArray)
        /** Whether there is time for another round of [ms]. */
        fun more(ms: Long): Boolean
    }

    /** How the conversation stands. */
    class State(val supported: Set<Int>, val protocol: String, val adapter: String, val vin: String?, val fuelCode: Int,
                val catalyst: OnBoardTests.Catalyst?, val freeze: FreezeFrame?, val batching: Boolean, val questions: Int,
                val unanswered: Int, val unansweredSinceAnswer: Int)

    private var car = RustEngine.carNew(engineLitres)
    lateinit var state: State; private set

    private fun <T> ask(line: Line, what: Int, question: ByteArray = ByteArray(0), answer: In.() -> T): T {
        val r = In(RustEngine.carAsk(car, line, what, question))
        return r.answer().also { state = r.state() }
    }

    /** Whether the car answers. */
    fun start(line: Line): Boolean = ask(line, 0) { yes() }
    fun extras(line: Line) = ask(line, 1) { }
    fun read(line: Line, previous: CarSnapshot?, full: Boolean, readCodes: Boolean, at: Long): CarSnapshot =
        ask(line, 2, Out().apply { yes(full); yes(readCodes); long(at); yes(previous != null); previous?.let(::reading) }.bytes()) { reading() }
    fun quick(line: Line): Map<Int, List<Int>> = ask(line, 3) { blocks() }
    fun freezeIfDue(line: Line): Boolean = ask(line, 4) { yes() }
    fun recheckCatalyst(line: Line) = ask(line, 5) { }
    fun reset(line: Line): Boolean = ask(line, 6) { yes() }
    fun volts(line: Line): Double? = ask(line, 7) { known() }
    /** [body], [steering] and [cluster]: the blocks to read of each, over and over; none = not that one. */
    fun burst(line: Line, body: List<Int>, steering: Int?, cluster: List<Int>) = ask(line, 8, Out().apply {
        all(body, ::int); all(listOfNotNull(steering), ::int); all(cluster, ::int) }.bytes()) { }

    override fun close() { RustEngine.carFree(car); car = 0 }

    /** What a drive keeps from its readings ([Trip], [CarAlerts], [GearCoach]). */
    class Drive(readySeconds: Int, told: Set<String>, stored: CodeTracker, pending: CodeTracker, gears: GearCoach) : AutoCloseable {
        class Sums(val alerts: List<CarAlerts.Alert>, val countingDown: Boolean, val numbers: List<Double>, val maxCoolant: Int?,
                   val episodes: List<Int>, val score: Int?, val speeds: List<Int>, val health: HealthSample, val told: Set<String>,
                   val stored: String, val pending: String, val gearsSaved: String, val gears: List<Double>)

        private var drive = RustEngine.driveNew(Out().apply {
            int(readySeconds); all(told, ::text); text(stored.save()); text(pending.save()); text(gears.save()) }.bytes())

        fun add(s: CarSnapshot): Sums = In(RustEngine.driveAdd(drive, Out().apply { reading(s) }.bytes())).run {
            // (Kotlin works out arguments in the order they are written.)
            Sums(all { CarAlerts.Alert(CarAlerts.Kind.values()[int()], yes(), known(), texts(), yes()) }, yes(), List(7) { double() }, whole(),
                List(6) { int() }, whole(), all { int() }, HealthSample(known(), known(), known(), known(), known(), known(), whole(), whole()),
                texts().toSet(), text(), text(), text(), all { double() })
        }

        override fun close() { RustEngine.driveFree(drive); drive = 0 }
    }

    /** [GearAdvisor]'s twin. [why], as Rust's `Why`: 1 = [what] ([com.daand.drivemusic.roads.RoadEvents]) at [kmh] comes in [aheadM]. */
    class Gears : AutoCloseable {
        class Advice(val kind: GearAdvisor.Kind, val gear: Int?, val to: Int?, val why: Int, val what: Int, val kmh: Int, val aheadM: Float, val stay: Boolean)

        private var advisor = RustEngine.gearsNew()

        fun advise(learned: List<Double>, r: GearAdvisor.Reading, style: DriveStyle): Advice = In(RustEngine.gearsAdvise(advisor, Out().apply {
            fun place(s: com.daand.drivemusic.roads.RoadEvents.Slow) { double(s.aheadM.toDouble()); int(s.kmh); int(s.kind) }
            all(learned, ::double); int(style.ordinal); long(r.atMs); int(r.kmh); int(r.rpm); known(r.loadPct); yes(r.warm); yes(r.brake)
            all(r.coming.slow, ::place); all(listOfNotNull(r.coming.faster), ::place)
        }.bytes())).run {
            Advice(GearAdvisor.Kind.values()[int()], int().takeIf { it > 0 }, int().takeIf { it > 0 }, int(), int(), int(), double().toFloat(), yes())
        }

        override fun close() { RustEngine.gearsFree(advisor); advisor = 0 }
    }

    internal class Out {
        private val to = java.io.ByteArrayOutputStream()
        private val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        private fun put(n: Int) { to.write(b.array(), 0, n); b.clear() }
        fun bytes(): ByteArray = to.toByteArray()
        fun yes(v: Boolean) = to.write(if (v) 1 else 0)
        fun int(v: Int) { b.putInt(v); put(4) }
        fun long(v: Long) { b.putLong(v); put(8) }
        fun double(v: Double) { b.putDouble(v); put(8) }
        /** Not known: NaN. */
        fun known(v: Number?) = double(v?.toDouble() ?: Double.NaN)
        fun text(v: String) { val t = v.encodeToByteArray(); int(t.size); to.write(t, 0, t.size) }
        fun <T> all(list: Collection<T>, each: (T) -> Unit) { int(list.size); list.forEach(each) }
        fun reading(s: CarSnapshot) {
            long(s.at)
            for (v in listOf(s.coolantC, s.rpm, s.speedKmh, s.fuelPct, s.volts, s.ambientC, s.checkEngine?.let { if (it) 1 else 0 }, s.runtimeS,
                s.litresPerHour, s.readiness?.first, s.readiness?.second, s.codeCount, s.codesReadAt, s.storedReadAt)) known(v)
            for (l in listOf(s.codes, s.pendingCodes, s.permanentCodes)) all(l, ::text)
            all(s.extra.entries) { int(it.key); double(it.value) }
        }
        fun blocks(m: Map<Int, List<Int>>) = all(m.entries) { e -> int(e.key); all(e.value) { to.write(it) } }
    }

    internal class In(bytes: ByteArray) {
        private val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun yes() = b.get() != 0.toByte()
        fun int() = b.getInt()
        fun long() = b.getLong()
        fun rest() = ByteArray(b.remaining()).also { b.get(it) }
        fun double() = b.getDouble()
        fun known(): Double? = double().takeIf { !it.isNaN() }
        fun whole(): Int? = known()?.toInt()
        private fun moment(): Long? = known()?.toLong()
        fun text() = ByteArray(int()).also { b.get(it) }.decodeToString()
        fun <T> all(each: In.() -> T): List<T> = List(int()) { each() }
        fun texts() = all { text() }
        fun blocks(): Map<Int, List<Int>> = all { int() to all { b.get().toInt() and 0xFF } }.toMap()
        private fun values(): Map<Int, Double> = all { int() to double() }.toMap()
        fun reading() = CarSnapshot(at = b.getLong(), coolantC = whole(), rpm = whole(), speedKmh = whole(), fuelPct = whole(), volts = known(),
            ambientC = whole(), checkEngine = whole()?.let { it != 0 }, runtimeS = whole(), litresPerHour = known(),
            readiness = whole().let { done -> whole()?.let { done!! to it } }, codeCount = whole(), codesReadAt = moment(), storedReadAt = moment(),
            codes = texts(), pendingCodes = texts(), permanentCodes = texts(), extra = values())
        fun state(): State = State(all { int() }.toSet(), text(), text(), text().ifEmpty { null }, int(),
            known().let { c -> yes().let { ok -> c?.let { OnBoardTests.Catalyst(it, ok) } } },
            text().let { code -> values().let { v -> if (code.isEmpty()) null else FreezeFrame(code, v) } }, yes(), int(), int(), int())
    }

    companion object {
        const val BODY = 0
        const val STEERING = 1
        const val CLUSTER = 2

        /** The blocks [Line.got] was given. */
        fun blocks(bytes: ByteArray): Map<Int, List<Int>> = In(bytes).blocks()

        /** [Body.decode]'s twin. */
        fun body(blocks: Map<Int, List<Int>>, at: Long): Body? {
            val b = RustEngine.bodyDecode(Out().apply { blocks(blocks) }.bytes()).map { v -> if (v < 0) null else v > 0 }
            return if (b.isEmpty()) null else Body(driverOpen = b[0], passengerOpen = b[1], rearLeftOpen = b[2], rearRightOpen = b[3], tailgateOpen = b[4],
                bonnetOpen = b[5], sideLights = b[6], lowBeam = b[7], highBeam = b[8], frontFog = b[9], rearFog = b[10], wipers = b[11], indicatorLeft = b[12],
                indicatorRight = b[13], flasher = b[14], brake = b[15], reverse = b[16], locked = b[17], at = at)
        }
    }
}
