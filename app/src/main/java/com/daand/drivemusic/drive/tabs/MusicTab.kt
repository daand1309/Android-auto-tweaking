package com.daand.drivemusic.drive.tabs

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*

/** The Music tab: the song card (cover, title, progress), the transport buttons, like / radio switch / dislike / more. */
@SuppressLint("SetTextI18n")
internal class MusicTab(private val a: DriveModeActivity) {
    private val kit get() = a.kit

    private lateinit var nowPlaying: TextView
    /** The song's cover (from the music app itself - see CoverArt); hidden when it has none. */
    private lateinit var cover: android.widget.ImageView
    private var coverShown: android.graphics.Bitmap? = null
    private lateinit var status: TextView
    private lateinit var thumbs: LinearLayout
    private val thumbButtons = mutableListOf<View>()
    private lateinit var sourceBtn: Button
    private lateinit var playBtn: android.widget.ImageButton

    private fun svc() = DriveMonitorService.instance
    private lateinit var songBar: SongProgressView

    fun build(): View {
        nowPlaying = TextView(a).apply {
            setTextColor(Style.TEXT); typeface = Ui.MEDIUM
            gravity = Gravity.CENTER; fitText(16, 28, 3)
        }
        songBar = SongProgressView(a).apply { visibility = View.INVISIBLE }
        cover = SquareImage(a, if (kit.wide) 1f else 0.62f).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = Style.rounded(Style.SURFACE2, kit.dp(Style.R_BIG).toFloat()); clipToOutline = true
            contentDescription = "Cover"; visibility = View.GONE
        }
        status = TextView(a).apply {
            setTextColor(Style.TEXT2); textSize = 13f; gravity = Gravity.CENTER; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        // The song card: cover, title and artist, one small status line.
        val songCard = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = Style.rounded(Style.SURFACE, kit.dp(Style.R_BIG).toFloat()); setPadding(kit.dp(12), kit.dp(12), kit.dp(12), kit.dp(10))
            addView(cover, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 0, 1.2f).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = kit.dp(8) })
            addView(nowPlaying, LinearLayout.LayoutParams(-1, 0, 0.8f))
            addView(songBar, LinearLayout.LayoutParams(-1, kit.dp(4)).apply { setMargins(kit.dp(24), kit.dp(6), kit.dp(24), kit.dp(8)) })
            addView(status, LinearLayout.LayoutParams(-1, -2))
        }

        // Big transport row (horizontal: weight drives WIDTH, height fills the row).
        val controls = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        // The same three buttons for whatever is playing: songs for YouTube Music, stations for the radio.
        controls.addView(bigButton(LineIcon(LineIcon.Kind.PREV, Color.WHITE), "Previous", accent = false) {
            if (RadioPlayer.on) RadioPlayer.step(a, -1) else svc()?.skipPrevious(); flash() }, kit.hLp(1f))
        playBtn = bigButton(a.getDrawable(R.drawable.ic_play)!!, "Play", accent = true) {
            if (RadioPlayer.on) RadioPlayer.stop("you pressed pause") else svc()?.playPause()
            a.handler.postDelayed({ update() }, 300) }
        controls.addView(playBtn, kit.hLp(1.4f))
        controls.addView(bigButton(LineIcon(LineIcon.Kind.NEXT, Color.WHITE), "Next", accent = false) {
            if (RadioPlayer.on) RadioPlayer.step(a, 1) else svc()?.skipNext(); flash() }, kit.hLp(1f))

        // One row: like · radio switch · dislike · ⋯ (Welcome, auto-resume and Close live behind ⋯).
        thumbs = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun chipLp(w: Float) = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, w).apply { setMargins(kit.dp(5), 0, kit.dp(5), 0) }
        fun thumb(up: Boolean) = Button(a).apply {
            Ui.secondary(this)
            setCompoundDrawablesRelative(LineIcon(if (up) LineIcon.Kind.THUMB_UP else LineIcon.Kind.THUMB_DOWN, Style.TEXT)
                .apply { setBounds(0, 0, kit.dp(if (kit.wide) 26 else 30), kit.dp(if (kit.wide) 26 else 30)) }, null, null, null)
            contentDescription = if (up) "Like this song" else "Dislike this song and skip it"
            setOnClickListener {
                val ok = svc()?.rate(up, "Drive Mode") == true
                status.text = when { !ok -> "YouTube Music didn't take the ${if (up) "like" else "dislike"}"; up -> "Liked"; else -> "Disliked - skipping" }
                lastShown = ""; a.handler.postDelayed({ update() }, 2_500)
            }
            Feel.press(this)
        }.also { thumbButtons += it }
        thumbs.addView(thumb(true), chipLp(1f))
        // One tap between the two: "Radio 2" <-> "Music" (YouTube Music keeps its place).
        sourceBtn = Button(a).apply {
            isAllCaps = false; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; fitText(11, if (kit.wide) 15 else 17, 1)
            background = Style.button(Style.SURFACE2, kit.dp(Style.R_CARD).toFloat()); stateListAnimator = null
            setOnClickListener {
                if (RadioPlayer.on) RadioPlayer.backToMusic(a)
                else RadioPlayer.play(a, RadioPlayer.lastStation(a))
                lastShown = ""; a.handler.postDelayed({ update() }, 400)
            }
            Feel.press(this)
        }
        thumbs.addView(sourceBtn, chipLp(2f))
        thumbs.addView(thumb(false), chipLp(1f))
        thumbs.addView(Button(a).apply {
            text = "⋯"; textSize = 24f; setTextColor(Style.TEXT); contentDescription = "More: welcome, auto-resume, close"
            background = Style.button(Style.SURFACE2, kit.dp(Style.R_CARD).toFloat()); stateListAnimator = null
            setOnClickListener { showMore() }; Feel.press(this)
        }, chipLp(1f))

        val pad = if (kit.wide) kit.dp(10) else kit.dp(14)
        if (kit.wide) {
            // Landscape: the song on the left, the buttons on the right - nothing gets squashed.
            val root = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Style.BG); setPadding(pad, pad, pad, pad) }
            val right = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            right.addView(controls, kit.vLp(weight = 2f))
            right.addView(thumbs, kit.vLp(weight = 0.8f))
            root.addView(songCard, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(kit.dp(6), kit.dp(6), kit.dp(6), kit.dp(6)) })
            root.addView(right, LinearLayout.LayoutParams(0, -1, 1.3f))
            return root
        }
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Style.BG); setPadding(pad, kit.dp(6), pad, kit.dp(4)) }
        root.addView(songCard, kit.vLp(weight = 2.4f))
        root.addView(controls, kit.vLp(weight = 2f))
        root.addView(thumbs, LinearLayout.LayoutParams(-1, kit.dp(58)).apply { val m = kit.dp(6); setMargins(m, m, m, m) })
        return root
    }

    /** ⋯ : what used to be the bottom row - Welcome (or Skip while it talks), auto-resume for this drive, Close. */
    fun showMore() {
        val dutch = Prefs(a).greetingDutch
        val speaking = Voice.speaking
        val resumeOn = ResumeToggle.isOnNow(a)
        a.showSheet(if (dutch) "Meer" else "More", listOf(
            if (speaking) SheetItem(LineIcon.Kind.NEXT, if (dutch) "Stem overslaan" else "Skip the voice", "") { Voice.stop("skip button in Drive Mode"); update() }
            else SheetItem(LineIcon.Kind.SPEAKER, if (dutch) "Welkom opnieuw" else "Welcome", if (dutch) "Begroeting, weer en wegen" else "Greeting, weather and roads") {
                WelcomeAnnouncer.run(a, svc()?.currentSong(), recordAsGreeted = false); update() },
            SheetItem(LineIcon.Kind.REPEAT, (if (dutch) "Automatisch hervatten: " else "Auto-resume: ") + (if (resumeOn) (if (dutch) "aan" else "on") else (if (dutch) "uit" else "off")),
                if (dutch) "Tik om te wisselen (deze rit)" else "Tap to switch (this drive)") { ResumeToggle.tapNow(a, "Drive Mode"); update() },
            SheetItem(LineIcon.Kind.CLOSE, if (dutch) "Drive Mode sluiten" else "Close Drive Mode", "") { a.finish() },
        ))
    }

    var lastShown = ""

    fun built() = ::nowPlaying.isInitialized && ::status.isInitialized && ::playBtn.isInitialized && ::cover.isInitialized && ::sourceBtn.isInitialized

    /** Refreshes song / status / buttons - only touching the views when something changed (saves redraws). */
    fun update() {
        val s = svc()
        val prefs = Prefs(a)
        val song = s?.currentSong()
        val songText = song?.let { "${it.title}${if (it.artist.isNotBlank()) "\n${it.artist}" else ""}" }
            ?: if (s == null) "Monitor not running" else "Nothing playing"
        val statusText = if (s == null) "Open the app and grant Notification access" else when (prefs.lastCarState) {
            "not connected", "" -> "Not connected to the car"
            DriveHold.STATE -> "Android Auto reconnecting…"
            else -> prefs.lastCarState
        }
        val radio = RadioPlayer.station?.takeIf { RadioPlayer.on }
        val statusText2 = when {
            radio == null -> statusText
            RadioPlayer.state == RadioPlayer.State.CONNECTING -> if (RadioPlayer.problem.isNotBlank()) "Signal lost - ${RadioPlayer.problem}…"
                else "Tuning in… YouTube Music plays until it's there"
            else -> "Radio · previous and next change station · YouTube Music waits in the background"
        }
        val songText2 = if (radio != null) "${radio.name}\n${RadioPlayer.nowPlaying ?: "Radio"}" else songText
        val playing = s?.isPlaying() == true || radio != null
        val resumeOn = ResumeToggle.isOnNow(a)
        val speaking = Voice.speaking
        val art = s?.currentArt()
        // The song's progress line (not for the radio: a live stream has no length). Cheap: checked every time.
        if (::songBar.isInitialized) {
            val prog = if (radio == null) s?.songProgress() else null
            val was = songBar.song
            if (prog?.positionMs != was?.positionMs || prog?.playing != was?.playing || prog?.durationMs != was?.durationMs) songBar.song = prog
        }
        val key = "$songText2|$statusText2|$playing|${RadioPlayer.lastStation(a).name}|$resumeOn|$speaking|${System.identityHashCode(art)}"
        if (key == lastShown) return
        lastShown = key
        Motion.swapText(nowPlaying, songText2)
        if (::sourceBtn.isInitialized) {
            sourceBtn.text = if (RadioPlayer.switchingToMusic()) "Music…" else if (radio != null) "Music" else RadioPlayer.lastStation(a).name.removePrefix("NPO ")
            sourceBtn.contentDescription = if (radio != null) "Switch back to YouTube Music" else "Switch to the radio"
            // Like / dislike are for YouTube Music's songs: not while the radio plays.
            thumbButtons.forEach { it.visibility = if (radio != null) View.GONE else View.VISIBLE }
        }
        val shownArt = if (radio != null) null else art
        if (shownArt !== coverShown) {
            coverShown = shownArt
            cover.setImageBitmap(shownArt)
            cover.visibility = if (shownArt == null) View.GONE else View.VISIBLE
            if (shownArt != null) Motion.fadeIn(cover)
        }
        status.text = statusText2
        val icon = if (playing) R.drawable.ic_pause else R.drawable.ic_play
        if (playBtn.tag != icon) { if (playBtn.tag != null) Motion.pop(playBtn); playBtn.tag = icon }
        playBtn.setImageResource(icon)
        playBtn.contentDescription = if (playing) "Pause" else "Play"
    }

    private fun flash() = a.handler.postDelayed({ update() }, 400)

    /** Big icon-only transport button. Only play gets the accent colour; the rest stay calm. */
    private fun bigButton(icon: android.graphics.drawable.Drawable, desc: String, accent: Boolean, onClick: () -> Unit) = android.widget.ImageButton(a).apply {
        setImageDrawable(icon); contentDescription = desc
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        imageTintList = Style.tint(if (accent) Style.ON_PRIMARY else Color.WHITE)
        background = Style.button(if (accent) Style.PRIMARY else Style.SURFACE2, kit.dp(Style.R_BIG).toFloat())
        // Icon about half the button, whatever its size (portrait, landscape, small phones).
        addOnLayoutChangeListener { v, l, t, r, btm, _, _, _, _ ->
            val pad = (minOf(r - l, btm - t) * 0.27f).toInt()
            // Applied on the next frame: changing padding in the middle of a layout pass is ignored/warned about.
            if (v.paddingLeft != pad) v.post { v.setPadding(pad, pad, pad, pad) }
        }
        setOnClickListener { onClick() }
        Feel.press(this)
    }

    /**
     * A square picture: as tall as its row in portrait (but at most [maxShare] of the width, so the
     * song text keeps room), as large as its column allows in landscape.
     */
    private class SquareImage(ctx: android.content.Context, private val maxShare: Float) : android.widget.ImageView(ctx) {
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val w = MeasureSpec.getSize(widthSpec); val h = MeasureSpec.getSize(heightSpec)
            val side = minOf(if (h > 0) h else w, (w * maxShare).toInt()).coerceAtLeast(0)
            setMeasuredDimension(side, side)
        }
    }

    fun tick() = update()
    fun onResume() {}
    fun onPause() {}
    fun onDestroy() {}

    /** The song card redraws at once (the radio changed, a thumb was tapped). */
    fun refreshNow() { lastShown = ""; update() }
}
