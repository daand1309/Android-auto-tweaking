package com.daand.drivemusic.roads

import com.daand.drivemusic.traffic.GarageFeed
import com.daand.drivemusic.traffic.GarageNear
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The garages list (tools/roads/build_garages.py), the RDW's live answer, and what the parking chip says. */
@RunWith(RobolectricTestRunner::class)
class GaragePackTest {
    private val text = "DMGA\t1\t20261209\t3\n" +
        "aaaaaaaa-0000-0000-0000-000000000001\t52000000\t5000000\t200\tCentrum\n" +
        "aaaaaaaa-0000-0000-0000-000000000002\t52009000\t5000000\t500\tP+R Noord\n" +
        "not an id\t52000000\t5000000\t10\tBroken\n" +
        "aaaaaaaa-0000-0000-0000-000000000003\t1\t2\t10\tOutside NL\n"

    @Test fun theListIsReadAndBrokenLinesSkipped() {
        val p = GaragePack.parse(text)!!
        assertEquals(20261209, p.buildDate)
        assertEquals(listOf("Centrum", "P+R Noord"), p.garages.map { it.name })
        assertNull(GaragePack.parse("DMRB\t1\t20261209\t0\n"))
        assertNull(GaragePack.parse(""))
    }

    @Test fun nearestFirstWithinTheRadius() {
        val p = GaragePack.parse(text)!!
        // 0.0005 deg north of Centrum: ~56 m from it, ~945 m from P+R Noord.
        val near = p.near(52.0005, 5.0, 1500.0, 3)
        assertEquals(listOf("Centrum", "P+R Noord"), near.map { it.first.name })
        assertEquals(56.0, near[0].second, 2.0)
        assertEquals(listOf("Centrum"), p.near(52.0005, 5.0, 500.0, 3).map { it.first.name })
        assertEquals(1, p.near(52.0005, 5.0, 1500.0, 1).size)
    }

    @Test fun theLiveAnswerIsRead() {
        val l = GarageFeed.parse("""{"parkingFacilityDynamicInformation":{"facilityActualStatus":
            {"open":true,"full":false,"parkingCapacity":335,"vacantSpaces":11,"lastUpdated":1796818560},
            "description":"","identifier":"x","name":"Forum - Forum"}}""")!!
        assertTrue(l.open); assertFalse(l.full)
        assertEquals(335, l.capacity); assertEquals(11, l.free); assertEquals(1796818560L, l.updatedS)
        // No spaces left is full even when the garage doesn't say so.
        assertTrue(GarageFeed.parse("""{"parkingFacilityDynamicInformation":{"facilityActualStatus":
            {"open":true,"full":false,"parkingCapacity":100,"vacantSpaces":0,"lastUpdated":1}}}""")!!.full)
        assertNull(GarageFeed.parse("""{"parkingFacilityDynamicInformation":{"facilityActualStatus":{"open":true}}}"""))
        assertNull(GarageFeed.parse("<html>busy</html>"))
    }

    @Test fun oldOrStuckDataIsNotShown() {
        val id = "aaaaaaaa-0000-0000-0000-00000000000f"
        GarageFeed.put(id, GarageFeed.Live(true, false, 100, 40, 1_000_000L), atMs = 0L)
        assertNotNull(GarageFeed.live(id, nowMs = 60_000L, nowS = 1_000_600L))
        assertNull("fetched too long ago", GarageFeed.live(id, nowMs = GarageFeed.STALE_MS + 1, nowS = 1_000_600L))
        assertNull("the garage's own feed is stuck", GarageFeed.live(id, nowMs = 60_000L, nowS = 1_000_000L + GarageFeed.OLD_DATA_S + 1))
    }

    @Test fun theChipSaysTheNearestKnownGarage() {
        val p = GaragePack.parse(text)!!
        val near = p.near(52.0005, 5.0, 1500.0, 3)
        val known = mapOf(near[1].first.id to GarageFeed.Live(true, false, 500, 230, 1L))
        val g = GarageNear.pick(near) { known[it] }!!   // Centrum has no live answer: the next one
        assertEquals("P+R Noord · 230 free", g.label(false))
        assertEquals("P+R Noord · 230 vrij", g.label(true))
        assertFalse(g.nearlyFull); assertFalse(g.noRoom)
        assertTrue(GarageNear("A", 1f, GarageFeed.Live(true, false, 500, 30, 1L)).nearlyFull)   // under 10%
        assertTrue(GarageNear("A", 1f, GarageFeed.Live(true, false, 50, 8, 1L)).nearlyFull)     // under 10 spaces
        assertEquals("A · full", GarageNear("A", 1f, GarageFeed.Live(true, true, 50, 0, 1L)).label(false))
        assertEquals("A · dicht", GarageNear("A", 1f, GarageFeed.Live(false, false, 50, 20, 1L)).label(true))
        assertNull(GarageNear.pick(near) { null })
    }
}
