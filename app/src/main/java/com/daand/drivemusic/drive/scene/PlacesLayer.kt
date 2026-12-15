package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView.Companion.BUILDING_OVAL_RX
import com.daand.drivemusic.DriveCar3DView.Companion.BUILDING_OVAL_RY
import com.daand.drivemusic.DriveCar3DView.Companion.BUILDING_OVAL_Y
import com.daand.drivemusic.DriveCar3DView.Companion.MAX_PLACE_LABELS
import com.daand.drivemusic.DriveCar3DView.Companion.PLACES_DRAW_M
import com.daand.drivemusic.DriveCar3DView.Companion.PLACE_CHIP_M
import com.daand.drivemusic.LineIcon
import com.daand.drivemusic.Style
import com.daand.drivemusic.Ui
import com.daand.drivemusic.DriveCar3DView

/** Shops, fuel, charging points, food and pharmacies near the car as small round chips with a name. */
class PlacesLayer(v: DriveCar3DView) : SceneLayer(v) {
    private val placeIcons = HashMap<Int, LineIcon>()
    private val placeChip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF16181B.toInt() }
    private val placeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF5A616B.toInt(); strokeWidth = 1f * d }
    private val placeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Style.TEXT2; textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM
        setShadowLayer(3f * d, 0f, 0f, Style.BG)
    }
    private val placeBoxes = Array(MAX_PLACE_LABELS) { RectF() }

    /** A place's icon: the fuel pump and the bolt have their own, every other kind of place the pin. */
    private fun placeIcon(category: Int): LineIcon = placeIcons.getOrPut(category) {
        LineIcon(when (category) {
            com.daand.drivemusic.roads.Place.FUEL -> LineIcon.Kind.FUEL
            com.daand.drivemusic.roads.Place.CHARGING -> LineIcon.Kind.BOLT
            else -> LineIcon.Kind.PIN
        }, Style.TEXT)
    }

    /**
     * Shops, fuel, charging points, food and pharmacies near the car as small dark round chips with an icon and the name
     * under them, standing upright at the place (through the camera, like the signs). Nearest first, at most
     * [MAX_PLACE_LABELS] a frame, none that would overlap an earlier one, only within [PLACES_DRAW_M], faded by the buildings' oval.
     */
    fun draw(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val r = v.roadNow ?: return
        val list = r.places
        if (list.isEmpty() || r.placesNow.size < list.size * 2) return
        val cam = v.camera?.of(frame) ?: return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        val on = v.signalMoved()
        val w = dst.width(); val h = dst.height()
        val ocx = dst.centerX(); val ocy = dst.top + h * BUILDING_OVAL_Y
        val orx = w * BUILDING_OVAL_RX / zoomNow; val ory = h * BUILDING_OVAL_RY / zoomNow
        var shown = 0
        for (i in list.indices) {
            val x = r.placesNow[2 * i] / u; val y = r.placesNow[2 * i + 1] / u + on
            val distM = Math.hypot(x.toDouble(), y.toDouble()) * u
            if (distM > PLACES_DRAW_M || distM < 7.0) continue   // never on top of the car
            if (!kit.project3(cam, x, y, 0f, kit.sp0) || !kit.project3(cam, x, y, PLACE_CHIP_M / u, kit.sp1)) continue
            val by = dst.top + kit.sp0.y * h
            val cx = dst.left + kit.sp1.x * w; val cy = dst.top + kit.sp1.y * h
            val ppm = (by - cy) / PLACE_CHIP_M
            val rad = (ppm * 0.9f).coerceIn(6f * d, 13f * d)
            if (ppm < 2.5f * d || cx + rad < 0f || cx - rad > width || cy + rad < 0f || cy - rad > height) continue
            val tx = (cx - ocx) / orx; val ty = (cy - ocy) / ory
            val a = (1f - (Math.sqrt((tx * tx + ty * ty).toDouble()).toFloat() - 0.4f) / 0.6f).coerceIn(0f, 1f) * alpha
            if (a < 0.05f) continue
            val name = list[i].name
            placeText.textSize = (ppm * 1.1f).coerceIn(8f * d, 11f * d)
            val half = maxOf(rad, placeText.measureText(name) / 2)
            val box = placeBoxes[shown]
            box.set(cx - half, cy - rad, cx + half, cy + rad + placeText.textSize * 1.3f)
            var clash = false
            for (k in 0 until shown) if (RectF.intersects(placeBoxes[k], box)) { clash = true; break }
            if (clash) continue
            val al = (a * 255).toInt()
            placeChip.alpha = (al * 0.88f).toInt(); canvas.drawCircle(cx, cy, rad, placeChip)
            placeRing.alpha = al; canvas.drawCircle(cx, cy, rad, placeRing)
            val ic = placeIcon(list[i].category)
            val s = (rad * 1.15f).toInt()
            ic.setBounds((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt())
            ic.alpha = al; ic.draw(canvas)
            placeText.alpha = al
            canvas.drawText(name, cx, cy + rad + placeText.textSize * 1.05f, placeText)
            if (++shown >= MAX_PLACE_LABELS) break
        }
    }
}
