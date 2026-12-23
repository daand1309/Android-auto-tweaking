package com.daand.drivemusic.obd

import com.daand.drivemusic.obd.ObdConnection.lastEcuAnswerAt
import com.daand.drivemusic.obd.ObdConnection.running
import com.daand.drivemusic.obd.ObdPoller.onAdapter

/** "Teach the car" and the car explorer: they borrow the adapter between rounds (as jobs on the poll thread), same read-only gate. */
object TeachSession {
    /** The car explorer is running (see [explore]). */
    @Volatile var exploring = false; internal set
    /** What the explorer is doing now, for the screen. */
    @Volatile var exploreProgress = ""; internal set
    @Volatile internal var exploreCancel = false

    /**
     * Run the car explorer on the poll thread ([ObdSession.explore]); [done] gets the report (on that
     * thread). False when no adapter is connected or one is already running.
     */
    fun explore(done: (Explorer.Report) -> Unit): Boolean {
        if (exploring || teaching) return false
        exploreCancel = false
        val queued = onAdapter { s ->
            exploring = true
            try {
                val r = s.explore(progress = { exploreProgress = it }, cancelled = { exploreCancel || !running })
                lastEcuAnswerAt = System.currentTimeMillis()   // the car was on all along
                done(r)
            } finally { exploring = false; exploreProgress = "" }
        }
        return queued
    }

    fun cancelExplore() { exploreCancel = true }

    /** "Teach the car" has the adapter (see [teach]). */
    @Volatile var teaching = false; internal set
    @Volatile internal var teachEnd = false
    internal val teachAsks = java.util.concurrent.LinkedBlockingQueue<(Sample) -> Unit>()

    /**
     * Hold the adapter for "Teach the car" ([Teach]): each [teachRead] does one reading of the body computer.
     * Ends with [endTeach], when the monitor stops, after [TEACH_IDLE_MS] without a reading, or when the battery
     * runs low; [ended] is called then (on the poll thread). False when no adapter is connected or it's running.
     */
    fun teach(computer: Teach.Computer = Teach.BODY, ended: (String?) -> Unit): Boolean {
        if (teaching || exploring) return false
        teachEnd = false; teachAsks.clear(); teachRecorder = null; teachBlocks = emptyList(); teachProgress = ""
        teaching = true
        val queued = onAdapter { s ->
            var why: String? = null
            try {
                s.teachBegin(computer)
                // A computer whose blocks aren't known yet: find them first (read questions 21 00..21 FF, up to a minute).
                var ids = computer.ids
                if (ids.isEmpty()) {
                    teachProgress = "Looking for the blocks of the ${computer.name}…"
                    ids = s.discoverBlocks(computer, { teachEnd || !running }) { teachProgress = "Looking for the blocks of the ${computer.name}… $it%" }
                    teachProgress = ""
                    if (ids.isEmpty() && !teachEnd && running) why = "the ${computer.name} didn't answer. Is the ignition on?"
                }
                teachBlocks = ids
                var idleSince = System.currentTimeMillis()
                var speedAskedAt = idleSince
                var sweeps = 0
                while (why == null && !teachEnd && running) {
                    // Driving off gives the adapter back: the readings and the car's warnings matter more then.
                    if (System.currentTimeMillis() - speedAskedAt > TEACH_SPEED_EVERY_MS) {
                        if (s.drivingOff(computer)) { why = "the car is moving"; break }
                        speedAskedAt = System.currentTimeMillis()
                    }
                    val rec = teachRecorder
                    if (rec != null) {
                        // Continuous recording: sweep again and again, as fast as the adapter answers.
                        if (sweeps++ % 25 == 0 && Explorer.batteryTooLow(s.adapterVolts())) { why = "battery under ${Explorer.STOP_VOLTS} V - stopped to spare it"; break }
                        // Forgotten on a screen that stays on: it must not keep the adapter for hours.
                        if (System.currentTimeMillis() - idleSince > TEACH_IDLE_MS) { why = "stopped after 10 minutes"; break }
                        val sample = s.teachSweep(ids, { teachEnd || !running || teachRecorder == null }, computer)
                        lastEcuAnswerAt = System.currentTimeMillis()
                        runCatching { rec(sample) }
                        continue
                    }
                    val ask = teachAsks.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (ask == null) {
                        if (System.currentTimeMillis() - idleSince > TEACH_IDLE_MS) { why = "stopped after 10 minutes without a reading"; break }
                        continue
                    }
                    if (Explorer.batteryTooLow(s.adapterVolts())) { why = "battery under ${Explorer.STOP_VOLTS} V - stopped to spare it"; break }
                    ask(s.teachSweep(ids, { teachEnd || !running }, computer))
                    lastEcuAnswerAt = System.currentTimeMillis()
                    idleSince = System.currentTimeMillis()
                }
                if (!running) why = "the adapter disconnected"
            } finally {
                teachRecorder = null
                runCatching { s.resetAdapter() }
                teaching = false
                ended(why)
            }
        }
        if (!queued) teaching = false
        return queued
    }

    /** One reading of the body computer while teaching; [done] gets it on the poll thread. */
    fun teachRead(done: (Sample) -> Unit) { if (teaching) teachAsks += done }
    fun endTeach() { teachEnd = true }

    /** The blocks the taught computer answers (given, or found), once teaching has started. */
    @Volatile var teachBlocks: List<Int> = emptyList(); internal set
    /** While looking for a computer's blocks: what it's doing, for the screen. */
    @Volatile var teachProgress = ""; internal set
    @Volatile internal var teachRecorder: ((Sample) -> Unit)? = null

    /**
     * Record continuously while teaching: [onSample] gets every full reading of the taught computer (on the poll
     * thread, ~5-10 a second, an empty map when nothing answered) until [teachRecordStop]. Read questions only.
     */
    fun teachRecord(onSample: (Sample) -> Unit) { if (teaching) teachRecorder = onSample }
    fun teachRecordStop() { teachRecorder = null }
    internal const val TEACH_IDLE_MS = 10 * 60_000L
    private const val TEACH_SPEED_EVERY_MS = 10_000L
}
