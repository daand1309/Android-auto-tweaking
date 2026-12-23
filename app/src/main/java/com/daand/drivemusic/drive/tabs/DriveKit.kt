package com.daand.drivemusic.drive.tabs

import android.app.Activity
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*

/** True when the adapter is on - or the demo drive is running (it plays the car). */
internal val Prefs.obdOn get() = obdEnabled || com.daand.drivemusic.drive.DemoDrive.active

/** One row of a pop-up panel (see [GoTab.showSheet]). */
internal class SheetItem(val icon: LineIcon.Kind?, val title: String, val sub: String, val onClick: (() -> Unit)?)

/** Shrinks the text until it fits the button - whole words only, never "Welco/me". */
internal fun TextView.fitText(minSp: Int, maxSp: Int, lines: Int) {
    maxLines = lines
    breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
    hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
    setAutoSizeTextTypeUniformWithConfiguration(minSp, maxSp, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
}

/** The rows of a tab come in one after another when you tap it, their icons drawing themselves; a tab filled again halfway goes on with it. */
internal class Rise(private val list: LinearLayout) {
    init { list.clipChildren = false; list.clipToPadding = false }   // a tile starts below its row
    private var at = -Motion.ENTER_MS
    fun start() { at = android.os.SystemClock.uptimeMillis(); goOn() }
    fun goOn() {
        val gone = android.os.SystemClock.uptimeMillis() - at
        if (gone < Motion.ENTER_MS) for (i in 0 until list.childCount) (list.getChildAt(i) as? android.view.ViewGroup)?.let { it.clipChildren = false; Motion.enter(it, gone - i * 70) }
    }
}

/** The small layout helpers every Drive Mode tab shares (sizes, weighted rows, the big tiles). */
internal class DriveKit(private val ctx: Activity) {
    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /** Wide screen (landscape phone / car mount): side-by-side layouts instead of stacked ones. */
    val wide get() = ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    /** Upright with little room across for the words: a narrow phone, or large text. */
    val tight get() = !wide && ctx.resources.configuration.run { screenWidthDp / fontScale } < 360f

    /** Vertical child: full width, weighted height (0 so the weight controls it). */
    fun vLp(weight: Float = 0f, height: Int = LinearLayout.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, if (weight > 0) 0 else height, weight).apply {
            val m = dp(6); setMargins(m, m, m, m)
        }

    /** Horizontal child: weighted width (0 so the weight controls it), full row height. */
    fun hLp(weight: Float) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply {
            val m = dp(6); setMargins(m, m, m, m)
        }

    /** One big row: icon, title, a smaller line under it. No [onClick] = just information. */
    fun goRow(icon: LineIcon.Kind?, title: String, sub: String, accent: Int? = null, titleLines: Int = 1, onClick: (() -> Unit)?) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(10), dp(18), dp(10))
        background = if (onClick != null) Style.button(Style.GLASS, dp(Style.R_BIG).toFloat()) else Style.rounded(Style.GLASS, dp(Style.R_BIG).toFloat())
        // The line icon in a fixed column (blank when there is none), so the titles line up.
        addView(android.widget.FrameLayout(ctx).apply {
            if (icon != null) addView(Ui.icon(ctx, icon, if (wide) 32 else 40, Style.TEXT),
                android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(if (wide) 46 else 56), -2))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = title; setTextColor(accent ?: Style.TEXT); typeface = Ui.MEDIUM
                textSize = if (wide) 18f else if (titleLines > 1) 19f else 21f; maxLines = titleLines; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (sub.isNotBlank()) addView(TextView(ctx).apply {
                text = sub; setTextColor(Style.SOFT); textSize = if (wide) 13f else 15f; maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END; fontFeatureSettings = Style.TABULAR
            })
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
        if (onClick != null) { setOnClickListener { onClick() }; Feel.press(this, 0.98f) }
        contentDescription = "$title. $sub"
    }

    /** A big square-ish tile: icon, word, one or two small lines. No [onClick] = just information. */
    fun tile(icon: LineIcon.Kind?, label: String, sub: String, selected: Boolean = false, onClick: (() -> Unit)?) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), dp(8))
        val r = dp(Style.R_BIG).toFloat()
        background = when {
            selected -> android.graphics.drawable.GradientDrawable().apply { setColor(Style.GLASS); cornerRadius = r; setStroke(dp(3), Style.GREEN) }
            onClick != null -> Style.button(Style.GLASS, r)
            else -> Style.rounded(Style.GLASS, r)
        }
        if (icon != null) addView(Ui.icon(ctx, icon, if (wide) 32 else 40, Style.TEXT),
            LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6); gravity = Gravity.CENTER_HORIZONTAL })
        addView(TextView(ctx).apply {
            text = label; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; gravity = Gravity.CENTER
            maxLines = 2; textSize = if (wide) 17f else 21f; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT))
        if (sub.isNotBlank()) addView(TextView(ctx).apply {
            text = sub; setTextColor(if (selected) Style.GREEN else Style.SOFT); textSize = if (wide) 12f else 13f; gravity = Gravity.CENTER
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; fontFeatureSettings = Style.TABULAR
        })
        if (onClick != null) { setOnClickListener { onClick() }; Feel.press(this, 0.97f) }
        contentDescription = "$label. $sub"
    }
}
