package com.daand.drivemusic.ui.pages

/** The screens of the phone app (same names and titles as ever; the tests open them by name). */
enum class Page(val title: String) {
    HOME("Bijrijder"), SETUP("Setup"), MUSIC("Music & driving"), GREETING("Welcome greeting"),
    VOICE("Voice"), DRIVE_MODE("Drive Mode"), UPDATES("Updates"), HELP("Help & privacy"),
    CAR("Car screen"), BACKUP("Backup & restore"), OBD("Car data (OBD)"), STATS("Car stats"), TRIPS("Trips & costs"), THEMES("Themes"), SERVICE("Service"), ISSUES("Possible issues")
}
