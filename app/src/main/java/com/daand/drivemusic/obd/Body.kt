package com.daand.drivemusic.obd

/**
 * The doors, lamps and pedals as the 2011 ASX's body computer (ETACS, 620 -> 504) reports them, worked out
 * with Teach the car on 3 Dec 2026 (docs/ASX_CAR_RESEARCH.md). Read questions only (21 xx); pure, unit tested.
 * Every value is null when its block didn't answer.
 *
 * - 21 7E byte 0: one bit per door, 1 = shut: bit 1 driver, 2 front passenger, 3 rear right, 4 rear left,
 *   5 tailgate. Byte 1 bit 3: bonnet (1 = shut). Byte 4: bit 4 brake pedal, bit 3 reverse gear.
 * - 21 7A byte 0: bit 7 side lights, bit 1 front fog lights (less sure: seen once, with the side lights on).
 *   Byte 1 bit 0: the indicator lamps themselves - it blinks, so one reading can catch it off.
 * - 21 73 byte 0: the indicator stalk, bit 3 left, bit 4 right (steady while it's set).
 * - 21 71 byte 1 bit 3: 0 while locked with the central locking (seen once).
 */
data class Body(
    val driverOpen: Boolean? = null, val passengerOpen: Boolean? = null,
    val rearLeftOpen: Boolean? = null, val rearRightOpen: Boolean? = null,
    val tailgateOpen: Boolean? = null, val bonnetOpen: Boolean? = null,
    val sideLights: Boolean? = null, val frontFog: Boolean? = null,
    val indicatorLeft: Boolean? = null, val indicatorRight: Boolean? = null,
    /** The indicator lamps lit at the moment of reading (blinking: see [Blinkers]). */
    val flasher: Boolean? = null,
    val brake: Boolean? = null, val reverse: Boolean? = null, val locked: Boolean? = null,
    val at: Long = 0L,
) {
    /** The open doors, front to back, as words ("driver's door", "tailgate"...); [lids] false = the four doors only. */
    fun openDoors(dutch: Boolean = false, lids: Boolean = true): List<String> = listOfNotNull(
        (if (dutch) "bestuurdersdeur" else "driver's door").takeIf { driverOpen == true },
        (if (dutch) "passagiersdeur" else "passenger door").takeIf { passengerOpen == true },
        (if (dutch) "achterdeur links" else "rear left door").takeIf { rearLeftOpen == true },
        (if (dutch) "achterdeur rechts" else "rear right door").takeIf { rearRightOpen == true },
        (if (dutch) "achterklep" else "tailgate").takeIf { lids && tailgateOpen == true },
        (if (dutch) "motorkap" else "bonnet").takeIf { lids && bonnetOpen == true },
    )

    companion object {
        /** A body reading older than this is not shown (the adapter stopped, or the car went to sleep). */
        const val STALE_MS = 8_000L
        /** The blocks read (in this order) - the rest of the body computer isn't needed. */
        val IDS = listOf(0x7E, 0x7A, 0x73, 0x71)

        private fun bit(b: List<Int>?, byte: Int, bit: Int): Boolean? = b?.getOrNull(byte)?.let { it shr bit and 1 == 1 }
        private fun open(b: List<Int>?, byte: Int, bit: Int) = bit(b, byte, bit)?.not()

        /** Block id -> its bytes (as [ObdSession.readBody] returns them) -> what they say. Null when nothing answered. */
        fun decode(blocks: Map<Int, List<Int>>, at: Long): Body? {
            if (blocks.isEmpty()) return null
            val e = blocks[0x7E]; val a = blocks[0x7A]; val s = blocks[0x73]; val l = blocks[0x71]
            return Body(
                driverOpen = open(e, 0, 1), passengerOpen = open(e, 0, 2), rearRightOpen = open(e, 0, 3),
                rearLeftOpen = open(e, 0, 4), tailgateOpen = open(e, 0, 5), bonnetOpen = open(e, 1, 3),
                brake = bit(e, 4, 4), reverse = bit(e, 4, 3),
                sideLights = bit(a, 0, 7), frontFog = bit(a, 0, 1), flasher = bit(a, 1, 0),
                indicatorLeft = bit(s, 0, 3), indicatorRight = bit(s, 0, 4),
                locked = bit(l, 1, 3)?.not(),
                at = at,
            )
        }
    }

    /**
     * Which indicators to blink. The stalk bits are steady; the hazards only show as the lamp bit, which
     * blinks, so it counts for [HOLD_MS] after it was last seen lit (readings come every couple of seconds).
     */
    class Blinkers {
        private var flasherSeenAt = 0L
        var left = false; private set
        var right = false; private set
        fun update(b: Body?, now: Long) {
            if (b == null || now - b.at > STALE_MS) { left = false; right = false; return }
            if (b.flasher == true) flasherSeenAt = b.at
            val l = b.indicatorLeft == true; val r = b.indicatorRight == true
            val hazards = !l && !r && now - flasherSeenAt < HOLD_MS
            left = l || hazards; right = r || hazards
        }
        companion object { const val HOLD_MS = 4_000L }
    }
}
