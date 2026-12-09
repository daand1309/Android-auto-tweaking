package com.daand.drivemusic.traffic

import com.daand.drivemusic.roads.Garage

/** The garage shown in Drive Mode's parking chip: its short name, how far its entrance is, and its live status. */
class GarageNear(val name: String, val distanceM: Float, val live: GarageFeed.Live) {

    /** Few spaces left (under 10%, or under 10 at all): amber. Full or closed: red. */
    val nearlyFull get() = !live.full && live.open && (live.free < 10 || (live.capacity > 0 && live.free * 10 < live.capacity))
    val noRoom get() = live.full || !live.open

    /** The chip's text: "P Forum · 11 free", "P Forum · full", "P Forum · closed". */
    fun label(dutch: Boolean): String {
        val what = when {
            !live.open -> if (dutch) "dicht" else "closed"
            live.full -> if (dutch) "vol" else "full"
            else -> if (dutch) "${live.free} vrij" else "${live.free} free"
        }
        return "$name · $what"
    }

    companion object {
        /** The nearest of [near] (nearest first, with distances) whose live status is known; null if none. */
        fun pick(near: List<Pair<Garage, Double>>, live: (String) -> GarageFeed.Live?): GarageNear? {
            for ((g, d) in near) {
                val l = live(g.id) ?: continue
                return GarageNear(g.name, d.toFloat(), l)
            }
            return null
        }
    }
}
