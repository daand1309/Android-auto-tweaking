package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView
import com.daand.drivemusic.DriveCar3DView.Companion.SIGNAL_SHOW_M
import com.daand.drivemusic.DriveCar3DView.Companion.SIGN_RED
import com.daand.drivemusic.Motion
import com.daand.drivemusic.Style
import com.daand.drivemusic.Ui

/** The small things in the corners: the map's speed limit, the next traffic light, a jam ahead, a garage with room, and the street name. */
class ChipsLayer(v: DriveCar3DView) : SceneLayer(v) {
    // ---- The street the car is on, small and grey under the car (owner, 9 Dec 2026: to compare real drives) ----
    private var streetShown = 0f
    private var streetLabel = ""
    private val streetText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Style.TEXT; textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM
    }

    /**
     * The map's name for the street, centred just under the car's picture. A new name fades the
     * old one out first, then in (no flicker of a junction's side road: it is the matched road's own name).
     */
    private fun drawStreetName(canvas: Canvas, dst: RectF) {
        val name = v.roadNow?.takeIf { it.fromMap && v.roadShown > 0.5f }?.streetName
        val target = if (name != null && name == streetLabel) 1f else 0f
        if (name != null && name != streetLabel && streetShown <= 0.02f) streetLabel = name
        streetShown = if (Motion.enabled) (streetShown + (target - streetShown) * fk(0.15f)).let { if (Math.abs(it - target) < 0.02f) target else it }
            else { if (name != null) streetLabel = name; if (name != null) 1f else 0f }
        if (streetShown != target || (name != null && name != streetLabel)) invalidate()
        if (streetShown <= 0.01f || streetLabel.isEmpty()) return
        streetText.textSize = minOf(14f * resources.displayMetrics.scaledDensity, 18f * d)   // capped: very large text ran into the warning beside it
        // Above the warning when one stands under the car.
        val under = minOf(dst.bottom + 26f * d, height - 78f * d)
        val y = under + (minOf(under, v.bannerTop - 8f * d) - under) * (1f - v.behindMusic)
        // On its side, on a short screen, or with a tall song, the song stands there.
        val taken = wide || height < 720f * d || (v.songTop > 0f && under + 8f * d > v.songTop)
        val car = if (!wide && v.noRoomUnder(dst)) v.behindMusic else 1f
        val seen = streetShown * car * if (taken) 1f - v.behindMusic else 1f
        if (seen <= 0.01f) return
        // (The shadow fades with the words: it has its own strength and stayed behind as a smudge.)
        streetText.setShadowLayer(6f * d, 0f, 0f, (0xB0 * seen).toInt() shl 24)
        streetText.alpha = (255 * seen).toInt()
        val maxW = dst.width() * 0.8f
        if (streetFitFor != streetLabel || streetFitW != maxW) {
            streetFit = android.text.TextUtils.ellipsize(streetLabel, android.text.TextPaint(streetText), maxW,
                android.text.TextUtils.TruncateAt.END).toString()
            streetFitFor = streetLabel; streetFitW = maxW
        }
        canvas.drawText(streetFit, dst.centerX(), y, streetText)
    }
    private var streetFit = ""
    private var streetFitFor = ""
    private var streetFitW = 0f

    // ---- The speed limit from the road map: a round Dutch road sign in the corner ----
    private var limitShown = 0f
    private var limitKmh = 0
    private val signFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF4F4F2.toInt() }
    private val signRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = SIGN_RED }
    private val signText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF16181B.toInt(); textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM
    }

    /** The map's limit for the road the car is on, top right; fades in and out with the map. Over it: a red ring that fills. */
    private fun drawSpeedLimit(canvas: Canvas) {
        val want = v.roadNow?.speedLimitKmh?.takeIf { it in 5..130 && v.roadShown > 0.5f } ?: 0
        if (want > 0) limitKmh = want
        val target = if (want > 0) 1f else 0f
        limitShown = if (Motion.enabled) (limitShown + (target - limitShown) * fk(0.12f)).let { if (Math.abs(it - target) < 0.02f) target else it } else target
        if (limitShown != target) invalidate()
        if (limitShown <= 0.01f || limitKmh <= 0) return
        val r = SIGN_R * d
        val cx = width - EDGE * d - r; val cy = signTop + r
        val a = (limitShown * 255).toInt()
        val over = v.speedKmh > limitKmh + 4
        signFill.alpha = a
        canvas.drawCircle(cx, cy, r, signFill)
        signRing.alpha = a
        signRing.strokeWidth = (if (over) 7.5f else 5.5f) * d
        canvas.drawCircle(cx, cy, r - signRing.strokeWidth / 2, signRing)
        signText.alpha = a
        signText.textSize = (if (limitKmh >= 100) 18f else 22f) * d   // the sign is a fixed size: larger text ran into its ring
        canvas.drawText(limitKmh.toString(), cx, cy - (signText.ascent() + signText.descent()) / 2, signText)
    }
    private val wide get() = width > height
    private val signTop get() = (if (wide) 20f else 50f) * d
    /** Jam and garage, the wide ones: upright they start under the advice pill, on its side straight under the light's chip. */
    private fun longTop() = if (wide) signTop + UNDER * d * limitShown + 40f * d * chipShown else 246f * d

    // ---- The next traffic light: a small chip under the speed limit, "120 m" ----
    private var chipShown = 0f
    private var chipM = 0
    private var chipLabel = ""
    private val chipBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB80F1B30.toInt() }
    private val chipIcon = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFE6E8EB.toInt() }
    private val chipText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE6E8EB.toInt(); typeface = Ui.MEDIUM
    }
    private val chipRect = RectF()

    /**
     * How far the next traffic light on the road is, top right under the speed limit sign: a line-drawn traffic
     * light and the distance (rounded to 10 m, to 50 m further out). Fades in and out with the map.
     */
    private fun drawSignalChip(canvas: Canvas) {
        val next = v.roadNow?.nextSignal?.takeIf { v.roadShown > 0.5f && it.aheadM in 0f..SIGNAL_SHOW_M }
        if (next != null) DriveCar.signalDistance(next.aheadM).let { if (it != chipM) { chipM = it; chipLabel = "$it m" } }
        val target = if (next != null) 1f else 0f
        chipShown = if (Motion.enabled) (chipShown + (target - chipShown) * fk(0.12f)).let { if (Math.abs(it - target) < 0.02f) target else it } else target
        if (chipShown != target) invalidate()
        if (chipShown <= 0.01f) return
        val a = (chipShown * 255).toInt()
        // Under the speed sign, sliding up into its place as the sign fades out (not jumping).
        val top = signTop + UNDER * d * limitShown
        val label = chipLabel
        chipText.textSize = 15f * resources.displayMetrics.scaledDensity
        val h = 32f * d
        val w = 12f * d + 10f * d + 8f * d + chipText.measureText(label) + 12f * d
        chipRect.set(width - EDGE * d - w, top, width - EDGE * d, top + h)
        chipBg.alpha = (chipShown * 0xB8).toInt()
        canvas.drawRoundRect(chipRect, h / 2, h / 2, chipBg)
        // The icon: a rounded box with three lamps, line-drawn like the app's other icons.
        val ix = chipRect.left + 12f * d; val iy = top + 7f * d
        chipIcon.alpha = a; chipIcon.strokeWidth = 1.5f * d
        chipRect.set(ix, iy, ix + 10f * d, iy + 18f * d)
        canvas.drawRoundRect(chipRect, 3f * d, 3f * d, chipIcon)
        for (k in 0 until 3) canvas.drawCircle(ix + 5f * d, iy + (3.5f + 5.5f * k) * d, 1.6f * d, chipIcon)
        chipText.alpha = a
        canvas.drawText(label, ix + 10f * d + 8f * d, top + h / 2 - (chipText.ascent() + chipText.descent()) / 2, chipText)
    }
    // ---- A live traffic jam ahead (NDW): a chip under the others, "Jam in 2.4 km · +14 min" ----
    private var jamShown = 0f
    private var jamLabel = ""
    private var jamKey = ""
    private var jamColor = Style.DANGER
    private val jamDot = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawJamChip(canvas: Canvas) {
        val j = v.roadNow?.jam?.takeIf { v.roadShown > 0.5f }
        if (j != null) {
            val tj = com.daand.drivemusic.traffic.TrafficJams
            val delay = if (j.delayS >= 60) " · +${Math.round(j.delayS / 60f)} min" else ""
            // Rounded calmly (the label changes every 100 m at most, not every frame).
            val label = if (j.inJam) (if (v.dutch) "File · nog ${tj.distance(j.lengthM.toFloat(), true)}" else "Jam · ${tj.distance(j.lengthM.toFloat(), false)} to go")
                else (if (v.dutch) "File over ${tj.distance(j.aheadM, true)}" else "Jam in ${tj.distance(j.aheadM, false)}") + delay
            if (label != jamKey) { jamKey = label; jamLabel = label }
            jamColor = if (j.kind == com.daand.drivemusic.traffic.Jam.SLOW) Style.AMBER else Style.DANGER
        }
        val target = if (j != null) 1f else 0f
        jamShown = if (Motion.enabled) (jamShown + (target - jamShown) * fk(0.12f)).let { if (Math.abs(it - target) < 0.02f) target else it } else target
        if (jamShown != target) invalidate()
        if (jamShown <= 0.01f) return
        val a = (jamShown * 255).toInt()
        // Under the speed sign and the traffic-light chip, moving up as they go.
        val top = longTop()
        chipText.textSize = 15f * resources.displayMetrics.scaledDensity
        val h = 32f * d
        val w = 12f * d + 10f * d + 8f * d + chipText.measureText(jamLabel) + 12f * d
        chipRect.set(width - EDGE * d - w, top, width - EDGE * d, top + h)
        chipBg.alpha = (jamShown * 0xB8).toInt()
        canvas.drawRoundRect(chipRect, h / 2, h / 2, chipBg)
        // The icon: a short queue, three cars nose to tail (the status colour: red standing, amber slow).
        jamDot.color = jamColor; jamDot.alpha = a
        val ix = chipRect.left + 12f * d; val cy = top + h / 2
        for (k in 0 until 3) {
            chipRect.set(ix, cy - 8f * d + k * 6f * d, ix + 10f * d, cy - 4f * d + k * 6f * d)
            canvas.drawRoundRect(chipRect, 1.5f * d, 1.5f * d, jamDot)
        }
        chipText.alpha = a
        canvas.drawText(jamLabel, ix + 10f * d + 8f * d, top + h / 2 - (chipText.ascent() + chipText.descent()) / 2, chipText)
    }
    // ---- A garage near with live free spaces (RDW): a chip under the others, "P Forum · 11 free" ----
    private var garageShown = 0f
    private var garageLabel = ""
    private var garageColor = Style.GREEN
    private val garageSign = Paint(Paint.ANTI_ALIAS_FLAG)
    private val garageP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM }

    private fun drawGarageChip(canvas: Canvas) {
        val gn = v.roadNow?.garage?.takeIf { v.roadShown > 0.5f }
        if (gn != null) {
            garageLabel = gn.label(v.dutch)
            garageColor = when { gn.noRoom -> Style.DANGER; gn.nearlyFull -> Style.AMBER; else -> Style.GREEN }
        }
        val target = if (gn != null) 1f else 0f
        garageShown = if (Motion.enabled) (garageShown + (target - garageShown) * fk(0.12f)).let { if (Math.abs(it - target) < 0.02f) target else it } else target
        if (garageShown != target) invalidate()
        if (garageShown <= 0.01f) return
        val a = (garageShown * 255).toInt()
        // Under the speed sign, the traffic-light chip and the jam chip, moving up as they go.
        val top = longTop() + 40f * d * jamShown
        chipText.textSize = 15f * resources.displayMetrics.scaledDensity
        val h = 32f * d
        // At most just over half the view wide (it ran into the fuel chip on the right): a long garage name is cut
        // with an ellipsis, the free spaces after it always kept.
        val maxText = width * 0.56f - (12f + 16f + 8f + 12f) * d
        val label = fitLabel(garageLabel, maxText)
        val w = 12f * d + 16f * d + 8f * d + chipText.measureText(label) + 12f * d
        chipRect.set(width - EDGE * d - w, top, width - EDGE * d, top + h)
        chipBg.alpha = (garageShown * 0xB8).toInt()
        canvas.drawRoundRect(chipRect, h / 2, h / 2, chipBg)
        // The icon: a small parking sign, "P" in a rounded square in the status colour (green room, amber nearly full, red full).
        val ix = chipRect.left + 12f * d; val cy = top + h / 2
        garageSign.color = garageColor; garageSign.alpha = a
        chipRect.set(ix, cy - 8f * d, ix + 16f * d, cy + 8f * d)
        canvas.drawRoundRect(chipRect, 3f * d, 3f * d, garageSign)
        garageP.color = Style.BG; garageP.alpha = a; garageP.textSize = 12f * resources.displayMetrics.scaledDensity
        canvas.drawText("P", ix + 8f * d, cy - (garageP.ascent() + garageP.descent()) / 2, garageP)
        chipText.alpha = a
        canvas.drawText(label, ix + 16f * d + 8f * d, cy - (chipText.ascent() + chipText.descent()) / 2, chipText)
    }

    /** [text] within [maxW] in [chipText]: the part before the last " · " shortened with an ellipsis, the rest kept. */
    private fun fitLabel(text: String, maxW: Float): String {
        if (maxW <= 0f || chipText.measureText(text) <= maxW) return text
        val cut = text.lastIndexOf(" · ")
        val tail = if (cut > 0) text.substring(cut) else ""
        val head = if (cut > 0) text.substring(0, cut) else text
        val room = maxW - chipText.measureText(tail) - chipText.measureText("…")
        if (room <= 0f) return text
        val n = chipText.breakText(head, true, room, null)
        return head.substring(0, n).trimEnd() + "…" + tail
    }

    /** The corner chips and the street name; over the bird's-eye map when it is up (see [DriveCar3DView.drawOver]). */
    fun draw(canvas: Canvas, dst: RectF) {
        if (v.showRoad) { drawSpeedLimit(canvas); drawSignalChip(canvas); drawJamChip(canvas); drawGarageChip(canvas); drawStreetName(canvas, dst) }
    }

    private companion object {
        /** The sign's radius, the room it takes with the gap under it, and everything's distance from the screen's edge (dp). */
        const val SIGN_R = 27f; const val UNDER = 62f; const val EDGE = 24f
    }
}
