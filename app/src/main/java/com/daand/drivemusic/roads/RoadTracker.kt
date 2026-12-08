package com.daand.drivemusic.roads

/**
 * Glue for Drive Mode: feed it GPS fixes, get the road around the car in the car frame ([RoadAhead]).
 * Keep one per drive (it remembers the last match for hysteresis); call from one thread. Holds the position
 * only in memory, for the length of the drive.
 */
class RoadTracker(
    private val source: RoadSource,
    private val buildings: BuildingSource? = null,
    private val signals: SignalSource? = null,
) {
    private val matcher = MapMatcher(source)

    /** The latest match, or null if the car is not on a known road. */
    val match: MapMatcher.Match? get() = matcher.last

    /**
     * @param fix  the new GPS fix (bearing null when the fix has none)
     * @param carHeadingDeg  the heading the screen should be oriented to; null = the road's direction
     * @param hint  the indicator (-1 left, 1 right, 0 none): the route ahead takes the next road off that way
     * @return the road around the car, or null when no road is close enough (draw the generic road then)
     */
    fun onFix(fix: MapMatcher.Fix, carHeadingDeg: Double? = fix.bearingDeg, hint: Int = 0): RoadAhead.Result? {
        val m = matcher.update(fix) ?: return null
        // Remember the heading the car drives onto a roundabout with: its exit straight on is the likeliest.
        if (!m.way.roundabout) beforeRing = m.bearingDeg
        return RoadAhead.compute(source, m, carHeadingDeg, buildings = buildings, signals = signals, hint = hint,
            entryHeadingDeg = if (m.way.roundabout) beforeRing else null)
    }

    /** The car's heading on the road before the roundabout it is on (memory only: a direction, not a place). */
    private var beforeRing: Double? = null

    fun reset() { matcher.reset(); beforeRing = null }
}
