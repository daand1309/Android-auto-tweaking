package com.daand.drivemusic.ui.pages

import android.content.Intent

/** A settings page: builds itself into the host's column with the shared helpers of [PageKit]. */
abstract class SettingsPage(host: PageHost) : PageKit(host) {
    abstract fun render()
    open fun onResult(req: Int, data: Intent?) = false
    open fun onPermission(req: Int, granted: Boolean) = false
    open fun onPause() {}
    open fun onDestroy() {}
}
