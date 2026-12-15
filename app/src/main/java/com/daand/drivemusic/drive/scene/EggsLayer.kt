package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.EasterEggs
import com.daand.drivemusic.DriveCar3DView

/** The easter eggs ([EasterEggs]): snow / fireworks by the date, rainbow road, Turbo's warp. Standing still only. */
class EggsLayer(v: DriveCar3DView) : SceneLayer(v) {
    // ---- The easter eggs ([EasterEggs]): snow / fireworks by the date, rainbow road, Turbo's warp. Standing still only ----
    private var scene = EasterEggs.Scene.NONE
    private var sceneAt = 0L
    private var rainbowUntil = 0L
    private var warpUntil = 0L
    private val eggPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val eggTmp = FloatArray(4)
    private fun standing() = v.speedKmh == 0 && moving()
    /** How much of the season's snow / fireworks still shows: 1 for a minute after parking, then gone (nothing more drawn). */
    private fun ambient(now: Long) = EasterEggs.ambient(if (v.stillSince == 0L) 0L else System.currentTimeMillis() - v.stillSince)

    /** Rainbow road: the ground under the car cycles through the colours for a while. False (nothing) when moving. */
    fun rainbow(): Boolean {
        if (!standing()) return false
        rainbowUntil = android.os.SystemClock.uptimeMillis() + EasterEggs.RAINBOW_MS; invalidate()
        return true
    }
    /** Turbo: stars streak past behind the car for a while (parked). */
    fun warp() { warpUntil = android.os.SystemClock.uptimeMillis() + EasterEggs.TURBO_MS; invalidate() }

    /** The rainbow colour now, or null when the rainbow road isn't on. */
    fun rainbowNow(): Int? {
        val now = android.os.SystemClock.uptimeMillis()
        if (now >= rainbowUntil || !standing()) return null
        return EasterEggs.rainbow((now % 4_000L) / 4_000f)
    }

    fun drawBehind(canvas: Canvas, dst: RectF, now: Long) {
        if (now - sceneAt > 60_000L || sceneAt == 0L) { scene = EasterEggs.scene(java.util.Calendar.getInstance()); sceneAt = now }
        if (!standing()) return
        var busy = now < rainbowUntil
        val amb = ambient(now)
        if (scene == EasterEggs.Scene.FIREWORKS && amb > 0f) {
            busy = true
            val w = width.toFloat(); val h = height.toFloat()
            for (b in 0 until EasterEggs.BURSTS) {
                eggPaint.color = EasterEggs.burstColor(b, now)
                for (k in 0 until EasterEggs.SPARKS) {
                    EasterEggs.spark(b, k, now, eggTmp)
                    if (eggTmp[2] <= 0.02f) continue
                    eggPaint.alpha = (eggTmp[2].coerceAtMost(1f) * 230 * amb).toInt()
                    canvas.drawCircle(eggTmp[0] * w, eggTmp[1] * h, 1.8f * d, eggPaint)
                }
            }
        }
        if (now < warpUntil) {
            busy = true
            // Stars streaking out from far behind the car, faster the further out (as if it were leaving them behind).
            val cx = dst.centerX(); val cy = dst.top + dst.height() * 0.42f
            val reach = maxOf(width, height) * 0.75f
            val fade = ((warpUntil - now) / 1_500f).coerceIn(0f, 1f) * ((now - (warpUntil - EasterEggs.TURBO_MS)) / 600f).coerceIn(0f, 1f)
            eggPaint.strokeWidth = 2f * d
            for (i in 0 until 60) {
                val a = EasterEggs.rnd(i, 21) * 6.2832f
                val life = 700f + 500f * EasterEggs.rnd(i, 22)
                val t = ((now / life) + EasterEggs.rnd(i, 23)) % 1f
                val r0 = reach * t * t; val r1 = reach * minOf(1f, t + 0.12f).let { it * it }
                val ca = kotlin.math.cos(a); val sa = kotlin.math.sin(a)
                eggPaint.color = if (i % 5 == 0) 0xFF7FB4FF.toInt() else 0xFFFFFFFF.toInt()
                eggPaint.alpha = (fade * t * 220).toInt()
                canvas.drawLine(cx + ca * r0, cy + sa * r0 * 0.6f, cx + ca * r1, cy + sa * r1 * 0.6f, eggPaint)
            }
        }
        if (busy) postInvalidateDelayed(16L)
    }

    /** December: snow drifting down over the whole view (over the car too). */
    fun drawSnow(canvas: Canvas) {
        if (scene != EasterEggs.Scene.SNOW || !standing()) return
        val now = android.os.SystemClock.uptimeMillis()
        val amb = ambient(now)
        if (amb <= 0f) return
        val w = width.toFloat(); val h = height.toFloat()
        eggPaint.color = 0xFFFFFFFF.toInt()
        for (i in 0 until EasterEggs.FLAKES) {
            EasterEggs.flake(i, now, eggTmp)
            eggPaint.alpha = (eggTmp[3] * 255 * amb).toInt()
            canvas.drawCircle(eggTmp[0] * w, eggTmp[1] * h, eggTmp[2] * d, eggPaint)
        }
        postInvalidateDelayed(16L)
    }
}
