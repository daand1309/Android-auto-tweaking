package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.RectF
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView.Companion.MAX_PLACE_LABELS
import com.daand.drivemusic.DriveCar3DView.Companion.PLACES_DRAW_M
import com.daand.drivemusic.DriveCar3DView.Companion.PLACE_CHIP_M
import com.daand.drivemusic.DriveCar3DView

/** Shops, fuel, charging points, food and pharmacies near the car as small round chips with a name. */
class PlacesLayer(v: DriveCar3DView) : SceneLayer(v) {
    private val art = SceneArt(d)
    private val placeBoxes = Array(MAX_PLACE_LABELS) { RectF() }

    /**
     * Shops, fuel, charging points, food and pharmacies near the car as small dark round chips with an icon and the name
     * under them, standing upright at the place (through the camera, like the signs). Nearest first, at most
     * [MAX_PLACE_LABELS] a frame, none that would overlap an earlier one, only within [PLACES_DRAW_M].
     */
    fun draw(canvas: Canvas, dst: RectF, frame: Int, alpha: Float) {
        val r = v.roadNow ?: return
        val list = r.places
        if (list.isEmpty() || r.placesNow.size < list.size * 2) return
        val cam = v.camera?.of(frame) ?: return
        val u = DriveCar.METRES_PER_UNIT.toFloat()
        val on = v.signalMoved()
        val w = dst.width(); val h = dst.height()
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
            // Fading in over the last 30 m of their reach, and out just before the car is level with them.
            val a = minOf((PLACES_DRAW_M - distM.toFloat()) / 30f, (distM.toFloat() - 7f) / 5f, 1f).coerceAtLeast(0f) * alpha
            if (a < 0.05f) continue
            val name = list[i].name
            art.placeText.textSize = (ppm * 1.1f).coerceIn(8f * d, 11f * d)
            val half = maxOf(rad, art.placeText.measureText(name) / 2)
            val box = placeBoxes[shown]
            box.set(cx - half, cy - rad, cx + half, cy + rad + art.placeText.textSize * 1.3f)
            var clash = false
            for (k in 0 until shown) if (RectF.intersects(placeBoxes[k], box)) { clash = true; break }
            if (clash) continue
            art.place(canvas, list[i], cx, cy, rad, a)
            if (++shown >= MAX_PLACE_LABELS) break
        }
    }
}
