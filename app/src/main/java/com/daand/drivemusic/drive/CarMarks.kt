package com.daand.drivemusic.drive

import com.daand.drivemusic.DriveCar
import com.daand.drivemusic.DriveCar3DView
import com.daand.drivemusic.drive.ScenePicture.Records

/**
 * What lies on the ground round the car itself, for the Rust scene: the road where the map has none, the parking bay, the
 * lines when reversing and the indicator's hint. Records as a map picture's, in the car's own frame (m).
 */
internal class CarMarks(v: DriveCar3DView, nowMs: Long = System.currentTimeMillis()) {
    private val out = Records(256)
    private val tints = ArrayList<Int>()
    val data: FloatArray
    val colours: IntArray

    init {
        val r = v.roadNow
        if (r?.fromMap != true && v.roadOver > 0.01f) road(v, r)
        if (v.bayNow > 0.01f) bay(v)
        if (v.rev > 0.01f) guides(v)
        if (v.hintShown * v.roadOver > 0.01f) hint(v, nowMs)
        data = out.done(); colours = tints.toIntArray()
    }

    private fun tint(c: Int, alpha: Float): Int {
        val t = (c and 0xFFFFFF) or (((c ushr 24) * alpha.coerceIn(0f, 1f)).toInt() shl 24)
        return tints.indexOf(t).takeIf { it >= 0 } ?: tints.size.also { tints += t }
    }
    private fun metres(a: FloatArray) = FloatArray(a.size) { a[it] * U }
    private fun wide(c: Int, half: Float, line: FloatArray) = out.put(c, half, -half, line)

    private fun road(v: DriveCar3DView, r: RoadAround?) {
        val centre = v.road.geometry(android.os.SystemClock.uptimeMillis()).centreM
        if (centre.size < 4) return
        val lay = r?.layout ?: RoadLayout.TWO_WAY
        val a = v.roadOver
        out.put(tint(v.light[Tint.EDGE], a), lay.leftEdge + MapRoad.AROUND_EDGE_M, lay.rightEdge - MapRoad.AROUND_EDGE_M, centre)
        out.put(tint(v.light[Tint.ROAD], a), lay.leftEdge, lay.rightEdge, centre)
        // The dashes are counted from the car, which has travelled that far.
        var behind = 0f
        var i = 2
        while (i < centre.size && centre[i + 1] > 0f) { behind += kotlin.math.hypot(centre[i] - centre[i - 2], centre[i + 1] - centre[i - 1]); i += 2 }
        val line = tint(v.light[Tint.LINE], a)
        for (l in lay.lines) out.line(line, l.offset, centre, l.dashed, (v.travelled * U - behind) % ((DriveCar.DASH_M + DriveCar.GAP_M) * 1000).toFloat())
    }

    private fun bay(v: DriveCar3DView) {
        val off = v.bayOffset.coerceAtLeast(0f)
        // Paved as far as the five bays go, with an edge like a real one.
        val front = (DriveCar.BAY_FRONT + off) * U; val back = (DriveCar.BAY_BACK + off) * U; val side = 2.5f * DriveCar.BAY_W * U
        fun tarmac(y0: Float, y1: Float, share: Float) =
            out.put(tint(v.light[Tint.PARKING], v.bayNow * share), 0f, 0f, floatArrayOf(-side, y0, side, y0, side, y1, -side, y1), kind = ScenePicture.AREA)
        val soft = DriveCar.baySoftEnd(off) { a, b, share -> tarmac(front + a * U, front + b * U, share) }
        tarmac(front + soft * U, back, 1f)
        val c = v.eggs.rainbowNow() ?: v.light[Tint.LINE]
        val line = tint(c, v.bayNow)
        for (l in DriveCar.bayLines(off)) {
            if (l[0] != l[2]) { wide(line, DriveCar.BAY_LINE / 2 * U, metres(l)); continue }
            // A line along the bay fades at its far end like the tarmac, or it stops dead across the real road.
            val soft = DriveCar.baySoftEnd(off, DriveCar.BAY_LINE_SOFT) { a, b, share ->
                wide(tint(c, v.bayNow * share), DriveCar.BAY_LINE / 2 * U, metres(floatArrayOf(l[0], l[1] + a, l[0], l[1] + b)))
            }
            wide(line, DriveCar.BAY_LINE / 2 * U, metres(floatArrayOf(l[0], l[1] + soft, l[0], l[3])))
        }
    }

    private fun guides(v: DriveCar3DView) {
        val lines = DriveCar.reverseGuides(v.steeringDeg).map(::metres)
        val n = lines[0].size / 2
        val c = tint(-1, 0.45f * v.rev)
        for (l in lines) wide(c, 0.04f, l)
        // Across at 1, 2 and 3 m.
        for (i in intArrayOf(n / 3, 2 * n / 3, n - 1)) wide(c, 0.03f, floatArrayOf(lines[0][2 * i], lines[0][2 * i + 1], lines[1][2 * i], lines[1][2 * i + 1]))
    }

    private fun hint(v: DriveCar3DView, now: Long) {
        val k = v.hintShown * v.roadOver
        val lit = (now / DriveCar.BLINK_MS) % 2 == 0L
        val alive = v.moving()
        if (v.hintTurn) {
            val arrow = DriveCar.turnArrow(v.hintSide)
            val c = tint(DriveCar.AMBER, k * 0.75f * if (alive) 0.12f + 0.88f * DriveCar.blinkPulse(now) else if (lit) 1f else 0.15f)
            wide(c, 0.09f, metres(arrow.shaft)); out.put(c, 0f, 0f, metres(arrow.head), kind = ScenePicture.AREA)
        } else for (i in 0 until DriveCar3DView.CHEVRONS) {
            val a = if (alive) (if (lit) 0.12f + 0.88f * DriveCar.chevronAlpha(i, DriveCar3DView.CHEVRONS, DriveCar.blinkPhase(now) * 2f) else 0f) else if (lit) 0.8f else 0.12f
            val shown = k * a * (1f - 0.55f * i / DriveCar3DView.CHEVRONS) * 0.85f
            if (shown > 0.01f) out.put(tint(DriveCar.AMBER, shown), 0f, 0f, metres(DriveCar.chevron(v.hintSide, i, DriveCar3DView.CHEVRONS)), kind = ScenePicture.AREA)
        }
    }

    private companion object { val U = DriveCar.METRES_PER_UNIT.toFloat() }
}
