package com.daand.drivemusic.ui.pages

import android.content.Intent
import android.widget.LinearLayout
import com.daand.drivemusic.HomeFeatures
import com.daand.drivemusic.LineIcon
import com.daand.drivemusic.Style
import com.daand.drivemusic.Ui
import com.daand.drivemusic.roads.MapPackStore
import com.daand.drivemusic.ui.Spinner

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

    /** A file the app fetches (a map, a voice): which one the phone has, and a tap to get it or a newer one. [big]: a main button while it is missing. */
    @android.annotation.SuppressLint("SetTextI18n")
    fun packRow(store: MapPackStore<*>, title: String, download: String, big: Boolean = false, summary: (MapPackStore.Status.Ready) -> String) {
        val dutch = prefs.greetingDutch
        val here = host.page
        val st = store.status(ctx)
        val have = store.installed(ctx)
        // A download reports progress from its own thread; redraw this page while it is showing.
        store.onChange = { ctx.runOnUiThread { if (!ctx.isDestroyed && host.page == here) host.refresh() } }
        val value = when (st) {
            is MapPackStore.Status.None -> if (dutch) "Nog niet gedownload" else "Not downloaded yet"
            is MapPackStore.Status.Downloading -> (if (dutch) "Downloaden " else "Downloading ") + st.percent + "%"
            is MapPackStore.Status.Ready -> summary(st)
            is MapPackStore.Status.Failed -> when (st.why) {
                MapPackStore.Why.NEEDS_WIFI ->
                    if (dutch) "Wacht op wifi - tik nogmaals om mobiel internet te gebruiken" else "Waiting for Wi-Fi - tap again to use mobile data"
                MapPackStore.Why.OFFLINE -> if (dutch) "Geen verbinding, probeer het later" else "No connection, try again later"
                MapPackStore.Why.NO_SPACE -> if (dutch) "Te weinig opslagruimte" else "Not enough free storage"
                MapPackStore.Why.NOT_PUBLISHED -> if (dutch) "Nog niet gepubliceerd" else "Not published yet"
                MapPackStore.Why.BAD_CHECKSUM -> if (dutch) "Download beschadigd, probeer opnieuw" else "Download damaged, try again"
                else -> if (dutch) "Downloaden mislukt" else "Download failed"
            } + (if (have != null) "\n" + summary(have) else "")
        }
        val busy = st is MapPackStore.Status.Downloading
        val get: () -> Unit = { store.download(ctx, allowMetered = st is MapPackStore.Status.Failed && st.needsUnmetered) }
        if (big && have == null) {
            button(if (busy) value else download, accent = true, enabled = !busy, busy = busy) { get() }
            if (st is MapPackStore.Status.Failed) text(value)
            return
        }
        val end: android.view.View? = when {
            busy -> Spinner(ctx, Style.TEXT).apply { layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)) }
            have == null -> android.widget.TextView(ctx).apply { text = "Download"; textSize = 14f; Ui.link(this); setPadding(dp(12), 0, 0, 0) }
            else -> Ui.icon(ctx, LineIcon.Kind.REFRESH, 18).apply { layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)) }
        }
        add(line(title, value, if (have == null) LineIcon.Kind.DOWNLOAD else null, end, onClick = if (busy) null else get).apply {
            contentDescription = "${title}: $value. " + if (have == null) download else if (dutch) "Zoek een nieuwere" else "Check for a newer one"
        }, true)
    }
}
