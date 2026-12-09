package com.daand.drivemusic.obd

/**
 * The doors, lamps and pedals as the 2011 ASX's body computer (ETACS, 620 -> 504) reports them, worked out
 * with Teach the car on 3 and 4 Dec 2026 (docs/ASX_CAR_RESEARCH.md). Read questions only (21 xx); pure, unit
 * tested. Every value is null when its block didn't answer.
 *
 * - 21 7E byte 0: one bit per door, 1 = shut: bit 1 driver, 2 front passenger, 3 rear right, 4 rear left,
 *   5 tailgate. Byte 1 bit 3: bonnet (1 = shut). Byte 2 bit 0: locked with the central locking.
 *   Byte 4: bit 4 brake pedal, bit 3 reverse gear, bit 5 front wipers on (seen in both teach runs).
 * - 21 73 byte 0, the light switch and stalk: bit 0 side lights (also set on low beam), bit 1 low beam,
 *   bit 3 indicating left, bit 4 right (steady while it's set).
 * - 21 7A, the lamps: byte 0 bit 0 high beam, bit 1 front fog lights; byte 2 bit 4 rear fog light.
 *   Byte 1 bit 0: the indicator lamps themselves - it blinks, so one reading can catch it off.
 */
data class Body(
    val driverOpen: Boolean? = null, val passengerOpen: Boolean? = null,
    val rearLeftOpen: Boolean? = null, val rearRightOpen: Boolean? = null,
    val tailgateOpen: Boolean? = null, val bonnetOpen: Boolean? = null,
    val sideLights: Boolean? = null, val lowBeam: Boolean? = null, val highBeam: Boolean? = null,
    val frontFog: Boolean? = null, val rearFog: Boolean? = null, val wipers: Boolean? = null,
    val indicatorLeft: Boolean? = null, val indicatorRight: Boolean? = null,
    /** The indicator lamps lit at the moment of reading (blinking: see [Blinkers]). */
    val flasher: Boolean? = null,
    val brake: Boolean? = null, val reverse: Boolean? = null, val locked: Boolean? = null,
    /** The light switch on AUTO, and the lamps the light sensor switched on (both taught: "lights_auto", "auto_lamps"). */
    val autoLights: Boolean? = null, val autoLamps: Boolean? = null,
    /** Handbrake up. Not on the body computer: taught from the instrument cluster (Teach step handbrake_cluster), merged in by ObdManager. */
    val handbrake: Boolean? = null,
    val at: Long = 0L,
) {
    /** The dipped headlights burning: low beam on the switch, or switched on by the AUTO light sensor. */
    val dipped: Boolean get() = lowBeam == true || autoLamps == true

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
        val IDS = listOf(0x7E, 0x7A, 0x73)

        private fun bit(b: List<Int>?, byte: Int, bit: Int): Boolean? = b?.getOrNull(byte)?.let { it shr bit and 1 == 1 }
        private fun open(b: List<Int>?, byte: Int, bit: Int) = bit(b, byte, bit)?.not()

        /** Block id -> its bytes (as [ObdSession.readBody] returns them) -> what they say. Null when nothing answered. */
        fun decode(blocks: Map<Int, List<Int>>, at: Long): Body? {
            if (blocks.isEmpty()) return null
            val e = blocks[0x7E]; val a = blocks[0x7A]; val s = blocks[0x73]
            return Body(
                driverOpen = open(e, 0, 1), passengerOpen = open(e, 0, 2), rearRightOpen = open(e, 0, 3),
                rearLeftOpen = open(e, 0, 4), tailgateOpen = open(e, 0, 5), bonnetOpen = open(e, 1, 3),
                brake = bit(e, 4, 4), reverse = bit(e, 4, 3), wipers = bit(e, 4, 5), locked = bit(e, 2, 0),
                sideLights = bit(s, 0, 0), lowBeam = bit(s, 0, 1),
                highBeam = bit(a, 0, 0), frontFog = bit(a, 0, 1), rearFog = bit(a, 2, 4), flasher = bit(a, 1, 0),
                indicatorLeft = bit(s, 0, 3), indicatorRight = bit(s, 0, 4),
                at = at,
            )
        }
    }

    /**
     * Which indicators to blink. The stalk bits are steady; the hazards only show as the lamp bit, which
     * blinks, so it counts for [HOLD_MS] after it was last seen lit (readings come every couple of seconds).
     */
    class Blinkers {
        private var hazardsSeenAt = Long.MIN_VALUE / 2
        private var stalkSeenAt = Long.MIN_VALUE / 2
        var left = false; private set
        var right = false; private set
        fun update(b: Body?, now: Long) {
            if (b == null || now - b.at > STALE_MS) { left = false; right = false; return }
            val l = b.indicatorLeft == true; val r = b.indicatorRight == true
            if (l || r) stalkSeenAt = b.at
            // A lamp lit with the stalk off is the hazards - unless the stalk was on just before: that is the
            // indicator's last blink after a turn (it showed as 4 s of hazards after every turn).
            if (b.flasher == true && !l && !r && b.at - stalkSeenAt > STALK_GRACE_MS) hazardsSeenAt = b.at
            val hazards = !l && !r && now - hazardsSeenAt < HOLD_MS
            left = l || hazards; right = r || hazards
        }
        companion object { const val HOLD_MS = 4_000L; const val STALK_GRACE_MS = 2_000L }
    }
}
