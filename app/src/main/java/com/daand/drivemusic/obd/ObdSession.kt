package com.daand.drivemusic.obd

/**
 * One conversation with the adapter: set it up, learn what this car supports, then read values.
 * Works over any [ObdLink], so it's tested against a fake adapter.
 */
class ObdSession(
    link: ObdLink,
    private val engineLitres: Double = 1.6,
    private val log: (String) -> Unit = {},
    /** Monotonic milliseconds (see [ObdLink.elapsedMs]): a budget is a duration, not a moment. */
    now: () -> Long = { ObdLink.elapsedMs() },
    /** Rust's session beside this one. */
    private val rust: CarCompared? = null,
) {
    private val tape = rust?.connect(link, now, engineLitres)
    private val link: ObdLink = tape ?: link
    private val now: () -> Long = tape?.let { it::now } ?: now

    /** [kotlin]'s answer, after Rust was asked the same ([CarCompared]). */
    private fun <T> both(rusts: (RustCar, RustCar.Line) -> T, kotlin: () -> T): T =
        if (rust != null && tape != null) rust.both(this, tape, rusts, kotlin) else kotlin()

    var supported: Set<Int> = emptySet(); private set
    var protocol: String = ""; private set
    var vin: String? = null; private set
    /** 01-51: the fuel the car says it runs on (null: not offered / not pump fuel). */
    var fuel: com.daand.drivemusic.FuelPrices.Fuel? = null; private set
    /** Mode 06: the catalytic converter's own self-test (null: not offered). */
    var catalyst: OnBoardTests.Catalyst? = null; private set
    /** Mode 02: what the car saved when the stored fault code was set (read once, when there is one). */
    var freeze: FreezeFrame? = null; private set
    private var freezeTried = false
    /** A stored code was just read: the freeze frame is fetched after the alert, see [readFreezeIfDue]. */
    private var freezeDue = false
    /** Adapter's own identification ("ELM327 v2.3"). */
    var adapter: String = ""; private set
    /** Ask for up to 6 values per question (CAN cars like the ASX); switched off if the car can't. */
    var batching = false; private set
    private var batchFailures = 0
    /** Questions the car didn't answer / garbled answers this session (for the log). */
    var unanswered = 0; private set
    /** Unanswered since the car last answered anything: the tail after the ignition went off. */
    private var unansweredSinceAnswer = 0
    /** Unanswered while the car was otherwise answering - the number that says something about the adapter. */
    val unansweredWhileOn get() = unanswered - unansweredSinceAnswer
    var questions = 0; private set
    /**
     * When the car's computer last gave a real answer - updated per answer, not per reading: one
     * reading can take a while on a slow adapter, and the stall safeguard must not mistake that for
     * the ignition being off.
     */
    @Volatile var lastAnswerAt = 0L; private set
    private val droppedLogged = mutableSetOf<Int>()

    /** Returns null when the car answers, or a readable reason why not. The essentials only: see [startExtras]. */
    fun startCore(): String? = both({ r, line -> if (r.start(line)) null else NOT_ANSWERING }) { startCoreNow() }

    private fun startCoreNow(): String? {
        for (cmd in Elm327.INIT) link.send(cmd, if (cmd == "ATZ") 3_000 else 1_500)
        // First real question: the adapter now searches for the car's protocol (can take seconds).
        val first = Elm327.lines(link.send("0100", 10_000))
        if (Elm327.isError(first)) return NOT_ANSWERING
        supported = Elm327.pidData(first, 0x00)?.let { Elm327.supported(it, 0x00) } ?: emptySet()
        // Further blocks of supported values (21-40, 41-60, ...), as far as the car says it has them.
        for (base in Pids.SUPPORT_BLOCKS.drop(1)) {
            if (base !in supported) break
            val ans = Elm327.lines(link.send("01%02X".format(base), 2_000))
            supported = supported + (Elm327.pidData(ans, base)?.let { Elm327.supported(it, base) } ?: emptySet())
        }
        protocol = Elm327.lines(link.send("ATDP", 1_500)).firstOrNull()?.removePrefix("AUTO, ")?.take(40) ?: ""
        adapter = runCatching { Elm327.lines(link.send("ATI", 1_500)).firstOrNull()?.take(40) }.getOrNull() ?: ""
        vin = runCatching { Elm327.vin(Elm327.lines(link.send("0902", 3_000))) }.getOrNull()
        // Combined questions work on CAN (ISO 15765), which the ASX uses.
        batching = supported.isNotEmpty() && (protocol.contains("15765") || protocol.contains("CAN"))
        log("OBD: connected - adapter '$adapter', protocol '$protocol', car supports ${supported.size} values" +
            if (batching) ", combined questions on" else "")
        return null
    }

    /** [startCore] and [startExtras] in one go (the diagnostics' connection test; tests). */
    fun start(): String? = startCore() ?: run { startExtras(); null }

    /**
     * The once-a-connection questions nobody waits for: unknown values (for the log), the fuel type and the
     * catalyst's self-test - a second or two on a slow adapter. Asked after the first reading, so the numbers
     * show that much sooner.
     */
    fun startExtras() = both({ r, line -> r.extras(line) }) { startExtrasNow() }

    private fun startExtrasNow() {
        discover()
        if (0x51 in supported) fuel = runCatching { Elm327.fuelType(Elm327.lines(link.send("0151", 1_500))) }.getOrNull()
        val catAnswer = runCatching { Elm327.lines(link.send("0621", 3_000)) }.getOrNull().orEmpty()
        catalyst = runCatching { OnBoardTests.catalyst(OnBoardTests.parse(catAnswer)) }.getOrNull()
        if (catalyst == null) log("OBD: catalytic converter self-test - not completed yet, or not shared (raw: ${catAnswer.joinToString(" ").take(80)})")
    }

    /**
     * Speed and rpm only, in one combined question (two when the car can't combine): Drive Mode's big numbers
     * between full readings. The values that answered, by PID.
     */
    fun readQuick(): Map<Int, List<Int>> = both({ r, line -> r.quick(line) }) { fetch(QUICK_PIDS) }

    /**
     * Ask for the catalyst's self-test again. The ASX resets it at every start (answers 0 / 0 until
     * the test has run), and the engine only runs it once warm, on a steady cruise - so a reading at
     * connect is nearly always "not yet". Returns the result once the test has completed this drive.
     */
    fun recheckCatalyst(): OnBoardTests.Catalyst? = both({ r, line -> r.recheckCatalyst(line); r.state.catalyst }) { recheckCatalystNow() }

    private fun recheckCatalystNow(): OnBoardTests.Catalyst? {
        if (catalyst != null) return catalyst
        val ans = runCatching { Elm327.lines(link.send("0621", 3_000)) }.getOrNull().orEmpty()
        catalyst = runCatching { OnBoardTests.catalyst(OnBoardTests.parse(ans)) }.getOrNull()
        return catalyst
    }

    /** The values worth knowing from the moment a fault code was stored. */
    private val FREEZE_PIDS = listOf(0x0D, 0x0C, 0x05, 0x04, 0x11, 0x0B, 0x0F, 0x06, 0x07, 0x03)

    /**
     * Once per connection, after a stored code was found and announced: what the car saved at that
     * moment. Kept out of [read] so the code alert and the live values don't wait for ~8 extra questions.
     * True when a frame was read.
     */
    fun readFreezeIfDue(): Boolean = both({ r, line -> r.freezeIfDue(line) }) { readFreezeIfDueNow() }

    private fun readFreezeIfDueNow(): Boolean {
        if (!freezeDue) return false
        freezeDue = false
        val read = try {
            readFreeze()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e                        // the drive is stopping: let the poll loop break out
        } catch (e: Exception) {
            // The freeze frame is optional, so a surprise must not hurt the drive - but silence is how
            // a bug in optional code hides for weeks, so it is said once.
            log("OBD: freeze frame read failed (${e.javaClass.simpleName}: ${e.message})")
            null
        }
        freeze = read ?: freeze
        return freeze != null
    }

    private fun readFreeze(): FreezeFrame? {
        val startedAt = now()
        // One budget for the whole sequence: it runs on the poll thread, so every millisecond here is
        // live data standing still (FreezeBudget explains the 22.8 s this used to be able to take).
        fun elapsed() = now() - startedAt
        fun ask(cmd: String, capMs: Long): List<String>? {
            val slice = FreezeBudget.slice(elapsed(), capMs) ?: return null
            // A failed question is fine (no freeze frame), a stop is not: swallowing the interrupt here
            // would clear the flag and keep the poll asking after stop() asked it to finish.
            val answer = try {
                link.send(cmd, slice)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            } catch (e: Exception) {
                return null
            }
            return Elm327.lines(answer)
        }
        val code = Elm327.freezeCode(ask("020200", FreezeBudget.CODE_MS) ?: return null) ?: return null
        val values = FREEZE_PIDS.mapNotNull { pid ->
            val info = Pids.ALL.firstOrNull { it.pid == pid } ?: return@mapNotNull null
            val lines = ask("02%02X00".format(pid), FreezeBudget.PID_MS) ?: return@mapNotNull null
            val d = runCatching { Elm327.freezeData(lines, pid) }.getOrNull() ?: return@mapNotNull null
            info.read(d)?.let { pid to it }
        }.toMap()
        if (values.size < FREEZE_PIDS.size) {
            log("OBD: freeze frame $code - ${values.size} of ${FREEZE_PIDS.size} values in ${elapsed()} ms " +
                "(the rest did not fit the ${FreezeBudget.TOTAL_MS} ms budget)")
        }
        return FreezeFrame(code, values)
    }

    /**
     * Values this car shares that the app doesn't show yet: log each with its raw answer (once per
     * connection), so they can be added later from a shared log.
     */
    private fun discover() {
        val unknown = (supported - Pids.KNOWN).sorted()
        if (unknown.isEmpty()) return
        val raw = unknown.take(20).joinToString(", ") { pid ->
            val ans = runCatching { Elm327.lines(link.send("01%02X".format(pid), 1_500)) }.getOrNull().orEmpty()
            "%02X=".format(pid) + (ans.firstOrNull()?.take(24) ?: "?")
        }
        log("OBD: car also shares ${unknown.size} values not shown yet (raw): $raw")
    }

    private fun raw(pid: Int): List<Int>? {
        if (supported.isNotEmpty() && pid !in supported) return null
        questions++
        val lines = Elm327.lines(link.send("01%02X".format(pid), 1_500))
        val d = if (Elm327.isError(lines)) null else Elm327.pidData(lines, pid)
        if (d == null) { unanswered++; unansweredSinceAnswer++ } else { lastAnswerAt = System.currentTimeMillis(); unansweredSinceAnswer = 0 }
        return d
    }

    /** Several values at once: combined questions (6 per question) when the car allows, else one by one. */
    private fun fetch(pids: List<Int>): Map<Int, List<Int>> {
        val ask = pids.filter { supported.isEmpty() || it in supported }
        if (!batching) return ask.mapNotNull { p -> raw(p)?.let { p to it } }.toMap()
        val out = HashMap<Int, List<Int>>()
        for (chunk in ask.chunked(6)) {
            questions++
            val lines = Elm327.lines(link.send("01" + chunk.joinToString("") { "%02X".format(it) }, 2_000))
            val got = if (Elm327.isError(lines)) emptyMap() else Elm327.multiPid(lines) { Pids.lengthOf(it) }.filterKeys { it in chunk }
            out.putAll(got)
            if (got.isNotEmpty()) { lastAnswerAt = System.currentTimeMillis(); unansweredSinceAnswer = 0 }
            // Anything the combined answer left out: ask on its own.
            var singlesAnswered = 0
            for (p in chunk) if (p !in out) raw(p)?.let { out[p] = it; singlesAnswered++ }
            // Combined questions only "don't work" if the car answers the same things asked one by one;
            // when nothing answers at all, the car simply went quiet (ignition off) - not a reason to switch.
            if (got.isEmpty() && chunk.size > 1 && singlesAnswered > 0) {
                if (++batchFailures >= 2 && batching) {
                    batching = false
                    log("OBD: this car/adapter doesn't answer combined questions - asking one at a time")
                }
            }
        }
        return out
    }

    /** null = the question failed (keep what we knew), empty = really no codes. */
    private fun codes(mode: String, answerByte: Int): List<String>? {
        val ans = Elm327.lines(link.send(mode, 4_000))
        if (Elm327.isError(ans)) return null
        // Pending (07) and permanent (0A) answers look like stored ones (03), just with 47 / 4A first.
        val asStored = ans.map { line ->
            val b = Elm327.bytes(line)
            if (b.firstOrNull() != answerByte) line
            else {
                // Keep a multi-frame "0:" number so continuation frames are still recognised.
                val frame = Regex("""^\s*([0-9A-Fa-f]:)""").find(line)?.groupValues?.get(1) ?: ""
                frame + "43" + b.drop(1).joinToString("") { "%02X".format(it) }
            }
        }
        return Elm327.dtcs(asStored)
    }

    /**
     * A reading. Fast values every time; [full] = everything else the car supports (every ~30 s);
     * [readCodes] = also the fault codes (every ~10 min).
     */
    fun read(previous: CarSnapshot?, full: Boolean, readCodes: Boolean): CarSnapshot {
        val at = System.currentTimeMillis()
        return both({ r, line -> r.read(line, previous, full, readCodes, at) }) { readNow(previous, full, readCodes, at) }
    }

    private fun readNow(previous: CarSnapshot?, full: Boolean, readCodes: Boolean, now: Long): CarSnapshot {
        val extra = (previous?.extra ?: emptyMap()).toMutableMap()
        val wanted = Pids.ALL.filter { it.fast || full }
        // Seconds since start: interesting in the first minutes (the "ready to drive" countdown).
        val wantRuntime = !full && (previous?.runtimeS ?: 0) < 300
        val answers = fetch(wanted.map { it.pid } + if (wantRuntime) listOf(Elm327.PID_RUNTIME) else emptyList())
        // A value that doesn't answer (or answers garbage) this time is dropped, not kept from before:
        // a stale air-flow reading would otherwise keep "using fuel" after the engine stopped.
        for (info in wanted) {
            val d = answers[info.pid]
            val v = d?.let { info.read(it) }
            if (v != null) extra[info.pid] = v else extra.remove(info.pid)
            if (d != null && v == null && droppedLogged.add(info.pid))
                log("OBD: ignored an implausible ${info.en} (PID %02X): raw ${Elm327.hex(d)} -> ${info.decode(d)}".format(info.pid))
        }
        if (wantRuntime) {
            val rt = answers[Elm327.PID_RUNTIME]?.let { Elm327.runtimeS(it) }
            if (rt != null) extra[0x1F] = rt.toDouble() else extra.remove(0x1F)
        }

        var volts = extra[0x42] ?: previous?.volts
        var status = previous?.checkEngine
        var readiness = previous?.readiness
        var codes = previous?.codes ?: emptyList()
        var pending = previous?.pendingCodes ?: emptyList()
        var permanent = previous?.permanentCodes ?: emptyList()
        var codesReadAt = previous?.codesReadAt
        var storedReadAt = previous?.storedReadAt
        var codeCount = previous?.codeCount
        if (full) {
            if (0x42 !in extra || Elm327.PID_VOLTAGE !in supported) volts = Elm327.atrvVolts(Elm327.lines(link.send("ATRV", 1_500))) ?: volts
            raw(Elm327.PID_STATUS)?.let { d ->
                val st = Elm327.status(d)
                status = st?.first
                codeCount = st?.second
                readiness = Elm327.readiness(d)
                // The car counts one more (or fewer) than last time: don't wait for the ten-minute round.
                if (readCodes || (st != null && st.second > 0 && (codes.isEmpty() || st.second != previous?.codeCount))) {
                    codes("03", 0x43)?.let { codes = it; storedReadAt = now }
                    // A stored code: once per connection, ask what the car saved at that moment.
                    if (codes.isNotEmpty() && !freezeTried) { freezeTried = true; freezeDue = true }
                }
                if (st?.first == false && st.second == 0) codes = emptyList()
            }
            if (readCodes) {
                codes("07", 0x47)?.let { pending = it; codesReadAt = now }
                codes("0A", 0x4A)?.let { permanent = it }
            }
        }
        val running = (extra[0x0C] ?: 0.0) > 400
        val lph = if (running) FuelMath.litresPerHour(extra, engineLitres) else if (extra.containsKey(0x0C)) 0.0 else null
        return CarSnapshot(
            at = now,
            coolantC = extra[0x05]?.toInt(), rpm = extra[0x0C]?.toInt(), speedKmh = extra[0x0D]?.toInt(),
            fuelPct = extra[0x2F]?.let { Math.round(it).toInt() }, volts = volts, ambientC = extra[0x46]?.toInt(),
            checkEngine = status, codes = codes, runtimeS = extra[0x1F]?.toInt(), extra = extra,
            pendingCodes = pending, permanentCodes = permanent, readiness = readiness, litresPerHour = lph,
            codesReadAt = codesReadAt, storedReadAt = storedReadAt, codeCount = codeCount,
        )
    }

    /**
     * Mode 06 results for these monitor ids (read-only questions, "06XX"). Empty for ids the car doesn't
     * share (it answers NO DATA). Used by the diagnostics for the misfire counters (A2..A5).
     */
    fun onBoardTests(mids: List<Int>): List<OnBoardTests.Result> = mids.flatMap { mid ->
        runCatching { OnBoardTests.parse(Elm327.lines(link.send("06%02X".format(mid), 2_000))) }
            .getOrDefault(emptyList()).filter { it.mid == mid }
    }

    /**
     * The car explorer (see [Explorer]): which computers are on the car's network, and what each shares.
     * Read questions only - [ReadOnly] refuses anything else at the lowest level. Takes a few minutes and
     * has the adapter to itself (it runs on the poll thread, between readings). Afterwards the adapter is
     * set up again from scratch (ATZ), so the normal readings carry on as before.
     */
    fun explore(progress: (String) -> Unit, cancelled: () -> Boolean): Explorer.Report {
        val at = System.currentTimeMillis()
        var asked = 0
        fun ask(cmd: String, ms: Long = 1_500): List<String> {
            asked++
            return runCatching { Elm327.lines(link.send(cmd, ms)) }.getOrDefault(emptyList())
        }
        val standard = ArrayList<Pair<String, String>>()
        var stopped: String? = null
        val ecus = ArrayList<Explorer.Ecu>()
        // Battery guard: read the voltage now and then; stop below Explorer.STOP_VOLTS.
        val voltsStart = adapterVolts()
        var voltsMin = voltsStart
        /** (Afterwards the header is the engine computer's.) */
        fun mayGoOn(): Boolean {
            ask("ATSH7E0")
            if (kmh(ask("010D", 600)) > PARKED_KMH) { stopped = "the car is moving"; return false }
            val v = adapterVolts() ?: return true
            voltsMin = minOf(voltsMin ?: v, v)
            if (Explorer.batteryTooLow(v)) { stopped = "battery at %.1f V - stopped to spare it".format(java.util.Locale.US, v); return false }
            return true
        }
        if (Explorer.batteryTooLow(voltsStart)) stopped = "battery at %.1f V - not started, to spare it".format(java.util.Locale.US, voltsStart)
        try {
            if (stopped != null) return Explorer.Report(at, standard, ecus, asked, stopped, voltsStart, voltsMin, voltsStart)
            // 1. Standard info from the engine computer (no VIN: 09 02 isn't asked here).
            progress("Standard info…")
            ask("ATH1")
            for ((cmd, what) in listOf("0904" to "calibration id", "090A" to "computer name")) {
                val p = Explorer.parse(ask(cmd, 3_000)).values.firstOrNull()
                val ans = Explorer.judge(p, 0x09)
                if (ans is Explorer.Answer.Positive) standard += what to Explorer.text(ans.data.drop(2))
            }
            // 2. Which computers answer: one read question to every request id, any reply counts.
            ask(Explorer.LISTEN_FILTER); ask(Explorer.LISTEN_MASK); ask("ATST32")   // hear 400-7FF replies; ~200 ms per silent id
            val found = ArrayList<Triple<Int, Int, Boolean>>()
            for ((i, id) in Explorer.CANDIDATE_IDS.withIndex()) {
                if (cancelled()) { stopped = "stopped"; break }
                if (i % 16 == 0 && !mayGoOn()) break
                if (i % 16 == 0) progress("Looking for computers… ${i * 100 / Explorer.CANDIDATE_IDS.size}%")
                ask("ATSH%03X".format(id))
                val replies = Explorer.parse(ask(Explorer.PROBE, 600))
                for ((rid, p) in replies) {
                    val ans = Explorer.judge(p, 0x22)
                    if (ans is Explorer.Answer.None) continue
                    val uds = ans is Explorer.Answer.Positive || (ans as Explorer.Answer.Negative).code != Explorer.NRC_SERVICE_NOT_SUPPORTED
                    if (found.none { it.second == rid }) found += Triple(id, rid, uds)
                }
            }
            // 3. Each computer: what it calls itself, and which Mitsubishi local ids (21 xx) it answers.
            for ((n, f) in found.withIndex()) {
                if (stopped != null) break
                val (id, rid, uds) = f
                ask("ATSH%03X".format(id))
                val ident = ArrayList<Pair<String, String>>()
                if (uds) for ((did, what) in Explorer.IDENT_DIDS) {
                    if (did in Explorer.SKIPPED_DIDS) continue
                    val ans = Explorer.judge(Explorer.parse(ask("22%04X".format(did), 1_000))[rid], 0x22)
                    if (ans is Explorer.Answer.Positive && ans.data.size > 2) ident += what to Explorer.text(ans.data.drop(2))
                } else for (lid in listOf(0x87, 0x8A, 0x9B)) {
                    val ans = Explorer.judge(Explorer.parse(ask("1A%02X".format(lid), 1_000))[rid], 0x1A)
                    if (ans is Explorer.Answer.Positive && ans.data.size > 1) ident += "1A%02X".format(lid) to Explorer.text(ans.data.drop(1))
                }
                // Its own stored fault codes (they stay in the computer: a read, never a clear).
                val codes = run {
                    val (q, svc) = if (uds) Explorer.CODES_UDS to 0x19 else Explorer.CODES_KWP to 0x18
                    val ans = Explorer.judge(Explorer.parse(ask(q, 2_000))[rid], svc)
                    if (ans is Explorer.Answer.Positive) Explorer.codes(ans.data, uds) else null
                }
                val refusals = HashMap<Int, Int>()
                val local = LinkedHashMap<Int, List<Int>>()
                for (lid in 0x00..0xFF) {
                    if (cancelled()) { stopped = "stopped"; break }
                    if (lid % 32 == 0 && !mayGoOn()) break
                    if (lid % 32 == 0) ask("ATSH%03X".format(id))
                    if (lid % 32 == 0) progress("Computer ${n + 1} of ${found.size} (%03X): reading… ${lid * 100 / 256}%%".format(id))
                    val ans = Explorer.judge(Explorer.parse(ask("21%02X".format(lid), 600))[rid], 0x21)
                    if (ans is Explorer.Answer.Positive && ans.data.isNotEmpty() && ans.data[0] == lid) local[lid] = ans.data.drop(1)
                    else if (ans is Explorer.Answer.Negative) refusals[ans.code] = (refusals[ans.code] ?: 0) + 1
                }
                ecus += Explorer.Ecu(id, rid, uds, ident, local, codes, refusals)
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt(); throw e
        } catch (e: Exception) {
            stopped = "${e.javaClass.simpleName}: ${e.message}"
        } finally {
            // Back to the normal set-up (headers off, broadcast address, default filter and timeout).
            resetAdapter()
        }
        val voltsEnd = adapterVolts()
        return Explorer.Report(at, standard, ecus, asked, stopped, voltsStart, voltsEnd?.let { minOf(voltsMin ?: it, it) } ?: voltsMin, voltsEnd)
    }

    /**
     * "Teach the car" set-up: headers on, every question to the body computer, and only its answers heard.
     * Read questions follow ([teachSweep]); [resetAdapter] puts the normal set-up back afterwards.
     */
    fun teachBegin(c: Teach.Computer = Teach.BODY) {
        for (cmd in listOf("ATH1", "ATSH%03X".format(c.request), "ATCF%03X".format(c.reply), "ATCM7FF", "ATST32"))
            runCatching { link.send(cmd, 1_500) }
    }

    /** The speed in an answer of the engine computer with headers on; no answer = standing still. */
    private fun kmh(lines: List<String>) =
        (Explorer.judge(Explorer.parse(lines)[0x7E8], 0x01) as? Explorer.Answer.Positive)?.data?.getOrNull(1) ?: 0

    /** Is the car being driven? Asked between two readings of [c] ([teachBegin] is done again after it). */
    fun drivingOff(c: Teach.Computer): Boolean {
        for (cmd in listOf("ATSH7E0", "ATCF7E8")) runCatching { link.send(cmd, 1_500) }
        val kmh = kmh(runCatching { Elm327.lines(link.send("010D", 600)) }.getOrDefault(emptyList()))
        teachBegin(c)
        return kmh > PARKED_KMH
    }

    /**
     * Which 21 xx data blocks computer [c] answers (read questions only, 21 00 .. 21 FF; a refusal or silence
     * means "not there"). Needs [teachBegin] for [c] first. Takes up to a minute; [progress] gets 0..100.
     */
    fun discoverBlocks(c: Teach.Computer, cancelled: () -> Boolean, progress: (Int) -> Unit = {}): List<Int> {
        val found = ArrayList<Int>()
        for (id in 0x00..0xFF) {
            if (cancelled()) break
            if (id % 16 == 0) progress(id * 100 / 256)
            val lines = runCatching { Elm327.lines(link.send("21%02X".format(id), 600)) }.getOrDefault(emptyList())
            val ans = Explorer.judge(Explorer.parse(lines)[c.reply], 0x21)
            if (ans is Explorer.Answer.Positive && ans.data.isNotEmpty() && ans.data[0] == id) found += id
        }
        if (found.isNotEmpty()) lastAnswerAt = System.currentTimeMillis()
        return found
    }

    /** One reading of the body computer's data blocks (21 xx, read questions only); a block that didn't answer is left out. */
    fun teachSweep(ids: List<Int>, cancelled: () -> Boolean, c: Teach.Computer = Teach.BODY): Sample {
        val out = LinkedHashMap<Int, List<Int>>()
        for (id in ids) {
            if (cancelled()) break
            val lines = runCatching { Elm327.lines(link.send("21%02X".format(id), 600)) }.getOrDefault(emptyList())
            val ans = Explorer.judge(Explorer.parse(lines)[c.reply], 0x21)
            if (ans is Explorer.Answer.Positive && ans.data.isNotEmpty() && ans.data[0] == id) out[id] = ans.data.drop(1)
        }
        if (out.isNotEmpty()) lastAnswerAt = System.currentTimeMillis()
        return out
    }

    /**
     * The body computer's doors / lamps / pedals ([Body]), between two normal rounds: header to the body computer,
     * only its answers heard (ATCRA), four read questions (21 xx), then back to the normal set-up (ATAR: answers
     * from the engine computer again, broadcast header, no headers shown). Empty when nothing answered.
     */
    fun readBody(extraIds: List<Int> = emptyList()): Map<Int, List<Int>> {
        var out: Map<Int, List<Int>> = emptyMap()
        readBurst(0L, { false }, withBody = true, extras = Extras(bodyIds = extraIds)) { out = it }
        return out
    }

    /**
     * Doors and lamps over and over until [until] (wall clock), set up for the body computer once: the
     * set-up and the way back cost six questions, the readings three each - so while parked the gap between
     * engine rounds becomes several fresh readings (a door shows in well under a second, not 2-4 s).
     * [onRead] gets every reading (empty when nothing answered). At least one reading, whatever [until] says.
     */
    fun readBodyBurst(until: Long, cancelled: () -> Boolean, onRead: (Map<Int, List<Int>>) -> Unit) =
        readBurst(until, cancelled, withBody = true, onBody = onRead)

    /** What to read live besides the body: the steering angle sensor's block ([Steering]) and the cluster's handbrake blocks. */
    class Extras(val steeringBlock: Int? = null, val clusterBlocks: List<Int> = emptyList(), val bodyIds: List<Int> = emptyList(),
                 val onSteering: (List<Int>) -> Unit = {}, val onCluster: (Sample) -> Unit = {})

    /**
     * [readBodyBurst] plus the optional [extras], batched so the adapter changes computer as little as possible: per
     * round the body blocks (if [withBody]), then the steering block read [STEER_READS_PER_ROUND] times in a row (one
     * header switch, ~3-4 readings), then the cluster blocks once. Steering alone ([withBody] false) stays on the
     * one header and reads as fast as the adapter answers. Read questions only (21 xx); the normal set-up comes back after.
     */
    fun readBurst(until: Long, cancelled: () -> Boolean, withBody: Boolean, extras: Extras? = null, onBody: (Map<Int, List<Int>>) -> Unit = {}) {
        val body = if (withBody) Body.IDS + extras?.bodyIds.orEmpty() else emptyList()
        both({ r, line -> r.burst(line, body, extras?.steeringBlock, extras?.clusterBlocks.orEmpty()) }) { readBurstNow(until, cancelled, withBody, extras, onBody) }
    }

    private fun readBurstNow(until: Long, cancelled: () -> Boolean, withBody: Boolean, extras: Extras?, onBody: (Map<Int, List<Int>>) -> Unit) {
        var onHeader = 0
        fun aim(c: Teach.Computer) {
            if (onHeader == c.request) return
            for (cmd in listOf("ATSH%03X".format(c.request), "ATCRA%03X".format(c.reply))) link.send(cmd, 1_000)
            onHeader = c.request
        }
        fun block(c: Teach.Computer, id: Int, ms: Long): List<Int>? {
            val lines = runCatching { Elm327.lines(link.send("21%02X".format(id), ms)) }.getOrDefault(emptyList())
            val ans = Explorer.judge(Explorer.parse(lines)[c.reply], 0x21)
            return if (ans is Explorer.Answer.Positive && ans.data.isNotEmpty() && ans.data[0] == id) ans.data.drop(1) else null
        }
        val steerId = extras?.steeringBlock
        val clusterIds = extras?.clusterBlocks.orEmpty()
        try {
            link.send("ATH1", 1_000)
            do {
                var answered = false
                if (withBody) {
                    aim(Teach.BODY)
                    val out = LinkedHashMap<Int, List<Int>>()
                    for (id in Body.IDS + extras?.bodyIds.orEmpty()) block(Teach.BODY, id, 400)?.let { out[id] = it }
                    tape?.got(RustCar.BODY, out)
                    onBody(out)
                    if (out.isNotEmpty()) answered = true
                }
                if (steerId != null) {
                    aim(Teach.STEERING)
                    repeat(if (withBody) STEER_READS_PER_ROUND else 1) {
                        block(Teach.STEERING, steerId, 300)?.let { tape?.got(RustCar.STEERING, mapOf(steerId to it)); extras?.onSteering?.invoke(it); answered = true }
                    }
                }
                if (clusterIds.isNotEmpty() && withBody) {
                    aim(Teach.CLUSTER)
                    val cs = LinkedHashMap<Int, List<Int>>()
                    for (id in clusterIds) block(Teach.CLUSTER, id, 300)?.let { cs[id] = it }
                    if (cs.isNotEmpty()) { tape?.got(RustCar.CLUSTER, cs); extras?.onCluster?.invoke(cs); answered = true }
                }
                if (!answered) break   // not answering: don't keep asking a silent computer
                val more = !cancelled() && System.currentTimeMillis() + (if (withBody) BODY_READ_MS else STEER_READ_MS) < until
            } while (tape?.more(more) ?: more)
        } finally {
            for (cmd in listOf("ATAR", "ATSH7DF", "ATH0")) runCatching { link.send(cmd, 1_000) }
        }
    }

    fun close() { runCatching { link.close() } }

    /** The battery voltage measured by the adapter itself (ATRV - fast, doesn't involve the car's computer). */
    fun adapterVolts(): Double? = both({ r, line -> r.volts(line) }) { adapterVoltsNow() }

    private fun adapterVoltsNow(): Double? = runCatching { Elm327.atrvVolts(Elm327.lines(link.send("ATRV", 600))) }.getOrNull()

    /**
     * The adapter stopped answering in the middle of a drive (cheap ELM327 clones get stuck when
     * answers pile up): reset it and set it up again, as at the start. True when the car answers again.
     */
    fun resetAdapter(): Boolean = both({ r, line -> r.reset(line) }) { resetAdapterNow() }

    private fun resetAdapterNow(): Boolean {
        for (cmd in Elm327.INIT) runCatching { link.send(cmd, if (cmd == "ATZ") 3_000 else 1_500) }
        val ok = runCatching { !Elm327.isError(Elm327.lines(link.send("0100", 10_000))) }.getOrDefault(false)
        if (ok) { lastAnswerAt = System.currentTimeMillis(); unansweredSinceAnswer = 0 }
        return ok
    }
}

/** Up to this speed the car counts as parked (the explorer and "Teach the car"). */
private const val PARKED_KMH = 3
private const val NOT_ANSWERING = "the car isn't answering (is the ignition on?)"
/** About how long one reading of the doors and lamps (three blocks) takes. */
private const val BODY_READ_MS = 450L
/** Steering readings taken in a row after each body reading (one header switch for all of them). */
private const val STEER_READS_PER_ROUND = 3
private const val STEER_READ_MS = 120L
/** What [ObdSession.readQuick] asks: rpm and speed. */
private val QUICK_PIDS = listOf(Elm327.PID_RPM, Elm327.PID_SPEED)
