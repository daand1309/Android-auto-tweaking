package com.daand.drivemusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DutchWordsTest {
    @Test
    fun numbers() = mapOf(0 to "nul", 1 to "één", 11 to "elf", 20 to "twintig", 21 to "eenentwintig", 22 to "tweeëntwintig", 33 to "drieëndertig",
        48 to "achtenveertig", 100 to "honderd", 101 to "honderdeen", 260 to "tweehonderdzestig", 1000 to "duizend", 1650 to "duizend zeshonderdvijftig",
        2004 to "tweeduizend vier", 121000 to "honderdeenentwintigduizend", -3 to "min drie")
        .forEach { (n, w) -> assertEquals(w, DutchWords.number(n.toLong())) }

    @Test
    fun linesTheAppSays() = mapOf(
        "Aangekomen. 18 kilometer, voor € 2,40 aan brandstof." to "Aangekomen. Achttien kilometer, voor twee euro veertig aan brandstof.",
        "De goedkoopste is 2,09 euro, 3,2 kilometer hiervandaan." to "De goedkoopste is twee euro en negen cent, drie komma twee kilometer hiervandaan.",
        "€ 1,999" to "twee euro", "€ 0,85" to "vijfentachtig cent",
        "De accu staat wat laag, 11 komma 6 volt." to "De accu staat wat laag, elf komma zes volt.",
        "Code P 0 3 0 1: overslag in cilinder 1." to "Code P nul drie nul één: overslag in cilinder één.",
        "Code P0301." to "Code P nul drie nul één.",
        "Het is -3 graden, 80% kans op regen." to "Het is min drie graden, tachtig procent kans op regen.",
        "Het is -3°C buiten" to "Het is min drie graden buiten",
        "Om 17.05 uur, en om 9.00 uur." to "Om zeventien uur vijf, en om negen uur.",
        "Op de A44 mag je 100 km/h." to "Op de A vierenveertig mag je honderd kilometer per uur.",
        "Windstoten tot 100 kilometer per uur (code 3)." to "Windstoten tot honderd kilometer per uur (code drie).",
        "1.250 kilometer" to "duizend tweehonderdvijftig kilometer", "MP3" to "MP drie",
        "Geen cijfers, dus niets te doen." to "Geen cijfers, dus niets te doen.",
    ).forEach { (from, to) -> assertEquals(from, to.lowercase(), DutchWords.inWords(from).lowercase()) }

    @Test
    fun nothingIsLeftToStumbleOver() {
        val r = java.util.Random(4)
        val bits = listOf("€", "%", "°", ",", ".", "-", " ", "A", "P", "km", "uur", "12", "0", "7", "1.000", "99999999999999999999", "2,5", ":", "é")
        repeat(20_000) {
            val s = (0..r.nextInt(9)).joinToString("") { bits[r.nextInt(bits.size)] }
            val w = DutchWords.inWords(s)
            assertFalse("$s -> $w", w.any { it.isDigit() })
        }
    }
}
