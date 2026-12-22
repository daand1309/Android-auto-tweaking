package com.daand.drivemusic.drive.scene

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import com.daand.drivemusic.DriveCar3DView
import com.daand.drivemusic.drive.MapRoad
import com.daand.drivemusic.drive.RoadAround
import com.daand.drivemusic.drive.ScenePicture
import com.daand.drivemusic.roads.RoadAhead
import com.daand.drivemusic.roads.RoadSign
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * What stands upright round the car, for the Rust scene (rust/render/src/boards.rs): the signs and traffic lights on their
 * poles and the names of places. Each different one is drawn once ([SceneArt]) and kept while a map picture has it.
 */
internal class SceneBoards(private val d: Float) {
    /** A drawing Rust needs, or (null) can do without from now on. */
    class Drawing(val key: Int, val bitmap: Bitmap?)
    val changes = ConcurrentLinkedQueue<Drawing>()

    private class Made(val key: Int, val halfW: Float, val halfH: Float)   // half its size in metres
    private val made = HashMap<String, Made>()
    private var before = emptySet<String>()
    private var last = 0
    private val art = SceneArt(d)

    /** The records of [r]'s boards, to follow [ScenePicture.of]'s. */
    fun of(r: RoadAhead.Result): FloatArray {
        val out = ScenePicture.Records(256)
        val now = HashSet<String>()
        fun board(what: String, x: Float, y: Float, middleM: Float, reachM: Float, pole: Boolean, scale: Float, draw: () -> Pair<Bitmap, Float>) {
            now += what
            val m = made.getOrPut(what) {
                val (b, perM) = draw()
                changes += Drawing(++last, b)
                Made(last, b.width / 2f / perM, b.height / 2f / perM)
            }
            // (A place's name keeps a readable size, near or far.)
            out.put(if (pole) 1 else 0, middleM, if (scale > 0f) 1f else 0f,
                floatArrayOf(x, y, m.halfW, m.halfH, m.key.toFloat(), reachM, 0.73f * scale, scale), kind = ScenePicture.BOARD)
        }
        for (s in MapRoad.signs(r, MapRoad.Pose.NONE, 0f)) board("sign ${s.code} ${s.value} ${s.text}", s.poleX, s.poleY,
            DriveCar3DView.SIGN_CENTRE_M + s.level * DriveCar3DView.SIGN_STACK_STEP_M, DriveCar3DView.SIGNAL_SHOW_M, s.level == 0, 0f) { sign(s) }
        for (s in MapRoad.signals(r, MapRoad.Pose.NONE, 0f)) board("light", s.poleX, s.poleY,
            DriveCar3DView.POLE_M - DriveCar3DView.HEAD_M / 2, DriveCar3DView.SIGNAL_SHOW_M, true, 0f, ::light)
        for (p in r.places) board("place ${p.category} ${p.name}", p.x, p.y,
            DriveCar3DView.PLACE_CHIP_M - 0.5f, DriveCar3DView.PLACES_DRAW_M, false, NAME_PER_M * d) { place(p) }
        // One picture longer: Rust still draws the last one until this one is ready.
        for (gone in made.keys - now - before) changes += Drawing(made.remove(gone)!!.key, null)
        before = now
        return out.done()
    }

    /** All drawings are lost (Android threw the drawing context away): they are made again. */
    fun forget() {
        for (m in made.values) changes += Drawing(m.key, null)
        made.clear(); before = emptySet()
    }

    private fun bitmap(w: Float, h: Float, draw: (Canvas, Float, Float) -> Unit): Bitmap {
        val b = createBitmap(w.toInt() + 4, h.toInt() + 4)
        draw(Canvas(b), b.width / 2f, b.height / 2f)
        return b
    }

    private fun sign(s: RoadAround.Sign): Pair<Bitmap, Float> {
        val plate = s.code == RoadSign.TOWN || s.code == RoadSign.TOWN_END || s.code == RoadSign.BORDER
        return bitmap(SIGN_PX * if (plate) 2.6f else 1f, SIGN_PX * if (plate) 1.05f else 1f) { c, x, y -> art.sign(c, s, x, y, SIGN_PX, 1f) } to SIGN_PX / DriveCar3DView.SIGN_SIZE_M
    }

    private fun light(): Pair<Bitmap, Float> {
        val h = SIGN_PX; val w = 0.36f * h
        return bitmap(w, h) { c, x, y -> art.head(c, RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2), 1f) } to h / DriveCar3DView.HEAD_M
    }

    private fun place(p: RoadAhead.Spot): Pair<Bitmap, Float> {
        val rad = 13f * d
        art.placeText.textSize = 11f * d
        val shadow = 4f * d
        return bitmap(maxOf(2 * rad, art.placeText.measureText(p.name)) + 2 * shadow, 2 * rad + 1.3f * art.placeText.textSize + shadow) { c, x, _ ->
            art.place(c, p, x, rad + 2f, rad, 1f)
        } to NAME_PER_M * d
    }

    private companion object {
        /** As large as a sign gets on the screen, about. */
        const val SIGN_PX = 192f
        /** dp a metre a place's chip and name are drawn at. */
        const val NAME_PER_M = 14.4f
    }
}
