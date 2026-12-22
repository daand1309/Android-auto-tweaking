package com.daand.drivemusic.brain

import com.daand.drivemusic.DriveHold
import com.daand.drivemusic.brain.DriveBrain.Command
import com.daand.drivemusic.brain.DriveBrain.Event
import com.daand.drivemusic.brain.DriveBrain.Tm
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Modifier
import kotlin.random.Random

/**
 * The brain in Rust against the one in Kotlin ([BrainCompared]) on drives that make no sense on purpose. (The brain's own
 * tests compare too, see [Harness]. Plain JUnit: see RustRoadsTest.)
 */
class RustBrainTest {
    /** Any answer to any question, but each drive with its own leanings, so that some things go on for hundreds of timers. */
    private class Chaos(private val rnd: Random) : DriveBrain.World {
        private val leanings = HashMap<String, Int>()
        /** True in so many out of 100, chosen once per drive for each thing. */
        private fun maybe(what: String) = rnd.nextInt(100) < leanings.getOrPut(what) { listOf(0, 10, 50, 90, 100).random(rnd) }
        private fun text(what: String) = listOf("call", "assistant", "Spotify", "navigation voice", "é ’ 🚗", "").random(rnd).takeIf { maybe(what) }
        var mayFail = false
        private fun <T> answer(v: T): T = if (mayFail && rnd.nextInt(30) == 0) error("no answer") else v

        override val autoOpenDriveMode get() = maybe("open")
        override val autoStart get() = maybe("start")
        override val greetingEnabled get() = maybe("greet")
        override val startDelaySec get() = rnd.nextInt(0, 30)
        override val radioWasOn get() = maybe("was on")
        override val radioResume get() = maybe("radio resume")
        override val announceSong get() = maybe("announce")
        override val pauseOnDisconnect get() = maybe("pause at drop")
        override val lastGreetingAt get() = if (maybe("greeted")) WALL - rnd.nextLong(1_200_000) else 0L
        override val updateMidDriveAt get() = if (maybe("updated")) WALL - rnd.nextLong(-5_000, 400_000) else 0L
        override fun wallMs() = WALL
        private fun state() = listOf(null, 0, 1, 2, 2, 3, 3, 3, 6, 7).random(rnd)
        override fun ytmState() = state()
        override fun freshYtmState() = state()
        override fun ytmFound() = maybe("found")
        override fun otherAppPlaying() = text("other")
        override fun currentSong() = if (maybe("song")) DriveBrain.SongRef("Song ${rnd.nextInt(9)}", "handle ${rnd.nextInt(9)}") else null
        override fun driveModeOnScreen() = maybe("on screen")
        override fun obdConnected() = maybe("obd")
        override fun obdEcuSilentMs() = rnd.nextLong(30_000)
        override fun obdAdapterSeen() = maybe("adapter")
        override fun obdCarOffForMs() = if (maybe("off")) rnd.nextLong(1, 900_000) else 0L
        override val autoResume get() = maybe("resume")
        override val resumeDelaySec get() = rnd.nextInt(0, 200)
        override val startBounceMs get() = if (maybe("start bounce")) 6_000L else 0L
        override val playBounceMs get() = if (maybe("play bounce")) 2_500L else 0L
        override fun radioOn() = answer(maybe("radio"))
        override val askBeforeUpdates get() = maybe("ask")
        override fun alertGate(alert: Any) = when {
            !maybe("gate shut") -> DriveBrain.AlertGate.Go
            rnd.nextBoolean() -> DriveBrain.AlertGate.Skip
            else -> DriveBrain.AlertGate.SkipWithLog("OBD: skipped $alert")
        }
        override fun alertKind(alert: Any) = "KIND $alert"
        override fun alertTimely(alert: Any) = maybe("timely")
        override fun alertUrgent(alert: Any) = maybe("urgent")
        override fun alertText(alert: Any) = "text of $alert"
        override fun obdSpeedKmh() = if (maybe("moving")) 50 else rnd.nextInt(8)
        override fun otherSpeaking() = maybe("speaking over")
        override fun resumeBlocker() = text("blocked")
        override fun diagnose(suppressed: Boolean) =
            listOf(emptyList(), emptyList(), listOf(""), listOf("Waze${DriveBrain.VOICE_CLUE}"), listOf("call", "bt $suppressed")).random(rnd)
        override fun voiceSpeaking() = answer(maybe("voice"))
        override fun silenceUnexplained() = answer(maybe("silent"))
    }

    private class Drive(private val rnd: Random, private val reached: MutableSet<Class<*>>, private val logs: MutableSet<String>) {
        private val world = Chaos(rnd)
        val compared = BrainCompared(world)
        private val brain = compared.brain
        private var now = rnd.nextLong(100_000, 10_000_000)
        private val pending = ArrayList<Pair<Long, Tm>>()
        private val things = listOf("alert", "update", 7)
        var events = 0; private set

        private fun send(e: Event) {
            events++
            reached += e.javaClass
            if (e is Event.Timer) reached += e.timer.javaClass
            // (Only the watchdog swallows a question that fails, also one asked after it has changed things.)
            world.mayFail = e == Event.Timer(Tm.MusicWatch)
            for (c in compared.on(e, now)) {
                reached += c.javaClass
                when (c) {
                    is Command.After -> {
                        reached += c.timer.javaClass
                        if (c.replace) pending.removeAll { it.second == c.timer }
                        pending += (now + c.ms) to c.timer
                    }
                    is Command.Cancel -> pending.removeAll { it.second == c.timer }
                    // As the service does it: one look, a moment after asking for Drive Mode.
                    is Command.OpenDriveMode -> pending += (now + 1_200) to Tm.DriveModeCheck(c.gen, rnd.nextBoolean())
                    is Command.Log -> logs += c.text.replace(Regex("\\d+"), "0")
                    else -> {}
                }
            }
        }

        private fun gen() = brain.connectGen - if (rnd.nextInt(8) == 0) 1 else 0
        private fun words() = listOf("play", "voice", "watchdog", "Android Auto connected", "é ’ 🚗", "").random(rnd)
        private fun state() = listOf(-1, 0, 1, 2, 2, 3, 3, 3, 3, 6, 7, 8, 9, 10, 11, 42).random(rnd)

        private fun anything(): Event = when (rnd.nextInt(30)) {
            0, 1, 2 -> rnd.nextBoolean().let { Event.CarState(it, if (it) "Android Auto connected" else "not connected", listOf(null, null, null, true, false).random(rnd)) }
            3 -> Event.IgnitionOff(rnd.nextLong(2_000_000))
            4 -> Event.EndDrive(words())
            5 -> Event.DriveModeOnScreen
            6 -> Event.ScreenOff
            7 -> Event.AdapterLinked
            8 -> Event.CarCheckAnswer(true, "Android Auto connected")
            9 -> Event.WelcomeDone(gen(), rnd.nextBoolean(), if (rnd.nextBoolean()) "Spotify" else null)
            10, 11, 12, 13, 14, 15, 16 -> Event.YtmState(state(), state(), listOf(null, "needs Premium", "PREMİUM", "premıum", "no network").random(rnd))
            17 -> Event.StartLoopSucceeded
            18 -> Event.StartLoopEnded
            19 -> Event.UserPause
            20 -> Event.UserPlay
            21 -> Event.Alert(things.random(rnd), gen())
            22 -> Event.UpdateFound(things.random(rnd), gen())
            23 -> Event.UpdateAnswered(things.random(rnd), gen(), rnd.nextBoolean())
            24 -> Event.SayOverMusic(words(), words(), words())
            25 -> Event.OwnSpeechDone(words(), if (rnd.nextBoolean()) null else gen())
            26 -> Event.StartMusic(words(), rnd.nextLong(0, 5_000), rnd.nextBoolean())
            // A timer nobody is waiting for any more.
            else -> Event.Timer(listOf(Tm.PendingPause, Tm.Resume, Tm.HoldCheck, Tm.OwnSpeechCheck, Tm.MusicWatch,
                Tm.BounceReplay(gen(), listOf(0, 1, 299, 300).random(rnd)), Tm.SongAnnounce(gen(), listOf(0, 39, 40).random(rnd)),
                Tm.AlertRetry(things.random(rnd), gen(), listOf(1, 19, 20, 39, 40, 59, 60).random(rnd)),
                Tm.DeliverUpdate(things.random(rnd), gen(), listOf(1, 4, 5).random(rnd))).random(rnd))
        }

        fun run(steps: Int) {
            val busy = listOf(1, 3, 10, 30, 60).random(rnd)
            repeat(steps) {
                // Now and then the service writes to the brain itself.
                when (rnd.nextInt(200)) {
                    0 -> brain.resumeThisDrive = listOf(null, true, false).random(rnd)
                    1 -> brain.startActive = false
                    2 -> brain.premiumResetTried = true
                    // Not the service: straight to the far end of the limits.
                    3 -> brain.resumeWaits = 299
                    4 -> repeat(4) { brain.resumeTimes.addLast(now) }
                }
                val next = pending.minByOrNull { it.first }
                if (next == null || rnd.nextInt(100) < busy) {
                    now += listOf(0L, 100L, 900L, 1_600L, 4_000L, 20_000L, 700_000L).random(rnd)
                    send(anything())
                } else {
                    pending.remove(next)
                    now = maxOf(now, next.first)
                    send(Event.Timer(next.second))
                }
            }
        }
    }

    @Test fun thousandsOfRandomDrives() {
        System.load(System.getProperty("bijrijder.library")!!)
        val rnd = Random(22)
        val reached = HashSet<Class<*>>()
        val logs = HashSet<String>()
        var events = 0
        val without = DriveHold.holdWithoutObdMs
        try {
            repeat(3_000) { n ->
                DriveHold.holdWithoutObdMs = listOf(0L, 90_000L, 400_000L).random(rnd)
                val drive = Drive(rnd, reached, logs)
                drive.run(rnd.nextInt(20, 700))
                assertEquals("drive $n", "ENGINE: brain compared, ${drive.events} events, 0 differ", drive.compared.line())
                events += drive.events
            }
        } finally {
            DriveHold.holdWithoutObdMs = without
        }
        val kinds = listOf(Event::class.java, Command::class.java, Tm::class.java).map { sealed ->
            val all = sealed.declaredClasses.filter { sealed.isAssignableFrom(it) }
            assertEquals("never reached", emptyList<String>(), all.filter { it !in reached }.map { it.simpleName })
            "${all.size} ${sealed.simpleName}"
        }
        for (limit in listOf("RESUME: gave up", "RESUME: skipped", "Pressing play again waits", "no longer useful", "watchdog pressed play"))
            assertEquals(limit, true, logs.any { limit in it })
        println("RustBrainTest: 3000 drives, $events events, 0 differ; reached all $kinds, ${logs.size} different log lines")
    }

    /** Equal to nothing, so what Rust hands back is not what Kotlin said. */
    private class Odd { override fun equals(other: Any?) = false; override fun hashCode() = 0 }

    @Test fun aDifferenceIsNoticed() {
        val h = Harness()
        h.car(true)
        val compared = BrainCompared(h.w)
        compared.on(Event.CarState(true, "Android Auto connected", false), 1_000)
        val commands = compared.on(Event.UpdateFound(Odd(), compared.brain.connectGen), 2_000)
        assertEquals(1, commands.filterIsInstance<Command.SpeakUpdate>().size)
        assertEquals("ENGINE: brain compared, 2 events, 1 differ (the commands 1x)", compared.line())
        assertEquals(null, compared.line())
    }

    @Test fun everythingTheBrainRemembersCrosses() {
        val notState = setOf("w", "now", "out", "DROP_STOP_MS")
        val fields = DriveBrain::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) && it.name !in notState }.map { it.name }
        assertEquals(fields.sorted(), BrainCompared.STATE.map { it.name }.sorted())
    }

    private companion object {
        const val WALL = 1_000_000_000L
    }
}
