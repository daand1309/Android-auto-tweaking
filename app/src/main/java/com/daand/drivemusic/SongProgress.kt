package com.daand.drivemusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View

/**
 * Where the song is: what the music app last said (position at a moment, and how fast it runs), carried on
 * by the clock in between - the app only reports on changes (play, pause, seek, next).
 */
class SongProgress(
    val positionMs: Long,
    /** When [positionMs] was true (SystemClock.elapsedRealtime). */
    val atMs: Long,
    val speed: Float,
    val durationMs: Long,
    val playing: Boolean,
) {
    /** 0..1 of the song at [nowMs] (elapsed realtime); null when the length isn't known. */
    fun fraction(nowMs: Long): Float? {
        if (durationMs <= 0) return null
        val pos = if (playing) positionMs + ((nowMs - atMs).coerceAtLeast(0L) * speed).toLong() else positionMs
        return (pos.toFloat() / durationMs).coerceIn(0f, 1f)
    }

    companion object {
        /** From a media session (null without a state, or for a stream without a length). */
        fun of(c: android.media.session.MediaController?): SongProgress? {
            val st = c?.playbackState ?: return null
            val dur = c.metadata?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L
            if (dur <= 0 || st.position < 0) return null
            val at = st.lastPositionUpdateTime.takeIf { it > 0 } ?: SystemClock.elapsedRealtime()
            return SongProgress(st.position, at, if (st.playbackSpeed > 0f) st.playbackSpeed else 1f, dur,
                st.state == android.media.session.PlaybackState.STATE_PLAYING)
        }
    }
}

/** A thin, calm progress line for the song (Drive Mode's Music tab): moves on by itself while playing. */
class SongProgressView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.SURFACE2 }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.TEXT }
    private val r = RectF()
    private var progress: SongProgress? = null
    /** What is drawn, eased towards where the song is (a seek or a new song slides, rather than jumps). */
    private var shown = -1f

    var song: SongProgress?
        get() = progress
        set(v) {
            progress = v
            if (v?.fraction(SystemClock.elapsedRealtime()) == null) { shown = -1f; visibility = INVISIBLE } else { visibility = VISIBLE; invalidate() }
        }

    override fun onDraw(canvas: Canvas) {
        val f = progress?.fraction(SystemClock.elapsedRealtime()) ?: return
        shown = if (shown < 0f || !Motion.enabled) f else shown + (f - shown) * 0.25f
        if (Math.abs(shown - f) < 0.001f) shown = f
        val h = height.toFloat(); val rad = h / 2
        r.set(0f, 0f, width.toFloat(), h); canvas.drawRoundRect(r, rad, rad, track)
        r.right = maxOf(h, width * shown); canvas.drawRoundRect(r, rad, rad, fill)
        // Moving: about ten times a second is smooth for a line this slow; settling after a jump, every frame.
        if (shown != f) postInvalidateOnAnimation() else if (progress?.playing == true && isShown) postInvalidateDelayed(100)
    }
}
