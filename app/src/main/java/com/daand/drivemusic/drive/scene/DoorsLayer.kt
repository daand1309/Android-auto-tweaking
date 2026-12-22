package com.daand.drivemusic.drive.scene

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.daand.drivemusic.CarDoors
import com.daand.drivemusic.Motion
import com.daand.drivemusic.DriveCar3DView

/** The opening doors, bonnet and tailgate ([CarDoors]) drawn on the car, easing open and shut. */
class DoorsLayer(v: DriveCar3DView) : SceneLayer(v) {
    /** The opening doors, bonnet and tailgate (assets/car3d/doors.json and the pictures in doors/), or null without them. */
    internal val doors: CarDoors? = runCatching { context.assets.open("car3d/doors.json").use { it.reader().readText() } }
        .getOrNull()?.let { CarDoors.parse(it) }
    /** The parts open now (from the body computer), how far each is shown open (0..1), and since when it waits. */
    internal var doorTarget: Set<String> = emptySet()
    private val doorShown = HashMap<String, Float>()
    /** The same for another thread: how far open each part is that isn't shut. */
    internal fun shown(): Map<String, Float> = if (doorShown.isEmpty()) emptyMap() else HashMap(doorShown)
    /** A part just opened: the car turns to show it, and it swings open once it's there (or after a moment). */
    private var showcase: String? = null
    private var showcaseAt = 0L
    private var lastDoorAt = 0L
    private val sprites = object : android.util.LruCache<String, android.graphics.Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }
    private val missing = HashSet<String>()
    private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val spriteRect = RectF()
    /** The open doors, bonnet and tailgate (see [CarDoors]), easing open and shut. */
    fun update(b: com.daand.drivemusic.obd.Body?) {
        val d = doors ?: return
        val open = CarDoors.openParts(b).filterTo(HashSet()) { it in d.parts }
        if (open == doorTarget) return
        val opened = CarDoors.ORDER.firstOrNull { it in open && it !in doorTarget }
        doorTarget = open
        if (opened != null) {
            // Turn to where it shows best (the driver's door: the usual front three-quarter view).
            showcase = opened; showcaseAt = android.os.SystemClock.uptimeMillis()
            d.parts[opened]?.show?.takeIf { it >= 0 }?.let { v.glideTo(it) }
            v.autoSpin = false
        } else if (showcase !in open) showcase = null
        invalidate()
    }

    internal fun sprite(file: String): android.graphics.Bitmap? {
        sprites.get(file)?.let { return it }
        if (file in missing) return null
        val bm = runCatching { context.assets.open("car3d/doors/$file.webp").use { android.graphics.BitmapFactory.decodeStream(it) } }.getOrNull()
        if (bm == null) { missing += file; return null }
        sprites.put(file, bm)
        return bm
    }

    /** The parts one frame on, with the car standing at [frame]. */
    fun step(frame: Int) {
        val d = doors ?: return
        if (doorTarget.isEmpty() && doorShown.isEmpty()) return
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (lastDoorAt == 0L || now - lastDoorAt > 100L) 16L else now - lastDoorAt
        lastDoorAt = now
        var swinging = false
        for (part in CarDoors.ORDER) {
            val target = if (part in doorTarget) 1f else 0f
            var p = doorShown[part] ?: 0f
            // The part just opened waits until the car has turned to show it (at most a second and a half).
            val waiting = part == showcase && target == 1f && p == 0f && frame != d.parts[part]?.show && now - showcaseAt < 1_500L
            p = when {
                waiting -> 0f
                !Motion.enabled -> target
                p < target -> minOf(target, p + dt / CarDoors.SWING_MS.toFloat())
                else -> maxOf(target, p - dt / CarDoors.SWING_MS.toFloat())
            }
            if (p != target) swinging = true
            if (p <= 0f && target == 0f) { doorShown.remove(part); continue }
            doorShown[part] = p
        }
        if (swinging) postInvalidateOnAnimation()
    }

    fun draw(canvas: Canvas, dst: RectF, frame: Int) {
        step(frame)
        for (part in CarDoors.ORDER) {
            val p = doorShown[part] ?: continue
            for (draw in doors!!.pick(part, frame, CarDoors.ease(p))) {
                val bm = sprite(draw.file) ?: continue
                spriteRect.set(dst.left + draw.box[0] * dst.width(), dst.top + draw.box[1] * dst.height(),
                    dst.left + (draw.box[0] + draw.box[2]) * dst.width(), dst.top + (draw.box[1] + draw.box[3]) * dst.height())
                spritePaint.alpha = (draw.alpha * 255).toInt().coerceIn(0, 255)
                canvas.drawBitmap(bm, null, spriteRect, spritePaint)
            }
        }
    }
}
