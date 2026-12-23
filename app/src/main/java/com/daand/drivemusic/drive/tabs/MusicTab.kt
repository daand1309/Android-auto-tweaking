package com.daand.drivemusic.drive.tabs

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.get
import androidx.core.graphics.scale
import androidx.core.view.isVisible
import com.daand.drivemusic.*

/** The Music tab: the song card (cover, title, progress), the transport buttons, like / radio switch / dislike / more. */
@SuppressLint("SetTextI18n")
internal class MusicTab(private val a: DriveModeActivity) {
    private val kit get() = a.kit

    private lateinit var nowPlaying: TextView
    private lateinit var artist: TextView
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

    /** The song over the road, the car standing above it: cover and names, its line, the three big buttons, the small ones. */
    fun build(): View {
        fun words(sp: Float, color: Int, lines: Int) = TextView(a).apply {
            setTextColor(color); textSize = sp; typeface = Ui.MEDIUM; maxLines = lines; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        nowPlaying = words(if (kit.wide) 24f else 27f, Style.TEXT, 2)
        artist = words(18f, Style.SOFT, 1)
        songBar = SongProgressView(a).apply { visibility = View.INVISIBLE }
        cover = android.widget.ImageView(a).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = Style.rounded(Style.GLASS, kit.dp(Style.R_CARD).toFloat()); clipToOutline = true
            contentDescription = "Cover"; visibility = View.GONE
        }
        status = words(13f, Style.SOFT, 1).apply { gravity = Gravity.CENTER }
        val song = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(cover, LinearLayout.LayoutParams(kit.dp(76), kit.dp(76)).apply { marginEnd = kit.dp(16) })
            addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(nowPlaying); addView(artist) }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        // The line, its times under it, and between the times one small line about the car or the last tap.
        val line = android.widget.FrameLayout(a).apply {
            addView(songBar, -1, -1)
            addView(status, android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }

        // The same three buttons for whatever is playing: songs for YouTube Music, stations for the radio.
        val controls = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun space() = controls.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        fun big(v: View, size: Int) = controls.addView(v, LinearLayout.LayoutParams(kit.dp(size), kit.dp(size)))
        space()
        big(bigButton(LineIcon(LineIcon.Kind.PREV, Color.WHITE), "Previous", main = false) {
            if (RadioPlayer.on) RadioPlayer.step(a, -1) else svc()?.skipPrevious(); flash() }, 76)
        space()
        playBtn = bigButton(a.getDrawable(R.drawable.ic_play)!!, "Play", main = true) {
            if (RadioPlayer.on) RadioPlayer.stop("you pressed pause") else svc()?.playPause()
            a.handler.postDelayed({ update() }, 300) }
        big(playBtn, if (kit.wide) 84 else 92)
        space()
        big(bigButton(LineIcon(LineIcon.Kind.NEXT, Color.WHITE), "Next", main = false) {
            if (RadioPlayer.on) RadioPlayer.step(a, 1) else svc()?.skipNext(); flash() }, 76)
        space()

        // One row: like · radio switch · dislike · ⋯ (Welcome, auto-resume and Close live behind ⋯).
        thumbs = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun pill() = Button(a).apply {
            isAllCaps = false; setTextColor(Style.TEXT); typeface = Ui.MEDIUM; stateListAnimator = null; minWidth = 0; minimumWidth = 0
            background = Style.button(Style.GLASS, kit.dp(28).toFloat()); Feel.press(this)
        }
        fun add(v: View, w: Float) = thumbs.addView(v, LinearLayout.LayoutParams(0, -1, w).apply { setMargins(kit.dp(4), 0, kit.dp(4), 0) })
        fun thumb(up: Boolean) = pill().apply {
            foreground = LineIcon(if (up) LineIcon.Kind.THUMB_UP else LineIcon.Kind.THUMB_DOWN, Style.TEXT).let { icon ->
                android.graphics.drawable.LayerDrawable(arrayOf(icon)).apply { setLayerSize(0, kit.dp(24), kit.dp(24)); setLayerGravity(0, Gravity.CENTER) } }
            contentDescription = if (up) "Like this song" else "Dislike this song and skip it"
            setOnClickListener {
                val ok = svc()?.rate(up, "Drive Mode") == true
                status.text = when { !ok -> "YouTube Music didn't take the ${if (up) "like" else "dislike"}"; up -> "Liked"; else -> "Disliked - skipping" }
                lastShown = ""; a.handler.postDelayed({ update() }, 2_500)
            }
        }.also { thumbButtons += it }
        add(thumb(true), 1f)
        // One tap between the two: "Radio 2" <-> "Music" (YouTube Music keeps its place).
        sourceBtn = pill().apply {
            fitText(11, 17, 1)
            setOnClickListener {
                if (RadioPlayer.on) RadioPlayer.backToMusic(a)
                else RadioPlayer.play(a, RadioPlayer.lastStation(a))
                lastShown = ""; a.handler.postDelayed({ update() }, 400)
            }
        }
        add(sourceBtn, 2f)
        add(thumb(false), 1f)
        add(pill().apply {
            text = "⋯"; textSize = 24f; contentDescription = "More: welcome, auto-resume, close"
            setOnClickListener { showMore() }
        }, 1f)

        fun row(h: Int, top: Int) = LinearLayout.LayoutParams(-1, if (h < 0) h else kit.dp(h)).apply { topMargin = kit.dp(top) }
        fun column() = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM }
        val names = column().apply { addView(song, row(-2, 0)); addView(line, row(28, 16)) }
        val buttons = column().apply { addView(controls, row(-2, if (kit.wide) 0 else 10)); addView(thumbs, row(56, 14)) }
        names.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> a.songStartsAt(v) }
        return LinearLayout(a).apply {
            gravity = Gravity.BOTTOM
            setPadding(kit.dp(24), 0, kit.dp(24), kit.dp(12))
            if (kit.wide) {   // on its side: the song on the left, the buttons on the right
                orientation = LinearLayout.HORIZONTAL
                addView(names, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = kit.dp(32) }); addView(buttons, LinearLayout.LayoutParams(0, -2, 1f))
            } else { orientation = LinearLayout.VERTICAL; addView(names, -1, -2); addView(buttons, -1, -2) }
        }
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
        val songText = song?.title ?: if (s == null) "Monitor not running" else "Nothing playing"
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
            else -> "Previous and next change station"
        }
        val songText2 = radio?.name ?: songText
        val artistText = if (radio != null) RadioPlayer.nowPlaying ?: "Radio" else song?.artist.orEmpty()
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
        // Between the song's two times only when there are times: else a longer line was cut off on a narrow phone.
        val room = if (::songBar.isInitialized && songBar.isVisible) kit.dp(52) else 0
        (status.layoutParams as android.widget.FrameLayout.LayoutParams).let { if (it.leftMargin != room) { it.leftMargin = room; it.rightMargin = room; status.layoutParams = it } }
        val key = "$songText2|$artistText|$statusText2|$playing|${RadioPlayer.lastStation(a).name}|$resumeOn|$speaking|${System.identityHashCode(art)}"
        if (key == lastShown) return
        lastShown = key
        Motion.swapText(nowPlaying, songText2)
        if (artist.text != artistText) Motion.swapText(artist, artistText)
        artist.visibility = if (artistText.isEmpty()) View.GONE else View.VISIBLE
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
            tint(shownArt)
        }
        status.text = statusText2
        val icon = if (playing) R.drawable.ic_pause else R.drawable.ic_play
        if (playBtn.tag != icon) { if (playBtn.tag != null) Motion.pop(playBtn); playBtn.tag = icon }
        playBtn.setImageResource(icon)
        playBtn.contentDescription = if (playing) "Pause" else "Play"
    }

    private fun flash() = a.handler.postDelayed({ update() }, 400)

    /** The song's own colour (the strongest in its cover) for the dark under the words and the sign on the play button. */
    private fun tint(art: android.graphics.Bitmap?) {
        val hsv = floatArrayOf(277f, 0.7f, 0f)   // without a cover: evening purple
        if (art != null) quietly("the cover's colour") {
            val small = art.copy(android.graphics.Bitmap.Config.ARGB_8888, false).scale(8, 8)
            val at = FloatArray(3); var best = 0.15f; hsv[1] = 0.1f
            for (i in 0 until 64) { Color.colorToHSV(small[i % 8, i / 8], at); if (at[1] * at[2] > best) { best = at[1] * at[2]; hsv[0] = at[0]; hsv[1] = at[1].coerceAtMost(0.7f) } }
        }
        a.sceneInk(Color.HSVToColor(hsv.also { it[2] = 0.19f }))
        playBtn.imageTintList = Style.tint(Color.HSVToColor(hsv.also { it[2] = 0.35f }))
    }

    /** Big icon-only transport button: play a white round, the other two bare. */
    private fun bigButton(icon: android.graphics.drawable.Drawable, desc: String, main: Boolean, onClick: () -> Unit) = android.widget.ImageButton(a).apply {
        setImageDrawable(icon); contentDescription = desc
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        imageTintList = Style.tint(if (main) 0xFF3D1A59.toInt() else Color.WHITE)
        background = Style.button(if (main) Color.WHITE else Color.TRANSPARENT, kit.dp(46).toFloat())
        val pad = kit.dp(if (main) 24 else 20); setPadding(pad, pad, pad, pad)
        setOnClickListener { onClick() }
        Feel.press(this)
    }

    fun tick() = update()
    fun onResume() {}
    fun onPause() {}
    fun onDestroy() {}

    /** The song card redraws at once (the radio changed, a thumb was tapped). */
    fun refreshNow() { lastShown = ""; update() }
}
