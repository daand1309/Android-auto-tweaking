package com.daand.drivemusic

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File

/** Shows the drive log and lets you share it (e.g. paste it into a chat to get help fixing a problem). */
@SuppressLint("SetTextI18n")
class LogActivity : Activity() {

    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var filterBtn: Button
    private var problemsOnly = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Screen stays on while the app is open (it sits in a car holder); normal timeout again once you leave.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        DriveLog.init(this)

        // Same header as the settings pages: a back chevron, then the title; the actions below.
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), dp(10), dp(4))
            addView(ImageView(this@LogActivity).apply {
                setImageDrawable(LineIcon(LineIcon.Kind.CHEVRON, Style.TEXT)); rotation = 180f
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = Style.button(Color.TRANSPARENT, dp(24).toFloat())
                contentDescription = "Back"; setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(4) })
            addView(TextView(this@LogActivity).apply { text = "Drive logs"; Ui.title(this, 24f) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), 0, dp(10), dp(6))
            addView(btn("Refresh") { load() })
            filterBtn = btn("Problems only", weight = 1.4f) {
                problemsOnly = !problemsOnly
                filterBtn.text = if (problemsOnly) "Show all lines" else "Problems only"
                load()
            }
            addView(filterBtn)
            addView(btn("Share") { share() })
            addView(btn("Clear", danger = true) {
                AlertDialog.Builder(this@LogActivity)
                    .setTitle("Delete all logs?")
                    .setMessage("They're only on this phone, so they can't be recovered.")
                    .setPositiveButton("Delete") { _, _ -> DriveLog.clear(); DriveLog.log("Log cleared"); load() }
                    .setNegativeButton("Cancel", null)
                    .show()
            })
        }
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Style.TEXT)
            setTextIsSelectable(true)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        scroll = ScrollView(this).apply {
            addView(logView)
            background = Style.rounded(Style.SURFACE, dp(Style.R_CARD).toFloat())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                setMargins(dp(10), 0, dp(10), dp(10))
            }
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Style.BG)
            addView(title)
            addView(buttons)
            addView(scroll)
        }
        setContentView(content)
        // Keep clear of the status/navigation bars (Android 15+ draws edge-to-edge).
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        window.statusBarColor = Style.BG
        window.navigationBarColor = Style.BG
    }

    /** Every time it comes into view, not only the first: left open during a drive, it still showed the log from before it. */
    override fun onStart() { super.onStart(); load() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /**
     * Four buttons share one row: labels shrink a little before they wrap, and only ever wrap between
     * words ("Refres/h" and "Proble/ms only" on a normal phone), all four the same height.
     */
    private fun btn(label: String, danger: Boolean = false, weight: Float = 1f, onClick: () -> Unit) = Button(this).apply {
        text = label
        if (danger) Ui.danger(this) else Ui.secondary(this)
        setPadding(dp(6), dp(10), dp(6), dp(10)); minHeight = dp(48); minimumHeight = dp(48)
        maxLines = 2
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply { marginEnd = dp(6) }
        setOnClickListener { onClick() }
    }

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
                scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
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
            val music = Prefs(this@LogActivity).musicPackage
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
