package com.daand.drivemusic.drive.scene

import com.daand.drivemusic.DriveCar3DView

/**
 * One piece of [DriveCar3DView]'s picture (the road, the lamps, the chips...). The view keeps the state every layer
 * reads (speed, revs, lamps, the road asked for, zoom) and calls the layers in a fixed order; a layer owns its paints
 * and its own little state, and asks the view to draw again (invalidate) exactly where the code did before the split.
 * The layers' draw functions differ (some take the ground, a frame, an alpha), so the base only holds what they share.
 */
abstract class SceneLayer(protected val v: DriveCar3DView) {
    protected val d: Float get() = v.d
    protected val width: Int get() = v.width
    protected val height: Int get() = v.height
    protected val zoomNow: Float get() = v.zoomNow
    protected val resources: android.content.res.Resources get() = v.resources
    protected val context: android.content.Context get() = v.context
    protected val kit: SceneKit get() = v.kit
    protected fun moving(): Boolean = v.moving()
    protected fun flowing(): Boolean = v.flowing()
    protected fun fk(share: Float): Float = v.fk(share)
    protected fun invalidate() = v.invalidate()
    protected fun postInvalidateOnAnimation() = v.postInvalidateOnAnimation()
    protected fun postInvalidateDelayed(ms: Long) = v.postInvalidateDelayed(ms)
}
