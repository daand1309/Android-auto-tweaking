package com.daand.drivemusic.drive.tabs

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*

/** The Radio tab: what's on, your first six stations, "near you" and "all stations". */
@SuppressLint("SetTextI18n")
internal class RadioTab(private val a: DriveModeActivity) {
    private val kit get() = a.kit

    private lateinit var radioList: LinearLayout
    lateinit var rise: Rise; private set
    private val radioChanged: () -> Unit = { refresh(); a.songChanged() }

    fun build(): View {
        radioList = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(kit.dp(14), a.topRoom, kit.dp(14), kit.dp(4)) }
        rise = Rise(radioList)
        RadioPlayer.addListener(radioChanged)
        return radioList
    }

    /** What's on (with stop / keep), your first six stations as tiles, then "near you" and "all stations". */
    fun refresh() {
        if (!::radioList.isInitialized) return
        val dutch = Prefs(a).greetingDutch
        radioList.removeAllViews()
        val st = RadioPlayer.station
        val state = RadioPlayer.state
        val mine = Radio.decode(Prefs(a).radioStations)

        // What's on: name and song (or what's happening), a big stop - and Keep for a station near you.
        if (st != null && state != RadioPlayer.State.OFF) {
            val line = when (state) {
                RadioPlayer.State.CONNECTING -> if (RadioPlayer.problem.isNotBlank()) (if (dutch) "Signaal kwijt - " else "Signal lost - ") + RadioPlayer.problem + "…"
                    else if (dutch) "Verbinden…" else "Tuning in…"
                RadioPlayer.State.PLAYING -> RadioPlayer.nowPlaying ?: (if (dutch) "Speelt nu" else "Playing")
                else -> (if (dutch) "Lukt niet: " else "Didn't work: ") + RadioPlayer.problem
            }
            val now = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(kit.dp(16), kit.dp(8), kit.dp(8), kit.dp(8))
                background = Style.rounded(Style.GLASS, kit.dp(Style.R_BIG).toFloat())
            }
            now.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(a).apply { text = st.name; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; textSize = 19f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                addView(TextView(a).apply { text = line; textSize = 14f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(when (state) { RadioPlayer.State.PLAYING -> Style.GREEN; RadioPlayer.State.ERROR -> Style.AMBER; else -> Style.SOFT }) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (RadioPlayer.on && mine.none { it.url == st.url } && mine.size < Radio.MAX_STATIONS)
                now.addView(Button(a).apply {
                    text = if (dutch) "Bewaar" else "Keep"; isAllCaps = false; setTextColor(Style.TEXT); typeface = Ui.MEDIUM
                    background = Style.button(Style.GLASS, kit.dp(28).toFloat()); stateListAnimator = null
                    setOnClickListener { Prefs(a).radioStations = Radio.encode(Radio.add(mine, st)); DriveLog.log("RADIO: '${st.name}' added to your stations"); refresh() }
                }, LinearLayout.LayoutParams(kit.dp(84), kit.dp(56)).apply { marginEnd = kit.dp(8) })
            now.addView(Button(a).apply {
                // Stop (or try again after an error): a line icon on the neutral button, not the accent fill.
                Ui.secondary(this); background = Style.button(Style.GLASS, kit.dp(28).toFloat())
                setCompoundDrawablesRelative(LineIcon(if (state == RadioPlayer.State.ERROR) LineIcon.Kind.REFRESH else LineIcon.Kind.STOP, Style.TEXT)
                    .apply { setBounds(0, 0, kit.dp(24), kit.dp(24)) }, null, null, null)
                contentDescription = if (state == RadioPlayer.State.ERROR) "Try again" else "Stop the radio"
                setOnClickListener { if (state == RadioPlayer.State.ERROR) RadioPlayer.play(a, st) else RadioPlayer.stop("you pressed stop") }
            }, LinearLayout.LayoutParams(kit.dp(68), kit.dp(56)))
            radioList.addView(now, LinearLayout.LayoutParams(-1, kit.dp(if (kit.wide) 64 else 78)).apply { bottomMargin = kit.dp(8) })
        }

        // Your first six stations, big; the one playing has a green edge.
        val six = mine.take(6)
        val perRow = if (kit.wide) 3 else 2
        for (pair in six.chunked(perRow)) {
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            for (s in pair) {
                val playing = RadioPlayer.on && s == st
                r.addView(kit.tile(null, s.name.removePrefix("NPO ").removePrefix("Radio ").ifBlank { s.name }.let { if (it.length <= 3) s.name else it },
                    if (playing) (if (dutch) "speelt nu" else "on now") else "", selected = playing) { RadioPlayer.toggle(a, s) }, kit.hLp(1f))
            }
            repeat(perRow - pair.size) { r.addView(View(a), kit.hLp(1f)) }
            radioList.addView(r, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        // Near you / all stations (and back to music while the radio plays): one tap away.
        RadioNearby.refresh(a) { if (!a.isDestroyed) refresh() }
        val near = RadioNearby.current()?.filter { nb -> mine.none { it.url == nb.station.url } }
        val chips = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        fun chip(label: String, onClick: () -> Unit) = Button(a).apply {
            text = label; isAllCaps = false; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; fitText(11, if (kit.wide) 15 else 17, 1)
            background = Style.button(Style.GLASS, kit.dp(28).toFloat()); stateListAnimator = null
            setOnClickListener { onClick() }; Feel.press(this)
        }
        if (RadioPlayer.on) chips.addView(chip(if (dutch) "Muziek" else "Music") { RadioPlayer.backToMusic(a) }, kit.hLp(0.8f))
        chips.addView(chip((if (dutch) "Buurt" else "Near you") + when { near == null -> "…"; else -> " (${near.size})" }) {
            a.go.showSheet(if (dutch) "Bij jou in de buurt" else "Near you",
                near.orEmpty().map { n -> SheetItem(LineIcon.Kind.PIN, n.station.name, "${n.km} km") { RadioPlayer.toggle(a, n.station) } }
                    .ifEmpty { listOf(SheetItem(LineIcon.Kind.PIN, if (dutch) "Nog niets" else "Nothing yet", if (dutch) "Locatie uit, of geen bereik" else "Location off, or no signal", null)) })
        }, kit.hLp(1f))
        chips.addView(chip(if (dutch) "Alle zenders" else "All stations") {
            a.go.showSheet(if (dutch) "Jouw zenders" else "Your stations", mine.map { s ->
                SheetItem(LineIcon.Kind.RADIO, s.name, if (RadioPlayer.on && s == st) (if (dutch) "speelt nu" else "on now") else "") { RadioPlayer.toggle(a, s) } })
        }, kit.hLp(1f))
        radioList.addView(chips, LinearLayout.LayoutParams(-1, kit.dp(if (kit.wide) 56 else 60)))
        rise.goOn()
    }

    /** On the Radio tab: the stations near you follow you (looked up again when 10 minutes are up). */
    fun tick() = RadioNearby.refresh(a) { if (!a.isDestroyed) refresh() }
    fun room(top: Int) = radioList.setPadding(radioList.paddingLeft, top, radioList.paddingRight, radioList.paddingBottom)
    fun onResume() {}
    fun onPause() {}
    fun onDestroy() { RadioPlayer.removeListener(radioChanged) }
}
