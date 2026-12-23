package com.daand.drivemusic.ui.pages

import android.content.Intent
import com.daand.drivemusic.HomeFeatures
import com.daand.drivemusic.LineIcon

/** A settings page: builds itself into the host's column with the shared helpers of [PageKit]. */
abstract class SettingsPage(override val host: PageHost) : PageKit(host) {
    abstract fun render()
    open fun onResult(req: Int, data: Intent?) = false
    open fun onPermission(req: Int, granted: Boolean) = false
    open fun onPause() {}
    open fun onDestroy() {}

    /** The page's head: back, the icon, the name and the same state line as on Home. */
    fun pageHeader(back: Page = Page.HOME, icon: LineIcon.Kind? = null, state: String? = null) {
        val f = HomeFeatures.forPage(host.page.name)
        host.view.head(host.page.title, icon ?: f?.icon, state ?: f?.let { host.featureState(it.id) }) { host.go(back, back = true) }
    }
}
