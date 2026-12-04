package com.daand.drivemusic

import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.Trip
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The driving score on real-life drives in the ASX 1.6 (5-speed: ~3,600 rpm at 130 km/h). It should
 * reward smooth driving and only mark down what the driver chooses - not traffic, the motorway, a
 * warm-up the app itself asks for, a glitchy reading, or whether the car tab happened to be open.
 */
class DrivingScoreTest {
    /** Plays a drive as a list of (seconds, speed km/h, rpm), sampled every [every] seconds. */
    private class Drive(private val every: Double = 5.0, private val peek: Boolean = false) {
        val trip = Trip()
        private var t = 0.0
        private var speed = 0.0
        private var coolant = 20
        fun hold(seconds: Int, kmh: Double, rpm: Int) = ramp(seconds, kmh, rpm)
        /** Change speed steadily to [to] over [seconds]. */
        fun ramp(seconds: Int, to: Double, rpm: Int): Drive {
            val from = speed
            var e = 0.0
            while (e < seconds) {
                e += every; t += every
                speed = from + (to - from) * minOf(1.0, e / seconds)
                if (coolant < 88) coolant++
                trip.add(CarSnapshot((t * 1000).toLong(), speedKmh = Math.round(speed).toInt(), rpm = if (speed < 1) 800 else rpm, coolantC = coolant))
                if (peek) { trip.score(); trip.scoreReasons() }  // like the half-minute draft, mid-drive
            }
            return this
        }
        fun glitch(kmh: Int, rpm: Int) { t += every; trip.add(CarSnapshot((t * 1000).toLong(), speedKmh = kmh, rpm = rpm, coolantC = coolant)) }
        fun score() = trip.score()!!
    }

    /** A town stretch: away from the lights, cruise, normal stop (≈2.2 m/s² both ways), wait at the light. */
    private fun Drive.townBlock() = ramp(8, 50.0, 2500).hold(40, 50.0, 1900).ramp(7, 0.0, 1200).hold(35, 0.0, 800)

    @Test fun askingTheScoreMidDriveDoesntChangeIt() {
        // The half-minute draft asks the score in the middle of a pull-away: that must not count it as two.
        fun drive(peek: Boolean) = Drive(every = 2.0, peek = peek).also { d ->
            repeat(4) { d.townBlock() }
            d.ramp(20, 100.0, 3200).hold(60, 100.0, 2400).ramp(14, 0.0, 1400).hold(20, 0.0, 800)
        }.trip
        val quiet = drive(peek = false); val asked = drive(peek = true)
        org.junit.Assert.assertEquals(quiet.score(), asked.score())
        org.junit.Assert.assertEquals(quiet.accelEpisodes, asked.accelEpisodes)
        org.junit.Assert.assertEquals(quiet.brakeEpisodes, asked.brakeEpisodes)
        org.junit.Assert.assertEquals(quiet.scoreReasons(), asked.scoreReasons())
    }

    @Test fun motorwayCruiseAt130IsSmooth() {
        val d = Drive().ramp(20, 100.0, 3000).hold(30 * 60, 130.0, 3650).ramp(30, 0.0, 1500)
        assertTrue("motorway ${d.score()}", d.score() >= 90)
    }

    @Test fun cityWithRedLightsIsSmooth() {
        val d = Drive()
        repeat(15) { d.townBlock() }
        assertTrue("city ${d.score()}", d.score() >= 85)
    }

    @Test fun theWarmUpTheAppAsksForIsNotMarkedDown() {
        val d = Drive().hold(60, 0.0, 800)   // 60 s idle after a cold start, as the butler suggests
        repeat(6) { d.townBlock() }
        assertTrue("warm-up ${d.score()}", d.score() >= 85)
    }

    @Test fun oneGarbledSpeedReadingIsNotAHardStop() {
        val d = Drive().ramp(15, 70.0, 2200).hold(120, 70.0, 2200)
        d.glitch(0, 2200)           // the adapter garbles one speed answer
        d.hold(5 * 60, 70.0, 2200).ramp(10, 0.0, 1200)
        assertTrue("glitch ${d.score()}", d.score() >= 90)
    }

    @Test fun theScoreDoesntDependOnTheCarTabBeingOpen() {
        fun drive(every: Double) = Drive(every).also { d -> repeat(10) { d.townBlock() }; d.ramp(6, 80.0, 4500).hold(60, 80.0, 2600).ramp(5, 0.0, 1500).hold(30, 0.0, 800) }.score()
        val closed = drive(5.0)   // normal polling
        val open = drive(1.5)     // Drive Mode car tab on screen: faster readings
        assertTrue("closed $closed vs open $open", Math.abs(closed - open) <= 6)
    }

    @Test fun aShortTripWithOneFirmStopIsStillGood() {
        val d = Drive().ramp(8, 50.0, 2500).hold(3 * 60, 50.0, 1900).ramp(4, 0.0, 1200).hold(20, 0.0, 800)
        assertTrue("short ${d.score()}", d.score() >= 65)
    }

    @Test fun reallyAggressiveDrivingScoresLow() {
        val d = Drive(2.0)
        repeat(12) {
            d.ramp(4, 60.0, 5800)            // 0-60 in 4 s at the limiter: ~4.2 m/s²
            d.hold(20, 60.0, 3000)
            d.ramp(3, 0.0, 1500)             // stamp on the brakes: ~5.6 m/s²
            d.hold(10, 0.0, 800)
        }
        assertTrue("aggressive ${d.score()}", d.score() <= 55)
    }

    @Test fun waitingWithTheEngineRunningCostsALittle() {
        val d = Drive()
        repeat(5) { d.townBlock() }
        d.hold(12 * 60, 0.0, 800)           // 12 minutes idling while parked
        repeat(5) { d.townBlock() }
        val s = d.score()
        assertTrue("idle-wait $s", s in 60..90)
    }

    // ---- not too soft: 100/100 on every real drive (17 Nov) said nothing

    @Test fun aFewBriskMomentsInACalmDriveCostAFewPoints() {
        val d = Drive()
        repeat(12) { d.townBlock() }
        repeat(3) { d.ramp(5, 50.0, 4500).hold(40, 50.0, 1900).ramp(7, 0.0, 1200).hold(20, 0.0, 800) }   // brisk away (~2.8 m/s²)
        repeat(2) { d.ramp(8, 50.0, 2500).hold(40, 50.0, 1900).ramp(5, 0.0, 1200).hold(20, 0.0, 800) }   // firm stop (~2.8 m/s²)
        val s = d.score()
        assertTrue("calm with a few brisk moments: $s", s in 80..96)
    }

    @Test fun briskEveryTimeIsNotSmooth() {
        val d = Drive()
        repeat(12) { d.ramp(5, 50.0, 4500).hold(40, 50.0, 1900).ramp(5, 0.0, 1200).hold(20, 0.0, 800) }
        val s = d.score()
        assertTrue("every start brisk, every stop firm: $s", s in 35..65)
    }

    @Test fun anActiveMivecStyleIsNotMarkedDown() {
        // The 1.6 MIVEC wants revs: 0-50 in 6 s up to 4,300 rpm and merging at 4,500, with calm stops.
        // Since 3 Dec (stricter) an eager start costs a little, but it's still "smooth" (85+), not marked down hard.
        val d = Drive()
        repeat(12) { d.ramp(6, 50.0, 4300).hold(40, 50.0, 1900).ramp(8, 0.0, 1200).hold(20, 0.0, 800) }
        d.ramp(10, 100.0, 4500).hold(5 * 60, 100.0, 2800).ramp(15, 0.0, 1200)
        val s = d.score()
        assertTrue("active MIVEC driving: $s", s >= 85)
    }

    // ---- stricter (3 Dec): 99-100 on every real drive again said nothing

    @Test fun ordinaryTownDrivingIsGoodButNot100() {
        val d = Drive()
        repeat(15) { d.townBlock() }   // away in 8 s, stop in 7 s: normal, not especially gentle
        assertTrue("ordinary town: ${d.score()}", d.score() in 85..96)
    }

    @Test fun onlyReallyGentleDrivingGets100() {
        val d = Drive()
        repeat(15) { d.ramp(12, 50.0, 2200).hold(40, 50.0, 1900).ramp(11, 0.0, 1100).hold(30, 0.0, 800) }   // 0-50 in 12 s, 50-0 in 11 s
        assertTrue("gentle: ${d.score()}", d.score() >= 98)
    }

    @Test fun canningItTowardsTheRedLineCosts() {
        val calm = Drive().also { d -> repeat(10) { d.ramp(12, 70.0, 2800).hold(60, 70.0, 2200).ramp(10, 0.0, 1200).hold(20, 0.0, 800) } }.score()
        val revvy = Drive().also { d -> repeat(10) { d.ramp(12, 70.0, 5300).hold(60, 70.0, 2200).ramp(10, 0.0, 1200).hold(20, 0.0, 800) } }.score()
        assertTrue("calm $calm vs revvy $revvy", revvy <= calm - 5)
    }
}
