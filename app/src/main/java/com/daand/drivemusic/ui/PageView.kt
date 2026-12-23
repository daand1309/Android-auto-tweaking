package com.daand.drivemusic.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import com.daand.drivemusic.LineIcon
import com.daand.drivemusic.Motion
import com.daand.drivemusic.R
import com.daand.drivemusic.Style
import com.daand.drivemusic.Ui
import com.daand.drivemusic.drive.Daylight
import com.daand.drivemusic.drive.Outside
import com.daand.drivemusic.drive.SkyDrawable
import com.daand.drivemusic.drive.Tint

/**
 * One page of the menus: the sky, which stays, the [column] that scrolls over it, and the head ([head]) that shrinks into a
 * bar while it does. A page without a head (Home) only gets a shade behind the clock.
 */
@SuppressLint("ViewConstructor")
class PageView(ctx: Context) : FrameLayout(ctx) {
    val column = Stack(ctx).apply { clipToPadding = false }
    val sky = View(ctx)
    val scroll = object : ScrollView(ctx) {
        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) { super.onScrollChanged(l, t, oldl, oldt); place() }
    }
    private val bar = View(ctx)
    private val back = ImageView(ctx)
    val icon = ImageView(ctx)
    val name = TextView(ctx)
    private val state = TextView(ctx)
    private val words = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
    /** All of the head but the icon and the name, which fly by themselves. */
    val rest: List<View> get() = listOf(bar, back, state)
    var hasHead = false; private set
    /** The head is a bar from the start (a page that is all about its end, like the log). */
    var small = false
    private var safe = Rect()
    /** On its way out: taps are for the other page. */
    var left = false
    override fun dispatchTouchEvent(e: android.view.MotionEvent) = !left && super.dispatchTouchEvent(e)

    private fun dp(v: Float) = Math.round(v * resources.displayMetrics.density)

    init {
        clipChildren = false   // the name flies out of the head's own box
        addView(sky, LayoutParams(-1, -1))
        scroll.apply {
            isVerticalScrollBarEnabled = false; clipToPadding = false
            isFocusableInTouchMode = true; descendantFocusability = FOCUS_BEFORE_DESCENDANTS   // no field grabs the keyboard by itself
            addView(column)
        }
        addView(scroll, LayoutParams(-1, -1))
        addView(bar)
        back.setImageDrawable(LineIcon(LineIcon.Kind.CHEVRON, Style.TEXT)); back.rotation = 180f
        dp(12f).let { back.setPadding(it, it, it, it) }
        back.background = Style.button(Color.TRANSPARENT, dp(24f).toFloat()); back.contentDescription = "Back"
        addView(back, LayoutParams(dp(48f), dp(48f)))
        icon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(icon, LayoutParams(dp(34f), dp(34f)))
        name.apply { typeface = Ui.MEDIUM; setTextColor(Style.TEXT); maxLines = 1; includeFontPadding = false; isAccessibilityHeading = true }
        state.apply { textSize = 14f; setTextColor(Style.SOFT); setPadding(0, dp(3f), 0, 0) }
        words.addView(name, LinearLayout.LayoutParams(-2, -2)); words.addView(state)
        addView(words, LayoutParams(-1, -2))
        listOf(bar, back, icon, words).forEach { it.visibility = GONE }
        setSky(null)
    }

    /** null = plain dark (Home brings its own scene). */
    fun setSky(d: SkyDrawable?) { sky.background = d ?: Style.BG.toDrawable() }

    /** The page's head; called again at every redraw, it only changes what changed. */
    fun head(title: String, kind: LineIcon.Kind?, line: String?, onBack: (() -> Unit)?) {
        hasHead = true
        bar.visibility = VISIBLE; words.visibility = VISIBLE
        back.visibility = if (onBack == null) INVISIBLE else VISIBLE
        back.setOnClickListener { onBack?.invoke() }
        if ((icon.drawable as? LineIcon)?.kind != kind) icon.setImageDrawable(kind?.let { LineIcon(it, Style.TEXT) })
        icon.visibility = if (kind == null) GONE else VISIBLE
        if (name.text.toString() != title) name.text = title
        state.visibility = if (line.isNullOrBlank()) GONE else VISIBLE
        if (!line.isNullOrBlank()) Motion.swapText(state, line)   // sets it at once the first time
        margins(safe)
    }

    /** What the clock, the camera and the buttons at the bottom take ([r]). */
    fun margins(r: Rect) {
        safe = r
        fun at(v: View, l: Float, t: Float, end: Float = 0f) {
            val p = v.layoutParams as LayoutParams
            p.setMargins(r.left + dp(l), r.top + dp(t), r.right + dp(end), 0); v.layoutParams = p
        }
        at(back, 8f, 8f)
        at(icon, 24f, 58f)
        at(words, if (icon.isVisible) 72f else 24f, 58f, 16f)
        val shade = !hasHead && r.top > 0
        if (shade) bar.visibility = VISIBLE
        bar.layoutParams = LayoutParams(-1, r.top + dp(if (hasHead) BAR else 14f))
        bar.background = if (shade) GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Style.BG and 0xFFFFFF, Style.BG and 0xFFFFFF or 0xD9000000.toInt(), Style.BG))
            else BarDrawable(Daylight.mix(Style.BG, Daylight.mix(Outside.light()[Tint.SKY_TOP], Outside.INK, 0.55f), 0.22f))
        if (!hasHead) pad(r.top + dp(16f))   // now already: what is built next to the clock asks for it
        requestLayout()
    }

    private fun pad(top: Int) {
        val l = safe.left + dp(16f); val r = safe.right + dp(16f); val b = safe.bottom + dp(40f)
        if (column.paddingTop == top && column.paddingBottom == b && column.paddingLeft == l && column.paddingRight == r) return
        column.setPadding(l, top, r, b)
        com.daand.drivemusic.ui.pages.PageKit.fitBleeds(column)
    }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        var top = safe.top + dp(16f)
        if (hasHead) {
            // The name always fits on one line, however large the letters are.
            val room = w - (words.layoutParams as LayoutParams).run { leftMargin + rightMargin }
            val base = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 31f, resources.displayMetrics)
            name.setTextSize(TypedValue.COMPLEX_UNIT_PX, base)
            val need = name.paint.measureText(name.text.toString()) + 2
            if (need > room) name.setTextSize(TypedValue.COMPLEX_UNIT_PX, base * room / need)
            words.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
            top = if (small) safe.top + dp(BAR + 4f) else safe.top + dp(58f + 18f) + words.measuredHeight
        }
        pad(top)
        super.onMeasure(ws, hs)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); place() }

    /** Where the icon or the name is: its left, its middle, and how large next to its own size. */
    class Spot(val x: Float, val y: Float, val scale: Float) {
        fun to(o: Spot, f: Float) = Spot(x + (o.x - x) * f, y + (o.y - y) * f, scale + (o.scale - scale) * f)
    }
    /** On its way between a row on another page and the head: the row's spots and how far it is (1 = in the head). */
    class Flight(val icon: Spot, val name: Spot, var f: Float)
    var flight: Flight? = null
        set(v) { field = v; place() }

    /** 0 = the page's head, 1 = the bar. */
    private fun shrunk() = if (small) 1f else (scroll.scrollY / dp(72f).toFloat()).coerceIn(0f, 1f)

    /** The search or a section goes to just under the bar. */
    fun under(v: View) = maxOf(0, v.top - safe.top - dp(if (hasHead) BAR else 8f) - dp(6f))

    fun place() {
        val s = shrunk()
        bar.alpha = s; bar.isClickable = hasHead && s > 0.5f   // what is under the bar can't be tapped through it
        if (!hasHead) return
        val nameX = (words.left + name.left).toFloat(); val nameY = words.top + name.top + name.height / 2f
        val iconY = words.top + words.height / 2f
        val barX = safe.left + dp(64f).toFloat(); val barY = safe.top + dp(BAR / 2).toFloat()
        val size = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 20f, resources.displayMetrics) / name.textSize
        var n = Spot(nameX, nameY, 1f).to(Spot(barX, barY, minOf(1f, size)), s)
        var i = Spot(icon.left.toFloat(), iconY, 1f).to(Spot(barX, barY, 0.6f), s)
        var seen = (1 - s * 1.8f).coerceAtLeast(0f)
        flight?.let { n = it.name.to(n, it.f); i = it.icon.to(i, it.f); seen = 1f + (seen - 1f) * it.f }
        fun put(v: View, at: Spot, baseX: Float, baseY: Float) {
            v.pivotX = 0f; v.pivotY = v.height / 2f; v.scaleX = at.scale; v.scaleY = at.scale; v.translationX = at.x - baseX; v.translationY = at.y - baseY
        }
        put(name, n, nameX, nameY); put(icon, i, icon.left.toFloat(), icon.top + icon.height / 2f)
        icon.alpha = seen
        state.translationY = -s * dp(34f)
        state.transitionAlpha = (1 - s * 2).coerceAtLeast(0f)   // its alpha belongs to coming in and to another line
    }

    private class BarDrawable(private val color: Int) : android.graphics.drawable.Drawable() {
        private val p = android.graphics.Paint()
        override fun draw(c: android.graphics.Canvas) {
            p.color = color; c.drawRect(bounds, p)
            p.color = Style.HAIRLINE; c.drawRect(bounds.left.toFloat(), bounds.bottom - 2f, bounds.right.toFloat(), bounds.bottom.toFloat(), p)
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(f: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
    }

    private companion object { const val BAR = 64f }
}
