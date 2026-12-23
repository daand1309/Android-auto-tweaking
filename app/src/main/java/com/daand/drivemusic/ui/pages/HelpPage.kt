package com.daand.drivemusic.ui.pages

import android.annotation.SuppressLint
import android.content.Intent
import com.daand.drivemusic.*

@SuppressLint("SetTextI18n")
class HelpPage(host: PageHost) : SettingsPage(host) {

    /** This page is there to be read. */
    override val folds get() = false

    override fun render() {
        pageHeader()

        header("If the music keeps pausing")
        text("• Samsung: put YouTube Music, Android Auto, MicroG and Bijrijder in 'Never sleeping apps'.\n" +
            "• YouTube Music: turn on Smart downloads; turn off 'Remind me to take a break'.\n" +
            "• Logs show GOOGLE ASSISTANT before pauses? Lower 'Hey Google' sensitivity.\n" +
            "• Wired Android Auto dropping? Try a short, good USB cable.\n" +
            "• Music doesn't start at all? Music & driving → check which app it plays from.")
        button("Open the drive logs", icon = LineIcon.Kind.LIST) { ctx.startActivity(Intent(ctx, LogActivity::class.java)) }

        header("The car screen")
        navRow("Car screen setup", "Show Bijrijder in Android Auto", LineIcon.Kind.SCREEN) { host.go(Page.CAR) }

        header("Privacy")
        text("• Internet only for update checks and map files (GitHub), weather (Open-Meteo, location rounded to ~10 km; in NL/BE also the Buienradar rain radar, rounded to ~5 km; MET Norway and wttr.in as backups, ~10 km - MET Norway is told the app's name and GitHub page), fuel prices " +
            "(ANWB's station database: a box of about 15 km around a position rounded to ~1 km) and, if on, " +
            "internet radio (the station you play; adding one searches radio-browser.info with the words you type, or for stations near you a position rounded to ~10 km), " +
            "drive news (NU.nl, NOS, NL Times and regional newsrooms; Google News is searched for your town name).\n" +
            "• Notifications are never read. Logs stay on the phone unless you share them.\n" +
            "• Where's my car (optional): your parked spot is saved on the phone only, never sent anywhere.\n" +
            "• The natural voices (George, Daan) run on the phone: nothing they say is sent. Each is fetched once from Hugging Face. Google's engine under them would report its use to Google; the app blocks that.\n" +
            "• The premium voice (if you set it up) sends the spoken text to Microsoft (with your name, if the greeting uses it), and nothing else.\n" +
            "• APK & recalls (if you enter your plate): the plate is sent to the RDW's open data, weekly - never logged.\n" +
            "• Search the web (Possible issues, only when you tap it): the fault code and \"Mitsubishi ASX 1.6\" go to Bing, the code to Mechanics Stack Exchange.\n" +
            "• Setting the weather to where you are: Android (Google) names the town, from a position rounded to ~1 km.\n" +
            "• FM tip: worked out on the phone from a built-in list of Dutch FM transmitters (frequencies: radios.nl; " +
            "places: © OpenStreetMap contributors) - nothing is sent.\n" +
            "• Traffic jams (Drive Mode, real road, if on): NDW's list for the whole country, every 2 minutes - your position is never sent.\n" +
            "• Garages near you (Drive Mode, real road, if on): asked at the RDW by number, which tells it the town.\n" +
            "• Record my drives (GPS), only if you switch it on: the last three, on the phone only - you share one yourself.\n" +
            "• Car screen shortcuts: Home / Work and up to 3 favourite contacts you pick yourself - stored on the phone only, never logged. An address you type is looked up by Android (Google).\n" +
            "• No overlay, accessibility, SMS or storage access, and no access to your contact list (only a contact you pick).")

        header("Still stuck?")
        text("Home → Music & driving is where the music settings live; Home → Setup runs the checklist again and " +
            "explains a greyed-out switch.\nFor help from someone else: Home → Logs → Share sends a file with what " +
            "happened, your Android version and your music app.")
    }

}
