package com.daand.drivemusic

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.Diagnostics
import com.daand.drivemusic.obd.Diagnostics.Step
import com.daand.drivemusic.obd.ObdManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Health checks on demand through the OBD adapter: a quick check (one full reading with the fault codes)
 * or a guided full test (parked, engine running, four steps). Only reads - the judging is in
 * [Diagnostics]; the adapter is used through ObdManager's own poll loop, never directly from here.
 */
@SuppressLint("SetTextI18n")
class DiagnosticsActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private var ticker: Runnable? = null
    /** A run is on (quick or full): back asks before stopping it. */
    private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        DriveLog.init(this)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(14)) }
        val content = ScrollView(this).apply { setBackgroundColor(Style.BG); addView(root) }
        setContentView(content)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        window.statusBarColor = Style.BG
        window.navigationBarColor = Style.BG
        showStart()
    }

    override fun onDestroy() {
        stopRun()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!running) { @Suppress("DEPRECATION") super.onBackPressed(); return }
        AlertDialog.Builder(this).setTitle("Stop the check?").setMessage("Nothing is saved from an unfinished run.")
            .setPositiveButton("Stop") { _, _ -> stopRun(); showStart() }
            .setNegativeButton("Keep going", null).show()
    }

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

    private fun showStart() {
        root.removeAllViews()
        header("Diagnostics") { finish() }
        val connected = ObdManager.isConnected()
        text(if (connected) "Adapter connected - ready." else
            "The adapter isn't connected. Switch the ignition on (or start the engine) with the adapter in, " +
                "and wait until Car data says Connected.", if (connected) Style.TEXT2 else Style.AMBER, 15f)
        bigButton("Quick check", "About 30 seconds · ignition on or engine running", LineIcon.Kind.BOLT, connected) { runQuick() }
        bigButton("Full test", "About 5 minutes · parked, engine running (best when warm) · you follow 4 steps", LineIcon.Kind.SEARCH, connected) { runFull() }
        bigButton("Teach the car", "About 5 minutes · parked, ignition on · you open each door, switch each light on and off, pull the handbrake, turn the steering wheel - and the app learns which signals they are, so the 3D car can show them", LineIcon.Kind.CAP, connected) { runTeach() }
        bigButton("Explore the car", "About 10-15 minutes · parked, ignition on (engine idling is best) · finds the car's computers and what they share, for a report to study", LineIcon.Kind.COMPASS, connected) { runExplore() }
        text("Read-only: the app only asks the car questions. It never clears codes or changes anything.", Style.TEXT2, 13f)
        Prefs(this).exploreReport.takeIf { it.isNotBlank() }?.let { rep ->
            label("Car explorer")
            row("Last report", rep.lineSequence().drop(1).firstOrNull() ?: "") { showExplore(rep) }
        }
        Prefs(this).steeringReport.takeIf { it.isNotBlank() }?.let { rep ->
            label("Steering wheel")
            row("What the wheel showed", rep.lineSequence().drop(3).firstOrNull() ?: "") { showReport("Taught the steering wheel", rep) }
        }
        Prefs(this).teachReport.takeIf { it.isNotBlank() }?.let { rep ->
            label("Taught")
            row("What the car showed", rep.lineSequence().drop(1).firstOrNull() ?: "") { showReport("Taught the car", rep) }
        }
        val history = Diagnostics.decode(Prefs(this).diagResults).reversed()
        if (history.isNotEmpty()) {
            label("Earlier results")
            history.forEach { r ->
                row("${if (r.full) "Full test" else "Quick check"} · ${date(r.at)}", r.summary()) { showResult(r, saved = true) }
            }
        }
    }

    private var exploreRunning = false

    /** The car explorer (obd/Explorer): read questions only, a few minutes, parked. */
    private fun runExplore() {
        val snap = ObdManager.latest
        if (!ObdManager.isConnected()) { alert("Adapter not connected", "Switch the ignition on with the adapter in, then try again."); return }
        if ((snap?.speedKmh ?: 0) > 3) { alert("Park first", "The explorer only runs with the car standing still."); return }
        AlertDialog.Builder(this).setTitle("Explore the car?")
            .setMessage("For 10-15 minutes the app asks every computer in the car what it is and what it shares - " +
                "read questions only, nothing is changed. The normal readings pause meanwhile. Keep the ignition on.\n\n" +
                "Battery: easiest with the engine idling. With the engine off, do it after a longer drive with the lights, " +
                "fan and rear heater off - the scan stops by itself if the battery drops below 11.5 V.\n\n" +
                "The report goes into the drive log (no chassis number), so you can share it.")
            .setPositiveButton("Start") { _, _ -> startExplore() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun startExplore() {
        running = true; exploreRunning = true
        root.removeAllViews()
        header("Exploring the car", null)
        val status = text("Starting…", Style.TEXT, 18f)
        text("Read questions only. Keep the ignition on; you can stop at any time.", Style.TEXT2, 13f)
        button("Stop", danger = true) { stopRun(); showStart() }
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
        Prefs(this).exploreReport = report
        report.lines().filter { it.isNotBlank() }.forEach { DriveLog.log("EXPLORE: $it") }
        if (!isFinishing && !isDestroyed) showExplore(report)
    }

    private fun showExplore(report: String) = showReport("Car explorer", report)

    private fun showReport(heading: String, report: String) {
        root.removeAllViews()
        header(heading) { showStart() }
        root.addView(TextView(this).apply {
            text = report; textSize = 12f; typeface = Typeface.MONOSPACE; setTextColor(Style.TEXT); setTextIsSelectable(true)
            background = Style.rounded(Style.SURFACE, dp(Style.R_CARD).toFloat()); setPadding(dp(12), dp(12), dp(12), dp(12))
        }, lp(top = 8))
        button("Share") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, report), "Share the report"))
        }
        button("Back") { showStart() }
    }

    // --- Teach the car (obd/Teach) ------------------------------------------------------------------

    private var teachRunning = false
    private val taught = LinkedHashMap<String, com.daand.drivemusic.obd.Teach.Result>()
    private var teachRest: com.daand.drivemusic.obd.Sample = emptyMap()
    private val teachNoisy = HashSet<com.daand.drivemusic.obd.Teach.Bit>()

    private fun runTeach() {
        if (!ObdManager.isConnected()) { alert("Adapter not connected", "Switch the ignition on with the adapter in, then try again."); return }
        if ((ObdManager.latest?.speedKmh ?: 0) > 3) { alert("Park first", "Teaching only runs with the car standing still."); return }
        AlertDialog.Builder(this).setTitle("Teach the car?")
            .setMessage("Parked with the ignition on, you do one thing at a time - open a door, switch a light on - and tap " +
                "Read. The app reads the body computer each time (read questions only, nothing is changed) and notes which " +
                "signals changed. Skip anything you can't or don't want to do.\n\n" +
                "The normal readings pause meanwhile. It stops by itself if the battery drops below 11.5 V.")
            .setPositiveButton("Next") { _, _ -> pickTeachKind() }
            .setNegativeButton("Cancel", null).show()
    }

    /** What to teach: the body computer's doors and lights, the handbrake (instrument cluster), or the steering wheel. */
    private fun pickTeachKind() {
        val t = com.daand.drivemusic.obd.Teach
        AlertDialog.Builder(this).setTitle("What to teach?")
            .setItems(arrayOf("Doors, lights and pedals", "Handbrake (handrem)", "Steering wheel (stuur)")) { _, i ->
                when (i) {
                    0 -> pickTeachSteps()
                    1 -> startTeach(t.stepsFor(t.CLUSTER), t.CLUSTER)
                    else -> startSteering()
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** The data blocks found for [c] last time (so the search for them runs once), as a computer to read. */
    private fun knownBlocks(c: com.daand.drivemusic.obd.Teach.Computer): com.daand.drivemusic.obd.Teach.Computer {
        if (c.ids.isNotEmpty()) return c
        val t = com.daand.drivemusic.obd.Teach
        return c.copy(ids = t.blocksFromJson(Prefs(this).teachBlocks)[c.request].orEmpty())
    }

    /** Keep the blocks [c] answered, once teaching has found them. */
    private fun rememberBlocks(c: com.daand.drivemusic.obd.Teach.Computer) {
        val t = com.daand.drivemusic.obd.Teach
        val found = ObdManager.teachBlocks
        if (found.isEmpty() || c.request == t.BODY.request) return
        val all = LinkedHashMap(t.blocksFromJson(Prefs(this).teachBlocks)); all[c.request] = found
        Prefs(this).teachBlocks = t.blocksToJson(all)
    }

    /** Which steps to teach this time: the ones not taught yet are ticked (redo any of the others by ticking them). */
    private fun pickTeachSteps() {
        val t = com.daand.drivemusic.obd.Teach
        val before = t.fromJson(Prefs(this).teachMap)
        val steps = t.stepsFor(t.BODY)
        val ticked = BooleanArray(steps.size) { before[steps[it].key]?.found.isNullOrEmpty() }
        AlertDialog.Builder(this).setTitle("What to teach this time?")
            .setMultiChoiceItems(steps.map { it.title + if (before[it.key]?.found.isNullOrEmpty()) "" else "  ✓" }.toTypedArray(), ticked) { _, i, on -> ticked[i] = on }
            .setPositiveButton("Start") { _, _ ->
                val plan = steps.filterIndexed { i, _ -> ticked[i] }
                if (plan.isEmpty()) alert("Nothing ticked", "Tick at least one thing to teach.") else startTeach(plan, t.BODY)
            }
            .setNegativeButton("Cancel", null).show()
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
        val progress = text("", Style.TEXT2, 15f)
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
    private fun teachScreen(heading: String, what: String, read: (() -> Unit)?, vararg extra: Pair<String, () -> Unit>) {
        root.removeAllViews()
        header("Teach the car", null)
        text(heading, Style.TEXT2, 15f)
        text(what, Style.TEXT, 22f)
        if (read == null) text("Reading… keep it like this.", Style.TEXT, 17f)
        else {
            text("Then tap Read.", Style.TEXT2)
            button("Done - Read") { read() }
        }
        if (read != null) for ((label, act) in extra) button(label) { act() }
        if (read != null) button(if (taught.isEmpty()) "Stop" else "Finish and save", danger = taught.isEmpty()) { teachFinish() }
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
        val all = LinkedHashMap(t.fromJson(Prefs(this).teachMap)).apply { putAll(taught) }
        val report = t.report(all, teachNoisy.size, date(System.currentTimeMillis()))
        rememberBlocks(teachComputer)
        Prefs(this).teachMap = t.toJson(all)
        ObdManager.reloadLearned()
        Prefs(this).teachReport = report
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
        AlertDialog.Builder(this).setTitle("Teach the steering wheel?")
            .setMessage("Parked, ignition on (the engine may idle). In ${phases.size} steps you hold the wheel straight, turn it fully left, " +
                "back to straight, fully right, back to straight, while the app records the steering sensor (read questions only, nothing " +
                "is changed). Turn slowly and smoothly. Each step takes a few seconds; the first time the app first looks for the " +
                "sensor's data blocks (up to a minute).\n\nThe app then works out which number is the wheel angle. Stops by itself " +
                "if the battery drops below 11.5 V.")
            .setPositiveButton("Start") { _, _ -> beginSteering() }
            .setNegativeButton("Cancel", null).show()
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
        val progress = text("", Style.TEXT2, 15f)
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
        root.removeAllViews()
        header("Teach the steering wheel", null)
        text(steerHeading(i), Style.TEXT2, 15f)
        text(ph.todo, Style.TEXT, 22f)
        val count = text("Recording… 0 readings", Style.TEXT, 17f)
        steerRec[i].clear()
        steerRecording = i
        ObdManager.teachRecord { sample -> if (steerRecording == i && sample.isNotEmpty()) steerRec[i] += sample }
        button("Done - this step is finished") {
            steerRecording = -1
            ObdManager.teachRecordStop()
            if (steerRec[i].size < 3) {
                alert("Too short", "Only ${steerRec[i].size} reading(s) - keep recording a few seconds. Do this step again.")
                steerPhase(i)
            } else if (i + 1 < steerRec.size) steerPhase(i + 1) else steerFinish()
        }
        tick(300) { count.text = "Recording… ${steerRec[i].size} readings"; teachRunning && steerRecording == i }
    }

    private fun steerFinish() {
        val sd = com.daand.drivemusic.obd.SteeringDecode
        ObdManager.endTeach(); teachRunning = false; running = false
        val result = sd.decode(com.daand.drivemusic.obd.SteeringDecode.Recording(steerRec.map { it.toList() }))
        val report = sd.report(result, date(System.currentTimeMillis()))
        Prefs(this).steeringReport = report
        result.mapping?.let { Prefs(this).steeringMap = sd.toJson(it); ObdManager.reloadLearned() }
        DriveLog.log("TEACH: steering wheel " + (result.mapping?.let { "learned: ${it.field}" } ?: "not found: ${result.why}"))
        showReport("Taught the steering wheel", report)
    }

    private fun steerEnded(why: String?) {
        if (why == null || !teachRunning) return
        teachFail(why)
    }

    private fun runQuick() {
        if (!ObdManager.isConnected()) { alert("Adapter not connected", "Switch the ignition on with the adapter in, then try again."); showStart(); return }
        running = true
        root.removeAllViews()
        header("Quick check", null)
        val status = text("Reading the car: every value and the fault codes…", Style.TEXT)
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
                if (snap == null || snap.at < startedAt) { status.text = "The car didn't answer. Is the ignition on?"; addBack(); return@tick false }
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
        root.removeAllViews()
        header("Full test · step ${i + 1} of ${steps.size}", null)
        label(step.title)
        text(step.todo, Style.TEXT, 19f)
        val count = text("", Style.TEXT, 40f).apply { gravity = Gravity.CENTER; typeface = Ui.MEDIUM }
        val live = text("", Style.TEXT2, 16f)
        button("Stop the test", danger = true) { stopRun(); showStart() }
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
            if (left <= 0) { runStep(test, i + 1, done); false } else { count.text = "$left s"; true }
        }
    }

    private fun finish(r: Diagnostics.Result) {
        val p = Prefs(this)
        p.diagResults = Diagnostics.encode(Diagnostics.decode(p.diagResults) + r)
        DriveLog.log("DIAGNOSTICS: ${if (r.full) "full test" else "quick check"} - ${r.summary()}")
        showResult(r, saved = false)
    }

    private fun showResult(r: Diagnostics.Result, saved: Boolean) {
        root.removeAllViews()
        header(if (r.full) "Full test" else "Quick check") { showStart() }
        text("${date(r.at)} · ${r.summary()}", Style.TEXT2)
        val order = listOf(Diagnostics.Verdict.BAD, Diagnostics.Verdict.WARN, Diagnostics.Verdict.OK, Diagnostics.Verdict.INFO)
        r.checks.sortedBy { order.indexOf(it.verdict) }.forEach { c -> checkRow(c) }
        if (r.checks.isEmpty()) text("Nothing could be measured - did the car answer?", Style.AMBER)
        button("Share") {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, r.text(date(r.at))), "Share the result"))
        }
        button(if (saved) "Back" else "Done") { showStart() }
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
            Diagnostics.Verdict.INFO -> Style.TEXT2 to LineIcon.Kind.INFO
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Style.rounded(Style.SURFACE, dp(Style.R_CARD).toFloat())
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(Ui.icon(this@DiagnosticsActivity, kind, 22, color),
                LinearLayout.LayoutParams(dp(22), dp(22)).apply { setMargins(0, dp(2), dp(12), 0) })
            addView(LinearLayout(this@DiagnosticsActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@DiagnosticsActivity).apply { text = c.title; textSize = 16f; setTextColor(Style.TEXT); typeface = Ui.MEDIUM })
                addView(TextView(this@DiagnosticsActivity).apply { text = c.detail; textSize = 14f; setTextColor(Style.TEXT2) })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }, lp(top = 8))
    }

    /** The page header, as on the settings pages: a back chevron, then the title. [onBack] null = no back button. */
    private fun header(heading: String, onBack: (() -> Unit)?) = root.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(2), 0, dp(12))
        val slot = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(4) }
        if (onBack == null) addView(View(this@DiagnosticsActivity), slot)
        else addView(ImageView(this@DiagnosticsActivity).apply {
            setImageDrawable(LineIcon(LineIcon.Kind.CHEVRON, Style.TEXT)); rotation = 180f
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Style.button(Color.TRANSPARENT, dp(24).toFloat())
            contentDescription = "Back"; setOnClickListener { onBack() }
        }, slot)
        addView(TextView(this@DiagnosticsActivity).apply { text = heading; Ui.title(this, 24f) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    })

    private fun label(t: String) = root.addView(TextView(this).apply {
        text = t; textSize = 15f; setTextColor(Style.TEXT2); typeface = Ui.MEDIUM
        setPadding(0, dp(18), 0, dp(4))
    })

    private fun text(t: String, color: Int, size: Float = 15f) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); setPadding(0, dp(6), 0, dp(6))
    }.also { root.addView(it) }

    /** An option card: a line icon at the left, the name and what it does. Reduced alpha while the adapter is off. */
    private fun bigButton(t: String, sub: String, icon: LineIcon.Kind, enabled: Boolean, onClick: () -> Unit) = root.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = Style.button(Style.SURFACE, dp(Style.R_BIG).toFloat())
        setPadding(dp(18), dp(16), dp(18), dp(16))
        isEnabled = enabled; alpha = if (enabled) 1f else 0.5f
        addView(Ui.icon(this@DiagnosticsActivity, icon, 24, Style.TEXT2),
            LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) })
        addView(LinearLayout(this@DiagnosticsActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@DiagnosticsActivity).apply { text = t; textSize = 17f; setTextColor(Style.TEXT); typeface = Ui.MEDIUM })
            addView(TextView(this@DiagnosticsActivity).apply { text = sub; textSize = 14f; setTextColor(Style.TEXT2) })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (enabled) { setOnClickListener { onClick() }; Feel.press(this, 0.98f) }
    }, lp(top = 10))

    private fun row(t: String, value: String, onClick: () -> Unit) = root.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = Style.button(Style.SURFACE, dp(Style.R_CARD).toFloat())
        setPadding(dp(14), dp(12), dp(14), dp(12))
        addView(TextView(this@DiagnosticsActivity).apply { text = t; textSize = 15f; setTextColor(Style.TEXT) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(this@DiagnosticsActivity).apply { text = value; textSize = 14f; setTextColor(Style.TEXT2) })
        setOnClickListener { onClick() }
    }, lp(top = 6))

    private fun button(t: String, danger: Boolean = false, onClick: () -> Unit) = root.addView(Button(this).apply {
        text = t; textSize = 16f
        if (danger) Ui.danger(this) else Ui.secondary(this)
        minHeight = dp(52)
        setOnClickListener { onClick() }
    }, lp(top = 12))

    private fun addBack() = button("Back") { showStart() }

    private fun alert(t: String, m: String) = AlertDialog.Builder(this).setTitle(t).setMessage(m).setPositiveButton("OK", null).show()

    private fun lp(top: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top) }

    private fun date(at: Long) = SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(at))

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        /** Mode 06 misfire monitors for cylinders 1-4. */
        val MISFIRE_MIDS = listOf(0xA2, 0xA3, 0xA4, 0xA5)
    }
}
