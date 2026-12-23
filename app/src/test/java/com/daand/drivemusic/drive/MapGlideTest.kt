package com.daand.drivemusic.drive

import com.daand.drivemusic.roads.MapMatcher
import com.daand.drivemusic.roads.RoadAhead
import com.daand.drivemusic.roads.TestScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.hypot

/** One GPS fix's map picture handed over to the next: it glides, it doesn't jump by the GPS error. */
@RunWith(RobolectricTestRunner::class)
class MapGlideTest {
    /** The test scene's straight road, driven east, from a fix at [x] metres. */
    private fun at(x: Double): RoadAhead.Result {
        val m = MapMatcher(TestScene.pack).update(TestScene.fix(x, 0.4, 90.0))!!
        return RoadAhead.compute(TestScene.pack, m, 90.0)
    }

    /** Where picture point (px, py) of [r] is drawn with [pose]. */
    private fun drawn(pose: MapRoad.Pose, px: Float, py: Float) = floatArrayOf(pose.x(px, py), pose.y(px, py))

    @Test fun composingPosesAppliesTheFirstThenTheOther() {
        val a = MapRoad.Pose(1f, -3f, 0.2f); val b = MapRoad.Pose(-2f, 5f, -0.4f)
        val ab = MapRoad.then(a, b)
        for ((x, y) in listOf(0f to 0f, 3f to -20f, -7f to 11f)) {
            assertEquals(b.x(a.x(x, y), a.y(x, y)), ab.x(x, y), 1e-4f)
            assertEquals(b.y(a.x(x, y), a.y(x, y)), ab.y(x, y), 1e-4f)
        }
    }

    @Test fun aFixThatAgreesNeedsNoHandOver() {
        // 10 m on: the old picture moved on 10 m is the new picture.
        val c = MapRoad.carry(at(-300.0), MapRoad.pose(at(-300.0), 10f), at(-290.0))!!
        assertEquals(0f, c.ox, 0.05f); assertEquals(0f, c.oy, 0.05f); assertEquals(0f, c.turn, 1e-3f)
    }

    @Test fun aFixAFewMetresOutIsCarriedFromWhereThePictureWas() {
        // The car drove 10 m, but GPS says 13 m: the new picture starts where the old one was drawn.
        val old = at(-300.0); val oldPose = MapRoad.pose(old, 10f); val new = at(-287.0)
        val c = MapRoad.carry(old, oldPose, new)!!
        assertEquals(3f, hypot(c.ox, c.oy), 0.1f)
        // A point on the map (a road point 40 m ahead of the old fix) is drawn in the same place by both.
        val p = old.centre.first { it.y < -40f }
        val before = drawn(oldPose, p.x, p.y)
        val inNew = drawn(c, p.x, p.y + 13f)   // the same spot in the new picture is 13 m nearer
        assertEquals(before[0], inNew[0], 0.1f); assertEquals(before[1], inNew[1], 0.1f)
    }

    @Test fun aWrongMatchJumpsRatherThanGlides() {
        assertNull(MapRoad.carry(at(-300.0), MapRoad.Pose.NONE, at(-200.0)))
        // Pictures without an origin (made elsewhere): no hand-over.
        val bare = RoadAhead.Result(at(-300.0).centre, 5, 3, false, false, false, false, false, 2, 1, 3f, 6f, 1.5f, 50, 90.0, emptyList())
        assertNull(MapRoad.carry(bare, MapRoad.Pose.NONE, at(-300.0)))
    }

    @Test fun theGlideStartsWhereTheOldPictureWasAndSettlesOnTheNewFix() {
        // Whole hand-over (nothing kept): see [alongTheRoadOnlyAFifthOfAFixIsTaken] for what the app does.
        val was = MapRoad.Glide.keepAlong
        MapRoad.Glide.keepAlong = 0f
        try { settles() } finally { MapRoad.Glide.keepAlong = was }
    }

    @Test fun alongTheRoadOnlyAFifthOfAFixIsTaken() {
        val g = MapRoad.Glide()
        val old = at(-300.0); val new = at(-287.0)   // the new fix is 3 m further along than the speed driven says
        g.shown(old, 0L, 10f, 0L)
        g.shown(old, 0L, 10f, 1000L)
        g.shown(new, 1000L, 10f, 1000L)
        val later = g.shown(new, 1000L, 10f, 3000L)   // long after: the glide is over
        val own = MapRoad.pose(new, 20f)   // as the new fix alone would draw it: 20 m driven since it
        // The picture takes 0.6 m (a fifth of the 3 m) of the way to it, and stays 2.4 m where the speed had it.
        assertEquals(2.4f, kotlin.math.abs(own.oy - later.oy), 0.2f)
    }

    @Test fun aFixThatIsHandledLateDoesNotPutTheCarAhead() {
        // Every fix is used 0.3 s after it was measured. That time was counted twice, and 80% of it kept at each fix:
        // at 36 km/h the car was drawn 15 m too far on (23 Dec 2026).
        val g = MapRoad.Glide()
        val fixes = (0..12).map { at(-300.0 + 10 * it) }
        for (t in 300L..12_000L step 33L) {
            val n = ((t - 300) / 1000).toInt()
            val p = g.shown(fixes[n], n * 1000L, 10f, t, 90.0)
            assertEquals("ahead at $t ms", 10f * t / 1000f, 10f * n - p.oy, 0.3f)
        }
    }

    private fun settles() {
        val g = MapRoad.Glide()
        val old = at(-300.0); val new = at(-287.0)
        val v = 10f
        g.shown(old, 0L, v, 0L)
        val oldNow = g.shown(old, 0L, v, 1000L)   // drawn at 1 s: moved 10 m
        assertEquals(MapRoad.pose(old, 10f).oy, oldNow.oy, 1e-3f)
        val first = g.shown(new, 1000L, v, 1000L)  // the new fix (GPS 3 m ahead) lands
        val p = old.centre.first { it.y < -40f }
        val was = drawn(oldNow, p.x, p.y); val now = drawn(first, p.x, p.y + 13f)
        assertTrue(hypot(was[0] - now[0], was[1] - now[1]) < 0.1f)
        // After a second it is nearly done (3% of the 3 m left), and soon after it is gone: the new fix's own picture.
        val mid = g.shown(new, 1000L, v, 2000L)
        assertEquals(MapRoad.pose(new, 10f).oy, mid.oy, 0.15f)
        val later = g.shown(new, 1000L, v, 2500L)
        val own = MapRoad.pose(new, 15f)
        assertEquals(own.ox, later.ox, 0.01f); assertEquals(own.oy, later.oy, 0.01f)
        assertNotNull(later)
    }

    @Test fun theStepBetweenTwoPosesTakesOneToTheOther() {
        val a = MapRoad.Pose(1f, -3f, 0.2f); val b = MapRoad.Pose(-2f, -9f, -0.4f)
        val d = MapRoad.delta(a, b)
        for ((x, y) in listOf(0f to 0f, 3f to -20f, -7f to 11f)) {
            assertEquals(b.x(x, y), d.x(a.x(x, y), a.y(x, y)), 1e-4f)
            assertEquals(b.y(x, y), d.y(a.x(x, y), a.y(x, y)), 1e-4f)
        }
    }

    @Test fun withTheGyroThePictureTurnsWithTheCar() {
        // The car turns right 90 degrees in a second at 8 m/s where the map's picture runs straight on (a turn
        // the route didn't predict): the picture turns with it, so the next fix needn't jump.
        val g = MapRoad.Glide()
        val r = at(-300.0)   // picture heading 90 (east)
        g.shown(r, 0L, 8f, 0L, 90.0)
        var p = MapRoad.Pose.NONE
        for (t in 33L..990L step 33L) p = g.shown(r, 0L, 8f, t, 90.0 + 90.0 * t / 990.0)
        assertEquals(Math.PI.toFloat() / 2, p.turn, 0.01f)
        // A quarter circle of 7.9 m driven, turning right: the car ended up ahead and to the right (x = left).
        assertTrue("right: ${p.ox}", p.ox < -4f); assertTrue("ahead: ${p.oy}", p.oy < -4f)
        assertEquals(hypot(p.ox, p.oy), 7.9f * Math.sqrt(2.0).toFloat() / (Math.PI.toFloat() / 2), 0.3f)
        // The step is the last frame's own small move.
        assertTrue(hypot(g.step.ox, g.step.oy) in 0.2f..0.35f)
    }

    @Test fun theRoadStartsAtTheCarNotWhereTheRoadBehindCrossesLevel() {
        // Rear to front: the road behind runs sideways at the car's level 45 m away, then the car's own road.
        val base = at(-300.0)
        val pts = listOf(RoadAhead.Pt(-45f, 6f), RoadAhead.Pt(-45f, -1f), RoadAhead.Pt(-44f, 5f), RoadAhead.Pt(0f, 5f),
            RoadAhead.Pt(0f, -10f), RoadAhead.Pt(0f, -60f))
        val r = RoadAhead.Result(pts, 4, 3, false, false, false, false, true, 1, 1, 3f, 3f, 0f, 50, 90.0, emptyList())
        val ahead = MapRoad.aheadLine(r, MapRoad.Pose.NONE)
        assertEquals(0f, ahead.first().x, 0.01f); assertEquals(0f, ahead.first().y, 0.01f)
        assertTrue(ahead.all { kotlin.math.abs(it.x) < 0.01f })
        assertNotNull(base)
    }
}
