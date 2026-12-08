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
     * @return the road around the car, or null when no road is close enough (draw the generic road then)
     */
    fun onFix(fix: MapMatcher.Fix, carHeadingDeg: Double? = fix.bearingDeg): RoadAhead.Result? {
        val m = matcher.update(fix) ?: return null
        return RoadAhead.compute(source, m, carHeadingDeg, buildings = buildings, signals = signals)
    }

    fun reset() = matcher.reset()
}
