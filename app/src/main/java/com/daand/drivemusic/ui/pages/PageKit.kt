package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*
import com.daand.drivemusic.ui.Choices
import com.daand.drivemusic.ui.Morph
import com.daand.drivemusic.ui.OnOff
import com.daand.drivemusic.ui.PageStage
import com.daand.drivemusic.ui.Roll
import com.daand.drivemusic.ui.Spinner
import com.daand.drivemusic.ui.Stack

/** What the builders below need to know of the screen they build for. */
interface KitHost {
    val activity: Activity
    val prefs: Prefs
    /** The column the current page is built into. */
    val root: LinearLayout
    /** The section card the next row goes into (shared, so a helper called from another page continues the same card). */
    var group: Stack?
    /** The explanations that are open, by the name of their row. */
    val open: MutableSet<String>
    /** The rows that open another page, by name: their icon and name fly to its head and come back to them. */
    val rows: MutableMap<String, PageStage.Row>
    /** The one of [rows] being tapped. */
    var tapped: PageStage.Row?
    /** Draw the current page again. */
    fun refresh()
}

/** The building blocks every page of the menus shares: headings, cards of glass, rows, buttons, steppers. See docs/DESIGN.md. */
@SuppressLint("SetTextI18n")
open class PageKit(open val host: KitHost) {
    val ctx: Activity get() = host.activity
    val prefs: Prefs get() = host.prefs
    /** Where the builders put what they make: the page, or for a moment a part of it ([into]). */
    val root: LinearLayout get() = part ?: host.root
    private var part: LinearLayout? = null
    protected fun into(v: LinearLayout, build: () -> Unit) { part = v; group = null; build(); group = null; part = null }

    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /** Large letters on a narrow screen: what stands at a row's end goes under its words. */
    private val cramped get() = ctx.resources.configuration.run { fontScale > 1.2f && screenWidthDp < 480 }

    /** A section heading; the rows after it go into a new card. */
    fun header(s: String) = add(TextView(ctx).apply {
        // Quiet, in sentence case, like a car maker's app (no shouting capitals).
        text = s.replaceFirstChar { it.uppercase() }; textSize = 15f; typeface = Ui.MEDIUM
        setTextColor(Style.SOFT); isAccessibilityHeading = true
        setPadding(dp(6), dp(22), 0, dp(8)); Morph.key(this, "heading $s")
    })

    /** The section card rows are going into: a new one starts after a heading or any other view. */
    var group: Stack?
        get() = host.group
        set(v) { host.group = v }

    fun openGroup(): Stack? = group?.takeIf { root.childCount > 0 && root.getChildAt(root.childCount - 1) === it }

    /** The rows a switch folds away under itself, while they are being made ([switch]). */
    private var folding: MutableList<View>? = null

    /** Adds a row to the current section card. */
    fun addRow(v: View) {
        val g = openGroup() ?: card().also { group = it }
        folding?.let { it += v; v.setTag(R.id.no_line, true) }
        g.addView(v, LinearLayout.LayoutParams(-1, -2))
    }

    /** A new card of glass under what is there already. */
    private fun card() = Stack(ctx, lines = true).apply {
        background = Style.glass(dp(Style.R_GLASS).toFloat()); clipToOutline = true; lineFrom = dp(16)
        Morph.key(this, "card after " + (if (root.childCount > 0) Morph.keyOf(root.getChildAt(root.childCount - 1)) else ""))
        root.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }

    /** A view that stands on its own (a warning, a big button): closes the current card. */
    fun addCard(v: View) = add(v)
    private fun add(v: View) { if (folding != null) addRow(v) else { group = null; root.addView(v) } }

    /** A view [h] px high up to the screen's edges, through the page's margins (the first on a page: up behind the clock too). */
    fun addBleed(v: View, h: Int) {
        v.tag = BLEED
        group = null; root.addView(v, LinearLayout.LayoutParams(-1, h)); fitBleeds(root)
    }

    private fun words(s: CharSequence, sp: Float, color: Int = Style.QUIET) = TextView(ctx).apply {
        text = s; textSize = sp; setTextColor(color); setLineSpacing(dp(2).toFloat(), 1f)
    }

    /** A small arrow: this opens something. */
    fun chevron(): View = Ui.icon(ctx, LineIcon.Kind.CHEVRON, 16).apply { alpha = 0.6f; layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(8) } }

    /**
     * One row of a card: its icon, its words, and what is at its end ([under] = below the words, where it needs the room).
     * [name] is also how the row is known when the page is built again, so what moves in it goes on.
     */
    fun line(name: String, sub: CharSequence? = null, icon: LineIcon.Kind? = null, end: View? = null, under: Boolean = false,
             lead: View? = icon?.let { Ui.icon(ctx, it, 26, Style.TEXT) }, color: Int = Style.TEXT, onClick: (() -> Unit)? = null) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(if (folding != null) 58 else 16), dp(11), dp(16), dp(11)); minimumHeight = dp(if (folding != null) 56 else 64)
        Morph.key(this, name)
        if (lead != null) addView(lead, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(16) })
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(words(name, 16f, color).apply { typeface = Ui.MEDIUM })
            if (!sub.isNullOrBlank()) addView(words(sub, 14f).apply { setPadding(0, dp(1), 0, 0) })
            if (under && end != null) addView(end, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (!under && end != null) addView(end)
        if (onClick != null) {
            background = Style.button(Color.TRANSPARENT, 0f); contentDescription = if (sub.isNullOrBlank()) name else "$name. $sub"
            setOnClickListener { onClick() }; Feel.press(this, 0.98f)
        }
    }

    /** Into the current card; the hairlines start after the icons, if the rows have them. */
    fun add(row: LinearLayout, icon: Boolean) { addRow(row); if (icon) openGroup()?.lineFrom = dp(58) }

    /**
     * Explanation text: the small print of a card, or on its own; long ones fold to their first sentence + "More ›" (tap to
     * read it all, tap again to fold). What explains a switch belongs to that switch ([switch]'s help).
     */
    fun text(s: String) {
        val inCard = openGroup() != null
        val short = if (folds) TextFold.short(s) else null
        val key = "text " + s.take(24)
        fun shown(all: Boolean): CharSequence {
            if (short == null) return s
            val tail = if (all) "  Less ‹" else "  More ›"
            return android.text.SpannableStringBuilder(if (all) s else short).append(tail).apply {
                setSpan(android.text.style.ForegroundColorSpan(Style.TEXT), length - tail.length, length, 0)
                setSpan(android.text.style.TypefaceSpan(Ui.MEDIUM), length - tail.length, length, 0)
            }
        }
        val tv = words(shown(key in host.open), 14f).apply {
            Morph.key(this, key)
            if (inCard) setPadding(dp(16), dp(10), dp(16), dp(13)) else setPadding(dp(6), dp(8), dp(6), dp(8))
            if (short != null) {
                minHeight = dp(48)
                setOnClickListener {
                    val all = host.open.add(key); if (!all) host.open.remove(key)
                    val was = height
                    text = shown(all)
                    // The words are there at once; the room for them opens or closes around them.
                    (parent as? Stack)?.room(this, was)
                }
            }
        }
        if (inCard) addRow(tv) else add(tv)
    }

    /** Long texts fold to their first sentence (not on a page that is there to be read). */
    protected open val folds get() = true

    /**
     * The page's main action ([accent]) is a big button of its own, with an arc going round while it is [busy]; any other
     * button is a row in the current card, in soft red when it throws something away ([danger]).
     */
    fun button(label: String, accent: Boolean = false, danger: Boolean = false, enabled: Boolean = true, icon: LineIcon.Kind? = null,
               sub: String? = null, busy: Boolean = false, onClick: () -> Unit) {
        if (!accent) {
            val red = if (danger) Ui.DANGER_TEXT else Style.TEXT
            add(line(label, sub, icon, if (danger) null else chevron(), lead = icon?.let { Ui.icon(ctx, it, 26, red) }, color = red) { if (enabled) onClick() }.apply { isEnabled = enabled; if (!enabled) alpha = 0.55f }, icon != null)
            return
        }
        val b = Button(ctx).apply {
            text = label; textSize = 17f
            isEnabled = enabled; if (!enabled && !busy) alpha = 0.55f
            Ui.main(this); background = Style.button(Ui.MAIN_BG, dp(Style.R_BIG).toFloat())
            minHeight = dp(60); setPadding(dp(18), dp(14), dp(18), dp(14))
            setOnClickListener { onClick() }
            Feel.press(this, 0.97f)
        }
        add(android.widget.FrameLayout(ctx).apply {
            Morph.key(this, "main button")
            addView(b, -1, -2)
            if (busy) addView(Spinner(ctx, Style.ON_BRIGHT), android.widget.FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER_VERTICAL or Gravity.START).apply { marginStart = dp(20) })
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); bottomMargin = dp(8) }
        })
    }

    fun row(vararg views: View) = add(LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, dp(4))
        views.forEach { addView(it) }
    })

    /** A value you nudge up or down: its name, and at the end − value +. The number rolls. */
    fun stepper(label: String, value: String, minus: () -> Unit, plus: () -> Unit, icon: LineIcon.Kind? = null) {
        fun round(kind: LineIcon.Kind, desc: String, act: () -> Unit) = Ui.icon(ctx, kind, 18, Style.TEXT).apply {
            background = Style.button(0x1CFFFFFF, dp(24).toFloat())
            setPadding(dp(15), dp(15), dp(15), dp(15)); layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            isClickable = true; contentDescription = "$desc $label"
            setOnClickListener { act(); host.refresh() }
            Feel.press(this, 0.9f)
        }
        val narrow = ctx.resources.configuration.run { screenWidthDp / fontScale < 350 }   // beside it the name would break in the middle of a word
        val end = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(if (narrow) 0 else 10), 0, 0, 0)
            addView(round(LineIcon.Kind.MINUS, "Less", minus))
            addView(Roll(ctx).apply {
                text = value; textSize = 18f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT); gravity = Gravity.CENTER
                minWidth = dp(56); setPadding(dp(6), dp(4), dp(6), dp(4))
            })
            addView(round(LineIcon.Kind.PLUS, "More", plus))
        }
        add(line(label, icon = icon, end = end, under = narrow).apply { setPadding(paddingLeft, dp(8), dp(12), dp(8)) }, icon != null)
    }

    /** One step of the setup: a tick once it's done, otherwise what to do about it. */
    fun check(label: String, help: String, ok: Boolean, action: String, onClick: () -> Unit) {
        val lead = Ui.icon(ctx, if (ok) LineIcon.Kind.CHECK else LineIcon.Kind.WARN, 26, if (ok) 0xFF0D2916.toInt() else Style.ON_BRIGHT).apply {
            dp(5).let { setPadding(it, it, it, it) }
            background = Style.rounded(if (ok) Style.GREEN else Style.AMBER, dp(13).toFloat())
        }
        // The fix button sits under the text, so the title gets the full width.
        val fix = if (ok) null else Button(ctx).apply { text = action; textSize = 15f; small(this); setOnClickListener { onClick() } }
        add(line(label, help, end = fix, under = true, lead = lead).apply { gravity = Gravity.TOP; setPadding(paddingLeft, dp(14), dp(16), dp(14)) }, true)
    }

    /** A button inside a card or a sheet. */
    fun small(b: Button) {
        Ui.secondary(b); b.background = Style.button(0x24FFFFFF, dp(16).toFloat())
        b.minHeight = dp(48); b.minimumHeight = dp(48); b.setPadding(dp(18), dp(10), dp(18), dp(10)); Feel.press(b)
    }

    /**
     * On or off. Its [help] and what [more] adds are folded under it: they open when you switch it on or tap its name. What
     * depends on it and has to be seen comes after it as rows of its own.
     */
    fun switch(label: String, value: Boolean, icon: LineIcon.Kind? = null, help: String? = null, more: (() -> Unit)? = null, onChange: (Boolean) -> Unit) {
        val sw = OnOff(ctx, value).apply { contentDescription = label; isClickable = true }
        val row = line(label, icon = icon, end = sw).apply { setPadding(paddingLeft, dp(4), dp(12), dp(4)); isClickable = true; background = Style.button(Color.TRANSPARENT, 0f) }
        val pic = row.getChildAt(0) as? ImageView
        pic?.alpha = if (value) 1f else DIM
        add(row, icon != null)
        val card = openGroup()!!
        val under = mutableListOf<View>()
        folding = under
        if (help != null) addRow(words(help, 14f).apply { setPadding(dp(if (icon != null) 58 else 16), 0, dp(20), dp(14)); Morph.key(this, "help $label") })
        more?.invoke()
        folding = null
        val opened = label in host.open
        under.forEach { card.part(it, if (opened) 1f else 0f) }
        val arrow = chevron().apply { rotation = if (opened) 270f else 90f }   // there is more under this row
        if (under.isNotEmpty()) row.addView(arrow, row.childCount - 1)
        fun show(open: Boolean) {
            if (open) host.open += label else host.open -= label
            under.forEach { card.fold(it, open) }
            Motion.turn(arrow, if (open) 270f else 90f)
        }
        fun flip() {
            val v = !sw.on
            sw.set(v); Feel.tick(sw)
            pic?.let { Motion.fadeTo(it, if (v) 1f else DIM); if (v) Motion.drawIn(it, durationMs = 520) }
            if (under.isNotEmpty()) show(v)
            onChange(v); DriveLog.log("Setting changed: $label = $v")
        }
        sw.setOnClickListener { flip() }
        row.setOnClickListener { if (under.isEmpty()) flip() else show(label !in host.open) }
        if (under.isNotEmpty()) row.contentDescription = "$label, explanation"
        else row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO   // the switch itself says it all
    }

    /** Opens another page or question. */
    fun navRow(title: String, subtitle: String, icon: LineIcon.Kind, key: String = title, color: Int = Style.TEXT, dot: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
        val end = if (!dot) chevron() else LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(View(ctx).apply { background = Style.rounded(Style.AMBER, dp(4).toFloat()) }, LinearLayout.LayoutParams(dp(8), dp(8)))
            addView(chevron())
        }
        val r = line(title, subtitle, icon, end, lead = Ui.icon(ctx, icon, 26, color), onClick = {})
        // Its icon and its name fly to the head of the page it opens, and back into it.
        val row = PageStage.Row(r, r.getChildAt(0), (r.getChildAt(1) as LinearLayout).getChildAt(0) as TextView, key)
        host.rows[key] = row
        r.setOnClickListener { host.tapped = row; onClick(); host.tapped = null }
        if (!enabled) { r.isEnabled = false; r.alpha = 0.5f }
        add(r, true)
    }

    /** Half-width button. */
    fun quickBtn(label: String, onClick: () -> Unit) = Button(ctx).apply {
        text = label; textSize = 15f; small(this)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(6), dp(6), 0) }
        setOnClickListener { onClick() }
    }

    /** What something is set to: its name, the value at the end (or under it, when that is long), and what a tap does. */
    fun setting(name: String, value: String, action: String = "Change", icon: LineIcon.Kind? = null, onClick: () -> Unit) {
        val word = action.takeIf { it !in CHANGES }?.let { words(it, 14f, Style.TEXT).apply { typeface = Ui.MEDIUM; setPadding(dp(12), dp(8), 0, dp(8)) } }
        add(valued(name, value, icon, word ?: chevron(), onClick).apply { contentDescription = (if (value.isEmpty()) name else "$name: $value") + ". $action" }, icon != null)
    }

    /** A name and what it is now. */
    fun statRow(label: String, value: String, icon: LineIcon.Kind? = null) = add(valued(label, value, icon, null, null), icon != null)

    private fun valued(name: String, value: String, icon: LineIcon.Kind?, end: View?, onClick: (() -> Unit)?): LinearLayout {
        val long = value.length > 20 || name.length + value.length > 30 || '\n' in value || cramped
        if (long || value.isEmpty()) return line(name, value, icon, end, onClick = onClick)
        return line(name, null, icon, LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Roll(ctx).apply { text = value; textSize = 16f; typeface = Ui.MEDIUM; setTextColor(Style.SOFT); setPadding(dp(12), dp(4), 0, dp(4)) })
            end?.let { addView(it) }
        }, onClick = onClick)
    }

    /** A choice between [tiles], [columns] next to each other, with the frame round the one that's [chosen]. */
    fun choices(name: String, columns: Int, chosen: Int, tiles: List<View>) = add(Choices(ctx, if (cramped) 1 else columns, chosen).apply {
        Morph.key(this, name); tiles.forEach { addView(it) }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
    })

    /** One of [choices]: glass, with its name and what it is like. */
    fun tile(name: String, sub: String?, chosen: Boolean, icon: LineIcon.Kind? = null, onClick: () -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
        background = Style.glass(dp(Style.R_GLASS).toFloat(), press = true); clipToOutline = true
        setPadding(dp(14), dp(14), dp(12), dp(14)); minimumHeight = dp(92)
        if (icon != null) addView(Ui.icon(ctx, icon, 26, Style.TEXT), LinearLayout.LayoutParams(dp(26), dp(26)).apply { bottomMargin = dp(8) })
        addView(words(name, 16f, Style.TEXT).apply { typeface = Ui.MEDIUM })
        if (sub != null) addView(words(sub, 14f).apply { setPadding(0, dp(2), 0, 0) })
        contentDescription = name + (if (sub != null) ". $sub" else "") + if (chosen) ". In use" else ""
        isSelected = chosen; setOnClickListener { onClick() }; Feel.press(this, 0.97f)
    }

    /**
     * An amber card for something that needs attention. With an [action] it carries the fix itself, so a
     * warning never sits there without a way out of it.
     */
    fun warnCard(msg: String, action: String? = null, onClick: (() -> Unit)? = null) = add(LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = Style.glass(dp(Style.R_GLASS).toFloat(), Style.WARN_BG)
        setPadding(dp(16), dp(14), dp(16), dp(14)); Morph.key(this, "warning " + msg.take(24))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        addView(LinearLayout(ctx).apply {
            addView(Ui.icon(ctx, LineIcon.Kind.WARN, 26, Style.AMBER), LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(16) })
            addView(words(msg, 15f, Style.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
        })
        if (action != null && onClick != null) addView(Button(ctx).apply {
            text = action; textSize = 15f; small(this); setTextColor(Style.ON_BRIGHT); background = Style.button(Style.AMBER, dp(16).toFloat())
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12); marginStart = dp(42) })
    })

    /** A numbered instruction: the step number in a bubble, the instruction beside it. */
    fun stepRow(n: Int, instruction: String) = add(LinearLayout(ctx).apply {
        setPadding(dp(16), dp(14), dp(16), dp(14)); Morph.key(this, "step $n")
        addView(TextView(ctx).apply {
            text = "$n"; textSize = 14f; typeface = Ui.MEDIUM; gravity = Gravity.CENTER; includeFontPadding = false
            setTextColor(Style.TEXT); background = Style.rounded(0x24FFFFFF, dp(13).toFloat())
        }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(16) })
        addView(words(instruction, 15f, Style.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
    }, true)

    /**
     * The live report as cards - one per group (Engine, Air & fuel, ...) with the label left and the value
     * right-aligned, instead of a wall of "Label: value" text. Lines that aren't "Label: value" stay text.
     */
    fun liveReport(report: String) {
        for (raw in report.lines()) {
            val line = raw.trimEnd()
            if (line.isBlank()) continue
            val colon = line.indexOf(": ")
            when {
                !line.startsWith(" ") -> header(line.trim())
                colon < 0 -> addRow(words(line.trim(), 15f, Style.TEXT).apply { setPadding(dp(16), dp(12), dp(16), dp(12)) })
                else -> statRow(line.substring(0, colon).trim(), line.substring(colon + 2).trim())
            }
        }
    }

    companion object {
        private const val BLEED = "bleed"
        /** Words in the first [addBleed] view that have to stay clear of the clock. */
        const val UNDER_CLOCK = "under the clock"
        /** The icon of something that's off. */
        private const val DIM = 0.45f
        /** Actions an arrow says as well. */
        private val CHANGES = setOf("Change", "Choose", "Set", "Wissel", "Paste", "")

        /** The page's margins changed (clock, camera hole, turned): the [addBleed] views reach through the new ones. */
        fun fitBleeds(root: LinearLayout) {
            for (i in 0 until root.childCount) root.getChildAt(i).takeIf { it.tag == BLEED }?.let { v ->
                v.layoutParams = (v.layoutParams as LinearLayout.LayoutParams).apply { setMargins(-root.paddingLeft, if (i == 0) -root.paddingTop else topMargin, -root.paddingRight, bottomMargin) }
                if (i == 0) v.findViewWithTag<View>(UNDER_CLOCK)?.let { it.setPadding(it.paddingLeft, root.paddingTop + (12 * v.resources.displayMetrics.density).toInt(), it.paddingRight, it.paddingBottom) }
            }
        }
    }
}
