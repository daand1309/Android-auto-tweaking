package com.daand.drivemusic.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.graphics.Rect
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isEmpty
import androidx.core.view.isNotEmpty
import com.daand.drivemusic.Feel
import com.daand.drivemusic.LineIcon
import com.daand.drivemusic.Motion
import com.daand.drivemusic.R
import com.daand.drivemusic.Style
import com.daand.drivemusic.Ui
import com.daand.drivemusic.drive.Daylight
import com.daand.drivemusic.drive.Outside
import com.daand.drivemusic.drive.Tint

/**
 * The app's one pop-up: it slides up from below over the page, which steps back a little. Drag it down, tap beside it or go
 * back to close it. What you pick in it closes it first and then happens, so one sheet can follow another.
 */
@SuppressLint("SetTextI18n")
class Sheet(private val a: Activity, title: String) {
    private val dialog = object : Dialog(a, R.style.Sheet) {
        @Deprecated("Deprecated in Java") override fun onBackPressed() = close()
    }
    private val dim = View(a)
    private val column = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(column) }
    private val panel = Panel()
    private val behind: View? get() = a.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0)
    private var buttons: LinearLayout? = null
    private var closing = false
    private var safe = Rect()

    private fun dp(v: Int) = Math.round(v * a.resources.displayMetrics.density)
    private fun words(s: CharSequence, sp: Float, color: Int) = TextView(a).apply { text = s; textSize = sp; setTextColor(color); setLineSpacing(dp(2).toFloat(), 1f) }

    init {
        dim.setBackgroundColor(0x99000000.toInt()); dim.setOnClickListener { close() }
        dim.contentDescription = "Close"
        panel.background = paper(dp(30).toFloat()); panel.isClickable = true   // a tap on the sheet itself isn't one beside it
        panel.addView(View(a).apply { background = Style.rounded(0x4DFFFFFF, dp(3).toFloat()) }, LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(10) })
        panel.addView(words(title, 22f, Style.TEXT).apply { typeface = Ui.MEDIUM; setPadding(dp(24), dp(14), dp(24), dp(8)); isAccessibilityHeading = true })
        panel.addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f))
        dialog.setContentView(Frame())
        dialog.window?.apply {
            setLayout(-1, -1); setWindowAnimations(0)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            @Suppress("DEPRECATION") run { statusBarColor = 0; navigationBarColor = 0 }
            attributes = attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        }
    }

    /** What it is about. */
    fun text(s: CharSequence) = apply { column.addView(words(s, 15f, Style.SOFT).apply { setPadding(dp(24), dp(2), dp(24), dp(10)) }) }

    fun view(v: View) = apply { column.addView(v) }

    /** One of a list; [chosen] = what it is now. */
    fun item(name: CharSequence, sub: CharSequence? = null, icon: LineIcon.Kind? = null, chosen: Boolean = false, onPick: () -> Unit) = apply {
        column.addView(row(name, sub, icon, chosen).apply { setOnClickListener { close(); onPick() } })
    }

    /** Several of a list can be on; [onChange] at every tap. */
    fun tick(name: CharSequence, on: Boolean, onChange: (Boolean) -> Unit) = apply {
        var now = on
        val r = row(name, null, null, on)
        val mark = r.getChildAt(r.childCount - 1)
        mark.visibility = View.VISIBLE; mark.alpha = if (on) 1f else 0f
        fun say() { r.contentDescription = "$name, " + if (now) "on" else "off" }
        say()
        r.setOnClickListener {
            now = !now; Feel.tick(r); say()
            if (now) { mark.alpha = 1f; Motion.drawIn(mark as android.widget.ImageView, durationMs = 320) } else Motion.fadeTo(mark, 0f)
            onChange(now)
        }
        column.addView(r)
    }

    private fun row(name: CharSequence, sub: CharSequence?, icon: LineIcon.Kind?, chosen: Boolean) = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(58); setPadding(dp(24), dp(9), dp(24), dp(9))
        background = Style.button(0, 0f); isClickable = true; Feel.press(this, 0.98f)
        if (icon != null) addView(Ui.icon(a, icon, 26, Style.TEXT), LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(16) })
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            addView(words(name, 16.5f, Style.TEXT).apply { typeface = Ui.MEDIUM })
            if (!sub.isNullOrBlank()) addView(words(sub, 14f, Style.QUIET))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(Ui.icon(a, LineIcon.Kind.CHECK, 22, Style.PRIMARY).apply { visibility = if (chosen) View.VISIBLE else View.GONE },
            LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(12) })
        isSelected = chosen
    }

    /** A button at the bottom, the first one the main one; null = just close. */
    fun button(label: String, danger: Boolean = false, onClick: (() -> Unit)? = null) = apply {
        val wide = a.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE   // little height: beside each other
        val all = buttons ?: LinearLayout(a).apply { orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(6)); buttons = this; panel.addView(this) }
        all.addView(Button(a).apply {
            text = label; textSize = 16.5f
            val main = all.isEmpty() && !danger
            if (main) Ui.main(this) else if (danger) Ui.danger(this) else Ui.secondary(this)
            background = Style.button(if (main) Ui.MAIN_BG else 0x1CFFFFFF, dp(18).toFloat())
            minHeight = dp(56); minimumHeight = dp(56); Feel.press(this, 0.97f)
            setOnClickListener { close(); onClick?.invoke() }
        }, (if (wide) LinearLayout.LayoutParams(0, -2, 1f).apply { if (all.isNotEmpty()) marginStart = dp(10) } else LinearLayout.LayoutParams(-1, -2)).apply { topMargin = dp(8) })
    }

    /** A line to type on: the keyboard is there straight away, what is in it selected, and its Done key answers [ok]. */
    fun input(hint: String, initial: String, numeric: Boolean, ok: String = "OK", onOk: (String) -> Unit) = apply {
        val field = EditText(a).apply {
            setText(initial); this.hint = hint; setSingleLine(); textSize = 17f
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            imeOptions = EditorInfo.IME_ACTION_DONE; setSelectAllOnFocus(true)
            setTextColor(Style.TEXT); setHintTextColor(Style.TEXT2); background = Style.glass(dp(18).toFloat(), Style.GLASS)
            setPadding(dp(18), dp(14), dp(18), dp(14)); minHeight = dp(56)
        }
        fun done() { close(); onOk(field.text.toString().trim()) }
        field.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_DONE) { done(); true } else false }
        column.addView(field, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(20), dp(4), dp(20), dp(8)) })
        button(ok) { onOk(field.text.toString().trim()) }; button("Cancel")
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        dialog.setOnShowListener { field.requestFocus() }
    }

    fun show(): Sheet {
        if (a.isFinishing || a.isDestroyed) return this
        // Gone with its screen (turned, closed): a pop-up without one is a leak.
        a.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityDestroyed(x: Activity) { if (dialog.isShowing) dialog.dismiss() }
            override fun onActivityCreated(x: Activity, b: Bundle?) {}
            override fun onActivityStarted(x: Activity) {}
            override fun onActivityResumed(x: Activity) {}
            override fun onActivityPaused(x: Activity) {}
            override fun onActivityStopped(x: Activity) {}
            override fun onActivitySaveInstanceState(x: Activity, b: Bundle) {}
        })
        if (Motion.enabled) { dim.alpha = 0f; panel.visibility = View.INVISIBLE }
        dialog.show()
        panel.post {
            panel.visibility = View.VISIBLE
            slide(panel.height.toFloat(), 0f, 460)
            Motion.play(320, update = { if (!closing) dim.alpha = it })
            val rows = (0 until column.childCount).map { column.getChildAt(it) }
            if (Motion.enabled) rows.forEachIndexed { i, v ->
                v.alpha = 0f
                Motion.slot(v, R.id.motion_enter, Motion.play(420, 110 + minOf(i, 8) * 45L, Motion.OUT, { v.alpha = it; v.translationY = dp(18) * (1 - it) }))
            }
            step(true)
        }
        return this
    }

    fun close() {
        if (closing) return
        closing = true
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        val from = dim.alpha
        step(false)
        slide(panel.translationY, panel.height.toFloat(), 260) { if (dialog.isShowing && !a.isDestroyed) dialog.dismiss() }
        Motion.play(240, update = { dim.alpha = from * (1 - it) })
    }

    private fun slide(from: Float, to: Float, ms: Long, end: () -> Unit = {}) {
        if (Motion.enabled) panel.translationY = from
        Motion.slot(panel, R.id.motion_page, Motion.play(ms, 0, Motion.OUT, { panel.translationY = from + (to - from) * it }, end))
    }

    /** The page steps back, or forward again: from where it is, as another sheet may just have closed. */
    private fun step(back: Boolean) {
        val v = behind ?: return
        val s0 = v.scaleX; val y0 = v.translationY
        val s1 = if (back) 0.93f else 1f; val y1 = if (back) -dp(8).toFloat() else 0f
        Motion.slot(v, R.id.motion_page, Motion.play(if (back) 460 else 300, 0, Motion.OUT, { f ->
            v.scaleX = s0 + (s1 - s0) * f; v.scaleY = v.scaleX; v.translationY = y0 + (y1 - y0) * f
        }))
    }

    companion object {
        /** What a sheet is made of: the sky's colour, deep enough to read on. */
        fun paper(radius: Float) = Style.glass(radius, Daylight.mix(0xFF14171B.toInt(), Daylight.mix(Outside.light()[Tint.SKY_TOP], Outside.INK, 0.55f), 0.38f))
    }

    /** The whole screen: the dim, and at its bottom the sheet, as high as it needs but never up to the clock. */
    private inner class Frame : FrameLayout(a) {
        init {
            addView(dim, -1, -1)
            addView(panel, LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, i ->
                val b = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                safe = Rect(b.left, b.top, b.right, maxOf(b.bottom, i.getInsets(WindowInsetsCompat.Type.ime()).bottom))
                requestLayout(); i
            }
        }
        override fun onMeasure(ws: Int, hs: Int) {
            val w = MeasureSpec.getSize(ws); val h = MeasureSpec.getSize(hs)
            // Its round foot stays under the screen's edge.
            panel.setPadding(0, 0, 0, safe.bottom + dp(18) + FOOT)
            (panel.layoutParams as LayoutParams).bottomMargin = -FOOT
            super.onMeasure(ws, hs)
            panel.measure(MeasureSpec.makeMeasureSpec(minOf(w - safe.left - safe.right, dp(560)), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h - safe.top - dp(28) + FOOT, MeasureSpec.AT_MOST))
        }
        private val FOOT = dp(32)
    }

    /** Follows a finger down once its list is at the top; let go far or fast enough and it closes. */
    private inner class Panel : LinearLayout(a) {
        private var y0 = 0f; private var x0 = 0f; private var grabbed = false
        private var speed: VelocityTracker? = null
        init { orientation = VERTICAL }
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            follow(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { y0 = e.rawY; x0 = e.rawX; grabbed = false }
                MotionEvent.ACTION_MOVE -> if (e.rawY - y0 > dp(10) && e.rawY - y0 > Math.abs(e.rawX - x0) && scroll.scrollY == 0) { grabbed = true; y0 = e.rawY; return true }
            }
            return false
        }
        @SuppressLint("ClickableViewAccessibility")   // dragging only; closing is also "Close" beside it and going back
        override fun onTouchEvent(e: MotionEvent): Boolean {
            follow(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { y0 = e.rawY; grabbed = true }
                MotionEvent.ACTION_MOVE -> if (grabbed && !closing) {
                    Motion.slot(this, R.id.motion_page, null)
                    translationY = maxOf(0f, e.rawY - y0); dim.alpha = 1 - 0.6f * (translationY / height.coerceAtLeast(1))
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (grabbed && !closing) {
                    speed?.computeCurrentVelocity(1000)
                    if (translationY > dp(90) || translationY > dp(12) && (speed?.yVelocity ?: 0f) > dp(900)) close()
                    else { slide(translationY, 0f, 340); val f0 = dim.alpha; Motion.play(200, update = { if (!closing) dim.alpha = f0 + (1 - f0) * it }) }
                    grabbed = false
                }
            }
            return true
        }
        private fun follow(e: MotionEvent) {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { speed?.recycle(); speed = VelocityTracker.obtain() }
            // By the screen, not by the sheet, which moves along with the finger.
            speed?.let { val m = MotionEvent.obtain(e); m.offsetLocation(e.rawX - e.x, e.rawY - e.y); it.addMovement(m); m.recycle() }
        }
    }
}
