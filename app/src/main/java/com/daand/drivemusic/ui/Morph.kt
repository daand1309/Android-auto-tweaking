package com.daand.drivemusic.ui

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.daand.drivemusic.LineIcon
import com.daand.drivemusic.Motion
import com.daand.drivemusic.R

/** A part of a page that goes on from where the [old] one was when the page is built again (a switch, a number, a frame). */
interface Keeps { fun take(old: View) }

/**
 * The pages build themselves again from the settings after every change. Morph makes that one movement: rows are known by
 * their key, what is new unfolds, what is gone folds away, and what stays goes on from where it was - also halfway.
 */
object Morph {
    fun key(v: View, k: String) = v.apply { setTag(R.id.row_key, k) }
    fun keyOf(v: View) = v.getTag(R.id.row_key) as? String ?: v.javaClass.simpleName

    /** By key; the second of the same name is another one. */
    private fun named(all: List<View>): Map<String, View> {
        val n = HashMap<String, Int>()
        return all.associateByTo(LinkedHashMap()) { v -> keyOf(v).let { k -> val i = n.merge(k, 1, Int::plus); "$k#$i" } }
    }

    fun parts(g: ViewGroup): List<View> = (0 until g.childCount).map { g.getChildAt(it) }

    /** [old] stood here before [into] was filled again. Without [fold] only the switches, numbers and frames go on. */
    fun run(old: List<View>, into: ViewGroup, fold: Boolean) {
        val was = named(old); val now = named(parts(into))
        for ((k, v) in now) {
            val o = was[k]
            if (o != null) carry(o, v, fold)
            if (!fold || into !is Stack) continue
            val to = into.part(v); val from = if (o == null) 0f else into.part(o)
            if (from != to) { into.part(v, from); into.fold(v, to > 0f) }
        }
        if (!fold || into !is Stack) return
        var at = 0
        for ((k, o) in was) {
            val same = now[k]
            if (same != null) { at = into.indexOfChild(same) + 1; continue }
            if (o.parent != null) continue
            Motion.slot(o, R.id.motion_enter, null); o.translationY = 0f
            o.setTag(R.id.leaving, true)
            into.addView(o, minOf(at++, into.childCount), o.layoutParams)
            into.fold(o, false) { into.removeView(o) }
        }
    }

    /** A line icon halfway drawing itself, or halfway from dim to bright, goes on. */
    private fun icon(o: ImageView, v: ImageView) {
        if (o.rotation != v.rotation) {   // an arrow turning
            val to = v.rotation; v.rotation = o.rotation; Motion.turn(v, to)
        }
        val was = o.drawable as? LineIcon ?: return; val now = v.drawable as? LineIcon ?: return
        if (was.drawn < 1f) { val from = was.drawn; Motion.slot(v, R.id.motion_draw, Motion.play(400, update = { now.drawn = from + (1 - from) * it })) }
        if (o.alpha != v.alpha) { val to = v.alpha; v.alpha = o.alpha; Motion.fadeTo(v, to) }
    }

    private fun carry(o: View, v: View, fold: Boolean) {
        when {
            v is ImageView && o is ImageView -> icon(o, v)
            v is Keeps -> if (o.javaClass == v.javaClass) v.take(o)
            v is Stack && o is Stack -> {
                val children = parts(o)
                // Only a row that is gone is taken out of the old card, to fold away in the new one.
                val stays = named(parts(v)).keys
                named(children).forEach { (k, c) -> if (fold && k !in stays) o.removeView(c) }
                run(children, v, fold)
            }
            v is ViewGroup && o is ViewGroup -> parts(v).zip(parts(o)).forEach { (n, was) -> if (n.javaClass == was.javaClass) carry(was, n, fold) }
        }
    }
}
