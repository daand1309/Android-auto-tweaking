package com.daand.drivemusic.ui.pages

import android.app.Activity
import android.content.Intent
import android.widget.LinearLayout
import com.daand.drivemusic.Prefs

/** What every settings page may use; implemented by MainActivity. */
interface PageHost {
    val activity: Activity
    val prefs: Prefs
    /** The column the current page is built into. */
    val root: LinearLayout
    /** The page's scroll view. */
    val scroll: android.widget.ScrollView
    /** The section card the next row goes into (shared, so a helper called from another page continues the same card). */
    var group: LinearLayout?
    /** Pages other pages call into (made once, kept). */
    val setupPage: SetupPage
    val carPage: CarPage
    val servicePage: ServicePage
    val issuesPage: IssuesPage
    val statsPage: StatsPage
    val tripsPage: TripsPage
    val updatesPage: UpdatesPage
    val musicPage: MusicPage
    /** The page being shown. */
    val page: Page
    /** The page being drawn glides in (a new page / app start). */
    val entering: Boolean
    /** Navigate (a new page glides in). */
    fun go(page: Page, back: Boolean = false, section: String? = null)
    /** Draw the current page again. */
    fun refresh()
    fun toast(text: String)
    /** The one-line state under a feature's name (same line as on Home). */
    fun featureState(id: String): String
    fun askText(title: String, hint: String, initial: String, numeric: Boolean = false, onOk: (String) -> Unit)
    /** A number input (comma or dot both fine); empty = 0; the page redraws afterwards. */
    fun askNumber(title: String, hint: String, initial: Double, onOk: (Double) -> Unit)
    /** Stops a voice sample playing on the Voice page, if one is. */
    fun stopVoiceSample()
    fun openAppSettings(pkg: String)
    fun pickDocument(intent: Intent, req: Int)
}
