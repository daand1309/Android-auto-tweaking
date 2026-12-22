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

    /**
     * A building over the car in the picture must stand behind it: it fades out from [NEAR_FADE] (in w) behind
     * the car's far corner to level with it, and as it slides over the car's picture ([SIDE_FADE] of the picture's size).
     * What is nearer the camera than [MIN_W] is cut off there (it would fill the picture).
     */
    const val NEAR_FADE = 0.15f
    const val SIDE_FADE = 0.06f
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

    /** The colours of one frame (opaque ARGB); [haze] is what everything goes over into with the distance. */
    class Paint(val wall: Int, val roof: Int, val trunk: Int, val crown: Int, val haze: Int)

    /** One frame's triangles, far to near: corners (x y pairs) with a colour each. Arrays are reused from frame to frame. */
    class Mesh {
        var verts = FloatArray(4096); private set
        var colors = IntArray(2048); private set
        var vertCount = 0; private set
        // Reused every frame (no allocation while driving): what is kept (a block's index, or -1 - a tree's), its depth, the draw order.
        private var item = IntArray(256)
        private var depth = FloatArray(256)
        private var idx = IntArray(256)
        private var count = 0
        private val gx = FloatArray(64); private val gy = FloatArray(64)
        private val sx = FloatArray(64); private val sy = FloatArray(64); private val sw = FloatArray(64)
        private val p = FloatArray(3)
        private val q = FloatArray(12)
        private val camC = FloatArray(3)
        private var carL = 0f; private var carT = 0f; private var carR = 0f; private var carB = 0f; private var carW = 0f
        private var cam = FloatArray(12); private var u = 1f
        private var left = 0f; private var top = 0f; private var wide = 1f; private var high = 1f
        private lateinit var paint: Paint

        /** Where the car's picture is drawn (px); 0..1 of the picture when never told. */
        fun place(left: Float, top: Float, width: Float, height: Float) { this.left = left; this.top = top; wide = width; high = height }

        /**
         * Builds the frame: [blocks] moved [movedM] towards the back (driven since they were placed) and turned
         * [turnRad] about the car (it turned right by that much since: the world turns the other way), and [trees] (x y
         * pairs where they are now, less [treesMovedM]), seen through [cam] (12 floats) with [mPerUnit] metres per model
         * unit. Walls are shaded by a light from ahead-left above.
         */
        fun build(blocks: List<Block>, movedM: Float, cam: FloatArray, mPerUnit: Float, paint: Paint, turnRad: Float = 0f, offX: Float = 0f,
                  trees: FloatArray = NONE, treesMovedM: Float = 0f) {
            mv = movedM; ox = offX; cs = kotlin.math.cos(turnRad); sn = kotlin.math.sin(turnRad)
            this.cam = cam; u = mPerUnit; this.paint = paint
            vertCount = 0; count = 0
            val c = camC
            if (!cameraCentre(cam, c)) return
            for (i in blocks.indices) {
                val b = blocks[i]
                val x = px(b.cx, b.cy); val y = py(b.cx, b.cy)
                if (hypot(x, y) <= 200f) keep(i, w(x, y, b.heightM / 2))
            }
            for (k in 0 until trees.size / 2) {
                val w = w(trees[2 * k], trees[2 * k + 1] + treesMovedM, 0f)
                if (w > TREE_GONE_W && w < TREE_HAZE_TO_W) keep(-1 - k, w)
            }
            // Far first: nearer ones paint over them. Insertion sort: a few hundred, nearly sorted frame to frame.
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
                if (!project(if (i and 1 == 0) -CAR_HALF_W else CAR_HALF_W, if (i and 2 == 0) -CAR_HALF_L else CAR_HALF_L, if (i and 4 == 0) 0f else CAR_H)) continue
                carL = minOf(carL, p[0]); carR = maxOf(carR, p[0]); carT = minOf(carT, p[1]); carB = maxOf(carB, p[1]); carW = maxOf(carW, p[2])
            }
            for (i in 0 until count) { val k = item[idx[i]]; if (k >= 0) block(blocks[k]) else tree(trees[-2 * k - 2], trees[-2 * k - 1] + treesMovedM, depth[idx[i]]) }
        }

        private fun keep(i: Int, w: Float) {
            if (count == depth.size) { depth = depth.copyOf(count * 2); idx = idx.copyOf(count * 2); item = item.copyOf(count * 2) }
            item[count] = i; depth[count++] = w
        }

        /** A block's point where it is now (moved on and turned), car frame, metres. */
        private var mv = 0f; private var ox = 0f; private var cs = 1f; private var sn = 0f
        private fun px(x: Float, y: Float) = (x - ox) * cs - (y + mv) * sn
        private fun py(x: Float, y: Float) = (x - ox) * sn + (y + mv) * cs

        private fun w(x: Float, y: Float, z: Float) = (cam[8] * x + cam[9] * y + cam[10] * z) / u + cam[11]
        /** A point (metres) into [p]: where in the picture (0..1) and its w; false when nearer than [MIN_W]. */
        private fun project(x: Float, y: Float, z: Float): Boolean {
            val w = w(x, y, z)
            if (w < MIN_W * 0.999f) return false
            p[0] = ((cam[0] * x + cam[1] * y + cam[2] * z) / u + cam[3]) / w
            p[1] = ((cam[4] * x + cam[5] * y + cam[6] * z) / u + cam[7]) / w
            p[2] = w
            return true
        }
        /** The same as one of a wall's four corners. */
        private fun corner(k: Int, x: Float, y: Float, z: Float) { if (project(x, y, z)) { q[3 * k] = p[0]; q[3 * k + 1] = p[1]; q[3 * k + 2] = p[2] } }

        /** [color] lit by [k], going over into the haze for something at [w]. */
        private fun lit(color: Int, k: Float, w: Float, alpha: Int, from: Float = HAZE_FROM_W, to: Float = HAZE_TO_W): Int {
            val far = ((w - from) / (to - from)).coerceIn(0f, 1f)
            return shade(Daylight.mix(color, paint.haze, far), k + (1f - k) * far, alpha)
        }

        private fun block(b: Block) {
            val n = minOf(b.n, 64); val h = b.heightM
            var wMin = Float.MAX_VALUE; var wMax = 0f
            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var bt = -Float.MAX_VALUE
            for (k in 0 until n) {
                gx[k] = px(b.pts[2 * k], b.pts[2 * k + 1]); gy[k] = py(b.pts[2 * k], b.pts[2 * k + 1])
                sw[k] = w(gx[k], gy[k], h)   // (the top is nearer than the foot: the camera looks down)
                wMin = minOf(wMin, sw[k]); wMax = maxOf(wMax, sw[k])
                for (top in 0..1) if (project(gx[k], gy[k], if (top == 1) h else 0f)) {
                    l = minOf(l, p[0]); r = maxOf(r, p[0]); t = minOf(t, p[1]); bt = maxOf(bt, p[1])
                    if (top == 1) { sx[k] = p[0]; sy[k] = p[1] }
                }
            }
            if (wMax < MIN_W || wMin > HAZE_TO_W) return
            // Over the car in the picture only if it stands well behind it.
            val beside = maxOf(maxOf(l - carR, carL - r), maxOf(t - carB, carT - bt)) / SIDE_FADE
            val behind = (maxOf(wMin, MIN_W) - carW) / NEAR_FADE
            val alpha = (maxOf(beside, behind).coerceIn(0f, 1f) * 255).toInt()
            if (alpha < 3) return
            // Walls facing the camera, shaded by how they face the light (ahead-left, above), darker at the foot.
            val cx = camC[0] * u; val cy = camC[1] * u
            for (k in 0 until n) {
                val j = (k + 1) % n
                var ax = gx[k]; var ay = gy[k]; var bx = gx[j]; var by = gy[j]
                val nx = by - ay; val ny = -(bx - ax)                           // outward normal (anticlockwise outline)
                if ((cx - ax) * nx + (cy - ay) * ny <= 0f) continue             // facing away
                val aw = sw[k]; val bw = sw[j]
                if (aw < MIN_W && bw < MIN_W) continue
                if (aw < MIN_W) { val f = (MIN_W - aw) / (bw - aw); ax += (bx - ax) * f; ay += (by - ay) * f }
                else if (bw < MIN_W) { val f = (MIN_W - aw) / (bw - aw); bx = ax + (bx - ax) * f; by = ay + (by - ay) * f }
                corner(0, ax, ay, 0f); corner(1, bx, by, 0f); corner(2, bx, by, h); corner(3, ax, ay, h)
                val len = sqrt(nx * nx + ny * ny).coerceAtLeast(1e-4f)
                val face = 0.80f + 0.22f * ((nx * LIGHT_X + ny * LIGHT_Y) / len).coerceIn(-1f, 1f)
                val c0 = lit(paint.wall, face * FOOT, q[2], alpha); val c1 = lit(paint.wall, face * FOOT, q[5], alpha)
                val c2 = lit(paint.wall, face, q[8], alpha); val c3 = lit(paint.wall, face, q[11], alpha)
                tri(q[0], q[1], q[3], q[4], q[6], q[7], c0, c1, c2)
                tri(q[0], q[1], q[6], q[7], q[9], q[10], c0, c2, c3)
            }
            // The roof, when the camera is above it. shortcut: a piece reaching past the camera is left out whole, cut it when it shows.
            if (camC[2] * u > h) {
                val f = b.roof
                for (i in 0 until f.size / 3) {
                    val a = f[3 * i]; val c = f[3 * i + 1]; val e = f[3 * i + 2]
                    if (a < n && c < n && e < n && minOf(sw[a], sw[c], sw[e]) >= MIN_W) tri(sx[a], sy[a], sx[c], sy[c], sx[e], sy[e],
                        lit(paint.roof, 1f, sw[a], alpha), lit(paint.roof, 1f, sw[c], alpha), lit(paint.roof, 1f, sw[e], alpha))
                }
            }
        }

        /** A trunk and a round crown, lighter on top; its edge fades over a pixel (triangles have no smooth edge of their own). */
        private fun tree(x: Float, y: Float, w: Float) {
            if (!project(x, y, 0f)) return
            val bx = p[0]; val by = p[1]
            if (!project(x, y, CROWN_M)) return
            val cx = p[0]; val cy = p[1]
            val r = (by - cy) * CROWN_R_M / CROWN_M; val aspect = high / wide
            if (r * high < 2f) return                                        // a speck
            // Up out of the haze as they come near, and gone again on their way past the camera.
            val alpha = (minOf((TREE_HAZE_TO_W - w) / 1.2f, (w - TREE_GONE_W) / 0.3f).coerceIn(0f, 1f) * 255).toInt()
            if (alpha < 3) return
            fun c(color: Int, k: Float, a: Int = alpha) = lit(color, k, w, a, TREE_HAZE_FROM_W, TREE_HAZE_TO_W * 1.6f)
            val half = r / CROWN_R_M * TRUNK_W_M / 2 * aspect
            val t0 = c(paint.trunk, 0.8f); val t1 = c(paint.trunk, 1f)
            tri(bx - half, by, bx + half, by, cx + half, cy, t0, t1, t1); tri(bx - half, by, cx + half, cy, cx - half, cy, t0, t1, t0)
            val mid = c(paint.crown, 1f)
            val out = r + 1.4f / high
            for (i in 0 until SIDES) {
                val j = (i + 1) % SIDES
                val x0 = cx + UX[i] * r * aspect; val y0 = cy + UY[i] * r; val x1 = cx + UX[j] * r * aspect; val y1 = cy + UY[j] * r
                val k0 = c(paint.crown, 1f - 0.28f * UY[i]); val k1 = c(paint.crown, 1f - 0.28f * UY[j])
                tri(cx, cy, x0, y0, x1, y1, mid, k0, k1)
                val ox0 = cx + UX[i] * out * aspect; val oy0 = cy + UY[i] * out; val ox1 = cx + UX[j] * out * aspect; val oy1 = cy + UY[j] * out
                tri(x0, y0, ox0, oy0, x1, y1, k0, k0 and 0xFFFFFF, k1); tri(x1, y1, ox0, oy0, ox1, oy1, k1, k0 and 0xFFFFFF, k1 and 0xFFFFFF)
            }
        }

        private fun tri(x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, c0: Int, c1: Int, c2: Int) {
            if (vertCount + 3 > colors.size) { verts = verts.copyOf(verts.size * 2); colors = colors.copyOf(colors.size * 2) }
            val v = vertCount * 2
            verts[v] = left + x0 * wide; verts[v + 1] = top + y0 * high; verts[v + 2] = left + x1 * wide; verts[v + 3] = top + y1 * high
            verts[v + 4] = left + x2 * wide; verts[v + 5] = top + y2 * high
            colors[vertCount] = c0; colors[vertCount + 1] = c1; colors[vertCount + 2] = c2
            vertCount += 3
        }
    }

    private val NONE = FloatArray(0)
    /** A wall at its foot against its top. */
    private const val FOOT = 0.86f
    /** The haze over a building (in w: distance from the camera against the car's): from about 45 m to 165 m, so none pops up at the map's edge. */
    const val HAZE_FROM_W = 4.5f; const val HAZE_TO_W = 14.5f
    /** Trees: known to 80 m, so they have come up out of the haze from about 75 m; gone when level with the car or a little behind. */
    private const val TREE_HAZE_FROM_W = 3f; private const val TREE_HAZE_TO_W = 7.2f; private const val TREE_GONE_W = 0.6f
    /** A tree: its crown's middle and radius, the trunk's width (metres). */
    private const val CROWN_M = 3.5f; private const val CROWN_R_M = 2.2f; private const val TRUNK_W_M = 0.3f
    private const val SIDES = 14
    private val UX = FloatArray(SIDES) { kotlin.math.cos(it * 2 * Math.PI / SIDES).toFloat() }
    private val UY = FloatArray(SIDES) { kotlin.math.sin(it * 2 * Math.PI / SIDES).toFloat() }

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
