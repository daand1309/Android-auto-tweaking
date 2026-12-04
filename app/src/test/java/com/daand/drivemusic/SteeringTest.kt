package com.daand.drivemusic

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.daand.drivemusic.obd.Body
import com.daand.drivemusic.obd.ObdLink
import com.daand.drivemusic.obd.ObdSession
import com.daand.drivemusic.obd.ReadOnly
import com.daand.drivemusic.obd.Sample
import com.daand.drivemusic.obd.SteeringDecode
import com.daand.drivemusic.obd.SteeringDecode.Field
import com.daand.drivemusic.obd.SteeringDecode.Mapping
import com.daand.drivemusic.obd.Teach
import com.daand.drivemusic.obd.Teach.Bit
import com.daand.drivemusic.obd.Teach.Change
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Random

/** Teach the steering wheel (SteeringDecode), the handbrake from the cluster, and reading both live - on synthetic data. */
@RunWith(RobolectricTestRunner::class)
class SteeringTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    /** The wheel as raw units over the five steps: still, ramp out and hold, ramp back and still, ... (about 100 readings). */
    private fun trajectory(centre: Int, out: Int, rnd: Random): List<List<Int>> {
        fun still(n: Int) = List(n) { centre + rnd.nextInt(3) - 1 }
        fun ramp(from: Int, to: Int, n: Int) = List(n) { from + (to - from) * (it + 1) / n }
        fun turn(to: Int) = ramp(centre, to, 15) + List(5) { to }
        fun back(from: Int) = ramp(from, centre, 8) + still(10)
        return listOf(still(20), turn(centre + out), back(centre + out), turn(centre - out), back(centre - out))
    }

    private fun recording(centre: Int, out: Int, make: (raw: Int, n: Int) -> Sample): SteeringDecode.Recording {
        var n = 0
        return SteeringDecode.Recording(trajectory(centre, out, Random(7)).map { ph -> ph.map { make(it, n++) } })
    }

    /** Noise byte, plus a counter that rises through all the steps (the decoy). */
    private fun noise(r: Random, n: Int) = listOf(r.nextInt(256), n and 0xFF)

    @Test fun bigEndianFieldCentredOn0x1000IsFoundAmongNoise() {
        val r = Random(3)
        val rec = recording(0x1000, 1080) { raw, n ->
            mapOf(0x01 to listOf(raw shr 8, raw and 0xFF) + noise(r, n) + listOf(0x55), 0x02 to listOf(0x00, 0x10, r.nextInt(256)), 0x05 to listOf(0xAA))
        }
        val res = SteeringDecode.decode(rec)
        val m = res.mapping!!
        assertEquals(Field(0x01, 0, 2, bigEndian = true, signed = false), m.field)
        assertTrue("the i-MiEV shape fits", m.hypothesis)
        assertEquals(0x1000, m.centre); assertEquals(0.5f, m.scale, 0.0001f); assertEquals(1, m.sign)
        // Left is positive: the hold at the end of the left step is about +540, the right one about -540, straight about 0.
        assertEquals(540f, m.angle(rec.phases[1].last())!!, 1f)
        assertEquals(-540f, m.angle(rec.phases[3].last())!!, 1f)
        assertEquals(0f, m.angle(rec.phases[4].last())!!, 1.5f)
        assertEquals(m.angle(rec.phases[1].last()), m.angle(rec.phases[1].last().getValue(0x01)))
    }

    @Test fun ifLeftReadsLowTheSignIsFlipped() {
        val rec = recording(0x1000, -1080) { raw, _ -> mapOf(0x01 to listOf(raw shr 8, raw and 0xFF)) }
        val m = SteeringDecode.decode(rec).mapping!!
        assertEquals(-1, m.sign)
        assertEquals(540f, m.angle(rec.phases[1].last())!!, 1f)   // still positive when turning left
    }

    @Test fun littleEndianVariant() {
        val r = Random(4)
        val rec = recording(0x1000, 1080) { raw, n -> mapOf(0x01 to listOf(r.nextInt(256), raw and 0xFF, raw shr 8, n and 0xFF)) }
        val m = SteeringDecode.decode(rec).mapping!!
        assertEquals(Field(0x01, 1, 2, bigEndian = false, signed = false), m.field)
        assertEquals(540f, m.angle(rec.phases[1].last())!!, 1f)
    }

    @Test fun signedByteVariantScalesToAssumedLock() {
        // 0 = straight, +-100 at full lock, a still wheel flickers between 255, 0 and 1 (so unsigned can't be it).
        val rec = recording(0, 100) { raw, n -> mapOf(0x03 to listOf(raw and 0xFF, 0x40, n and 0xFF)) }
        val res = SteeringDecode.decode(rec)
        val m = res.mapping!!
        assertEquals(Field(0x03, 0, 1, bigEndian = true, signed = true), m.field)
        assertFalse(m.hypothesis)
        assertEquals(5.4f, m.scale, 0.01f)       // 540 degrees / 100 units, the lock-to-lock assumption
        assertEquals(540f, m.angle(rec.phases[1].last())!!, 1f)
        assertTrue(SteeringDecode.report(res, "4 Dec").contains("assumes full lock"))
    }

    @Test fun aCounterRisingThroughAllTheStepsDoesNotWin() {
        val r = Random(5)
        val rec = SteeringDecode.Recording(List(5) { ph -> List(20) { i -> mapOf(0x01 to listOf(ph * 20 + i, 0x33, r.nextInt(256))) } })
        val res = SteeringDecode.decode(rec)
        assertNull(res.mapping)
        assertTrue(res.why.isNotEmpty())
        assertTrue(SteeringDecode.report(res, "4 Dec").contains("Nothing found"))
    }

    @Test fun aCounterNextToTheRealFieldStillLosesToIt() {
        val rec = recording(0x1000, 1080) { raw, n -> mapOf(0x01 to listOf(n, raw shr 8, raw and 0xFF)) }
        assertEquals(Field(0x01, 1, 2, true, false), SteeringDecode.decode(rec).mapping!!.field)
    }

    @Test fun tooFewReadingsIsRefused() {
        val rec = SteeringDecode.Recording(List(5) { listOf(mapOf(0x01 to listOf(1, 2))) })
        assertNull(SteeringDecode.decode(rec).mapping)
    }

    @Test fun mappingSurvivesTheRoundTrip() {
        val m = Mapping(Field(0x02, 3, 2, bigEndian = false, signed = true), 4100, -1, 0.4321f, hypothesis = false)
        assertEquals(m, SteeringDecode.fromJson(SteeringDecode.toJson(m)))
        assertNull(SteeringDecode.fromJson("garbage"))
        assertNull(SteeringDecode.fromJson("""{"block":1,"offset":0,"width":3,"be":true,"signed":false,"centre":0,"sign":1,"scale":1.0}"""))
        assertNull(SteeringDecode.fromJson("""{"block":1,"offset":0,"width":1,"be":true,"signed":false,"centre":0,"sign":1,"scale":0.0}"""))
    }

    @Test fun mappingIsKeptInPrefsAndInABackup() {
        val m = Mapping(Field(0x01, 0, 2, true, false), 0x1000, 1, 0.5f, true)
        val p = Prefs(ctx)
        p.steeringMap = SteeringDecode.toJson(m)
        p.teachBlocks = Teach.blocksToJson(mapOf(0x622 to listOf(1, 2, 5)))
        val json = p.exportJson()
        ctx.getSharedPreferences("drive_music", Context.MODE_PRIVATE).edit().clear().commit()
        assertEquals("", Prefs(ctx).steeringMap)
        Prefs(ctx).importJson(json)
        assertEquals(m, SteeringDecode.fromJson(Prefs(ctx).steeringMap))
        assertEquals(mapOf(0x622 to listOf(1, 2, 5)), Teach.blocksFromJson(Prefs(ctx).teachBlocks))
    }

    @Test fun reportHoldsNoVinOrPlate() {
        val rec = recording(0x1000, 1080) { raw, _ -> mapOf(0x01 to listOf(raw shr 8, raw and 0xFF)) }
        val rep = SteeringDecode.report(SteeringDecode.decode(rec), "4 Dec 20:00")
        assertTrue(rep.startsWith("Drive Music - taught the steering wheel (sensor 622 -> 484) - 4 Dec 20:00"))
        assertTrue(rep.contains("2101 byte 0, 16-bit big-endian unsigned"))
        assertFalse(Regex("[A-HJ-NPR-Z0-9]{17}").containsMatchIn(rep.replace(" ", "")))
    }

    // --- Handbrake from the instrument cluster -------------------------------------------------------

    @Test fun handbrakeBitIsFoundOnTheClusterAndGoesBack() {
        // Cluster blocks: 21 A1 holds an odometer that ticks, 21 B2 byte 1 bit 6 follows the handbrake.
        fun at(odo: Int, hb: Boolean) = mapOf(0xA1 to listOf(odo and 0xFF, odo shr 8), 0xB2 to listOf(0x10, if (hb) 0x40 else 0x00))
        val rest = listOf(at(1000, false), at(1000, false), at(1001, false))
        val noisy = Teach.noisy(rest)
        val up = at(1001, true)
        val found = Teach.stepChanges(rest.last(), up, noisy)
        assertEquals(listOf(Change(Bit(0xB2, 1, 6), true)), found)
        val undone = at(1001, false)
        assertEquals("it went back", emptyList<Change>(), Teach.stuck(found, rest.last(), undone))
        val map = mapOf("handbrake_cluster" to Teach.Result(found))
        assertEquals(true, Teach.isOn(map, "handbrake_cluster", up))
        assertEquals(false, Teach.isOn(map, "handbrake_cluster", undone))
        assertEquals(listOf(0xB2), Teach.idsOf(map, "handbrake_cluster"))
        assertEquals(map, Teach.fromJson(Teach.toJson(map)))
        // The step reads the cluster, not the body computer, and shows up in the report with its ids.
        val st = Teach.STEPS.first { it.key == "handbrake_cluster" }
        assertEquals(Teach.CLUSTER, st.computer)
        assertEquals(listOf(st), Teach.stepsFor(Teach.CLUSTER))
        assertFalse(Teach.stepsFor(Teach.BODY).contains(st))
        assertTrue(Teach.report(map, 1, "4 Dec").contains("[6A0 -> 514]: 21B2 byte 1 bit 6 0→1"))
        assertEquals("the body teach is unchanged", "handbrake", Teach.stepsFor(Teach.BODY).first { it.key == "handbrake" }.key)
    }

    // --- Reading it from the car -----------------------------------------------------------------------

    /** Body, steering sensor and cluster on one bus: each answers only when the header points at it and its reply id is heard. */
    private class FakeCar : ObdLink {
        val sent = mutableListOf<String>()
        var header = 0x7DF; var hear = 0
        var wheel = 0x1000 + 400            // 200 degrees left
        var brake = false
        override fun send(cmd: String, timeoutMs: Long): String {
            assertTrue("only questions: '$cmd'", ReadOnly.allowed(cmd))
            sent += cmd
            when {
                cmd.startsWith("ATSH") -> header = cmd.substring(4).toInt(16)
                cmd.startsWith("ATCRA") || cmd.startsWith("ATCF") -> hear = cmd.substring(if (cmd.startsWith("ATCRA")) 5 else 4).toInt(16)
                cmd == "ATAR" -> hear = 0
                cmd.startsWith("AT") -> {}
                header == 0x620 && hear == 0x504 && cmd == "217E" -> return "50407617EBEBDFE1E04"
                header == 0x622 && hear == 0x484 && cmd == "2101" -> return "48406" + "6101" + "%04X".format(wheel) + "0000"
                header == 0x622 && hear == 0x484 && cmd == "2102" -> return "484046102" + "00AA"
                header == 0x622 && hear == 0x484 && cmd == "2105" -> return "484046105" + "00BB"
                header == 0x6A0 && hear == 0x514 && cmd == "21B2" -> return "5140561B2" + "10" + (if (brake) "40" else "00") + "00"
                else -> return "NO DATA"
            }
            return "OK"
        }
        override fun close() {}
    }

    private val mapping = Mapping(Field(0x01, 0, 2, true, false), 0x1000, 1, 0.5f, true)

    @Test fun steeringAloneStaysOnItsHeaderAndReadsFast() {
        val car = FakeCar()
        val deg = ArrayList<Float>()
        ObdSession(car).readBurst(0L, { false }, withBody = false, extras = ObdSession.Extras(steeringBlock = 0x01, onSteering = { mapping.angle(it)?.let(deg::add) }))
        assertEquals(listOf(200f), deg)
        assertEquals("one header switch only", 1, car.sent.count { it.startsWith("ATSH622") })
        assertEquals("the normal set-up comes back", listOf("ATAR", "ATSH7DF", "ATH0"), car.sent.takeLast(3))
        assertFalse(car.sent.any { it.startsWith("ATSH620") })
    }

    @Test fun bodySteeringAndHandbrakeShareOneRound() {
        val car = FakeCar().apply { brake = true }
        var body: Map<Int, List<Int>>? = null
        val deg = ArrayList<Float>(); var cluster: Sample? = null
        ObdSession(car).readBurst(0L, { false }, withBody = true,
            extras = ObdSession.Extras(steeringBlock = 0x01, clusterBlocks = listOf(0xB2),
                onSteering = { mapping.angle(it)?.let(deg::add) }, onCluster = { cluster = it })) { body = it }
        assertNotNull(body!![0x7E])
        assertEquals("a few steering readings per round", 3, deg.size)
        assertEquals(mapOf(0xB2 to listOf(0x10, 0x40, 0x00)), cluster)
        val map = mapOf("handbrake_cluster" to Teach.Result(listOf(Change(Bit(0xB2, 1, 6), true))))
        assertEquals(true, Teach.isOn(map, "handbrake_cluster", cluster!!))
        // One header switch per computer per round, then everything back.
        assertEquals(listOf("ATSH620", "ATSH622", "ATSH6A0"), car.sent.filter { it.startsWith("ATSH") && it != "ATSH7DF" })
        assertEquals(listOf("ATAR", "ATSH7DF", "ATH0"), car.sent.takeLast(3))
    }

    @Test fun theBodyBurstIsUnchangedWithoutExtras() {
        val car = FakeCar()
        val blocks = ObdSession(car).readBody()
        assertEquals(setOf(0x7E), blocks.keys)
        assertEquals(listOf("ATH1", "ATSH620", "ATCRA504"), car.sent.take(3))
        assertNull(Body.decode(emptyMap(), 1L))
    }

    @Test fun otherComputersCanBeTaughtAndTheirBlocksFound() {
        val car = FakeCar()
        val s = ObdSession(car)
        s.teachBegin(Teach.STEERING)
        assertTrue(car.sent.containsAll(listOf("ATSH622", "ATCF484")))
        assertEquals(listOf(0x01, 0x02, 0x05), s.discoverBlocks(Teach.STEERING, { false }))
        val sample = s.teachSweep(listOf(0x01, 0x02, 0x05), { false }, Teach.STEERING)
        assertEquals(setOf(0x01, 0x02, 0x05), sample.keys)
        assertEquals(listOf(0x11, 0x90, 0x00, 0x00), sample.getValue(0x01))
        // The cluster, by the same call.
        car.brake = true
        s.teachBegin(Teach.CLUSTER)
        assertEquals(listOf(0x10, 0x40, 0x00), s.teachSweep(listOf(0xB2), { false }, Teach.CLUSTER)[0xB2])
    }

    @Test fun stillOnlyQuestions() {
        for (id in 0x00..0xFF) assertTrue(ReadOnly.allowed("21%02X".format(id)))
        for (cmd in listOf("ATSH622", "ATCRA484", "ATCF514", "ATSH6A0", "ATCRA514")) assertTrue(cmd, ReadOnly.allowed(cmd))
        for (cmd in listOf("2701", "2702", "1092", "1081", "3E00", "2EF190", "2F0101", "3101", "1101", "04", "14FF00", "0801", "3400"))
            assertFalse(cmd, ReadOnly.allowed(cmd))
    }
}
