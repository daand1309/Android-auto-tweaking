package com.daand.drivemusic.roads

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Which lane of a multi-lane road the car is in (owner, 9 Dec 2026: "on the highway I might switch lanes"). The road
 * map knows how many lanes a road has, GPS (a few metres off) can't tell them apart - but the phone's gyroscope can
 * follow the car sideways: between two GPS fixes the car's own dead-reckoned move ([CarMotion]) is measured across the
 * road's direction. A sideways move of over half a lane (less with the indicator on that way) and the car is a lane
 * over; the picture follows the car across while it moves, so the road never snaps back to the rightmost lane.
 *
 * A small steady error in the gyro's heading against the road (a degree is half a metre a second sideways at 100 km/h)
 * would add up: it is learned while the car runs straight in its lane ([bias]) and taken off, and what is left of a
 * part-move drifts back to the lane's middle. One instance per drive; memory only. Pure, unit tested.
 */
class LaneTracker {
    /** The car's lane, 0 = the rightmost of its direction. */
    var lane = 0; private set
    /** How far the car sits left (+) of its lane's middle, metres. */
    var off = 0f; private set
    /** Lane changes followed (for the drive log: a count, never where). */
    var changes = 0; private set
    /** The learned sideways drift of the dead reckoning when the car is not moving across (m/s). */
    var bias = 0f; private set
    private var lastBearing = Double.NaN
    private var learning = 0L
    private var sideways = 0L
    private var signalLeftAt = -1L
    private var signalRightAt = -1L

    /** The car's position left of the rightmost lane's middle (metres): what the road is drawn with. */
    fun leftOfRightmostM(laneWidthM: Float) = lane * laneWidthM + off

    /**
     * A GPS fix: the matched road's direction ([roadBearingDeg]), its lanes in the car's direction and their width,
     * the car's own move since the last fix ([movedE], [movedN] metres; null: not known) over [dtMs], the indicator
     * (-1 left, 1 right, 0 none) and the time. Returns [leftOfRightmostM].
     */
    fun onFix(roadBearingDeg: Double, lanes: Int, laneWidthM: Float, movedE: Double?, movedN: Double?, dtMs: Long,
              indicator: Int, nowMs: Long): Float {
        if (indicator < 0) signalLeftAt = nowMs
        if (indicator > 0) signalRightAt = nowMs
        if (lanes < 2) { reset(); lastBearing = roadBearingDeg; return 0f }
        // A lane added or dropped: counted from the right, so the car keeps its number while it still exists.
        if (lane > lanes - 1) { lane = lanes - 1; off = 0f }
        if (movedE == null || movedN == null || dtMs <= 0 || dtMs > MAX_GAP_MS) { lastBearing = roadBearingDeg; return leftOfRightmostM(laneWidthM) }
        val dt = dtMs / 1000f
        // The car's move across the road (left of its direction: (-cos, sin) of the bearing, east / north). In a bend
        // the car moved along the chord: the road's direction halfway between last fix's and this one's.
        val before = lastBearing
        lastBearing = roadBearingDeg
        val mid = if (before.isNaN()) roadBearingDeg
            else roadBearingDeg - (((roadBearingDeg - before) % 360.0 + 540.0) % 360.0 - 180.0).let { if (kotlin.math.abs(it) < 20.0) it / 2 else 0.0 }
        val th = Math.toRadians(mid)
        val side = (-movedE * cos(th) + movedN * sin(th)).toFloat()
        val v = side / dt
        var across = v - bias
        // Joining a multi-lane road (from a slip road: the rightmost lane) the drift is learned quickly; later, a move
        // across that never ends (no lane change takes [DRIFT_AFTER_MS]) is drift too.
        learning += dtMs
        sideways = if (abs(across) >= STEADY_MS) sideways + dtMs else 0L
        val fast = learning <= LEARN_MS || sideways > DRIFT_AFTER_MS
        if (fast || abs(across) < STEADY_MS) {
            // Running straight in the lane: learn the drift, and let a part-move settle back to the lane's middle.
            bias += (v - bias) * (1f - exp(-dt / if (fast) FAST_BIAS_S else BIAS_S))
            across = v - bias
            off *= exp(-dt / if (fast) FAST_BIAS_S else SETTLE_S)
        }
        if (!(learning <= LEARN_MS)) off += across * dt
        // Over half a lane (less with the indicator on that way within the last few seconds): a lane over.
        val leftSignal = signalLeftAt >= 0 && nowMs - signalLeftAt <= SIGNAL_MS
        val rightSignal = signalRightAt >= 0 && nowMs - signalRightAt <= SIGNAL_MS
        val toLeft = laneWidthM * (if (leftSignal) SIGNALLED else UNSIGNALLED)
        val toRight = laneWidthM * (if (rightSignal) SIGNALLED else UNSIGNALLED)
        if (off > toLeft && lane < lanes - 1) { lane++; off -= laneWidthM; changes++ }
        else if (off < -toRight && lane > 0) { lane--; off += laneWidthM; changes++ }
        // Never drawn off the carriageway: at most half a lane past the outer lanes' middles.
        off = off.coerceIn(if (lane == 0) -laneWidthM / 2 else -laneWidthM, if (lane == lanes - 1) laneWidthM / 2 else laneWidthM)
        return leftOfRightmostM(laneWidthM)
    }

    /** Off the map, or on a road of one lane: the rightmost lane again (the drift learned is kept). */
    fun reset() { lane = 0; off = 0f; learning = 0L; sideways = 0L }

    companion object {
        /** A gap longer than this between fixes: the move isn't trusted for a lane. */
        const val MAX_GAP_MS = 3_000L
        /** Slower than this across the road (m/s): running straight in the lane. A lane change is ~1 m/s across. */
        const val STEADY_MS = 0.3f
        const val BIAS_S = 20f
        const val FAST_BIAS_S = 3f
        /** The first this long on a multi-lane road: the drift is learned, the car taken to be in the rightmost lane. */
        const val LEARN_MS = 12_000L
        const val DRIFT_AFTER_MS = 9_000L
        const val SETTLE_S = 8f
        const val SIGNAL_MS = 8_000L
        const val SIGNALLED = 0.45f
        const val UNSIGNALLED = 0.65f
    }
}
