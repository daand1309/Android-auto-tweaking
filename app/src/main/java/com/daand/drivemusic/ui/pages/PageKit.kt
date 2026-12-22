package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.daand.drivemusic.*

/** The building blocks every settings page shares: titles, headings, cards, rows, buttons, steppers. */
@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
open class PageKit(val host: PageHost) {
    val ctx: Activity get() = host.activity
    val prefs: Prefs get() = host.prefs
    val root: LinearLayout get() = host.root

    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun title(s: String) = root.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 0, 0, dp(6))
        addView(TextView(ctx).apply { text = s; Ui.title(this, 30f) })
    })

    /** A section heading; the rows after it go into a new card. */
    fun header(s: String) {
        group = null
        root.addView(TextView(ctx).apply {
            // Quiet, in sentence case, like a car maker's app (no shouting capitals).
            text = s.replaceFirstChar { it.uppercase() }; textSize = 15f; typeface = Ui.MEDIUM
            setTextColor(Style.TEXT2)
            setPadding(dp(4), dp(22), 0, dp(6))
        })
    }

    /** The section card rows are going into: a new one starts after a heading or any other view. */
    var group: LinearLayout?
        get() = host.group
        set(v) { host.group = v }

    fun openGroup(): LinearLayout? = group?.takeIf { root.childCount > 0 && root.getChildAt(root.childCount - 1) === it }

    /** Adds a row to the current section card (rows inside one card, thin lines between them). */
    fun addRow(v: View) {
        val g = openGroup() ?: LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.rounded(Style.SURFACE, dp(Style.R_CARD + 2).toFloat()); clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(6) }
            root.addView(this); group = this
        }
        if (g.childCount > 0) g.addView(View(ctx).apply { setBackgroundColor(Style.BG) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(14) })
        g.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    /** A view that stands on its own (a warning, a big button): closes the current card. */
    fun addCard(v: View) { group = null; root.addView(v) }

    /** A view [h] px high up to the screen's edges, through the page's margins (the first on a page: up behind the clock too). */
    fun addBleed(v: View, h: Int) {
        v.tag = BLEED
        group = null; root.addView(v, LinearLayout.LayoutParams(-1, h)); fitBleeds(root)
    }

    /**
     * Explanation text. Inside a card it becomes the card's footnote; long ones fold to their first
     * sentence + "More ›" (tap to read it all, tap again to fold).
     */
    fun text(s: String) {
        val inCard = openGroup() != null
        // The Help page is there to be read: nothing folds there.
        val short = if (host.page == Page.HELP) null else TextFold.short(s)
        fun shown(folded: Boolean): CharSequence {
            if (short == null) return s
            val tail = if (folded) "  More ›" else "  Less ‹"
            return android.text.SpannableStringBuilder(if (folded) short else s).append(tail).apply {
                setSpan(android.text.style.ForegroundColorSpan(Style.TEXT), length - tail.length, length, 0)
                setSpan(android.text.style.TypefaceSpan(Ui.MEDIUM), length - tail.length, length, 0)
            }
        }
        val tv = TextView(ctx).apply {
            text = shown(true); setTextColor(Style.TEXT2); setLineSpacing(dp(3).toFloat(), 1f)
            textSize = if (inCard) 13f else 14f
            if (inCard) setPadding(dp(14), dp(10), dp(14), dp(12)) else setPadding(dp(4), dp(6), dp(4), dp(8))
            if (short != null) {
                var folded = true
                minHeight = dp(44)
                setOnClickListener { folded = !folded; text = shown(folded) }
            }
        }
        if (inCard) addRow(tv) else root.addView(tv)
    }

    /**
     * The page's main action (accent / danger) is a big button of its own; any other button is a
     * "label ›" row in the current card.
     */
    fun button(label: String, accent: Boolean = false, danger: Boolean = false, enabled: Boolean = true,
                       onClick: () -> Unit) {
        if (!accent && !danger) {
            addRow(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                background = Style.button(Color.TRANSPARENT, 0f)
                setPadding(dp(16), dp(12), dp(14), dp(12)); minimumHeight = dp(52)
                isEnabled = enabled; if (!enabled) alpha = 0.55f
                isClickable = true; contentDescription = label
                setOnClickListener { if (enabled) onClick() }
                Feel.press(this, 0.98f)
                addView(TextView(ctx).apply { text = label; textSize = 15f; setTextColor(Style.TEXT) },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(Ui.icon(ctx, LineIcon.Kind.CHEVRON, 16).apply { alpha = 0.6f }, LinearLayout.LayoutParams(dp(16), dp(16)))
            })
            return
        }
        addCard(Button(ctx).apply {
            text = label; textSize = 16f
            isEnabled = enabled; if (!enabled) alpha = 0.55f
            if (danger) Ui.danger(this) else Ui.main(this)
            minHeight = dp(52)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            setOnClickListener { onClick() }
            Feel.press(this, 0.97f)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        })
    }

    fun row(vararg views: View) = root.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, dp(4))
        views.forEach { addView(it) }
    })

    /** A value you nudge up/down: card with the name on the left and compact round − value + on the right. */
    fun stepper(label: String, value: String, minus: () -> Unit, plus: () -> Unit) {
        fun round(kind: LineIcon.Kind, desc: String, act: () -> Unit) = Ui.icon(ctx, kind, 18, Style.TEXT).apply {
            background = Style.button(Style.SURFACE2, dp(22).toFloat())
            setPadding(dp(13), dp(13), dp(13), dp(13))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            isClickable = true; contentDescription = "$desc $label"
            setOnClickListener { act(); host.refresh() }
            Feel.press(this, 0.9f)
        }
        addRow(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = null
            setPadding(dp(16), dp(8), dp(10), dp(8))
            minimumHeight = dp(60)
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also {
                it.topMargin = dp(8); layoutParams = it
            }
            addView(TextView(ctx).apply {
                text = label; textSize = 15f; setTextColor(Style.TEXT)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(round(LineIcon.Kind.MINUS, "Less", minus))
            addView(TextView(ctx).apply {
                text = value; textSize = 16f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT)
                gravity = android.view.Gravity.CENTER; maxLines = 1; fontFeatureSettings = Style.TABULAR
                minWidth = dp(64); setPadding(dp(6), 0, dp(6), 0)
            })
            addView(round(LineIcon.Kind.PLUS, "More", plus))
        })
    }

    fun check(label: String, help: String, ok: Boolean, action: String, onClick: () -> Unit) {
        addRow(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.TOP
            background = null
            setPadding(dp(14), dp(12), dp(14), dp(12))
            (LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)).also {
                it.topMargin = dp(8); layoutParams = it
            }
            addView(Ui.icon(ctx, if (ok) LineIcon.Kind.CHECK else LineIcon.Kind.WARN, 26, Color.WHITE).apply {
                setPadding(dp(6), dp(6), dp(6), dp(6))
                background = Style.rounded(if (ok) Style.GREEN else Style.AMBER, dp(13).toFloat())
                val sz = dp(26); layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = dp(12) }
            })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(ctx).apply {
                    text = label; textSize = 15f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT)
                })
                addView(TextView(ctx).apply {
                    text = help; textSize = 13f; setTextColor(Style.TEXT2); setLineSpacing(dp(2).toFloat(), 1f)
                    setPadding(0, dp(2), 0, 0)
                })
                // The fix button sits under the text, so the title gets the full width.
                if (!ok) addView(Button(ctx).apply {
                    text = action; textSize = 14f; Ui.secondary(this)
                    setPadding(dp(18), dp(10), dp(18), dp(10)); minHeight = dp(44)
                    Feel.press(this)
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
                    setOnClickListener { onClick() }
                })
            })
        })
    }

    fun switch(label: String, value: Boolean, onChange: (Boolean) -> Unit) = addRow(Switch(ctx).apply {
        text = label; textSize = 15f; isChecked = value; setTextColor(Style.TEXT)
        background = null
        setPadding(dp(14), dp(14), dp(14), dp(14))
        Ui.switch(this)
        (LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)).also {
            it.topMargin = dp(8); layoutParams = it
        }
        setOnCheckedChangeListener { sw, v ->
            sw.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            onChange(v); DriveLog.log("Setting changed: $label = $v")
        }
    })

    /** The page's header: the home icon grown up - back, icon, name and the same state line as on Home. */
    fun pageHeader(back: Page = Page.HOME, icon: LineIcon.Kind? = null, state: String? = null) {
        group = null
        val f = HomeFeatures.forPage(host.page.name) ?: icon?.let { Feature("", FeatureGroup.CAR, host.page.title, it, emptyList()) }
        root.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(12))
            // Back as a plain chevron, then the title - no icon box (the icon is on the home list already).
            addView(android.widget.ImageView(ctx).apply {
                setImageDrawable(LineIcon(LineIcon.Kind.CHEVRON, Style.TEXT)); rotation = 180f
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = Style.button(Color.TRANSPARENT, dp(24).toFloat())
                contentDescription = "Back"; setOnClickListener { host.go(back, back = true) }
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(4) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply { text = host.page.title; Ui.title(this, 28f) })
                if (f != null) addView(TextView(ctx).apply {
                    text = state ?: host.featureState(f.id); textSize = 13f; setTextColor(Style.TEXT2)
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        })
    }

    /** Menu row: title + short subtitle, opens something when tapped. */
    fun navRow(title: String, subtitle: String, highlight: Boolean = false, warn: Boolean = false, onClick: () -> Unit) =
        (if (highlight || warn) ::addCard else ::addRow)(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = if (highlight || warn) Style.button(if (highlight) Style.HIGHLIGHT else Style.WARN_BG, dp(Style.R_CARD).toFloat())
                else Style.button(Color.TRANSPARENT, 0f)
            setPadding(dp(16), dp(14), dp(14), dp(14))
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also {
                it.topMargin = dp(8); layoutParams = it
            }
            isClickable = true
            setOnClickListener { onClick() }
            Feel.press(this, 0.98f)
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(ctx).apply {
                    text = title; textSize = 16f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT)
                })
                addView(TextView(ctx).apply {
                    text = subtitle; textSize = 13f; setTextColor(Style.TEXT2); setPadding(0, dp(2), 0, 0)
                })
            })
            addView(Ui.icon(ctx, LineIcon.Kind.CHEVRON, 16).apply { alpha = 0.6f }, LinearLayout.LayoutParams(dp(16), dp(16)))
        })

    /** Half-width button for the home screen's quick actions. */
    fun quickBtn(label: String, onClick: () -> Unit) = Button(ctx).apply {
        text = label; textSize = 15f; Ui.secondary(this)
        setPadding(dp(12), dp(14), dp(12), dp(14))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, dp(6), dp(6), 0)
        }
        setOnClickListener { onClick() }
        Feel.press(this)
    }

    // ---------------------------------------------------------------- greeting settings

    /**
     * A setting as a card: "Name: value" shows the name small on top and the value big underneath,
     * with the action as an accent word on the right. The whole card is the tap target.
     */
    fun stepperLike(label: String, action: String, swatch: Style.Theme? = null, inUse: Boolean = false, onClick: () -> Unit) {
        val cut = label.indexOf(": ")
        val title = if (cut > 0) label.substring(0, cut) else label
        val value = if (cut > 0) label.substring(cut + 2) else ""
        addRow(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = Style.button(Color.TRANSPARENT, 0f)
            setPadding(dp(16), dp(12), dp(14), dp(12))
            minimumHeight = dp(56)
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also {
                it.topMargin = dp(8); layoutParams = it
            }
            isClickable = true
            contentDescription = "$label. $action"
            setOnClickListener { onClick() }
            Feel.press(this, 0.98f)
            if (swatch != null) addView(themeSwatch(swatch))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(ctx).apply {
                    text = title; textSize = if (value.isEmpty()) 15f else 13f
                    setTextColor(if (value.isEmpty()) Style.TEXT else Style.TEXT2)
                })
                if (value.isNotEmpty()) addView(TextView(ctx).apply {
                    text = value; textSize = 16f; setTextColor(Style.TEXT); typeface = Ui.MEDIUM
                    setPadding(0, dp(2), 0, 0)
                })
            })
            // "In use" is a state, not an action: a grey word with a check in the theme colour.
            val actionView: View = if (inUse) LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(4), dp(8))
                addView(Ui.icon(ctx, LineIcon.Kind.CHECK, 16, Style.PRIMARY),
                    LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(6) })
                addView(TextView(ctx).apply { text = action; textSize = 14f; setTextColor(Style.TEXT2); typeface = Ui.MEDIUM })
            } else TextView(ctx).apply {
                text = action; textSize = 14f; Ui.link(this); setPadding(dp(12), dp(8), dp(4), dp(8))
            }
            addView(actionView)
        })
    }

    /** A small preview of a theme: its background with a button colour and the accent on it. */
    fun themeSwatch(t: Style.Theme) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(t.bg); cornerRadius = dp(10).toFloat(); setStroke(dp(1), t.surface2)
        }
        setPadding(dp(6), dp(6), dp(6), dp(6))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(View(ctx).apply { background = Style.rounded(t.surface2, dp(5).toFloat()) },
            LinearLayout.LayoutParams(dp(18), dp(28)).apply { marginEnd = dp(4) })
        addView(View(ctx).apply { background = Style.rounded(t.primary, dp(5).toFloat()) },
            LinearLayout.LayoutParams(dp(18), dp(28)))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { marginEnd = dp(14) }
    }

    /**
     * An amber card for something that needs attention. With an [action] it carries the fix itself, so a
     * warning never sits there without a way out of it.
     */
    fun warnCard(msg: String, action: String? = null, onClick: (() -> Unit)? = null) =
        root.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Style.rounded(Style.WARN_BG, dp(Style.R_CARD).toFloat())
            setPadding(dp(16), dp(12), dp(16), dp(12))
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also {
                it.topMargin = dp(8); layoutParams = it
            }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.TOP
                addView(Ui.icon(ctx, LineIcon.Kind.WARN, 20, Style.AMBER),
                    LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) })
                addView(TextView(ctx).apply {
                    text = msg; textSize = 14f; setTextColor(Style.TEXT); setLineSpacing(dp(2).toFloat(), 1f)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            })
            if (action != null && onClick != null) addView(Button(ctx).apply {
                text = action; isAllCaps = false; textSize = 14f; setTextColor(Style.ON_BRIGHT)
                background = Style.button(Style.AMBER, dp(12).toFloat()); stateListAnimator = null
                setPadding(dp(18), dp(10), dp(18), dp(10)); minHeight = dp(44)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(10) }
                Feel.press(this); setOnClickListener { onClick() }
            })
        })

    /** A numbered instruction: the step number in a bubble, the instruction beside it. */
    fun stepRow(n: Int, instruction: String) = addRow(LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.TOP
        background = null
        setPadding(dp(14), dp(12), dp(14), dp(12))
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).also {
            it.topMargin = dp(8); layoutParams = it
        }
        addView(TextView(ctx).apply {
            text = "$n"; textSize = 14f; typeface = Ui.MEDIUM; gravity = android.view.Gravity.CENTER
            setTextColor(Style.TEXT); background = Style.rounded(Style.SURFACE2, dp(13).toFloat())
            val sz = dp(26); layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = dp(12) }
        })
        addView(TextView(ctx).apply {
            text = instruction; textSize = 14f; setTextColor(Style.TEXT); setLineSpacing(dp(2).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
    })

    /** A label over a value, in a card. */
    fun statRow(label: String, value: String) = addRow(LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = null
        setPadding(dp(16), dp(12), dp(16), dp(12))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        addView(TextView(ctx).apply { text = label; textSize = 13f; setTextColor(Style.TEXT2) })
        addView(TextView(ctx).apply { text = value; textSize = 16f; setTextColor(Style.TEXT); setPadding(0, dp(2), 0, 0) })
    })

    /**
     * The live report as cards - one per group (Engine, Air & fuel, ...) with the label left and the value
     * right-aligned, instead of a wall of "Label: value" text. Lines that aren't "Label: value" stay text.
     */
    fun liveReport(report: String) {
        var card: LinearLayout? = null
        for (raw in report.lines()) {
            val line = raw.trimEnd()
            if (line.isBlank()) { card = null; continue }
            val indented = line.startsWith(" ")
            val colon = line.indexOf(": ")
            if (!indented) {
                card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = Style.rounded(Style.SURFACE, dp(Style.R_CARD).toFloat())
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
                    addView(TextView(ctx).apply {
                        text = line.trim(); textSize = 13f; setTextColor(Style.TEXT2); typeface = Ui.MEDIUM
                        setPadding(0, 0, 0, dp(4))
                    })
                }
                root.addView(card)
                continue
            }
            val c = card ?: run { text(line.trim()); null } ?: continue
            if (colon < 0) { c.addView(TextView(ctx).apply { text = line.trim(); textSize = 14f; setTextColor(Style.TEXT) }); continue }
            val label = line.substring(0, colon).trim(); val value = line.substring(colon + 2).trim()
            if (value.length > 22) {
                // A long value (a fault code's meaning): label on top, value under it, not squeezed right.
                c.addView(TextView(ctx).apply { text = label; textSize = 15f; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; setPadding(0, dp(6), 0, 0) })
                c.addView(TextView(ctx).apply { text = value; textSize = 14f; setTextColor(Style.TEXT2); setPadding(0, dp(2), 0, dp(4)) })
                continue
            }
            c.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(5), 0, dp(5))
                addView(TextView(ctx).apply {
                    text = label; textSize = 15f; setTextColor(Style.TEXT2)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(ctx).apply {
                    text = value; textSize = 15f; setTextColor(Style.TEXT)
                    typeface = Ui.MEDIUM; gravity = android.view.Gravity.END
                    fontFeatureSettings = "tnum"
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            })
        }
    }


    companion object {
        private const val BLEED = "bleed"

        /** The page's margins changed (clock, camera hole, turned): the [addBleed] views reach through the new ones. */
        fun fitBleeds(root: LinearLayout) {
            for (i in 0 until root.childCount) root.getChildAt(i).takeIf { it.tag == BLEED }?.let { v ->
                v.layoutParams = (v.layoutParams as LinearLayout.LayoutParams).apply { setMargins(-root.paddingLeft, if (i == 0) -root.paddingTop else topMargin, -root.paddingRight, bottomMargin) }
            }
        }
    }
}
