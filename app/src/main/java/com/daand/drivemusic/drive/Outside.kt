package com.daand.drivemusic.drive

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import com.daand.drivemusic.Style

/** The light outside now, for every screen that shows the sky. */
object Outside {
    private var light = Daylight.NIGHT
    private var until = 0L

    /** A new one once a minute; five times a second in the demo, where the day flies by. The two black themes keep the night. */
    fun light(): Daylight {
        if (Style.BG == android.graphics.Color.BLACK) return Daylight.NIGHT
        val now = SystemClock.elapsedRealtime()
        if (now >= until) {
            val demo = DemoDrive.active
            light = if (demo) Daylight.demo(DemoDrive.elapsedMs() / 1000f) else Daylight.at(preview ?: System.currentTimeMillis())
            until = now + if (demo) 200L else 60_000L
        }
        return light
    }

    /** Another moment than now (only for the pictures of LookPreview). */
    @androidx.annotation.VisibleForTesting internal var preview: Long? = null
        set(v) { field = v; changed() }

    /** The dark the words stand on, at the bottom of every screen. */
    const val INK = 0xFF14181F.toInt()

    /** The demo started or stopped: another light from now on. */
    internal fun changed() { until = 0L }
}

/**
 * The sky as a screen's background where the road isn't: deep enough for white words, running into the dark below ([ink]).
 * [tall] = how far down it reaches (px) at the top of a page that scrolls; 0 = its whole self. Without [haze] only the
 * deep of it, fading away: behind a page of settings.
 */
class SkyDrawable(private val ink: Int = Outside.INK, private val tall: Int = 0, private val haze: Boolean = true) : android.graphics.drawable.Drawable() {
    private val paint = Paint()
    private var made: Daylight? = null
    override fun onBoundsChange(bounds: android.graphics.Rect) { made = null }
    override fun draw(canvas: Canvas) {
        val light = Outside.light()
        if (light !== made) {
            made = light
            fun deep(t: Tint) = Daylight.mix(light[t], Outside.INK, 0.55f)
            paint.shader = LinearGradient(0f, 0f, 0f, if (tall > 0) tall / 0.62f else bounds.height().toFloat(),
                if (haze) intArrayOf(deep(Tint.SKY_TOP), deep(Tint.SKY_MID), deep(Tint.SKY_LOW), ink) else intArrayOf(deep(Tint.SKY_TOP), ink),
                if (haze) floatArrayOf(0f, 0.26f, 0.42f, 0.62f) else floatArrayOf(0f, 0.62f), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(bounds, paint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(f: android.graphics.ColorFilter?) { paint.colorFilter = f }
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
}
