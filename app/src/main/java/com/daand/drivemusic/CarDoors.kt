package com.daand.drivemusic

import org.json.JSONObject

/**
 * The opening doors, bonnet and tailgate on the 3D car (tools/car3d/doors.py + sprites.py): for each part a
 * small overlay of it fully open at every angle, and the opening steps at the one angle that shows it best.
 * Which overlay to draw for an angle and how far open is decided here (pure, unit tested); [DriveCar3DView]
 * draws them.
 *
 * Boxes are 0..1 of the frame: x, y, width, height.
 */
class CarDoors(val parts: Map<String, Part>) {
    class Step(val at: Float, val box: FloatArray)
    class Part(val name: String, val open: List<FloatArray?>, val steps: List<Step>, val show: Int)

    /** One overlay to draw: assets/car3d/doors/[file].webp at [box], at [alpha]. */
    data class Draw(val file: String, val box: FloatArray, val alpha: Float)

    /**
     * What to draw for [part] at [frame], [progress] open (0 shut .. 1 open). At the part's show angle the
     * opening steps, the two around [progress] blended; at any other angle the open part fading in.
     */
    fun pick(part: String, frame: Int, progress: Float): List<Draw> {
        val p = parts[part] ?: return emptyList()
        if (progress <= 0.001f) return emptyList()
        val open = p.open.getOrNull(frame)
        if (frame == p.show && p.steps.isNotEmpty()) {
            // The steps and fully open (the open overlay at this angle) as one ladder.
            val ladder = p.steps.map { Draw(stepFile(part, it.at), it.box, 1f) } +
                listOfNotNull(open?.let { Draw(openFile(part, frame), it, 1f) })
            val ats = p.steps.map { it.at } + listOfNotNull(open?.let { 1f })
            val i = ats.indexOfLast { it <= progress + 0.0001f }
            if (i < 0) return listOf(ladder[0].copy(alpha = (progress / ats[0]).coerceIn(0f, 1f)))
            if (i == ats.lastIndex) return listOf(ladder[i])
            val f = ((progress - ats[i]) / (ats[i + 1] - ats[i])).coerceIn(0f, 1f)
            return if (f < 0.02f) listOf(ladder[i]) else listOf(ladder[i], ladder[i + 1].copy(alpha = f))
        }
        return if (open == null) emptyList() else listOf(Draw(openFile(part, frame), open, progress.coerceAtMost(1f)))
    }

    companion object {
        const val FL = "fl"; const val FR = "fr"; const val RL = "rl"; const val RR = "rr"
        const val BONNET = "bonnet"; const val TAILGATE = "tailgate"
        /** Drawn in this order: the far side first, the bonnet and tailgate (over the body) last. */
        val ORDER = listOf(FR, RR, FL, RL, BONNET, TAILGATE)
        /** How long a part takes to open or shut on screen. */
        const val SWING_MS = 750L

        fun openFile(part: String, frame: Int) = "%s_%02d".format(java.util.Locale.ROOT, part, frame)
        fun stepFile(part: String, at: Float) = "%s_s%03d".format(java.util.Locale.ROOT, part, Math.round(at * 100))

        /** The parts open in [b] (left-hand drive: the driver's door is front left). */
        fun openParts(b: com.daand.drivemusic.obd.Body?): Set<String> {
            if (b == null) return emptySet()
            val out = HashSet<String>()
            if (b.driverOpen == true) out += FL
            if (b.passengerOpen == true) out += FR
            if (b.rearLeftOpen == true) out += RL
            if (b.rearRightOpen == true) out += RR
            if (b.bonnetOpen == true) out += BONNET
            if (b.tailgateOpen == true) out += TAILGATE
            return out
        }

        /** The door label's spot for a part, so the view can drop the amber marker where the door itself shows. */
        fun spotOf(part: String): String? = when (part) {
            FL -> DriveCar.DOOR_DRIVER; FR -> DriveCar.DOOR_PASSENGER
            RL -> DriveCar.DOOR_REAR_LEFT; RR -> DriveCar.DOOR_REAR_RIGHT
            else -> null
        }

        /** Eased so a door swings like one: slow start, slow finish. */
        fun ease(t: Float): Float { val x = t.coerceIn(0f, 1f); return x * x * (3 - 2 * x) }

        fun parse(json: String): CarDoors? = runCatching {
            val ps = JSONObject(json).getJSONObject("parts")
            fun box(a: org.json.JSONArray, from: Int) = FloatArray(4) { a.getDouble(from + it).toFloat() }
            CarDoors(ps.keys().asSequence().associateWith { name ->
                val o = ps.getJSONObject(name)
                val open = o.getJSONArray("open").let { a -> (0 until a.length()).map { if (a.isNull(it)) null else box(a.getJSONArray(it), 0) } }
                val steps = o.optJSONArray("steps")?.let { a -> (0 until a.length()).map { a.getJSONArray(it).let { s -> Step(s.getDouble(0).toFloat(), box(s, 1)) } } }
                    ?.sortedBy { it.at } ?: emptyList()
                Part(name, open, steps, o.optInt("show", -1))
            })
        }.getOrNull()
    }
}
