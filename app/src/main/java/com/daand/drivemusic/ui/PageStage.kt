package com.daand.drivemusic.ui

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.daand.drivemusic.Motion
import com.daand.drivemusic.R
import com.daand.drivemusic.Style

/** Where the pages stand: the one you are on and, while you go from one to the other, both. */
class PageStage(ctx: Context) : FrameLayout(ctx) {
    lateinit var page: PageView; private set
    private var leaving: PageView? = null
    private val moves = ArrayList<Motion.Handle>()
    private var safe = Rect()
    private var enteredAt = -Motion.ENTER_MS
    /** How long ago this page began to come in; null once it has. */
    private val entering: Long? get() = (SystemClock.uptimeMillis() - enteredAt).takeIf { it < Motion.ENTER_MS }
    val moving: Boolean get() = leaving != null
    var onScroll: () -> Unit = {}

    init { setBackgroundColor(Style.BG) }

    /** The clock, the camera, the bottom bar, the keyboard: what every page has to leave free. */
    fun margins(r: Rect) { safe = r; if (::page.isInitialized) page.margins(r) }

    /** A new, still empty page on top of (or, going back, under) the one that was here. */
    fun next(under: Boolean = false): PageView {
        settle()
        leaving = (if (::page.isInitialized) page else null)?.also { it.left = true; it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        page = PageView(context).apply { margins(safe); scroll.setOnScrollChangeListener { _, _, _, _, _ -> onScroll() } }
        addView(page, if (under) 0 else childCount, LayoutParams(-1, -1))
        return page
    }

    /** Lays the new page out now, so it can be scrolled and measured before it moves; false = the screen itself has no size yet. */
    fun ready(): Boolean {
        if (width == 0 || height == 0) return false
        page.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        page.layout(0, 0, width, height)
        return true
    }

    private fun play(ms: Long, delay: Long = 0, update: (Float) -> Unit) { if (Motion.enabled) update(0f); moves += Motion.play(ms, delay, Motion.OUT, update) }
    private fun done(ms: Long) { moves += Motion.play(ms, update = {}, end = { gone() }) }
    private fun gone() { leaving?.let { removeView(it) }; leaving = null; moves.clear() }

    /** What still moves between two pages is there at once. */
    fun settle() { moves.toList().forEach { it.finish() }; gone() }

    private fun enter() { enteredAt = SystemClock.uptimeMillis(); Motion.enter(page.column) }
    /** The page was built again: if it was still coming in, it goes on doing that. */
    fun goOn() { entering?.let { Motion.enter(page.column, it) } }

    /** The page comes in over the old one, its icon and name out of the row [from] that was tapped. */
    fun open(from: Row?) {
        val new = page; val old = leaving
        enter()
        if (old == null) return
        val row = from?.spots(this)?.takeIf { new.hasHead }
        if (row != null) {
            from.icon.alpha = 0f; from.name.alpha = 0f
            new.flight = PageView.Flight(row.first, scaled(row.second, from.name, new), 0f)
            play(460) { f -> new.flight = if (f < 1f) new.flight?.apply { this.f = f } else null; if (f < 1f) new.place() }
        } else { play(260) { new.name.alpha = it }; Motion.drawIn(new.icon) }
        play(260) { new.sky.alpha = it; new.scroll.alpha = it }
        play(400, 200) { new.rest.drop(1).forEach { v -> v.alpha = it } }
        play(420) { f -> (1 - 0.06f * f).let { old.scaleX = it; old.scaleY = it } }
        done(480)
    }

    /** Back: the page slides off, its icon and name go back into the row [to] they came from. */
    fun back(to: Row?) {
        val new = page; val old = leaving ?: return
        val row = to?.spots(this)?.takeIf { old.hasHead }
        if (row != null) {
            to.icon.alpha = 0f; to.name.alpha = 0f
            old.flight = PageView.Flight(row.first, scaled(row.second, to.name, old), 1f)
            play(420) { f -> old.flight?.f = 1 - f; old.place(); if (f >= 1f) { to.icon.alpha = 1f; to.name.alpha = 1f } }
        }
        val away = listOf(old.sky, old.scroll) + old.rest + if (row == null) listOf(old.icon, old.name) else emptyList()
        val was = away.map { it.alpha }
        play(300) { f -> away.forEachIndexed { i, v -> v.alpha = was[i] * (1 - f); if (v !== old.icon && v !== old.name) v.translationX = 0.18f * width * f } }
        play(420) { f -> (0.94f + 0.06f * f).let { new.scaleX = it; new.scaleY = it } }
        done(440)
    }

    /** The same page in other colours melts over the old one. */
    fun melt() {
        val new = page
        play(700) { new.alpha = it }
        done(710)
    }

    private fun scaled(s: PageView.Spot, row: TextView, p: PageView) = PageView.Spot(s.x, s.y, row.textSize / p.name.textSize)

    /** A row that opens a page: what flies out of it, and by which [key] it is found again. */
    class Row(val view: View, val icon: View, val name: TextView, val key: String) {
        /** Where its icon and name are on [stage]; null when they can't be seen. */
        internal fun spots(stage: PageStage): Pair<PageView.Spot, PageView.Spot>? {
            if (!view.isAttachedToWindow && view.parent == null) return null
            fun spot(v: View): Rect? = runCatching { Rect(0, 0, v.width, v.height).also { stage.offsetDescendantRectToMyCoords(v, it) } }.getOrNull()
            val i = spot(icon) ?: return null; val n = spot(name) ?: return null
            if (n.isEmpty || n.centerY() < stage.safe.top || n.centerY() > stage.height) return null
            return PageView.Spot(i.left.toFloat(), i.exactCenterY(), i.width() / (34 * stage.resources.displayMetrics.density)) to
                PageView.Spot(n.left.toFloat(), n.exactCenterY(), 1f)
        }
    }
}
