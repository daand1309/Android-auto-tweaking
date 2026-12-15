package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView.Companion.NETWORK_DRAW_M
import com.daand.drivemusic.DriveCar3DView.Companion.ROAD_FADE_SOLID
import com.daand.drivemusic.DriveCar3DView.Companion.SIGNAL_SHOW_M
import com.daand.drivemusic.DriveCar3DView

/**
 * What the scene layers share (see [SceneLayer]): the ground helpers (a polygon on the ground into a path, many into
 * one), the fade oval, the traffic lights' fades, the upright-point projection, and the reused paths and buffers.
 */
class SceneKit(val d: Float) {
    internal val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt(), 0), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
    }
    internal val roadPath = android.graphics.Path()
    internal val marksPath = android.graphics.Path()
    val gp = android.graphics.PointF()
    internal val sp0 = android.graphics.PointF()
    internal val sp1 = android.graphics.PointF()
    internal val sp2 = android.graphics.PointF()
    internal val sp3 = android.graphics.PointF()
    /** A point (model units, z up) through camera [cam] into [out] (0..1 of the frame); false when it is too near or behind it. */
    internal fun project3(cam: FloatArray, x: Float, y: Float, z: Float, out: android.graphics.PointF): Boolean {
        val w = cam[8] * x + cam[9] * y + cam[10] * z + cam[11]
        if (w < com.daand.drivemusic.drive.Buildings3D.MIN_W) return false
        out.set((cam[0] * x + cam[1] * y + cam[2] * z + cam[3]) / w, (cam[4] * x + cam[5] * y + cam[6] * z + cam[7]) / w)
        return true
    }

    /** A traffic light shows from [SIGNAL_SHOW_M] ahead, fading in over the 40 m before, and fades out just after it is passed. */
    internal fun signalFade(aheadM: Float): Float =
        ((SIGNAL_SHOW_M - aheadM) / 40f).coerceIn(0f, 1f) * ((aheadM + com.daand.drivemusic.drive.MapRoad.SIGNAL_PASSED_M) / 4f).coerceIn(0f, 1f)

    internal fun signFade(aheadM: Float): Float =
        ((SIGNAL_SHOW_M - aheadM) / 40f).coerceIn(0f, 1f) * ((aheadM + com.daand.drivemusic.drive.MapRoad.SIGNAL_PASSED_M) / 4f).coerceIn(0f, 1f)

    internal var fadeOn = true
    internal var fadeAlpha = 1f
    internal val fadeM = android.graphics.Matrix()
    private class Fade { var color = 0; var stop = -1f; var shader: RadialGradient? = null }
    private val fades = HashMap<Paint, Fade>()

    /**
     * [path] in [paint], fading out towards the oval set in [fadeM] (solid to [solid] of the way out): the paint gets
     * an oval gradient of its own colour for this draw, its alpha times [fadeAlpha] (the road coming and going).
     */
    internal fun drawFaded(canvas: Canvas, path: android.graphics.Path, paint: Paint, solid: Float = ROAD_FADE_SOLID) {
        val a0 = paint.alpha
        paint.alpha = (a0 * fadeAlpha).toInt()
        if (fadeOn) paint.shader = fadeShader(paint, paint.color, solid)
        canvas.drawPath(path, paint)
        paint.shader = null
        paint.alpha = a0
    }

    /** [paint]'s oval gradient: [color] solid to [solid] of the way out to the oval in [fadeM], then clear. */
    internal fun fadeShader(paint: Paint, color: Int, solid: Float): Shader {
        val f = fades.getOrPut(paint) { Fade() }
        val c = color or 0xFF000000.toInt()
        if (f.shader == null || f.color != c || f.stop != solid) {
            f.shader = RadialGradient(0f, 0f, 1f, intArrayOf(c, c, c and 0x00FFFFFF), floatArrayOf(0f, solid, 1f), Shader.TileMode.CLAMP)
            f.color = c; f.stop = solid
        }
        f.shader!!.setLocalMatrix(fadeM)
        return f.shader!!
    }

    /** Many small ground polygons in one path, one draw (arrows and teeth come by the hundred). */
    internal fun fillGround(canvas: Canvas, g: DriveCar.Ground, frame: Int, dst: RectF, list: List<FloatArray>, paint: Paint) {
        if (list.isEmpty()) return
        marksPath.reset()
        for (pts in list) addGround(g, frame, dst, pts, marksPath)
        if (!marksPath.isEmpty) drawFaded(canvas, marksPath, paint)
    }
    internal val unionPath = android.graphics.Path()

    /** One list into [unionPath] (no vararg array per frame); false when none shows. */
    internal fun unionGround(g: DriveCar.Ground, frame: Int, dst: RectF, list: List<FloatArray>): Boolean {
        unionPath.reset()
        for (pts in list) addGround(g, frame, dst, pts, unionPath)
        return !unionPath.isEmpty
    }

    /** Every polygon of [lists] into [unionPath]; false when none shows. */
    internal fun unionGround(g: DriveCar.Ground, frame: Int, dst: RectF, vararg lists: List<FloatArray>): Boolean {
        unionPath.reset()
        for (list in lists) for (pts in list) addGround(g, frame, dst, pts, unionPath)
        return !unionPath.isEmpty
    }

    /**
     * One ground polygon (model units) into [into] as a closed contour on screen: clipped in front of the camera,
     * points closer than about a pixel to the last one dropped (far roads come in by the thousand and shrink to
     * nothing on screen), and always wound the same way round - in one path, two overlapping pieces wound opposite
     * ways cancel out under the default fill rule and leave a hole where roads meet.
     */
    internal fun addGround(g: DriveCar.Ground, frame: Int, dst: RectF, pts: FloatArray, into: android.graphics.Path) {
        if (!mayShow(g, frame, dst, pts)) return
        val need = pts.size + pts.size / 2 + 4
        if (clipBuf.size < need) clipBuf = FloatArray(need * 2)
        if (screenBuf.size < need) screenBuf = FloatArray(need * 2)
        val c = clipBuf
        val n = g.clipInto(frame, pts, c)
        if (n < 6) return
        val sc = screenBuf
        var m = 0
        val minStep = 0.8f * d
        for (i in 0 until n / 2) {
            if (!g.project(frame, c[2 * i], c[2 * i + 1], gp)) continue
            val x = dst.left + gp.x * dst.width(); val y = dst.top + gp.y * dst.height()
            if (m >= 2 && kotlin.math.abs(x - sc[m - 2]) < minStep && kotlin.math.abs(y - sc[m - 1]) < minStep) continue
            sc[m++] = x; sc[m++] = y
        }
        if (m < 6) return
        var area = 0f
        for (i in 0 until m / 2) {
            val j = (i + 1) % (m / 2)
            area += sc[2 * i] * sc[2 * j + 1] - sc[2 * j] * sc[2 * i + 1]
        }
        if (kotlin.math.abs(area) < 1f) return                   // under a pixel on screen
        if (area > 0) {
            into.moveTo(sc[0], sc[1])
            for (i in 1 until m / 2) into.lineTo(sc[2 * i], sc[2 * i + 1])
        } else {
            into.moveTo(sc[m - 2], sc[m - 1])
            for (i in m / 2 - 2 downTo 0) into.lineTo(sc[2 * i], sc[2 * i + 1])
        }
        into.close()
    }
    private var screenBuf = FloatArray(256)
    internal val seen = RectF()
    /** The fade's oval (centre x, y, radii x, y; radius 0 = no oval): nothing shows outside it. */
    internal val seenOval = FloatArray(4)

    /**
     * False when ground polygon [pts] is certainly outside [seen]: its bounding box's four corners, all in front of
     * the camera, land on screen in a box that misses it (the ground's perspective keeps a box's inside inside the
     * four corners' outline). Anything reaching behind the camera is kept - the clip deals with that.
     */
    internal fun mayShow(g: DriveCar.Ground, frame: Int, dst: RectF, pts: FloatArray): Boolean {
        if (pts.size < 6) return false
        var minX = pts[0]; var maxX = pts[0]; var minY = pts[1]; var maxY = pts[1]
        var i = 2
        while (i < pts.size - 1) {
            val x = pts[i]; val y = pts[i + 1]
            if (x < minX) minX = x else if (x > maxX) maxX = x
            if (y < minY) minY = y else if (y > maxY) maxY = y
            i += 2
        }
        var sx0 = Float.MAX_VALUE; var sx1 = -Float.MAX_VALUE; var sy0 = Float.MAX_VALUE; var sy1 = -Float.MAX_VALUE
        for (k in 0 until 4) {
            val x = if (k and 1 == 0) minX else maxX; val y = if (k < 2) minY else maxY
            if (!g.project(frame, x, y, gp)) return true
            val px = dst.left + gp.x * dst.width(); val py = dst.top + gp.y * dst.height()
            if (px < sx0) sx0 = px; if (px > sx1) sx1 = px; if (py < sy0) sy0 = py; if (py > sy1) sy1 = py
        }
        if (sx1 < seen.left || sx0 > seen.right || sy1 < seen.top || sy0 > seen.bottom) return false
        // Tighter: the box's point nearest the oval's centre still outside the oval = fully faded away (the box's
        // corners beyond the oval are what the far roads near the horizon mostly are, seen from behind the car).
        val rx = seenOval[2]; val ry = seenOval[3]
        if (rx <= 0f || ry <= 0f) return true
        val nx = (seenOval[0].coerceIn(sx0, sx1) - seenOval[0]) / rx
        val ny = (seenOval[1].coerceIn(sy0, sy1) - seenOval[1]) / ry
        return nx * nx + ny * ny < 1f
    }

    /** A polyline on the ground (model units, x y pairs) in [frame]'s perspective, broken where it passes the camera. */
    /** A ground polyline appended to [into] (many lines, one draw: the edges, the lane lines' dashes). */
    internal fun lineInto(dst: RectF, g: DriveCar.Ground, frame: Int, pts: FloatArray, into: android.graphics.Path) {
        var open = false
        for (i in 0 until pts.size / 2) {
            if (!g.project(frame, pts[2 * i], pts[2 * i + 1], gp)) { open = false; continue }
            val x = dst.left + gp.x * dst.width(); val y = dst.top + gp.y * dst.height()
            if (open) into.lineTo(x, y) else { into.moveTo(x, y); open = true }
        }
    }

    /** A ground polygon (model x, y pairs) as a path on screen, cut in front of the camera; null if all behind. */
    private var clipBuf = FloatArray(256)
    internal fun groundPath(g: DriveCar.Ground, frame: Int, dst: RectF, pts: FloatArray): android.graphics.Path? {
        val need = pts.size + pts.size / 2 + 4
        if (clipBuf.size < need) clipBuf = FloatArray(need * 2)
        val c = clipBuf
        val n = g.clipInto(frame, pts, c)
        if (n < 6) return null
        roadPath.reset()
        for (i in 0 until n / 2) {
            if (!g.project(frame, c[2 * i], c[2 * i + 1], gp)) continue
            val x = dst.left + gp.x * dst.width(); val y = dst.top + gp.y * dst.height()
            if (roadPath.isEmpty) roadPath.moveTo(x, y) else roadPath.lineTo(x, y)
        }
        roadPath.close()
        return roadPath
    }
}

/**
 * Outlines placed once per GPS fix (x y pairs, metres, the picture's frame), moved on by the pose every time the road
 * is asked (30 times a second) into buffers kept while the fix's picture lasts: no new arrays each time. Only those
 * within [NETWORK_DRAW_M] (a bounding circle per outline, checked after the pose).
 */
internal class Posed {
    private var src: List<FloatArray>? = null
    private var buf: List<FloatArray> = emptyList()
    private var bounds = FloatArray(0)
    private val shown = ArrayList<FloatArray>()

    fun update(from: List<FloatArray>, pose: com.daand.drivemusic.drive.MapRoad.Pose, u: Float, within: Float = NETWORK_DRAW_M): List<FloatArray> {
        if (from !== src) {
            src = from; buf = from.map { FloatArray(it.size) }
            bounds = FloatArray(from.size * 3).also { b ->
                for (k in from.indices) {
                    val a = from[k]; var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
                    for (i in 0 until a.size / 2) { minX = minOf(minX, a[2 * i]); maxX = maxOf(maxX, a[2 * i]); minY = minOf(minY, a[2 * i + 1]); maxY = maxOf(maxY, a[2 * i + 1]) }
                    b[3 * k] = (minX + maxX) / 2; b[3 * k + 1] = (minY + maxY) / 2
                    b[3 * k + 2] = kotlin.math.hypot(maxX - minX, maxY - minY) / 2
                }
            }
        }
        shown.clear()
        for (k in from.indices) {
            val bx = bounds[3 * k]; val by = bounds[3 * k + 1]
            if (kotlin.math.hypot(pose.x(bx, by), pose.y(bx, by)) - bounds[3 * k + 2] > within) continue
            val a = from[k]; val b = buf[k]
            for (i in 0 until a.size / 2) {
                b[2 * i] = pose.x(a[2 * i], a[2 * i + 1]) / u; b[2 * i + 1] = pose.y(a[2 * i], a[2 * i + 1]) / u
            }
            shown += b
        }
        return shown
    }
}
