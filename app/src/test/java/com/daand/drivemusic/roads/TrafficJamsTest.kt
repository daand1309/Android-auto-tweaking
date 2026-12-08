package com.daand.drivemusic.roads

import com.daand.drivemusic.roads.TestScene.fix
import com.daand.drivemusic.traffic.Jam
import com.daand.drivemusic.traffic.TrafficJams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Live traffic jams (NDW's DATEX II "actueel beeld"): read from the feed's XML (an invented snippet in its shape)
 * and found on the road ahead of a car on the test scene's road (CURVE: east along y = 0 from x = -400 to 0).
 */
class TrafficJamsTest {
    private fun pos(vararg xy: Pair<Double, Double>) = xy.joinToString(" ") { (x, y) -> "%.6f %.6f".format(java.util.Locale.ROOT, TestScene.lat(y), TestScene.lon(x)) }

    private fun record(type: String, body: String) = """
        <sit:situationRecord xsi:type="sit:$type" id="X_${type}_${body.hashCode()}" version="1">
          <sit:probabilityOfOccurrence>certain</sit:probabilityOfOccurrence>
          $body
        </sit:situationRecord>"""

    private fun queue(line: String, kind: String = "stationaryTraffic", delay: String = "822.0", length: String? = "2800", end: String? = null) =
        record("AbnormalTraffic", """
          <sit:validity><com:validityTimeSpecification>${end?.let { "<com:overallEndTime>$it</com:overallEndTime>" } ?: ""}
            <com:overallStartTime>2026-12-08T14:47:26Z</com:overallStartTime></com:validityTimeSpecification></sit:validity>
          <sit:impact><sit:delays><sit:delayTimeValue>$delay</sit:delayTimeValue></sit:delays></sit:impact>
          <sit:locationReference xsi:type="loc:ItineraryByIndexedLocations"><loc:locationContainedInItinerary index="0">
            <loc:location xsi:type="loc:LinearLocation"><loc:gmlLineString srsName="WGS 84"><loc:posList>$line</loc:posList>
            </loc:gmlLineString></loc:location></loc:locationContainedInItinerary></sit:locationReference>
          <sit:abnormalTrafficType>$kind</sit:abnormalTrafficType>${length?.let { "<sit:queueLength>$it</sit:queueLength>" } ?: ""}""")

    private fun feed(vararg records: String) = "<?xml version=\"1.0\"?><d2:payload><sit:situation>${records.joinToString("")}</sit:situation></d2:payload>"

    @Test fun queuesAreReadAndEverythingElseIsLeftOut() {
        val xml = feed(
            queue(pos(-250.0 to 0.0, -100.0 to 0.0)),
            queue(pos(0.0 to 500.0, 0.0 to 600.0), kind = "slowTraffic", delay = "60", length = null),
            queue(pos(0.0 to 900.0, 0.0 to 950.0), end = "2026-12-08T10:00:00Z"),                       // already over
            record("Accident", "<loc:posList>${pos(0.0 to 0.0, 10.0 to 0.0)}</loc:posList>"),           // not a queue
            record("RoadOrCarriagewayOrLaneManagement", "<loc:posList>${pos(0.0 to 0.0, 10.0 to 0.0)}</loc:posList>"),
        )
        val jams = TrafficJams.parse(xml, nowMs = java.time.Instant.parse("2026-12-08T15:00:00Z").toEpochMilli())
        assertEquals(2, jams.size)
        assertEquals(Jam.STOPPED, jams[0].kind); assertEquals(822, jams[0].delayS); assertEquals(2800, jams[0].lengthM)
        assertEquals(Jam.SLOW, jams[1].kind); assertEquals(60, jams[1].delayS)
        assertEquals(100.0, jams[1].lengthM.toDouble(), 1.0)          // no queue length given: the line's own
        assertEquals(Math.round(TestScene.lat(0.0) * 1e6).toInt(), jams[0].latE6[0])
    }

    @Test fun brokenInputGivesNothing() {
        assertTrue(TrafficJams.parse("").isEmpty())
        assertTrue(TrafficJams.parse(feed(queue("52.0 5.0"))).isEmpty())                 // one point: no line
        assertTrue(TrafficJams.parse(feed(queue("10.0 5.0 10.1 5.1"))).isEmpty())        // not in the Netherlands
        assertTrue(TrafficJams.parse(feed(queue("52.0 5.0 abc"))).isEmpty())
    }

    // ---- On the road ahead ----

    private fun ahead(x: Double, bearing: Double, vararg jams: String): com.daand.drivemusic.traffic.JamAhead? {
        val m = MapMatcher(TestScene.pack).update(fix(x, 0.0, bearing))!!
        val r = RoadAhead.compute(TestScene.pack, m, bearing)
        return TrafficJams.ahead(TrafficJams.parse(feed(*jams)), r)
    }

    @Test fun aJamOnTheDrawnRoadAhead() {
        // Car at x = -350 eastbound; a queue from x = -250 to -100, eastbound, on the road's line (NDW draws a line,
        // a few metres off the carriageway is normal).
        val j = ahead(-350.0, 90.0, queue(pos(-250.0 to 4.0, -100.0 to 4.0), length = "150"))!!
        assertEquals(100f, j.aheadM, 3f)
        assertEquals(100f, j.fromM, 3f)
        assertEquals(150f, j.toM, 3f)                   // the drawn road ends 150 m ahead
        assertEquals(822, j.delayS)
        assertTrue(!j.inJam)
    }

    @Test fun aJamTheOtherWayIsNotOurs() {
        // The same stretch, westbound traffic queuing (the other carriageway): nothing for an eastbound car.
        assertNull(ahead(-350.0, 90.0, queue(pos(-100.0 to -4.0, -250.0 to -4.0))))
        // ... but for a westbound car it is (the road ahead runs west).
        val j = ahead(-20.0, 270.0, queue(pos(-100.0 to -4.0, -250.0 to -4.0)))!!
        assertEquals(80f, j.aheadM, 4f)
    }

    @Test fun inTheJamSaysHowMuchIsLeft() {
        val j = ahead(-200.0, 90.0, queue(pos(-250.0 to 2.0, -100.0 to 2.0), length = "150"))!!
        assertTrue(j.inJam)
        assertEquals(0f, j.aheadM)
        assertEquals(100f, j.lengthM.toFloat(), 5f)
    }

    @Test fun aJamFurtherOnStraightAheadCounts() {
        // Beyond the drawn road (150 m) but straight on: 290 m to its tail.
        val j = ahead(-390.0, 90.0, queue(pos(-100.0 to 0.0, -40.0 to 0.0)))!!
        assertEquals(290f, j.aheadM, 3f)
        assertTrue(j.fromM.isNaN())
        // Far off to the side, or running the other way, or too far: not on this road.
        assertNull(ahead(-390.0, 90.0, queue(pos(-100.0 to 300.0, -40.0 to 300.0))))
        assertNull(ahead(-390.0, 90.0, queue(pos(-40.0 to 0.0, -100.0 to 0.0))))
        assertNull(ahead(-390.0, 90.0, queue(pos(20000.0 to 0.0, 20100.0 to 0.0))))
        // Behind the car: no.
        assertNull(ahead(-200.0, 90.0, queue(pos(-390.0 to 0.0, -300.0 to 0.0))))
    }

    @Test fun theNearestJamIsTheOneShown() {
        val j = ahead(-390.0, 90.0, queue(pos(-100.0 to 0.0, -40.0 to 0.0)), queue(pos(-300.0 to 0.0, -260.0 to 0.0), length = "40"))!!
        assertEquals(90f, j.aheadM, 3f)
    }

    @Test fun distancesReadCalmly() {
        assertEquals("100 m", TrafficJams.distance(20f, false))
        assertEquals("800 m", TrafficJams.distance(790f, false))
        assertEquals("2.4 km", TrafficJams.distance(2400f, false))
        assertEquals("2,4 km", TrafficJams.distance(2400f, true))
        assertEquals("12 km", TrafficJams.distance(12400f, false))
    }
}
