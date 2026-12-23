package com.daand.drivemusic

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.drive.SkyDrawable
import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.Diagnostics
import com.daand.drivemusic.obd.Diagnostics.Step
import com.daand.drivemusic.obd.ObdManager
import com.daand.drivemusic.ui.Morph
import com.daand.drivemusic.ui.Ring
import com.daand.drivemusic.ui.Sheet
import com.daand.drivemusic.ui.pages.KitActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Health checks on demand through the OBD adapter: a quick check (one full reading with the fault codes)
 * or a guided full test (parked, engine running, four steps). Only reads - the judging is in
 * [Diagnostics]; the adapter is used through ObdManager's own poll loop, never directly from here.
 */
@SuppressLint("SetTextI18n")
class DiagnosticsActivity : KitActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var ticker: Runnable? = null
    /** A run is on (quick or full): back asks before stopping it. */
    private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showStart()
    }

    override fun onDestroy() {
        stopRun()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!running) { goBack?.invoke(); return }
        Sheet(this, "Stop the check?").text("Nothing is saved from an unfinished run.")
            .button("Stop", danger = true) { stopRun(); showStart() }.button("Keep going").show()
    }

    /** What the arrow at the top and the phone's own back do here; null = nothing to go back to while something runs. */
    private var goBack: (() -> Unit)? = null
    /** The row on the start page that led here. */
    private var opened: String? = null

    /**
     * Another screen: it opens out of the row that was tapped, the start page ([start]) comes back from under it, and a next
     * step of the same thing (the same [title]) moves on from the one before.
     */
    private fun screen(title: String, icon: LineIcon.Kind, state: String? = null, start: Boolean = false, back: (() -> Unit)? = null, build: () -> Unit) {
        val first = fresh
        val same = !first && !start && view.name.text.toString() == title
        val old = if (same) Morph.parts(root) else emptyList()
        val row = rows[opened]
        fresh = false; goBack = back
        if (same) root.removeAllViews() else { stage.next(under = start); view.setSky(SkyDrawable(Style.BG, haze = false)) }
        group = null; rows.clear(); open.clear()
        view.head(title, icon, state, back)
        build()
        if (same) { Morph.run(old, root, fold = true); stage.goOn(); return }
        stage.ready()
        if (start && !first) stage.back(rows[opened]) else stage.open(row)
    }
    /** Nothing has been shown yet. */
    private var fresh = true

    private fun stopRun() {
        if (exploreRunning) ObdManager.cancelExplore()
        if (teachRunning) ObdManager.endTeach()
        teachRunning = false
        exploreRunning = false
        running = false
        ObdManager.diagnosing = false
        ticker?.let { handler.removeCallbacks(it) }; ticker = null
    }

    // --- Screens -----------------------------------------------------------------------------------

    private fun showStart(): Unit = screen("Diagnostics", LineIcon.Kind.PULSE, if (ObdManager.isConnected()) "Adapter connected - ready" else "Adapter not connected", start = true, back = { finish() }) {
        val connected = ObdManager.isConnected()
        if (!connected) kit.warnCard("The adapter isn't connected. Switch the ignition on (or start the engine) with the adapter in, " +
            "and wait until Car data says Connected.")
        kit.header("Checks")
        option("Quick check", "About 30 seconds · ignition on or engine running", LineIcon.Kind.BOLT, connected) { runQuick() }
        option("Full test", "About 5 minutes · parked, engine running (best when warm) · you follow 4 steps", LineIcon.Kind.SEARCH, connected) { runFull() }
        kit.header("Get to know the car")
        option("Teach the car", "About 5 minutes · parked, ignition on · you open each door, switch each light on and off, pull the handbrake, turn the steering wheel - and the app learns which signals they are, so the 3D car can show them", LineIcon.Kind.CAP, connected) { runTeach() }
        option("Explore the car", "About 10-15 minutes · parked, ignition on (engine idling is best) · finds the car's computers and what they share, for a report to study", LineIcon.Kind.COMPASS, connected) { runExplore() }
        kit.text("Read-only: the app only asks the car questions. It never clears codes or changes anything.")
        val reports = listOf(
            Triple("Car explorer", prefs.exploreReport, 1), Triple("What the steering wheel showed", prefs.steeringReport, 3), Triple("What the car showed", prefs.teachReport, 1),
        ).filter { it.second.isNotBlank() }
        if (reports.isNotEmpty()) kit.header("Reports")
        reports.forEach { (name, rep, line) -> option(name, rep.lineSequence().drop(line).firstOrNull() ?: "", LineIcon.Kind.LIST) { showReport(name, rep) } }
        val history = Diagnostics.decode(prefs.diagResults).reversed()
        if (history.isNotEmpty()) kit.header("Earlier results")
        history.forEach { r -> option("${if (r.full) "Full test" else "Quick check"} · ${date(r.at)}", r.summary(), if (r.full) LineIcon.Kind.SEARCH else LineIcon.Kind.BOLT) { showResult(r) } }
    }

    private fun option(name: String, sub: String, icon: LineIcon.Kind, enabled: Boolean = true, onClick: () -> Unit) =
        kit.navRow(name, sub, icon, enabled = enabled) { opened = name; onClick() }

    private var exploreRunning = false

    /** The car explorer (obd/Explorer): read questions only, a few minutes, parked. */
    private fun runExplore() {
        val snap = ObdManager.latest
        if (!ObdManager.isConnected()) { alert("Adapter not connected", "Switch the ignition on with the adapter in, then try again."); return }
        if ((snap?.speedKmh ?: 0) > 3) { alert("Park first", "The explorer only runs with the car standing still."); return }
        Sheet(this, "Explore the car?")
            .text("For 10-15 minutes the app asks every computer in the car what it is and what it shares - " +
                "read questions only, nothing is changed. The normal readings pause meanwhile. Keep the ignition on.\n\n" +
                "Battery: easiest with the engine idling. With the engine off, do it after a longer drive with the lights, " +
                "fan and rear heater off - the scan stops by itself if the battery drops below 11.5 V.\n\n" +
                "The report goes into the drive log (no chassis number), so you can share it.")
            .button("Start") { startExplore() }.button("Cancel").show()
    }

    private fun startExplore() {
        running = true; exploreRunning = true
        lateinit var status: TextView
        screen("Exploring the car", LineIcon.Kind.COMPASS) {
            status = words("Starting…", Style.TEXT, 20f)
            words("Read questions only. Keep the ignition on; you can stop at any time.", Style.QUIET, 15f)
            kit.button("Exploring…", accent = true, enabled = false, busy = true) { }
            kit.button("Stop", danger = true, icon = LineIcon.Kind.STOP) { stopRun(); showStart() }
        }
        DriveLog.log("EXPLORE: started (read questions only)")
        val ok = ObdManager.explore { r -> handler.post { exploreDone(r) } }
        if (!ok) { stopRun(); alert("Couldn't start", "The adapter isn't connected, or the explorer is already running."); showStart(); return }
        tick(1_000) {
            val p = ObdManager.exploreProgress
            if (p.isNotEmpty()) status.text = p
            running
        }
    }

    private fun exploreDone(r: com.daand.drivemusic.obd.Explorer.Report) {
        exploreRunning = false
        stopRun()
        val report = com.daand.drivemusic.obd.Explorer.text(r, date(r.at))
        prefs.exploreReport = report
        report.lines().filter { it.isNotBlank() }.forEach { DriveLog.log("EXPLORE: $it") }
        if (!isFinishing && !isDestroyed) showExplore(report)
    }

    private fun showExplore(report: String) = showReport("Car explorer", report)

    private fun showReport(heading: String, report: String): Unit = screen(heading, LineIcon.Kind.LIST, back = { showStart() }) {
        kit.addCard(TextView(this).apply {
            text = report; textSize = 12f; typeface = Typeface.MONOSPACE; setTextColor(Style.TEXT); setTextIsSelectable(true)
            background = Style.glass(dp(Style.R_GLASS).toFloat()); setPadding(dp(16), dp(14), dp(16), dp(14))
        })
        kit.button("Share", accent = true) { share(report, "Share the report") }
    }

    private fun share(words: String, title: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, words), title))

    // --- Teach the car (obd/Teach) ------------------------------------------------------------------

    private var teachRunning = false
    private val taught = LinkedHashMap<String, com.daand.drivemusic.obd.Teach.Result>()
    private var teachRest: com.daand.drivemusic.obd.Sample = emptyMap()
    private val teachNoisy = HashSet<com.daand.drivemusic.obd.Teach.Bit>()

    private fun runTeach() {
        if (!ObdManager.isConnected()) { alert("Adapter not connected", "Switch the ignition on with the adapter in, then try again."); return }
        if ((ObdManager.latest?.speedKmh ?: 0) > 3) { alert("Park first", "Teaching only runs with the car standing still."); return }
        Sheet(this, "Teach the car?")
            .text("Parked with the ignition on, you do one thing at a time - open a door, switch a light on - and tap " +
                "Read. The app reads the body computer each time (read questions only, nothing is changed) and notes which " +
                "signals changed. Skip anything you can't or don't want to do.\n\n" +
                "The normal readings pause meanwhile. It stops by itself if the battery drops below 11.5 V.")
            .button("Next") { pickTeachKind() }.button("Cancel").show()
    }

    /** What to teach: the body computer's doors and lights, the handbrake (instrument cluster), or the steering wheel. */
    private fun pickTeachKind() {
        val t = com.daand.drivemusic.obd.Teach
        Sheet(this, "What to teach?")
            .item("Doors, lights and pedals", icon = LineIcon.Kind.CAR) { pickTeachSteps() }
            .item("Handbrake (handrem)", icon = LineIcon.Kind.PARKING) { startTeach(t.stepsFor(t.CLUSTER), t.CLUSTER) }
            .item("Steering wheel (stuur)", icon = LineIcon.Kind.REFRESH) { startSteering() }.show()
    }

    /** The data blocks found for [c] last time (so the search for them runs once), as a computer to read. */
    private fun knownBlocks(c: com.daand.drivemusic.obd.Teach.Computer): com.daand.drivemusic.obd.Teach.Computer {
        if (c.ids.isNotEmpty()) return c
        val t = com.daand.drivemusic.obd.Teach
        return c.copy(ids = t.blocksFromJson(prefs.teachBlocks)[c.request].orEmpty())
    }

    /** Keep the blocks [c] answered, once teaching has found them. */
    private fun rememberBlocks(c: com.daand.drivemusic.obd.Teach.Computer) {
        val t = com.daand.drivemusic.obd.Teach
        val found = ObdManager.teachBlocks
        if (found.isEmpty() || c.request == t.BODY.request) return
        val all = LinkedHashMap(t.blocksFromJson(prefs.teachBlocks)); all[c.request] = found
        prefs.teachBlocks = t.blocksToJson(all)
    }

    /** Which steps to teach this time: the ones not taught yet are ticked (redo any of the others by ticking them). */
    private fun pickTeachSteps() {
        val t = com.daand.drivemusic.obd.Teach
        val before = t.fromJson(prefs.teachMap)
        val steps = t.stepsFor(t.BODY)
        val ticked = BooleanArray(steps.size) { before[steps[it].key]?.found.isNullOrEmpty() }
        val sheet = Sheet(this, "What to teach this time?")
        steps.forEachIndexed { i, st -> sheet.tick(st.title + if (before[st.key]?.found.isNullOrEmpty()) "" else " · taught", ticked[i]) { ticked[i] = it } }
        sheet.button("Start") {
            val plan = steps.filterIndexed { i, _ -> ticked[i] }
            if (plan.isEmpty()) alert("Nothing ticked", "Tick at least one thing to teach.") else startTeach(plan, t.BODY)
        }.button("Cancel").show()
    }

    private var teachPlan: List<com.daand.drivemusic.obd.Teach.Step> = emptyList()

    private var teachComputer = com.daand.drivemusic.obd.Teach.BODY

    private fun startTeach(plan: List<com.daand.drivemusic.obd.Teach.Step>, computer: com.daand.drivemusic.obd.Teach.Computer) {
        taught.clear(); teachNoisy.clear(); teachRest = emptyMap(); teachPlan = plan
        teachComputer = computer
        val ok = ObdManager.teach(knownBlocks(computer)) { why -> handler.post { teachEnded(why) } }
        if (!ok) { alert("Couldn't start", "The adapter isn't connected, or the explorer or teaching is already running."); return }
        running = true; teachRunning = true
        DriveLog.log("TEACH: started (read questions only, ${computer.name}, ${plan.size} step(s))")
        val cluster = computer.request != com.daand.drivemusic.obd.Teach.BODY.request
        teachScreen("Before we start", (if (cluster) "Handbrake (handrem) down, in neutral (neutraal), feet off the pedals, engine off or idling." else
            "Close all doors, the tailgate (achterklep) and bonnet (motorkap). All lights off, indicators off, wipers off, " +
            "handbrake (handrem) up, in neutral (neutraal), feet off the pedals.") +
            "\n\nThen keep your hands off for a moment: the app reads the car " +
            "three times, to learn which signals change by themselves.", null)
        val samples = ArrayList<com.daand.drivemusic.obd.Sample>()
        // The first time, the computer's data blocks are searched for (read questions only, up to a minute).
        val progress = words("", Style.QUIET, 15f)
        tick(500) { progress.text = ObdManager.teachProgress; teachRunning && samples.isEmpty() }
        fun next() {
            ObdManager.teachRead { sample -> handler.post {
                if (!teachRunning) return@post
                samples += sample
                if (sample.isEmpty()) { teachFail("The ${teachComputer.name} didn't answer. Is the ignition on?"); return@post }
                if (samples.size < 3) next()
                else {
                    teachNoisy += com.daand.drivemusic.obd.Teach.noisy(samples)
                    teachRest = samples.last()
                    teachStep(0)
                }
            } }
        }
        next()
    }

    /** One screen of the teaching: [heading], what to do, the Read button (null = reading, wait), and [extra] buttons. */
    private fun teachScreen(heading: String, what: String, read: (() -> Unit)?, vararg extra: Pair<String, () -> Unit>) = screen("Teach the car", LineIcon.Kind.CAP) {
        words(heading, Style.SOFT, 15f)
        words(what, Style.TEXT, 22f)
        kit.button(if (read == null) "Reading… keep it like this" else "Done - Read", accent = true, enabled = read != null, busy = read == null) { read?.invoke() }
        if (read != null) for ((label, act) in extra) kit.button(label, icon = if (label.startsWith("Skip")) LineIcon.Kind.NEXT else LineIcon.Kind.REPEAT) { act() }
        if (read != null) { if (taught.isEmpty()) kit.button("Stop", danger = true, icon = LineIcon.Kind.STOP) { teachFinish() } else kit.button("Finish and save", icon = LineIcon.Kind.SAVE) { teachFinish() } }
    }

    /** Read once, then [then] with the reading (on the main thread, if still teaching). No answer is not "nothing changed": it ends. */
    private fun teachReadThen(then: (com.daand.drivemusic.obd.Sample) -> Unit) =
        ObdManager.teachRead { r -> handler.post {
            if (r.isEmpty()) teachEnded("The ${teachComputer.name} stopped answering. Is the ignition on?")
            else if (teachRunning) then(r)
        } }

    private fun stepHeading(i: Int, part: String = "") =
        "Step ${i + 1} of ${teachPlan.size} · ${teachPlan[i].title}" + if (part.isEmpty()) "" else " · $part"

    /** Step [i]: get ready (if it needs to), do it, undo it, back to normal (if it needs to). */
    private fun teachStep(i: Int) {
        if (i >= teachPlan.size) { teachFinish(); return }
        val st = teachPlan[i]
        val skip = "Skip this one" to { teachBackToNormal(i) }
        val prep = st.prep
        if (prep == null) { teachDo(i); return }
        teachScreen(stepHeading(i, "get ready"), prep, {
            teachScreen(stepHeading(i, "get ready"), prep, null)
            teachReadThen { r -> teachRest = r; teachDo(i) }
        }, skip)
    }

    private fun teachDo(i: Int) {
        val st = teachPlan[i]
        teachScreen(stepHeading(i), st.action, {
            teachScreen(stepHeading(i), st.action, null)
            teachReadThen { done -> teachUndo(i, com.daand.drivemusic.obd.Teach.stepChanges(teachRest, done, teachNoisy)) }
        }, "Skip this one" to { teachBackToNormal(i) })
    }

    /** After a step that set the car up first (or skipping it): everything back to normal, read as the next start. */
    private fun teachBackToNormal(i: Int) {
        val after = teachPlan[i].after ?: run { teachStep(i + 1); return }
        teachScreen(stepHeading(i, "back to normal"), after, {
            teachScreen(stepHeading(i, "back to normal"), after, null)
            teachReadThen { r -> teachRest = r; teachStep(i + 1) }
        })
    }

    private fun teachUndo(i: Int, found: List<com.daand.drivemusic.obd.Teach.Change>) {
        val st = teachPlan[i]
        val seen = if (found.isEmpty()) "No signal changed for that one." else "Got it: ${found.size} signal(s) changed."
        teachScreen(stepHeading(i, "undo") + "\n$seen", st.undo, {
            teachScreen(stepHeading(i, "undo"), st.undo, null)
            teachReadThen { undone ->
                val t = com.daand.drivemusic.obd.Teach
                val stuck = t.stuck(found, teachRest, undone)
                // Anything else that moved meanwhile changes by itself: leave it out from now on.
                val foundBits = found.map { it.bit }.toSet()
                teachNoisy += t.changes(teachRest, undone).map { it.bit }.filter { it !in foundBits }
                taught[st.key] = com.daand.drivemusic.obd.Teach.Result(found, stuck)
                DriveLog.log("TEACH: ${st.title}: " + (if (found.isEmpty()) "no change seen" else found.joinToString(", ")))
                teachRest = undone
                if (st.after != null) teachBackToNormal(i) else teachStep(i + 1)
            }
        }, "Something went wrong - redo this step" to { teachRedo(i) })
    }

    /** Back to how it was before the step, read that, and do the step again. */
    private fun teachRedo(i: Int) {
        val st = teachPlan[i]
        val back = listOfNotNull(st.undo, st.after).joinToString(" ")
        teachScreen(stepHeading(i, "redo"), "Put everything back as it was before this step. $back", {
            teachScreen(stepHeading(i, "redo"), "Put everything back as it was before this step.", null)
            teachReadThen { r -> teachRest = r; teachStep(i) }
        })
    }

    private fun teachFail(why: String) {
        ObdManager.endTeach(); teachRunning = false; running = false
        DriveLog.log("TEACH: stopped - $why")
        alert("Teaching stopped", why)
        showStart()
    }

    private fun teachFinish() {
        if (!teachRunning) return
        ObdManager.endTeach(); teachRunning = false; running = false
        if (taught.isEmpty()) { DriveLog.log("TEACH: stopped, nothing taught"); showStart(); return }
        val t = com.daand.drivemusic.obd.Teach
        // Keep what was taught before for steps skipped this time.
        val all = LinkedHashMap(t.fromJson(prefs.teachMap)).apply { putAll(taught) }
        val report = t.report(all, teachNoisy.size, date(System.currentTimeMillis()))
        rememberBlocks(teachComputer)
        prefs.teachMap = t.toJson(all)
        ObdManager.reloadLearned()
        prefs.teachReport = report
        DriveLog.log("TEACH: saved ${taught.size} step(s), ${teachNoisy.size} bit(s) left out as changing by themselves")
        showReport("Taught the car", report)
    }

    /** The adapter side ended (monitor stopped, battery, idle); [why] null = we ended it. */
    private fun teachEnded(why: String?) {
        if (why == null || !teachRunning) return
        if (taught.isNotEmpty()) { teachFinish(); alert("Teaching stopped", why) } else teachFail(why)
    }

    // --- Teach the steering wheel (obd/SteeringDecode) ------------------------------------------------

    private val steerRec = ArrayList<MutableList<com.daand.drivemusic.obd.Sample>>()
    @Volatile private var steerRecording = -1

    private fun startSteering() {
        val phases = com.daand.drivemusic.obd.SteeringDecode.Phase.values()
        Sheet(this, "Teach the steering wheel?")
            .text("Parked, ignition on (the engine may idle). In ${phases.size} steps you hold the wheel straight, turn it fully left, " +
                "back to straight, fully right, back to straight, while the app records the steering sensor (read questions only, nothing " +
                "is changed). Turn slowly and smoothly. Each step takes a few seconds; the first time the app first looks for the " +
                "sensor's data blocks (up to a minute).\n\nThe app then works out which number is the wheel angle. Stops by itself " +
                "if the battery drops below 11.5 V.")
            .button("Start") { beginSteering() }.button("Cancel").show()
    }

    private fun beginSteering() {
        val t = com.daand.drivemusic.obd.Teach
        steerRec.clear(); repeat(com.daand.drivemusic.obd.SteeringDecode.Phase.values().size) { steerRec.add(java.util.Collections.synchronizedList(ArrayList())) }
        steerRecording = -1; teachComputer = t.STEERING
        val ok = ObdManager.teach(knownBlocks(t.STEERING)) { why -> handler.post { steerEnded(why) } }
        if (!ok) { alert("Couldn't start", "The adapter isn't connected, or the explorer or teaching is already running."); return }
        running = true; teachRunning = true
        DriveLog.log("TEACH: steering wheel started (read questions only, steering sensor)")
        teachScreen("Steering wheel", "Looking for the steering sensor…", null)
        val progress = words("", Style.QUIET, 15f)
        var first = true
        tick(500) { progress.text = ObdManager.teachProgress; teachRunning && first }
        ObdManager.teachRead { sample -> handler.post {
            first = false
            if (!teachRunning) return@post
            if (sample.isEmpty()) { teachFail("The steering sensor didn't answer. Is the ignition on?"); return@post }
            rememberBlocks(t.STEERING)
            steerPhase(0)
        } }
    }

    private fun steerHeading(i: Int) = "Step ${i + 1} of ${steerRec.size} · ${com.daand.drivemusic.obd.SteeringDecode.Phase.values()[i].title}"

    private fun steerPhase(i: Int) {
        val ph = com.daand.drivemusic.obd.SteeringDecode.Phase.values()[i]
        steerRec[i].clear()
        teachScreen(steerHeading(i), ph.todo, { steerRecord(i) })
    }

    private fun steerRecord(i: Int) {
        val ph = com.daand.drivemusic.obd.SteeringDecode.Phase.values()[i]
        steerRec[i].clear()
        lateinit var count: TextView
        screen("Teach the car", LineIcon.Kind.CAP) {
            words(steerHeading(i), Style.SOFT, 15f)
            words(ph.todo, Style.TEXT, 22f)
            count = words("Recording… 0 readings", Style.TEXT, 17f, "count")
            kit.button("Done - this step is finished", accent = true) {
                steerRecording = -1
                ObdManager.teachRecordStop()
                if (steerRec[i].size < 3) {
                    alert("Too short", "Only ${steerRec[i].size} reading(s) - keep recording a few seconds. Do this step again.")
                    steerPhase(i)
                } else if (i + 1 < steerRec.size) steerPhase(i + 1) else steerFinish()
            }
        }
        steerRecording = i
        ObdManager.teachRecord { sample -> if (steerRecording == i && sample.isNotEmpty()) steerRec[i] += sample }
        tick(300) { count.text = "Recording… ${steerRec[i].size} readings"; teachRunning && steerRecording == i }
    }

    private fun steerFinish() {
        val sd = com.daand.drivemusic.obd.SteeringDecode
        ObdManager.endTeach(); teachRunning = false; running = false
        val result = sd.decode(com.daand.drivemusic.obd.SteeringDecode.Recording(steerRec.map { it.toList() }))
        val report = sd.report(result, date(System.currentTimeMillis()))
        prefs.steeringReport = report
        result.mapping?.let { prefs.steeringMap = sd.toJson(it); ObdManager.reloadLearned() }
        DriveLog.log("TEACH: steering wheel " + (result.mapping?.let { "learned: ${it.field}" } ?: "not found: ${result.why}"))
        showReport("Taught the steering wheel", report)
    }

    private fun steerEnded(why: String?) {
        if (why == null || !teachRunning) return
        teachFail(why)
    }

    private fun runQuick() {
        if (!ObdManager.isConnected()) { alert("Adapter not connected", "Switch the ignition on with the adapter in, then try again."); return }
        running = true
        lateinit var status: TextView
        screen("Quick check", LineIcon.Kind.BOLT) {
            status = words("Reading the car: every value and the fault codes…", Style.TEXT, 20f)
            kit.button("Reading the car…", accent = true, enabled = false, busy = true) { }
        }
        val startedAt = System.currentTimeMillis()
        ObdManager.diagnosing = true
        ObdManager.requestCodes()
        // Misfire counters (mode 06), read on the poll thread between readings.
        val misfires = java.util.concurrent.atomic.AtomicReference<Map<Int, Int>?>(null)
        val misfiresDone = java.util.concurrent.atomic.AtomicBoolean(false)
        if (!ObdManager.onAdapter { s -> misfires.set(Diagnostics.misfires(s.onBoardTests(MISFIRE_MIDS))); misfiresDone.set(true) })
            misfiresDone.set(true)
        tick(500) {
            val snap = ObdManager.latest
            val codesIn = snap != null && (snap.storedReadAt ?: 0) >= startedAt && (snap.codesReadAt ?: 0) >= startedAt
            val waited = System.currentTimeMillis() - startedAt
            if ((codesIn && misfiresDone.get()) || waited > 25_000) {
                stopRun()
                if (snap == null || snap.at < startedAt) { screen("Quick check", LineIcon.Kind.BOLT, back = { showStart() }) { kit.warnCard("The car didn't answer. Is the ignition on?", "Try again") { runQuick() } }; return@tick false }
                finish(Diagnostics.Result(System.currentTimeMillis(), false,
                    Diagnostics.quick(snap, ObdManager.catalyst, misfires.get()?.takeIf { it.isNotEmpty() })))
                false
            } else { status.text = "Reading the car… ${waited / 1000} s"; true }
        }
    }

    private fun runFull() {
        val snap = ObdManager.latest?.takeIf { ObdManager.isConnected() && System.currentTimeMillis() - it.at < 30_000 }
        if (snap == null || !snap.engineRunning) { alert("Start the engine first", "The full test measures the running engine."); return }
        if ((snap.speedKmh ?: 0) > 3) { alert("Park first", "The full test only runs with the car standing still."); return }
        running = true
        ObdManager.diagnosing = true
        ObdManager.requestCodes()
        DriveLog.log("DIAGNOSTICS: full test started")
        val test = Diagnostics.FullTest()
        val misfires = java.util.concurrent.atomic.AtomicReference<Map<Int, Int>?>(null)
        ObdManager.onAdapter { s -> misfires.set(Diagnostics.misfires(s.onBoardTests(MISFIRE_MIDS))) }
        runStep(test, 0) {
            val last = ObdManager.latest ?: snap
            val quick = Diagnostics.quick(last, ObdManager.catalyst, misfires.get()?.takeIf { it.isNotEmpty() })
                .filter { it.id != "trim" }   // measured per step (idle and 2500 rpm)
            val steps = test.evaluate()
            // A cold engine: the test's own temperature line says why the mixture wasn't judged - not twice.
            val merged = if (steps.any { it.id == "warm" }) quick.filter { it.id != "coolant" } + steps else quick + steps
            finish(Diagnostics.Result(System.currentTimeMillis(), true, merged))
        }
    }

    private fun runStep(test: Diagnostics.FullTest, i: Int, done: () -> Unit) {
        val steps = Step.values()
        if (i >= steps.size) { stopRun(); done(); return }
        val step = steps[i]
        val count = TextView(this).apply { textSize = 34f; typeface = Ui.LIGHT; setTextColor(Style.TEXT); fontFeatureSettings = Style.TABULAR }
        val ring = Ring(this, 0f, Style.PRIMARY)
        lateinit var live: TextView
        screen("Full test", LineIcon.Kind.SEARCH, "Step ${i + 1} of ${steps.size}") {
            words(step.title, Style.SOFT, 15f)
            words(step.todo, Style.TEXT, 22f)
            kit.addCard(FrameLayout(this).apply {
                Morph.key(this, "countdown"); setPadding(0, dp(18), 0, dp(10))
                addView(ring, FrameLayout.LayoutParams(dp(150), dp(150), Gravity.CENTER)); addView(count, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            })
            live = words("", Style.QUIET, 16f, "live").apply { gravity = Gravity.CENTER }
            kit.button("Stop the test", danger = true, icon = LineIcon.Kind.STOP) { stopRun(); showStart() }
        }
        val startedAt = System.currentTimeMillis()
        var lastAt = 0L
        tick(500) {
            val s = ObdManager.latest
            if (s != null && s.at != lastAt && s.at >= startedAt) {
                lastAt = s.at
                if (!test.add(step, s)) {
                    stopRun()
                    DriveLog.log("DIAGNOSTICS: full test stopped - ${test.aborted}")
                    alert("Test stopped", (test.aborted ?: "").replaceFirstChar { it.uppercase() } + ".")
                    showStart()
                    return@tick false
                }
                live.text = liveLine(s)
            }
            val left = step.seconds - ((System.currentTimeMillis() - startedAt) / 1000).toInt()
            if (left <= 0) { runStep(test, i + 1, done); false } else { count.text = "$left"; ring.to(1f - left / step.seconds.toFloat()); true }
        }
    }

    private fun finish(r: Diagnostics.Result) {
        val p = prefs
        p.diagResults = Diagnostics.encode(Diagnostics.decode(p.diagResults) + r)
        DriveLog.log("DIAGNOSTICS: ${if (r.full) "full test" else "quick check"} - ${r.summary()}")
        showResult(r)
    }

    private fun showResult(r: Diagnostics.Result): Unit = screen(if (r.full) "Full test" else "Quick check", if (r.full) LineIcon.Kind.SEARCH else LineIcon.Kind.BOLT, date(r.at), back = { showStart() }) {
        words(r.summary(), Style.TEXT, 20f)
        val order = listOf(Diagnostics.Verdict.BAD, Diagnostics.Verdict.WARN, Diagnostics.Verdict.OK, Diagnostics.Verdict.INFO)
        r.checks.sortedBy { order.indexOf(it.verdict) }.forEach { c -> checkRow(c) }
        if (r.checks.isEmpty()) kit.warnCard("Nothing could be measured - did the car answer?")
        kit.button("Share", accent = true) { share(r.text(date(r.at)), "Share the result") }
    }

    // --- Pieces --------------------------------------------------------------------------------------

    private fun liveLine(s: CarSnapshot): String = listOfNotNull(
        s.rpm?.let { "$it rpm" }, s.volts?.let { "%.1f V".format(Locale.US, it) }, s.coolantC?.let { "$it °C" },
        s.extra[0x06]?.let { st -> "trim %+.0f%%".format(Locale.US, st + (s.extra[0x07] ?: 0.0)) },
    ).joinToString("   ·   ")

    /** Repeats [body] every [ms] while it returns true and a run is on. */
    private fun tick(ms: Long, body: () -> Boolean) {
        ticker?.let { handler.removeCallbacks(it) }
        val r = object : Runnable { override fun run() { if (body() && running) handler.postDelayed(this, ms) } }
        ticker = r
        handler.post(r)
    }

    private fun checkRow(c: Diagnostics.Check) {
        val (color, kind) = when (c.verdict) {
            Diagnostics.Verdict.OK -> Style.GREEN to LineIcon.Kind.CHECK
            Diagnostics.Verdict.WARN -> Style.AMBER to LineIcon.Kind.WARN
            Diagnostics.Verdict.BAD -> Style.DANGER to LineIcon.Kind.CLOSE
            Diagnostics.Verdict.INFO -> Style.SOFT to LineIcon.Kind.INFO
        }
        kit.add(kit.line(c.title, c.detail, lead = Ui.icon(this, kind, 26, color)), true)
    }

    /** Words on the page itself, large where you read them from the driver's seat; [key] = the same ones when the page moves on. */
    private fun words(t: String, color: Int, size: Float, key: String = t) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); setLineSpacing(dp(2).toFloat(), 1f); setPadding(dp(6), dp(6), dp(6), dp(6)); Morph.key(this, key)
        if (size > 15f) typeface = Ui.MEDIUM
    }.also { kit.addCard(it) }

    private fun alert(t: String, m: String) { Sheet(this, t).text(m).button("OK").show() }

    private fun date(at: Long) = SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(at))

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        /** Mode 06 misfire monitors for cylinders 1-4. */
        val MISFIRE_MIDS = listOf(0xA2, 0xA3, 0xA4, 0xA5)
    }
}
