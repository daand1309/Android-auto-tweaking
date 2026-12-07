package com.daand.drivemusic.drive

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The buildings round the 3D car, pure maths (unit tested): footprints made ready once ([block]), then every
 * frame turned into coloured triangles in the turntable frame's perspective ([Mesh.build]) for one
 * Canvas.drawVertices call, painted far to near.
 *
 * Car frame, metres: x positive = the car's LEFT, y negative = ahead, z up. The camera is a 3x4 projection per
 * turntable frame in model units ([DriveCar.Camera]): [u, v, w] = P [x, y, z, 1], w = 1 at the car and smaller
 * towards the camera.
 */
object Buildings3D {
    /** A building: outline anticlockwise seen from above (x y pairs, metres, not closed), height, roof triangles. */
    class Block(val pts: FloatArray, val heightM: Float, val roof: IntArray) {
        val n get() = pts.size / 2
        val cx: Float = (0 until pts.size / 2).map { pts[2 * it] }.average().toFloat()
        val cy: Float = (0 until pts.size / 2).map { pts[2 * it + 1] }.average().toFloat()
    }

    /** Buildings closer to the car than this (metres, any corner) are left out: they'd stand on or over it. */
    const val CLEAR_M = 7f
    /**
     * A building over the car in the picture must stand behind it: it fades out from [NEAR_FADE] (in w) behind
     * the car's far corner to level with it. Anything nearer the camera than [MIN_W] is left out (it would fill
     * the picture).
     */
    const val NEAR_FADE = 0.15f
    const val MIN_W = 0.45f
    /** The car's box (metres, half length, half width, height) for "is it over the car in the picture". */
    const val CAR_HALF_L = 2.2f
    const val CAR_HALF_W = 0.95f
    const val CAR_H = 1.65f

    /** Ready to draw: anticlockwise, roof cut into triangles; null for a broken outline. */
    fun block(pts: FloatArray, heightM: Float): Block? {
        val n = pts.size / 2
        if (n < 3 || heightM <= 0f) return null
        val p = if (area(pts) < 0f) FloatArray(pts.size).also { o ->
            for (i in 0 until n) { o[2 * i] = pts[2 * (n - 1 - i)]; o[2 * i + 1] = pts[2 * (n - 1 - i) + 1] }
        } else pts
        if (abs(area(p)) < 1f) return null
        return Block(p, heightM, triangulate(p))
    }

    /** Signed area, positive when anticlockwise (x right, y up as drawn: here x = left, y = back, still a plane). */
    fun area(p: FloatArray): Float {
        var a = 0f
        val n = p.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            a += p[2 * i] * p[2 * j + 1] - p[2 * j] * p[2 * i + 1]
        }
        return a / 2
    }

    /** Ear clipping of an anticlockwise simple polygon: (n - 2) triangles as index triples. */
    fun triangulate(p: FloatArray): IntArray {
        val n = p.size / 2
        val idx = ArrayList<Int>(n).apply { for (i in 0 until n) add(i) }
        val out = ArrayList<Int>((n - 2) * 3)
        var guard = 0
        while (idx.size > 3 && guard++ < n * n) {
            var cut = false
            for (k in idx.indices) {
                val a = idx[(k + idx.size - 1) % idx.size]; val b = idx[k]; val c = idx[(k + 1) % idx.size]
                if (cross(p, a, b, c) <= 0f) continue                       // a reflex corner: not an ear
                var inside = false
                for (o in idx) if (o != a && o != b && o != c && inTri(p, o, a, b, c)) { inside = true; break }
                if (inside) continue
                out += a; out += b; out += c
                idx.removeAt(k)
                cut = true
                break
            }
            if (!cut) break                                                  // self-touching outline: fan the rest
        }
        for (k in 1 until idx.size - 1) { out += idx[0]; out += idx[k]; out += idx[k + 1] }
        return out.toIntArray()
    }

    private fun cross(p: FloatArray, a: Int, b: Int, c: Int): Float =
        (p[2 * b] - p[2 * a]) * (p[2 * c + 1] - p[2 * a + 1]) - (p[2 * b + 1] - p[2 * a + 1]) * (p[2 * c] - p[2 * a])

    private fun inTri(p: FloatArray, o: Int, a: Int, b: Int, c: Int): Boolean =
        cross(p, a, b, o) >= 0f && cross(p, b, c, o) >= 0f && cross(p, c, a, o) >= 0f

    /** The camera's position (model units) from its projection, or null if it is degenerate: P [C, 1] = 0. */
    fun cameraCentre(m: FloatArray): FloatArray? = FloatArray(3).takeIf { cameraCentre(m, it) }

    /** [cameraCentre] into [out] (x, y, z), without allocating; false if degenerate. */
    fun cameraCentre(m: FloatArray, out: FloatArray): Boolean {
        // Solve M c = -p4, M = the left 3x3 of P.
        val a = m[0]; val b = m[1]; val c = m[2]; val d = m[4]; val e = m[5]; val f = m[6]; val g = m[8]; val h = m[9]; val i = m[10]
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        if (abs(det) < 1e-9f) return false
        val r0 = -m[3]; val r1 = -m[7]; val r2 = -m[11]
        val x = (r0 * (e * i - f * h) - b * (r1 * i - f * r2) + c * (r1 * h - e * r2)) / det
        val y = (a * (r1 * i - f * r2) - r0 * (d * i - f * g) + c * (d * r2 - r1 * g)) / det
        val z = (a * (e * r2 - r1 * h) - b * (d * r2 - r1 * g) + r0 * (d * h - e * g)) / det
        out[0] = x; out[1] = y; out[2] = z
        return true
    }

    /**
     * One frame's triangles (x y pairs, 0..1 of the turntable frame) with a colour each corner, and the outlines
     * (line segments, x0 y0 x1 y1) of the nearer buildings. Arrays are reused from frame to frame.
     */
    class Mesh {
        var verts = FloatArray(4096); private set
        var colors = IntArray(2048); private set
        var vertCount = 0; private set
        var lines = FloatArray(2048); private set
        var lineCount = 0; private set
        /** Line colour alpha-weighted per building is not possible in one drawLines: the outline's strength (0..1). */
        // Reused every frame (no allocation while driving): the blocks kept, their depth, the draw order.
        private val order = ArrayList<Block>()
        private var depth = FloatArray(256)
        private var idx = IntArray(256)
        private val sx = FloatArray(128); private val sy = FloatArray(128); private val sw = FloatArray(128)
        private val tx = FloatArray(128); private val ty = FloatArray(128)
        private val camC = FloatArray(3)
        private var carL = 0f; private var carT = 0f; private var carR = 0f; private var carB = 0f; private var carW = 0f

        /**
         * Builds the frame: [blocks] moved [movedM] towards the back (driven since they were placed) and turned
         * [turnRad] about the car (it turned right by that much since: the world turns the other way), seen
         * through [cam] (12 floats) with [mPerUnit] metres per model unit. Colours: [wall] and [roof] (opaque
         * ARGB) shaded by a light from ahead-left above, faded to transparent towards the camera.
         */
        fun build(blocks: List<Block>, movedM: Float, cam: FloatArray, mPerUnit: Float, wall: Int, roof: Int, turnRad: Float = 0f, offX: Float = 0f) {
            mv = movedM; ox = offX; cs = kotlin.math.cos(turnRad); sn = kotlin.math.sin(turnRad)
            vertCount = 0; lineCount = 0
            val c = camC
            if (!cameraCentre(cam, c)) return
            val cxM = c[0] * mPerUnit; val cyM = c[1] * mPerUnit; val czM = c[2] * mPerUnit
            order.clear()
            for (b in blocks) {
                val x = px(b.cx, b.cy); val y = py(b.cx, b.cy)
                if (hypot(x, y) > 200f) continue
                // Nearest corner to the car: too close and it stands on the road the car is on.
                var near = Float.MAX_VALUE
                for (k in 0 until b.n) near = minOf(near, hypot(px(b.pts[2 * k], b.pts[2 * k + 1]), py(b.pts[2 * k], b.pts[2 * k + 1])))
                if (near < CLEAR_M) continue
                val w = cam[8] * (x / mPerUnit) + cam[9] * (y / mPerUnit) + cam[10] * (b.heightM / 2 / mPerUnit) + cam[11]
                if (w < MIN_W) continue
                if (order.size == depth.size) { depth = depth.copyOf(depth.size * 2); idx = idx.copyOf(idx.size * 2) }
                depth[order.size] = w
                order += b
            }
            // Far first: nearer ones paint over them. Insertion sort: a few hundred, nearly sorted frame to frame.
            val count = order.size
            for (i in 0 until count) idx[i] = i
            for (i in 1 until count) {
                val v = idx[i]; val dv = depth[v]
                var j = i - 1
                while (j >= 0 && depth[idx[j]] < dv) { idx[j + 1] = idx[j]; j-- }
                idx[j + 1] = v
            }
            // Where the car is in the picture, and its farthest depth.
            carL = Float.MAX_VALUE; carT = Float.MAX_VALUE; carR = -Float.MAX_VALUE; carB = -Float.MAX_VALUE; carW = 0f
            for (i in 0 until 8) {
                val x = (if (i and 1 == 0) -CAR_HALF_W else CAR_HALF_W) / mPerUnit
                val y = (if (i and 2 == 0) -CAR_HALF_L else CAR_HALF_L) / mPerUnit
                val z = (if (i and 4 == 0) 0f else CAR_H) / mPerUnit
                val w = cam[8] * x + cam[9] * y + cam[10] * z + cam[11]
                if (w <= 0.05f) continue
                val px = (cam[0] * x + cam[1] * y + cam[2] * z + cam[3]) / w
                val py = (cam[4] * x + cam[5] * y + cam[6] * z + cam[7]) / w
                carL = minOf(carL, px); carR = maxOf(carR, px); carT = minOf(carT, py); carB = maxOf(carB, py); carW = maxOf(carW, w)
            }
            for (i in 0 until count) add(order[idx[i]], cam, mPerUnit, cxM, cyM, czM, wall, roof)
        }

        /** A block's point where it is now (moved on and turned), car frame, metres. */
        private var mv = 0f; private var ox = 0f; private var cs = 1f; private var sn = 0f
        private fun px(x: Float, y: Float) = (x - ox) * cs - (y + mv) * sn
        private fun py(x: Float, y: Float) = (x - ox) * sn + (y + mv) * cs
        private val gx = FloatArray(128); private val gy = FloatArray(128)

        private fun add(b: Block, cam: FloatArray, u: Float, cxM: Float, cyM: Float, czM: Float, wall: Int, roof: Int) {
            val n = minOf(b.n, 64)
            for (k in 0 until n) { gx[k] = px(b.pts[2 * k], b.pts[2 * k + 1]); gy[k] = py(b.pts[2 * k], b.pts[2 * k + 1]) }
            var wMin = Float.MAX_VALUE
            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var bt = -Float.MAX_VALUE
            for (k in 0 until n) for (top in 0..1) {
                val x = gx[k] / u; val y = gy[k] / u; val z = if (top == 1) b.heightM / u else 0f
                val w = cam[8] * x + cam[9] * y + cam[10] * z + cam[11]
                if (w < 0.05f) return                                          // (nearly) behind the camera
                wMin = minOf(wMin, w)
                val px = (cam[0] * x + cam[1] * y + cam[2] * z + cam[3]) / w
                val py = (cam[4] * x + cam[5] * y + cam[6] * z + cam[7]) / w
                if (top == 0) { sx[k] = px; sy[k] = py; sw[k] = w } else { tx[k] = px; ty[k] = py }
                l = minOf(l, px); r = maxOf(r, px); t = minOf(t, py); bt = maxOf(bt, py)
            }
            if (wMin < MIN_W) return
            // Over the car in the picture: only if it stands well behind it.
            val overCar = l < carR && r > carL && t < carB && bt > carT
            val fade = if (overCar) ((wMin - carW) / NEAR_FADE).coerceIn(0f, 1f) else 1f
            if (fade <= 0.01f) return
            // Far ones fade into the dark (the oval mask fades the edges as well).
            val far = ((wMin - 1f) / 3f).coerceIn(0f, 0.7f)
            val alpha = (fade * (1f - far) * 255).toInt()
            // Walls facing the camera, shaded by how they face the light (ahead-left, above).
            for (k in 0 until n) {
                val j = (k + 1) % n
                val ax = gx[k]; val ay = gy[k]
                val bx = gx[j]; val by = gy[j]
                val nx = by - ay; val ny = -(bx - ax)                           // outward normal (anticlockwise outline)
                if ((cxM - ax) * nx + (cyM - ay) * ny <= 0f) continue           // facing away
                val len = sqrt(nx * nx + ny * ny).coerceAtLeast(1e-4f)
                val lit = 0.78f + 0.22f * ((nx * LIGHT_X + ny * LIGHT_Y) / len).coerceIn(-1f, 1f)
                val col = shade(wall, lit, alpha)
                // Lighter towards the top: tall walls don't loom over the car, like light glass.
                val topCol = shade(wall, lit, (alpha * TOP_ALPHA).toInt())
                tri(sx[k], sy[k], sx[j], sy[j], tx[j], ty[j], col, col, topCol)
                tri(sx[k], sy[k], tx[j], ty[j], tx[k], ty[k], col, topCol, topCol)
                if (fade > 0.5f && far < 0.4f) line(sx[k], sy[k], sx[j], sy[j])      // the foot of the wall
            }
            // The roof, when the camera is above it.
            if (czM > b.heightM) {
                val col = shade(roof, 1f, (alpha * TOP_ALPHA).toInt())
                val r = b.roof
                var t = 0
                while (t + 2 < r.size) {
                    val a = r[t]; val bb = r[t + 1]; val cc = r[t + 2]
                    if (a < n && bb < n && cc < n) tri(tx[a], ty[a], tx[bb], ty[bb], tx[cc], ty[cc], col, col, col)
                    t += 3
                }
                if (fade > 0.5f && far < 0.4f) for (k in 0 until n) { val j = (k + 1) % n; line(tx[k], ty[k], tx[j], ty[j]) }
            }
        }

        private fun tri(x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, c0: Int, c1: Int, c2: Int) {
            if (vertCount + 3 > colors.size) { verts = verts.copyOf(verts.size * 2); colors = colors.copyOf(colors.size * 2) }
            val v = vertCount * 2
            verts[v] = x0; verts[v + 1] = y0; verts[v + 2] = x1; verts[v + 3] = y1; verts[v + 4] = x2; verts[v + 5] = y2
            colors[vertCount] = c0; colors[vertCount + 1] = c1; colors[vertCount + 2] = c2
            vertCount += 3
        }

        private fun line(x0: Float, y0: Float, x1: Float, y1: Float) {
            if (lineCount + 4 > lines.size) lines = lines.copyOf(lines.size * 2)
            lines[lineCount] = x0; lines[lineCount + 1] = y0; lines[lineCount + 2] = x1; lines[lineCount + 3] = y1
            lineCount += 4
        }
    }

    /** How opaque a wall is at the top (and a roof) against its foot. */
    const val TOP_ALPHA = 0.18f

    /** The light's direction on the ground (unit, car frame): from ahead and to the left. */
    private const val LIGHT_X = 0.6f
    private const val LIGHT_Y = -0.8f

    /** [base] (ARGB) scaled by [k] with [alpha]. */
    fun shade(base: Int, k: Float, alpha: Int): Int {
        val f = k.coerceIn(0f, 1.2f)
        val r = ((base shr 16 and 0xFF) * f).toInt().coerceIn(0, 255)
        val g = ((base shr 8 and 0xFF) * f).toInt().coerceIn(0, 255)
        val bl = ((base and 0xFF) * f).toInt().coerceIn(0, 255)
        return (alpha.coerceIn(0, 255) shl 24) or (r shl 16) or (g shl 8) or bl
    }
}
