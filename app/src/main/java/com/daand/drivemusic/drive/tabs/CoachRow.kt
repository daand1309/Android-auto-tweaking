package com.daand.drivemusic.drive.tabs

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*

/**
 * The drive mode (one tap: Eco → Normal → Performance) and the gear advice beside it: which gear, when to
 * lift off for what's coming on the road. Not engine settings - the app never writes to the car.
 */
@SuppressLint("SetTextI18n")
internal class CoachRow(
    private val a: DriveModeActivity,
    private val mapRoad: () -> com.daand.drivemusic.drive.MapRoadFeed,
    private val car3d: () -> DriveCar3DView?,
) : LinearLayout(a) {
    private val kit get() = a.kit

    private val advisor = com.daand.drivemusic.obd.GearAdvisor()
    private var advisedAt = 0L
    private var modeButton: TextView? = null
    private var adviceMain: TextView? = null
    private var adviceSub: TextView? = null
    private var adviceKind: com.daand.drivemusic.obd.GearAdvisor.Kind? = null
    private var turboUntil = 0L

    init {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = kit.dp(60)
        background = Style.rounded(Style.SURFACE, kit.dp(Style.R_SMALL).toFloat())
        setPadding(kit.dp(2), kit.dp(2), kit.dp(12), kit.dp(2))
        val dutch = Prefs(a).greetingDutch
        modeButton = TextView(a).apply {
            textSize = 16f; typeface = Ui.MEDIUM; gravity = Gravity.CENTER; setTextColor(Style.TEXT)
            background = Style.button(Style.SURFACE2, kit.dp(Style.R_SMALL).toFloat())
            setPadding(kit.dp(14), 0, kit.dp(14), 0); minWidth = kit.dp(96)
            setOnClickListener {
                val p = Prefs(a)
                val all = com.daand.drivemusic.obd.DriveStyle.values()
                p.driveStyle = all[(p.driveStyle.ordinal + 1) % all.size]
                DriveLog.log("Drive Mode: drive mode ${p.driveStyle.key}")
                showMode(); update()
            }
            // Easter egg: hold the button for the mode this car doesn't have.
            setOnLongClickListener { turbo(); true }
            Feel.press(this)
        }
        addView(modeButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, kit.dp(56)))   // Drive Mode: ≥ 56 dp
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            adviceMain = TextView(a).apply {
                textSize = 20f; typeface = Ui.MEDIUM; setTextColor(Style.TEXT); maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END; fontFeatureSettings = Style.TABULAR
            }
            adviceSub = TextView(a).apply {
                textSize = 13f; setTextColor(Style.TEXT2); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                fontFeatureSettings = Style.TABULAR; visibility = View.GONE
            }
            addView(adviceMain); addView(adviceSub)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = kit.dp(12) })
        visibility = if (Prefs(a).gearAdvice) View.VISIBLE else View.GONE
        showMode()
        adviceMain?.text = if (dutch) "Schakeladvies onderweg" else "Gear advice while driving"
        adviceMain?.setTextColor(Style.TEXT2)
    }

    /** "Turbo": a mode the 1.6 MIVEC doesn't have - says so, dryly, while stars streak past behind the car. */
    private fun turbo() {
        if (android.os.SystemClock.uptimeMillis() < turboUntil) return
        turboUntil = android.os.SystemClock.uptimeMillis() + EasterEggs.TURBO_MS
        val dutch = Prefs(a).greetingDutch
        DriveLog.log("Drive Mode: turbo")
        modeButton?.text = "Turbo"
        adviceMain?.let { it.setTextColor(Style.PRIMARY); Motion.swapText(it, if (dutch) "Turbo: niet aanwezig" else "Turbo: not fitted") }
        adviceSub?.let { it.text = if (dutch) "De 1.6 MIVEC doet al zijn best" else "The 1.6 MIVEC is already doing its best"; it.visibility = View.VISIBLE }
        car3d()?.warp()
        Greeter(a).speak(if (dutch) "Turbomodus inschakelen. Even kijken. Geen turbo gevonden. De één punt zes zegt dat hij al zijn best doet."
            else "Engaging turbo mode. Checking. No turbo found. The one point six says it's already doing its best.", dutch) {}
        modeButton?.postDelayed({
            if (a.isFinishing) return@postDelayed
            showMode(); adviceKind = null; update()
        }, EasterEggs.TURBO_MS)
    }

    private fun showMode() {
        val p = Prefs(a)
        val st = p.driveStyle
        modeButton?.let { b ->
            b.text = st.label(p.greetingDutch)
            b.contentDescription = (if (p.greetingDutch) "Rijmodus: " else "Drive mode: ") + st.label(p.greetingDutch) +
                (if (p.greetingDutch) ". Tik om te wisselen" else ". Tap to change")
        }
    }

    /** The advice for the latest reading (once per reading), with what's coming on the map's road. */
    fun update() {
        val row = this
        val p = Prefs(a)
        val want = if ((p.gearAdvice || com.daand.drivemusic.drive.DemoDrive.active) && p.obdOn) View.VISIBLE else View.GONE
        if (row.visibility != want) row.visibility = want
        if (want != View.VISIBLE) return
        if (android.os.SystemClock.uptimeMillis() < turboUntil) return   // the Turbo joke has the row for now
        val obd = com.daand.drivemusic.obd.ObdManager
        val s = obd.live()
        val dutch = p.greetingDutch
        val style = p.driveStyle
        val a = if (s?.speedKmh != null && s.rpm != null) {
            if (s.at != advisedAt) {
                advisedAt = s.at
                advisor.learned(obd.learnedGears())
                val fixed = mapRoad().fresh()
                val speedMs = s.speedKmh / 3.6f
                val on = com.daand.drivemusic.drive.MapRoad.Glide.moved(speedMs, android.os.SystemClock.elapsedRealtime() - (fixed?.atMs ?: 0L))
                lastAdvice = advisor.advise(com.daand.drivemusic.obd.GearAdvisor.Reading(s.at, s.speedKmh, s.rpm,
                    s.extra[0x04], warm = (s.coolantC ?: 70) >= 60, brake = obd.body()?.brake == true,
                    coming = fixed?.result?.coming?.movedOn(on) ?: com.daand.drivemusic.roads.RoadEvents.Coming.NONE,
                    limitKmh = fixed?.result?.maxSpeedKmh ?: 0), style, dutch)
                logAdvice(lastAdvice, s, style, fixed != null)
            }
            lastAdvice
        } else null
        val main: String; val sub: String; val color: Int
        when {
            a == null -> { main = if (dutch) "Schakeladvies onderweg" else "Gear advice while driving"; sub = ""; color = Style.TEXT2 }
            a.kind == com.daand.drivemusic.obd.GearAdvisor.Kind.NONE -> {
                main = a.gear?.let { if (dutch) "In $it" else "In $it" } ?: ""
                sub = ""; color = Style.TEXT2
            }
            else -> {
                main = a.text; sub = a.sub
                color = when (a.kind) { com.daand.drivemusic.obd.GearAdvisor.Kind.UP -> Style.PRIMARY; com.daand.drivemusic.obd.GearAdvisor.Kind.SHIFT_NOW -> Style.ON_PRIMARY; com.daand.drivemusic.obd.GearAdvisor.Kind.DOWN -> Style.AMBER; com.daand.drivemusic.obd.GearAdvisor.Kind.LIFT_OFF -> Style.GREEN; else -> Style.TEXT }
            }
        }
        adviceMain?.let { if (Motion.target(it) != main && it.text != main) Motion.swapText(it, main); if (it.currentTextColor != color) it.setTextColor(color) }
        adviceSub?.let { tv ->
            if (tv.text != sub) tv.text = sub
            val vis = if (sub.isEmpty()) View.GONE else View.VISIBLE
            if (tv.visibility != vis) tv.visibility = vis
        }
        // Shift now (Performance, near the red line): the row lights up.
        val kind = a?.kind
        if (kind != adviceKind) {
            val was = adviceKind; adviceKind = kind
            row.background = Style.rounded(if (kind == com.daand.drivemusic.obd.GearAdvisor.Kind.SHIFT_NOW) Style.PRIMARY else Style.SURFACE, kit.dp(Style.R_SMALL).toFloat())
            if (kind != null && kind != com.daand.drivemusic.obd.GearAdvisor.Kind.NONE && kind != was) Motion.nudge(row)
        }
    }
    private var lastAdvice: com.daand.drivemusic.obd.GearAdvisor.Advice? = null
    /** Why, without the countdown: a new reason is a new line (19 Dec 2026: one "60 zone" line stood for 61 s). */
    private fun reason(a: com.daand.drivemusic.obd.GearAdvisor.Advice) = a.sub.replace(Regex("""[\d.]+ k?m\b"""), "")
    private var loggedAdvice: com.daand.drivemusic.obd.GearAdvisor.Advice? = null

    /**
     * One log line each time the advice shown changes (not its countdown), to check its timing after a drive: what it
     * said, and the speed, revs and load then. No position - "50 zone in 300 m" is a distance along the road only.
     */
    private fun logAdvice(a: com.daand.drivemusic.obd.GearAdvisor.Advice?, s: com.daand.drivemusic.obd.CarSnapshot,
                          style: com.daand.drivemusic.obd.DriveStyle, map: Boolean) {
        val was = loggedAdvice
        if (a == null || (was != null && was.kind == a.kind && was.gear == a.gear && was.to == a.to && reason(was) == reason(a))) return
        loggedAdvice = a
        if (a.kind == com.daand.drivemusic.obd.GearAdvisor.Kind.NONE && (was == null || was.kind == com.daand.drivemusic.obd.GearAdvisor.Kind.NONE)) return
        DriveLog.log("GEAR: ${style.key} " + (if (a.kind == com.daand.drivemusic.obd.GearAdvisor.Kind.NONE) "advice gone" else "${a.text}" +
            (if (a.sub.isNotEmpty()) " (${a.sub})" else "")) +
            " - ${s.speedKmh} km/h, ${s.rpm} rpm, gear ${a.gear ?: "?"}, load ${s.extra[0x04]?.let { Math.round(it).toString() + "%" } ?: "?"}" +
            if (map) "" else ", no map")
    }
}
