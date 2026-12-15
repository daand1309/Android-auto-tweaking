package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.app.AlertDialog
import com.daand.drivemusic.*

@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class ThemesPage(host: PageHost) : SettingsPage(host) {

    /** Themes and animations: how the whole app looks. A new theme shows up here by itself (Style.ALL_THEMES). */
    override fun render() {
        pageHeader()
        header("Theme")
        Style.ALL_THEMES.forEach { t ->
            val current = Style.theme(prefs.theme).id == t.id
            stepperLike(t.name, if (current) "In use" else "Use", swatch = t, inUse = current) {
                if (!current) { prefs.theme = t.id; Style.apply(t.id); ctx.recreate() }
            }
        }
        header("Animations")
        switch("Animations (launch, pages, power-up sweep)", prefs.animations) {
            prefs.animations = it; Motion.enabled = it; host.refresh()
        }
        text("The Drive Mode intro has its own switch under Drive Mode.")
    }
}
