package com.daand.drivemusic.roads

/**
 * Water, green areas and woods round the car (car frame, metres, x y pairs, outlines not closed), nearest first.
 * Drawn flat on the ground under everything else; from the land map ([LandPackStore]).
 */
class LandAround(val water: List<FloatArray>, val green: List<FloatArray>, val wood: List<FloatArray>) {
    val count: Int get() = water.size + green.size + wood.size

    companion object {
        val NONE = LandAround(emptyList(), emptyList(), emptyList())
    }
}
