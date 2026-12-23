package com.daand.drivemusic

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import com.daand.drivemusic.drive.SkyDrawable
import com.daand.drivemusic.ui.Sheet
import com.daand.drivemusic.ui.pages.KitActivity
import java.io.File

/** Shows the drive log and lets you share it (e.g. paste it into a chat to get help fixing a problem). */
@SuppressLint("SetTextI18n")
class LogActivity : KitActivity() {

    private lateinit var logView: TextView
    private lateinit var filter: TextView
    /** What you can do with it: always there, under the thumb, as the log itself opens at its end. */
    private lateinit var tools: LinearLayout
    private var problemsOnly = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        stage.next(); view.small = true; view.setSky(SkyDrawable(Style.BG, haze = false))
        view.head("Drive logs", null, null) { finish() }
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE; textSize = 11f; setTextColor(Style.TEXT); setTextIsSelectable(true)
            background = Style.glass(kit.dp(Style.R_GLASS).toFloat()); setPadding(kit.dp(14), kit.dp(14), kit.dp(14), kit.dp(14))
        }
        kit.addCard(logView)
        filter = tool("Problems only", LineIcon.Kind.WARN) {
            problemsOnly = !problemsOnly
            Motion.swapText(filter, if (problemsOnly) "Show all" else "Problems only")
            load()
        }
        tools = LinearLayout(this).apply {
            background = Style.glass(kit.dp(Style.R_GLASS).toFloat(), 0xF01B1D20.toInt()); clipToOutline = true; isClickable = true
            addView(tool("Refresh", LineIcon.Kind.REFRESH) { load() }.parent as View, cell())
            addView(filter.parent as View, cell(1.3f))
            addView(tool("Share", LineIcon.Kind.SHARE) { share() }.parent as View, cell())
            addView(tool("Clear", LineIcon.Kind.TRASH, Ui.DANGER_TEXT) {
                Sheet(this@LogActivity, "Delete all logs?").text("They're only on this phone, so they can't be recovered.")
                    .button("Delete", danger = true) { DriveLog.clear(); DriveLog.log("Log cleared"); load() }.button("Cancel").show()
            }.parent as View, cell())
        }
        stage.addView(tools, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        tools.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ -> onMargins(safe, b - t) }
        stage.open(null)
        if (Motion.enabled) { tools.alpha = 0f; Motion.play(420, 200, Motion.OUT, { tools.alpha = it; tools.translationY = kit.dp(30) * (1 - it) }) }
    }

    private var safe = Rect()
    override fun onMargins(r: Rect) = onMargins(r, tools.height)
    /** The log ends above the buttons, however high large letters make them. */
    private fun onMargins(r: Rect, tall: Int) {
        val gap = kit.dp(10)
        val under = Rect(r.left, r.top, r.right, r.bottom + tall)
        if (safe == r && margins == under) return
        safe = r; margins = under
        tools.layoutParams = (tools.layoutParams as FrameLayout.LayoutParams).apply { setMargins(r.left + gap, 0, r.right + gap, r.bottom + gap) }
        stage.post { stage.margins(under); toEnd() }
    }
    private var margins = Rect()
    private fun toEnd() = view.scroll.post { view.scroll.fullScroll(View.FOCUS_DOWN) }

    private fun cell(share: Float = 1f) = LinearLayout.LayoutParams(0, -1, share)

    /** One of the buttons at the bottom: its icon over its word (which is what comes back, to change it). */
    private fun tool(name: String, icon: LineIcon.Kind, color: Int = Style.TEXT, onClick: () -> Unit): TextView {
        val word = TextView(this).apply {
            text = name; textSize = 13f; typeface = Ui.MEDIUM; setTextColor(color); gravity = Gravity.CENTER; maxLines = 2; setPadding(0, kit.dp(4), 0, 0)
        }
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; minimumHeight = kit.dp(64); setPadding(kit.dp(4), kit.dp(10), kit.dp(4), kit.dp(10))
            background = Style.button(Color.TRANSPARENT, 0f)
            addView(Ui.icon(this@LogActivity, icon, 22, color), LinearLayout.LayoutParams(kit.dp(22), kit.dp(22)))
            addView(word)
            setOnClickListener { onClick() }; Feel.press(this, 0.94f)
        }
        return word
    }

    /** Every time it comes into view, not only the first: left open during a drive, it still showed the log from before it. */
    override fun onStart() { super.onStart(); load() }

    /** Which load is the latest: an older one finishing late doesn't overwrite it. */
    private var loadGen = 0

    /** Reads the log (up to 1.5 MB on disk) and colours it on a background thread; the screen never waits for it. */
    private fun load() {
        val gen = ++loadGen
        val onlyProblems = problemsOnly
        if (logView.text.isNullOrEmpty()) logView.text = "Loading…"
        Thread({
            val text = runCatching { build(onlyProblems) }.getOrElse { "Couldn't read the log (${it.message})" }
            runOnUiThread {
                if (gen != loadGen || isFinishing) return@runOnUiThread
                logView.text = text
                toEnd()
            }
        }, "log-load").start()
    }

    private fun build(problemsOnly: Boolean): CharSequence {
        var lines = DriveLog.readAll().lines().filter { it.isNotBlank() }
        lines = lines.filter { LogFilter.keep(it, problemsOnly) }
        lines = lines.takeLast(600)
        if (lines.isEmpty()) return if (problemsOnly) "No problems logged 🎉" else "No logs yet. Go for a drive!"
        // Colour-code: red = problems, green = success, blue = start/end of a drive.
        val sb = SpannableStringBuilder()
        for (line in lines) {
            val start = sb.length
            sb.append(line).append('\n')
            val color = when {
                LogFilter.isProblem(line) -> Color.rgb(0xE5, 0x39, 0x35)
                line.contains("success") || line.contains("RESUME: auto-resuming") -> Color.rgb(0x2E, 0x9D, 0x4F)
                LogFilter.isDriveMark(line) -> Color.rgb(0x1E, 0x88, 0xE5)
                else -> null
            }
            if (color != null) {
                sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    private fun share() {
        val pm = getSystemService(PowerManager::class.java)
        fun ver(pkg: String) = try { packageManager.getPackageInfo(pkg, 0).versionName } catch (e: Exception) { "not installed" }
        val header = buildString {
            appendLine("Bijrijder log")
            appendLine("Bijrijder: ${ver(packageName)}")
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            val music = prefs.musicPackage
            val microG = MusicApps.findMicroG(this@LogActivity)
            appendLine("Music app: $music ${ver(music)}, MicroG: ${microG?.let { "$it ${ver(it)}" } ?: "not found"}")
            appendLine("Android Auto: ${ver(DriveMonitorService.ANDROID_AUTO)}")
            appendLine("Battery unrestricted: music=${pm.isIgnoringBatteryOptimizations(music)}, MicroG=${microG?.let { pm.isIgnoringBatteryOptimizations(it) }}, " +
                "AA=${pm.isIgnoringBatteryOptimizations(DriveMonitorService.ANDROID_AUTO)}, app=${pm.isIgnoringBatteryOptimizations(packageName)}")
            appendLine("Monitor running: ${DriveMonitorService.instance != null}")
            appendLine("----")
        }
        // Reading and writing the whole log off the main thread, then the share sheet.
        Thread({
            val dir = File(cacheDir, "shared").apply { mkdirs() }
            val file = File(dir, "drive-music-log.txt")
            val ok = runCatching { file.writeText(header + DriveLog.readAll()) }.isSuccess
            runOnUiThread { if (!isFinishing) { if (ok) shareFile(file) else android.widget.Toast.makeText(this, "Couldn't read the log", android.widget.Toast.LENGTH_SHORT).show() } }
        }, "log-share").start()
    }

    private fun shareFile(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Bijrijder log")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Share log"))
    }
}
