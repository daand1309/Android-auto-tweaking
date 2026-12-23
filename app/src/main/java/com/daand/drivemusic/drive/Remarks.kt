package com.daand.drivemusic.drive

import com.daand.drivemusic.obd.Body
import com.daand.drivemusic.traffic.Jam
import com.daand.drivemusic.traffic.JamAhead
import kotlin.math.roundToInt

/** Something the co-driver mentions by itself, once, over the music (never a warning about the engine: those are CarAlerts). */
sealed class Remark(val at: Long) {
    class JamOnRoad(at: Long, val metres: Float, val delayS: Int) : Remark(at)
    class Open(at: Long, val body: Body) : Remark(at)
    class NoLights(at: Long) : Remark(at)
    class LightsLeftOn(at: Long) : Remark(at)
    class Break(at: Long, val hours: Int) : Remark(at)
    class Arrived(at: Long, val km: Double, val euros: Double) : Remark(at)

    /** Waited behind a call or another voice: no longer worth saying after this. */
    fun stale(now: Long) = now - at > 60_000L

    fun text(dutch: Boolean, butler: Boolean): String {
        val sir = if (!butler) "" else if (dutch) ", meneer" else ", sir"
        return when (this) {
            is JamOnRoad -> {
                val far = if (metres < 950) "${(metres / 100).roundToInt() * 100} " + (if (dutch) "meter" else "metres")
                    else (metres / 1000).roundToInt().let { "$it " + if (dutch) "kilometer" else if (it == 1) "kilometre" else "kilometres" }
                val min = (delayS / 60f).roundToInt()
                if (dutch) "Er staat een file over $far$sir." + if (min > 0) " Ongeveer $min ${if (min == 1) "minuut" else "minuten"} vertraging." else ""
                else "Traffic jam in $far$sir." + if (min > 0) " About $min ${if (min == 1) "minute" else "minutes"}." else ""
            }
            is Open -> {
                val parts = body.openDoors(dutch).map { if (it == "tailgate") "boot" else it }
                val list = (if (parts.size > 1) parts.dropLast(1).joinToString(if (dutch) ", de " else ", the ") + (if (dutch) " en de " else " and the ") else "") + parts.last()
                if (dutch) "De $list ${if (parts.size > 1) "staan" else "staat"} nog open$sir."
                else "The $list ${if (parts.size > 1) "are" else "is"} still open$sir."
            }
            is NoLights -> if (dutch) "Het is donker$sir. ${if (butler) "Uw" else "Je"} lichten zijn uit." else "It is dark$sir. Your lights are off."
            is LightsLeftOn -> if (dutch) "${if (butler) "Uw" else "Je"} lichten zijn nog aan$sir." else "You have left the lights on$sir."
            is Break -> if (dutch) "We rijden nu $hours uur$sir. Misschien even pauze?" else "$hours hours at the wheel$sir. A short break, perhaps?"
            is Arrived -> {
                val k = km.roundToInt(); val cents = (euros * 100).roundToInt()
                val price = if (cents <= 0) "" else if (dutch) ", " + money(cents, true) + " aan brandstof" else ", " + money(cents, false) + " in fuel"
                if (dutch) "Aangekomen. $k kilometer$price." else "Arrived. $k ${if (k == 1) "kilometre" else "kilometres"}$price."
            }
        }
    }

    companion object {
        /**
         * What to say as the drive ends: only when the car itself has just gone quiet, standing still. Not after ten minutes (Android Auto
         * that stays connected ends the drive that late), nor for a move across the car park.
         */
        fun goodbye(now: Long, km: Double, euros: Double, carQuietMs: Long, moving: Boolean, lightsOn: Boolean): List<Remark> =
            if (km < 1.0 || carQuietMs !in 3_000L..120_000L || moving) emptyList()
            else listOfNotNull(LightsLeftOn(now).takeIf { lightsOn }, Arrived(now, km, euros))

        fun cheapest(price: Double, km: Double, dutch: Boolean): String {
            val far = if (km < 0.95) "${(km * 10).roundToInt().coerceAtLeast(1) * 100} " + (if (dutch) "meter" else "metres")
                else km.roundToInt().let { "$it " + if (dutch) "kilometer" else if (it == 1) "kilometre" else "kilometres" }
            val m = money((price * 100).roundToInt(), dutch)
            return if (dutch) "Het goedkoopst in de buurt is $m, $far hiervandaan." else "The cheapest nearby is $m, $far from here."
        }
        /** "2 euros and 9 cents": said in words of its own, so no voice has to make something of a euro sign. */
        fun money(cents: Int, dutch: Boolean): String {
            val e = cents / 100; val c = cents % 100
            val euros = if (dutch) "$e euro" else if (e == 1) "1 euro" else "$e euros"
            val rest = if (dutch) "$c cent" else if (c == 1) "1 cent" else "$c cents"
            return if (e == 0) rest else if (c == 0) euros else euros + (if (dutch) " en " else " and ") + rest
        }
    }
}

/**
 * When to mention what (owner, 23 Dec 2026: "give it more things to say, this way it's useful"): a jam on the road ahead, something open
 * as you drive off, no lights in the dark, a break every two hours. Pure: [look] gets the moment, time included, and is asked
 * after every reading of the car. Lives across drives: a stop for petrol doesn't make a long day at the wheel a new one.
 */
class Remarks {
    private var stintFrom = 0L
    private var movedAt = 0L
    private var breaks = 0
    private var jamTold = false
    private var jamFrom = 0L
    private var jamSeenAt = 0L
    private var openTold = false
    private var openSeen = 0
    private var bodyAt = 0L
    private var darkFrom = 0L
    private var darkTold = false
    private var lampsKnown = true
    private var stoodAt = 0L
    private var pulledAwayAt = 0L

    fun look(now: Long, speedKmh: Int?, body: Body?, dark: Boolean, jam: JamAhead?): List<Remark> {
        val out = ArrayList<Remark>(1)
        val v = speedKmh ?: return out
        if (v == 0) stoodAt = now else if (stoodAt >= pulledAwayAt) pulledAwayAt = now
        if (v > 5) {
            if (now - movedAt > REST_MS) { stintFrom = now; breaks = 0; darkTold = false; jamTold = false }
            movedAt = now
            if (now - stintFrom >= (breaks + 1) * BREAK_EVERY_MS) { breaks++; out += Remark.Break(now, breaks * 2) }
        }
        jam(now, jam)?.let { out += it }
        if (body != null && body.at != bodyAt) {
            bodyAt = body.at
            lampsKnown = body.autoLamps != null
            val open = body.openDoors().isNotEmpty()
            if (!open) openTold = false
            // Seen twice on the move: a door that shuts just as you pull away is not worth a word.
            openSeen = if (open && v >= 8) openSeen + 1 else 0
            if (openSeen >= 2 && !openTold) { openTold = true; out += Remark.Open(now, body) }
            // On AUTO the switch says nothing about the lamps: only with the lamps themselves taught (Teach the car) is "off" sure.
            val off = dark && body.autoLamps != null && !body.dipped && v >= 15
            if (!off) darkFrom = 0L
            else if (darkFrom == 0L) darkFrom = now
            else if (now - darkFrom >= DARK_HOLD_MS && !darkTold) { darkTold = true; out += Remark.NoLights(now) }
        }
        return out
    }

    /** The doors and lamps matter now: just pulled away, or driving in the dark while the lamps can be known and weren't told yet. */
    fun wantsBody(now: Long, dark: Boolean) = now - movedAt < 5_000L && (now - pulledAwayAt < OPEN_WATCH_MS || dark && !darkTold && lampsKnown)

    private fun jam(now: Long, j: JamAhead?): Remark? {
        if (j == null) { if (now - jamSeenAt > JAM_GONE_MS) jamTold = false; jamFrom = 0L; return null }
        jamSeenAt = now
        if (jamFrom == 0L) jamFrom = now
        // Slow traffic without a delay is no news, nor is a minute.
        val worth = if (j.delayS > 0) j.delayS >= 120 else j.kind != Jam.SLOW
        if (jamTold || now - jamFrom < JAM_HOLD_MS || !worth || j.aheadM !in 300f..JAM_MAX_M) return null
        jamTold = true
        return Remark.JamOnRoad(now, j.aheadM, j.delayS)
    }

    companion object {
        /** Standing still this long is a break. */
        const val REST_MS = 10 * 60_000L
        const val BREAK_EVERY_MS = 2 * 3_600_000L
        const val DARK_HOLD_MS = 20_000L
        /** The sun this far under the horizon (degrees): dark enough that a car without lights is not seen. */
        const val DARK_BELOW = -4f
        const val OPEN_WATCH_MS = 40_000L
        /** A jam has to stay on your road this long (the predicted route can swing for a fix or two), and be gone this long before a next one is news. */
        const val JAM_HOLD_MS = 5_000L
        const val JAM_GONE_MS = 5 * 60_000L
        const val JAM_MAX_M = 6_000f
    }
}
