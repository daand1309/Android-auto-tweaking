package com.daand.drivemusic.ui.pages

import android.content.Intent
import com.daand.drivemusic.ui.PageView

/** What every settings page may use; implemented by MainActivity. */
interface PageHost : KitHost {
    /** The page as it stands: its sky, its head, its scroll view. */
    val view: PageView
    val scroll: android.widget.ScrollView get() = view.scroll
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
    /** Another theme: the new colours melt over the page. */
    fun recolour()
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
