package com.daand.drivemusic.drive

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.daand.drivemusic.Style
import com.daand.drivemusic.Ui
import com.daand.drivemusic.roads.RoadAhead

/** Pinch in Drive Mode's 3D view: how far the fingers have come together, as a 3D zoom and then a bird's-eye blend (pure, tested). */
object PinchZoom {
    /** The 3D view's smallest zoom (pinch value) - past it the view blends into the flat map. */
    const val MIN_3D = 0.35f
    /** The pinch value where the map is all there is (about 2x further than [MIN_3D]). */
    const val MIN_BIRDS = 0.175f
    /** Seconds without a touch before the view eases back by itself. */
    const val IDLE_RESET_MS = 20_000L

    fun userZoom(pinch: Float) = pinch.coerceIn(MIN_3D, 1f)
    fun birdsEye(pinch: Float) = ((MIN_3D - pinch) / (MIN_3D - MIN_BIRDS)).coerceIn(0f, 1f)
    /** The smallest pinch value allowed: without a map the 3D limit. */
    fun floor(mapShown: Boolean) = if (mapShown) MIN_BIRDS else MIN_3D
}

/**
 * The flat, heading-up map Drive Mode blends into when you pinch past the 3D view's limit: the roads, land, car parks and
 * building footprints of the current map picture (car frame, metres, moved on by its pose), the car an arrow low in the view.
 * One path per colour, built once per GPS fix and drawn through a matrix; nothing allocates per frame.
 */
class BirdsEye {
    private class Layer(val paint: Paint) {
        var first: Any? = null; var size = -1
        val path = Path()
        /** Rebuilds [path] from closed outlines when the picture changed (same first outline and count = same picture). */
        fun set(list: List<FloatArray>) {
            val f = list.firstOrNull()
            if (f === first && list.size == size) return
            first = f; size = list.size; path.rewind()
            for (a in list) addOutline(path, a)
        }
        fun setBlocks(list: List<Buildings3D.Block>) {
            val f = list.firstOrNull()
            if (f === first && list.size == size) return
            first = f; size = list.size; path.rewind()
            for (b in list) addOutline(path, b.pts)
        }
    }
    private fun p(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val water = Layer(p(DriveCar3DViewColors.WATER)); private val green = Layer(p(DriveCar3DViewColors.GREEN))
    private val wood = Layer(p(DriveCar3DViewColors.WOOD)); private val parking = Layer(p(DriveCar3DViewColors.PARKING))
    private val roads = Layer(p(DriveCar3DViewColors.ROAD)); private val buildings = Layer(p(DriveCar3DViewColors.BUILDING))
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DriveCar3DViewColors.ROAD; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.BUTT
    }
    private val bgPaint = Paint().apply { style = Paint.Style.FILL }
    private val carPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val route = Path()
    private val carArrow = Path()
    private val m = Matrix()
    private val v = FloatArray(9).also { it[8] = 1f }
    private val a = FloatArray(6)

    /**
     * Draws the map over a [w] x [h] view at [alpha] 0..1 on [background]. [r] is the current picture, [movedM] the
     * metres driven since it was asked, [unit] one dp in pixels.
     */
    fun draw(canvas: Canvas, w: Float, h: Float, alpha: Float, background: Int, carColor: Int, r: RoadAround, movedM: Float, unit: Float, birds: Float) {
        val cx = w / 2; val cy = h * CAR_AT
        val ppm = h / metresShown(birds)
        bgPaint.color = background; bgPaint.alpha = (255 * alpha).toInt()
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        affine(r.pose, cx, cy, ppm, movedM, a); load(a)
        canvas.save(); canvas.concat(m)
        fill(canvas, water, alpha) { it.set(r.land.water) }
        fill(canvas, green, alpha) { it.set(r.land.green) }
        fill(canvas, wood, alpha) { it.set(r.land.wood) }
        fill(canvas, parking, alpha) { it.set(r.parking) }
        fill(canvas, roads, alpha) { it.set(r.network) }
        fill(canvas, buildings, alpha) { it.setBlocks(r.buildings) }
        canvas.restore()
        // The route's own centre line is already in the car's frame (no pose), a stroke as wide as the road.
        val c = r.centre
        if (c.size >= 4) {
            route.rewind(); route.moveTo(c[0], c[1])
            for (i in 1 until c.size / 2) route.lineTo(c[2 * i], c[2 * i + 1])
            affine(MapRoad.Pose.NONE, cx, cy, ppm, movedM, a); load(a)
            routePaint.strokeWidth = (r.layout.leftEdge - r.layout.rightEdge).coerceAtLeast(3f)
            routePaint.alpha = (255 * alpha).toInt()
            canvas.save(); canvas.concat(m); canvas.drawPath(route, routePaint); canvas.restore()
        }
        affine(r.pose, cx, cy, ppm, movedM, a)
        drawPlaces(canvas, r, alpha, unit)
        // The car: an arrow, nose up (the map is heading-up), standing where the frame's origin is.
        val s = 9f * unit
        carArrow.rewind(); carArrow.moveTo(cx, cy - s * 1.5f); carArrow.lineTo(cx + s, cy + s); carArrow.lineTo(cx, cy + s * 0.45f); carArrow.lineTo(cx - s, cy + s); carArrow.close()
        carPaint.color = carColor; carPaint.alpha = (255 * alpha).toInt()
        canvas.drawPath(carArrow, carPaint)
    }

    private val placeDot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val placeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.MEDIUM }
    private val placeBoxes = Array(RoadAhead.MAX_PLACES) { RectF() }

    /** A dot and the name for each place of the picture ([a] is still the picture's affine); a name that would sit on an earlier one is left out. */
    private fun drawPlaces(canvas: Canvas, r: RoadAround, alpha: Float, unit: Float) {
        val list = r.places
        if (list.isEmpty()) return
        placeDot.color = Style.TEXT2; placeDot.alpha = (255 * alpha).toInt()
        placeText.color = Style.TEXT2; placeText.alpha = (255 * alpha).toInt(); placeText.textSize = 10f * unit
        var shown = 0
        for (s in list) {
            if (shown >= placeBoxes.size) break
            val sx = a[0] * s.x + a[1] * s.y + a[2]; val sy = a[3] * s.x + a[4] * s.y + a[5]
            val half = placeText.measureText(s.name) / 2
            val box = placeBoxes[shown]
            box.set(sx - half, sy - 3f * unit, sx + half, sy + 14f * unit)
            var clash = false
            for (k in 0 until shown) if (RectF.intersects(placeBoxes[k], box)) { clash = true; break }
            if (clash) continue
            canvas.drawCircle(sx, sy, 3f * unit, placeDot)
            canvas.drawText(s.name, sx, sy + 12f * unit, placeText)
            shown++
        }
    }
    private inline fun fill(canvas: Canvas, l: Layer, alpha: Float, set: (Layer) -> Unit) {
        set(l)
        l.paint.alpha = (255 * alpha).toInt()
        canvas.drawPath(l.path, l.paint)
    }

    private fun load(f: FloatArray) {
        v[0] = f[0]; v[1] = f[1]; v[2] = f[2]; v[3] = f[3]; v[4] = f[4]; v[5] = f[5]
        m.setValues(v)
    }

    companion object {
        /** Where the car stands, as a share of the view's height from the top: above the street's name. */
        const val CAR_AT = 0.62f
        /** The view's height in metres at the 3D limit (birds = 0) and at the full map (birds = 1, the 300 m the data covers ahead of the car). */
        const val SPAN_NEAR_M = 150f
        const val SPAN_FAR_M = 480f

        fun metresShown(birds: Float): Float = SPAN_NEAR_M * Math.pow((SPAN_FAR_M / SPAN_NEAR_M).toDouble(), birds.coerceIn(0f, 1f).toDouble()).toFloat()

        /**
         * Car frame (x = left, y = ahead is negative; a point first moved on by [pose], then [movedM] further back) to the
         * screen, heading-up, [ppm] pixels a metre, the car at ([cx], [cy]): x' = a*x + b*y + c, y' = d*x + e*y + f in [out].
         */
        fun affine(pose: MapRoad.Pose, cx: Float, cy: Float, ppm: Float, movedM: Float, out: FloatArray) {
            val c = kotlin.math.cos(pose.turn); val s = kotlin.math.sin(pose.turn)
            out[0] = -ppm * c; out[1] = ppm * s; out[2] = cx + ppm * (pose.ox * c - pose.oy * s)
            out[3] = ppm * s; out[4] = ppm * c; out[5] = cy + ppm * (-pose.ox * s - pose.oy * c + movedM)
        }

        /** Closed outline (x y pairs), wound one way whatever its direction, so overlapping outlines in one path never leave holes. */
        fun addOutline(into: Path, pts: FloatArray) {
            val n = pts.size / 2
            if (n < 3) return
            var area = 0f
            for (i in 0 until n) { val j = (i + 1) % n; area += pts[2 * i] * pts[2 * j + 1] - pts[2 * j] * pts[2 * i + 1] }
            if (area >= 0) { into.moveTo(pts[0], pts[1]); for (i in 1 until n) into.lineTo(pts[2 * i], pts[2 * i + 1]) }
            else { into.moveTo(pts[2 * n - 2], pts[2 * n - 1]); for (i in n - 2 downTo 0) into.lineTo(pts[2 * i], pts[2 * i + 1]) }
            into.close()
        }
    }
}

/** The 3D view's ground colours, shared with the flat map. */
object DriveCar3DViewColors {
    const val ROAD = 0xFF24282E.toInt()
    const val WATER = 0xFF14222E.toInt()
    const val GREEN = 0xFF16221A.toInt()
    const val WOOD = 0xFF132019.toInt()
    const val PARKING = 0xFF2A2E35.toInt()
    const val BUILDING = 0xFF5C6570.toInt()
}
