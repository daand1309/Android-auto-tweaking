package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.daand.drivemusic.*

@SuppressLint("UseSwitchCompatOrMaterialCode", "SetTextI18n")
class BackupPage(host: PageHost) : SettingsPage(host) {

    override fun render() {
        pageHeader()
        header("What a backup holds")
        text("Your name, voice, location, car and adapter details, service intervals and every switch - " +
            "so you don't have to set the app up again after a reinstall or a new phone.\n" +
            "Your radio stations are in it too.\n" +
            "Not in it: your trips, battery history, fuel log, logs and pictures (those stay on the phone), and nothing " +
            "personal - no number plate, no Home / Work, no favourite contacts (set those again on a new phone).")

        header("Save")
        button("Save settings to a file", accent = true) {
            @Suppress("DEPRECATION")
            host.pickDocument(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "drive-music-settings.json")
            }, MainActivity.REQ_EXPORT)
        }
        header("Restore")
        button("Restore settings from a file") {
            @Suppress("DEPRECATION")
            host.pickDocument(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }, MainActivity.REQ_IMPORT)
        }
        text("A restore only changes what the file contains - anything it doesn't mention stays as it is on this phone.")
    }

}
