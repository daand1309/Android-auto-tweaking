package com.daand.drivemusic.roads

import com.daand.drivemusic.drive.MapRoad
import com.daand.drivemusic.roads.TestScene.fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The traffic-signs pack (DMTS v1, tools/roads/build_signs.py on tools/roads/test/signs-test.json + gemeenten-test.json
 * + roads-test.bin) read back, and the signs picked out by the road ahead of a car on the test scene's CURVE road
 * (east along y = 0 from x = -400 to 0).
 */
class SignPackTest {
    private val pack: SignPack by lazy {
        SignPack.fromBytes(SignPackTest::class.java.getResourceAsStream("/signs-test.bin")!!.use { it.readBytes() })!!
    }

    @Test fun thePackHoldsTheKeptSignsAndTheBorders() {
        assertEquals(20261209, pack.buildDate)
        val all = (0 until pack.count).map { pack.at(it) }
        // A1 both ways, H1, B6, C2, and two border signs; L2 (not drawn), B7 without a direction, a removed E4: gone.
        assertEquals(7, all.size)
        assertEquals(listOf(50, 50), all.filter { it.code == RoadSign.SPEED }.map { it.value })   // from the road map's maxspeed
        assertEquals("Testdorp", all.single { it.code == RoadSign.TOWN }.text)
        val borders = all.filter { it.code == RoadSign.BORDER }
        assertEquals(setOf("Oostgem" to 90f, "Westgem" to 270f), borders.map { it.text to it.facingDeg }.toSet())
        assertTrue(all.none { it.code == RoadSign.STOP || it.code == RoadSign.PARKING })
    }

    @Test fun nearFindsOnlyWhatIsWithinTheRadius() {
        assertEquals(2, pack.signsNear(TestScene.lat(0.0), TestScene.lon(-300.0), 20.0).size)
        assertTrue(pack.signsNear(TestScene.lat(500.0), TestScene.lon(-300.0), 50.0).isEmpty())
    }

    @Test fun damagedPacksAreRefused() {
        val good = SignPackTest::class.java.getResourceAsStream("/signs-test.bin")!!.use { it.readBytes() }
        assertNull(SignPack.fromBytes(good.copyOf(good.size - 3)))
        assertNull(SignPack.fromBytes(good.copyOf().also { it[0] = 'X'.code.toByte() }))
        assertNull(SignPack.fromBytes(good.copyOf().also { it[4] = 2 }))
        assertNull(SignPack.fromBytes(ByteArray(5)))
    }

    private fun ahead(x: Double, bearing: Double, source: SignSource? = pack): RoadAhead.Result {
        val m = MapMatcher(TestScene.pack).update(fix(x, 0.0, bearing))!!
        return RoadAhead.compute(TestScene.pack, m, bearing, signs = source)
    }

    @Test fun eastboundSeesItsOwnSignsNearestFirst() {
        val r = ahead(-350.0, 90.0)
        // A1 50 (50 m), Testdorp (100 m); the give-way sign is 200 m on (past 150 m: not yet); the westbound A1 is not ours.
        assertEquals(listOf(RoadSign.SPEED, RoadSign.TOWN), r.signs.map { it.code })
        assertEquals(listOf(50, 100), r.signs.map { Math.round(it.aheadM) })
        assertEquals(50, r.signs[0].value)
        assertEquals("Testdorp", r.signs[1].text)
        // Further on: Testdorp 10 m, give way 110 m; the C2 at x = -120 is for the crossing road (faces north).
        val on = ahead(-260.0, 90.0)
        assertEquals(listOf(RoadSign.TOWN, RoadSign.GIVE_WAY), on.signs.map { it.code })
        assertEquals(listOf(10, 110), on.signs.map { Math.round(it.aheadM) })
    }

    @Test fun theBorderSignNamesTheMunicipalityAhead() {
        assertEquals("Oostgem", ahead(-160.0, 90.0).signs.single { it.code == RoadSign.BORDER }.text)
        assertEquals("Westgem", ahead(-40.0, 270.0).signs.single { it.code == RoadSign.BORDER }.text)
    }

    @Test fun westboundSeesTheOtherA1Only() {
        val r = ahead(-200.0, 270.0)
        assertEquals(listOf(RoadSign.SPEED), r.signs.map { it.code })
        assertEquals(100, Math.round(r.signs[0].aheadM))
    }

    @Test fun noMapNoSigns() {
        assertTrue(ahead(-350.0, 90.0, null).signs.isEmpty())
        assertTrue(ahead(-350.0, 90.0, SignSource { _, _, _ -> throw IllegalStateException() }).signs.isEmpty())
    }

    @Test fun signsStandOnARightHandPoleAndShareItWhenClose() {
        val r = ahead(-350.0, 90.0)
        val s = MapRoad.signs(r, MapRoad.Pose.NONE, 0f)
        assertEquals(2, s.size)
        // 3 m lanes, one each way: the right edge 1.5 m right of the car, the pole a little beyond it.
        assertEquals(-1.5f - MapRoad.SIGN_OUT_M, s[0].poleX, 0.2f)
        assertEquals(-50f, s[0].poleY, 0.5f)
        assertTrue(s.all { it.level == 0 })
        // Two signs 3 m apart: one pole, the second above the first.
        val close = SignSource { _, _, _ -> listOf(
            RoadSign(Math.round(TestScene.lat(-5.0) * 1e6).toInt(), Math.round(TestScene.lon(-300.0) * 1e6).toInt(), RoadSign.TOWN, 90f, 0, "A"),
            RoadSign(Math.round(TestScene.lat(-5.0) * 1e6).toInt(), Math.round(TestScene.lon(-297.0) * 1e6).toInt(), RoadSign.SPEED, 90f, 50, null)) }
        val two = MapRoad.signs(ahead(-350.0, 90.0, close), MapRoad.Pose.NONE, 0f)
        assertEquals(listOf(0, 1), two.map { it.level })
        assertEquals(two[0].poleY, two[1].poleY, 0.01f)
        // Driven past: gone.
        assertTrue(MapRoad.signs(ahead(-350.0, 90.0, close), MapRoad.Pose.NONE, 60f).isEmpty())
    }
}
