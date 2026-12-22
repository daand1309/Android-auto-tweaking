package com.daand.drivemusic

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.View
import android.widget.ImageView
import android.widget.Switch
import android.widget.TextView

/**
 * The app's one look (the calm style of a car maker's app), in one place so every screen matches:
 *
 * - Icons: [LineIcon] only - thin white/grey lines - never emoji.
 * - Text: titles in medium weight ([MEDIUM]), never bold; secondary text in [Style.TEXT2].
 * - Colour: the theme colour ([Style.PRIMARY]) only for "on" and "selected" (switches, the chosen item,
 *   progress, the score ring). Buttons and links are neutral: the main action light ([main]), others dark
 *   grey ([secondary]); "Change" / "Use" style links white ([link]). Green / amber / red only for status.
 * - Shapes: cards [Style.SURFACE] with [Style.R_CARD] corners; no outlines.
 */
object Ui {
    /** Hanken Grotesk (res/font, one file with every weight; its digits are all the same width). The phone's own until [load]. */
    var MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); private set
    var LIGHT: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); private set

    /** Once, at the app's start. */
    fun load(c: Context) = quietly("the font") {
        fun weight(w: Int): Typeface = Typeface.CustomFallbackBuilder(android.graphics.fonts.FontFamily.Builder(
            android.graphics.fonts.Font.Builder(c.resources, R.font.hanken_grotesk).setFontVariationSettings("'wght' $w").build()).build())
            .setSystemFallback("sans-serif").build()
        MEDIUM = weight(560); LIGHT = weight(300)
    }
    /** The main action's fill: near-white, with dark text on it. */
    const val MAIN_BG = 0xFFE9E9EB.toInt()
    /** Text for a "delete / clear" kind of action: a soft red, on a dark button. */
    const val DANGER_TEXT = 0xFFFF6B61.toInt()
    /** Thumb of a switch that is off. */
    private const val THUMB_OFF = 0xFFB4B5B8.toInt()

    private fun dp(c: Context, v: Float) = (v * c.resources.displayMetrics.density)

    /** A line icon as a view: [sizeDp] square, in [color] (default the grey of secondary text). */
    fun icon(c: Context, kind: LineIcon.Kind, sizeDp: Int = 24, color: Int = Style.TEXT2): ImageView = ImageView(c).apply {
        setImageDrawable(LineIcon(kind, color))
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        minimumWidth = dp(c, sizeDp.toFloat()).toInt(); minimumHeight = minimumWidth
    }

    /** The page's one main action: near-white, dark medium text, rounded. */
    fun main(v: TextView) {
        v.background = Style.button(MAIN_BG, dp(v.context, Style.R_CARD.toFloat()))
        v.setTextColor(Style.ON_BRIGHT); v.typeface = MEDIUM; v.isAllCaps = false; v.stateListAnimator = null
    }

    /** Any other button: dark grey, white medium text. */
    fun secondary(v: TextView) {
        v.background = Style.button(Style.SURFACE2, dp(v.context, Style.R_CARD.toFloat()))
        v.setTextColor(Style.TEXT); v.typeface = MEDIUM; v.isAllCaps = false; v.stateListAnimator = null
    }

    /** A delete / clear / stop kind of button: dark grey with soft red text (red fill is for real alarms only). */
    fun danger(v: TextView) {
        secondary(v); v.setTextColor(DANGER_TEXT)
    }

    /** A small text action at the end of a row ("Change", "Use", "Set"): white, medium. */
    fun link(v: TextView) { v.setTextColor(Style.TEXT); v.typeface = MEDIUM }

    /** A switch in the theme: white thumb on the theme colour when on, grey on dark grey when off. Follows its state by itself. */
    fun switch(sw: Switch) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        sw.thumbTintList = ColorStateList(states, intArrayOf(0xFFFFFFFF.toInt(), THUMB_OFF))
        sw.trackTintList = ColorStateList(states, intArrayOf(Style.PRIMARY, Style.SURFACE2))
        sw.trackTintMode = android.graphics.PorterDuff.Mode.SRC
    }

    /** A page or section title: medium weight, white. */
    fun title(v: TextView, sp: Float = 22f) { v.textSize = sp; v.typeface = MEDIUM; v.setTextColor(Style.TEXT) }
}
