package com.daand.drivemusic

import android.content.Context
import android.view.View

/**
 * Where the car is shown (home card, Car data): the 3D turntable ([Car3DView], frames rendered from a 3D
 * model, in assets/car3d) when the app has it, else the photo turntable ([CarTurntableView]).
 */
abstract class CarStage(context: Context) : View(context) {
    var onTap: (() -> Unit)? = null
    /** Space kept free above the car (px), for text laid over the top of the view (the home card's title). */
    var topInset = 0
        set(v) { field = v; requestLayout() }

    /** A small turn, e.g. when tapped where a tap has nothing else to do. */
    abstract fun nudge()

    companion object {
        fun create(context: Context): CarStage =
            if (Car3DView.frameNames(context).size >= Car3D.MIN_FRAMES) Car3DView(context) else CarTurntableView(context)
    }
}
