package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.daand.drivemusic.CarDoors
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.Motion
import com.daand.drivemusic.Style
import com.daand.drivemusic.DriveCar3DView

/** The callouts: live values pinned to the car with a hairline, and the open doors named on the roof when out of sight. */
class LabelsLayer(v: DriveCar3DView) : SceneLayer(v) {
    private val shown = HashMap<String, Float>()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f * d; style = Paint.Style.STROKE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14 * resources.displayMetrics.scaledDensity; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = Style.TABULAR
    }
    private val shownLabels = HashMap<String, DriveCar.Label>()
    private val hiddenDoors = ArrayList<String>()
    private val placed = ArrayList<RectF>()
    private val pinOrder: List<String> by lazy { listOf(DriveCar.ROOF, DriveCar.BONNET, DriveCar.REAR) + DriveCar.DOORS }

    /** The live values pinned to the car and the open-door glows / names; [settlingIn] = the lamps are still easing. */
    fun draw(canvas: Canvas, dst: RectF, pos: Float, settlingIn: Boolean) {
        var settling = settlingIn
        // Open doors: an amber glow on the door; a door out of sight (the other side) is named on the roof instead.
        shownLabels.clear(); shownLabels.putAll(v.labels); hiddenDoors.clear(); placed.clear()
        for (k in DriveCar.DOORS) {
            if (k !in v.labels) continue
            val sp = v.anchors[k]?.let { DriveCar.spotAt(it, pos) }
            if (sp == null || !sp.seen) { shownLabels.remove(k); hiddenDoors += v.labels.getValue(k).text; continue }
            // The door itself swings open on the car: no marker needed (only without the door pictures).
            if (v.doorsLayer.doors?.parts?.keys?.any { CarDoors.spotOf(it) == k } != true) v.lamps.lamp(canvas, dst, sp, 0.75f, 0.07f, 0xFFFFE0A0.toInt(), DriveCar.AMBER)
        }
        if (hiddenDoors.isNotEmpty()) shownLabels[DriveCar.ROOF] = DriveCar.Label(hiddenDoors.joinToString(" · "), DriveCar.AMBER)
        if (shownLabels.isEmpty() || v.labelAlpha <= 0f) { if (settling) postInvalidateOnAnimation(); return }
        // Roof first (top middle), then the sides: later labels move down out of the way of earlier ones.
        for (key in pinOrder) {
            val label = shownLabels[key] ?: continue
            val spot = v.anchors[key]?.let { DriveCar.spotAt(it, pos) } ?: continue
            val target = if (spot.seen) 1f else 0f
            val a0 = shown[key] ?: target
            val a = if (Motion.enabled) a0 + (target - a0) * fk(0.35f) else target
            shown[key] = if (Math.abs(a - target) < 0.02f) target else a.also { settling = true }
            if (a < 0.02f) continue
            val px = dst.left + spot.x * dst.width(); val py = dst.top + spot.y * dst.height()
            val tw = text.measureText(label.text)
            val padH = 11 * d; val h = 28 * d
            val w = tw + 2 * padH
            val r = when (key) {
                DriveCar.ROOF -> RectF(px - w / 2, py - h - 18 * d, px + w / 2, py - 18 * d)
                else -> if (spot.x < 0.5f) RectF(px - 28 * d - w, py - h - 14 * d, px - 28 * d, py - 14 * d)
                        else RectF(px + 28 * d, py - h - 14 * d, px + 28 * d + w, py - 14 * d)
            }
            // Keep it on screen and clear of the labels already drawn.
            r.offset(maxOf(0f, 4 * d - r.left) - maxOf(0f, r.right - (width - 4 * d)), maxOf(0f, 2 * d - r.top))
            for (o in placed) if (RectF.intersects(o, r)) r.offset(0f, o.bottom - r.top + 4 * d)
            placed += r
            val alpha = (a * v.labelAlpha * 255).toInt()
            // Like Tesla's callouts: just the words and a hairline down to the spot - no bubble. A soft shadow
            // keeps the words readable where they cross the car or the road.
            line.color = Style.TEXT2; line.alpha = (alpha * 0.6f).toInt()
            canvas.drawLine(px, py, px.coerceIn(r.left + padH, r.right - padH), r.bottom - 4 * d, line)
            dot.color = label.color ?: Style.TEXT; dot.alpha = alpha; canvas.drawCircle(px, py, 2.4f * d, dot)
            text.setShadowLayer(6 * d, 0f, 0f, Style.BG)
            text.color = label.color ?: Style.TEXT; text.alpha = alpha
            canvas.drawText(label.text, r.left + padH, r.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
        if (settling) postInvalidateOnAnimation()
    }
}
