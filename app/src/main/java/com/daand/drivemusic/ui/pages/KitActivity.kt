package com.daand.drivemusic.ui.pages

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.daand.drivemusic.DriveLog
import com.daand.drivemusic.Motion
import com.daand.drivemusic.Prefs
import com.daand.drivemusic.Style
import com.daand.drivemusic.ui.PageStage
import com.daand.drivemusic.ui.PageView
import com.daand.drivemusic.ui.Stack

/** A screen of its own (diagnostics, the log) made of the same pages, cards and movement as the rest of the menus. */
abstract class KitActivity : Activity(), KitHost {
    protected val kit = PageKit(this)
    protected lateinit var stage: PageStage; private set
    val view: PageView get() = stage.page
    override val activity: Activity get() = this
    override lateinit var prefs: Prefs
    override val root: LinearLayout get() = view.column
    override var group: Stack? = null
    override val open = mutableSetOf<String>()
    override val rows = mutableMapOf<String, PageStage.Row>()
    override var tapped: PageStage.Row? = null
    override fun refresh() {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Screen stays on while the app is open (it sits in a car holder); normal timeout again once you leave.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        DriveLog.init(this)
        prefs = Prefs(this); Motion.enabled = prefs.animations
        stage = PageStage(this)
        setContentView(stage)
        @Suppress("DEPRECATION") run { window.statusBarColor = 0; window.navigationBarColor = Style.BG }
        WindowCompat.setDecorFitsSystemWindows(window, false)   // the sky goes on behind the clock
        ViewCompat.setOnApplyWindowInsetsListener(stage) { _, i ->
            val b = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            onMargins(android.graphics.Rect(b.left, b.top, b.right, b.bottom)); i
        }
    }

    /** What the clock and the bars take. */
    protected open fun onMargins(r: android.graphics.Rect) = stage.margins(r)
}
