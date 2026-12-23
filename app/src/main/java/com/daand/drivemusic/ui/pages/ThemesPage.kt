package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.widget.LinearLayout
import com.daand.drivemusic.*
import com.daand.drivemusic.ui.OnOff

@SuppressLint("SetTextI18n")
class ThemesPage(host: PageHost) : SettingsPage(host) {

    /** Themes and animations: how the whole app looks. A new theme shows up here by itself (Style.ALL_THEMES). */
    override fun render() {
        pageHeader()
        header("Theme")
        val now = Style.theme(prefs.theme).id
        choices("themes", 2, Style.ALL_THEMES.indexOfFirst { it.id == now }, Style.ALL_THEMES.map { t ->
            tile(t.name, null, t.id == now) { if (t.id != now) { prefs.theme = t.id; Style.apply(t.id); host.recolour() } }.apply {
                // In its own colours: the dark it stands on, and its accent as a switch that's on.
                background = Style.glass(dp(Style.R_GLASS).toFloat(), t.bg, press = true)
                (getChildAt(0) as android.widget.TextView).setTextColor(t.text)
                addView(OnOff(ctx, true, t.primary, t.onPrimary).apply { importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO }, 0,
                    LinearLayout.LayoutParams(dp(56), dp(38)))
            }
        })
        header("Animations")
        switch("Animations (launch, pages, power-up sweep)", prefs.animations, LineIcon.Kind.SPARK) {
            prefs.animations = it; Motion.enabled = it; host.refresh()
        }
    }
}
