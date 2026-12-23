package com.daand.drivemusic

/**
 * Writes every number in a Dutch line out in words ("2,09 euro" -> "twee euro en negen cent"), because the Dutch
 * voice on the phone (Daan) stumbles over digits and signs: it once made fifteen seconds of noise out of "€ 2,40".
 * The English voice reads them itself. Pure, unit tested; the last step before speaking, so no text needs to know.
 */
object DutchWords {
    private val SMALL = ("nul één twee drie vier vijf zes zeven acht negen tien elf twaalf dertien veertien vijftien zestien " +
        "zeventien achttien negentien").split(" ")
    private val TENS = "_ _ twintig dertig veertig vijftig zestig zeventig tachtig negentig".split(" ")

    /** 0 .. 999,999 in words: 21 -> "eenentwintig". Anything bigger digit by digit. */
    fun number(n: Long): String = when {
        n < 0 -> "min ${number(-n)}"
        n < 20 -> SMALL[n.toInt()]
        n < 100 -> (n % 10).toInt().let { u -> (if (u == 0) "" else joined(u.toLong()) + (if (u == 2 || u == 3) "ën" else "en")) + TENS[(n / 10).toInt()] }
        n < 1000 -> (if (n / 100 == 1L) "" else joined(n / 100)) + "honderd" + (if (n % 100 == 0L) "" else joined(n % 100))
        n < 1_000_000 -> (if (n / 1000 == 1L) "" else joined(n / 1000)) + "duizend" + (if (n % 1000 == 0L) "" else " " + number(n % 1000))
        else -> digits(n.toString())
    }

    /** Inside a longer word "één" loses its accents. */
    private fun joined(n: Long) = number(n).replace("één", "een")
    private fun digits(s: String) = s.filter(Char::isDigit).map { SMALL[it - '0'] }.joinToString(" ")
    private fun whole(s: String) = s.replace(".", "").toLongOrNull()?.let(::number) ?: digits(s)

    /** "2,09" -> "twee euro en negen cent"; "2,40" -> "twee euro veertig"; "2,094" (a litre price) -> rounded to the cent. */
    private fun euros(s: String): String {
        val cents = Math.round(s.replace(",", ".").toDouble() * 100)
        val (e, c) = cents / 100 to cents % 100
        return when {
            c == 0L -> "${number(e)} euro"
            e == 0L -> "${number(c)} cent"
            c < 10 -> "${number(e)} euro en ${number(c)} cent"
            else -> "${number(e)} euro ${number(c)}"
        }
    }

    private val STEPS: List<Pair<Regex, (MatchResult) -> String>> = listOf(
        Regex("""€\s*(\d+(?:[.,]\d+)?)""") to { m -> euros(m.groupValues[1]) },
        Regex("""\b(\d+(?:[.,]\d+)?)\s*(?:euro\b|€)""") to { m -> euros(m.groupValues[1]) },
        Regex("""\b(\d{1,2})[.:](\d{2}) uur\b""") to { m -> "${whole(m.groupValues[1])} uur" + if (m.groupValues[2] == "00") "" else " ${whole(m.groupValues[2])}" },
        Regex("""\b([PCBU])(\d)([0-9A-F]{3})\b""") to { m -> m.value.toList().joinToString(" ") },     // a fault code, letter by letter
        Regex("""\b([AN])(\d{1,3})\b""") to { m -> "${m.groupValues[1]} ${whole(m.groupValues[2])}" },   // a road
        Regex("""(?<![\w-])[-−–](?=\d)""") to { _ -> "min " },
        Regex("""\s*%""") to { _ -> " procent" },
        Regex("""\s*°\s*C?(?![A-Za-z])""") to { _ -> " graden" },
        Regex("""\bkm/h\b|\bkm/u\b""") to { _ -> "kilometer per uur" },
        Regex("""\bkm\b""") to { _ -> "kilometer" },
        Regex("""\b1e\b""") to { _ -> "eerste" },
        Regex("""\b(\d{1,3}(?:\.\d{3})+|\d+),(\d+)\b""") to { m ->      // 6,4 -> zes komma vier; 0,05 -> nul komma nul vijf
            whole(m.groupValues[1]) + " komma " + m.groupValues[2].let { d -> if (d.startsWith("0") || d.length > 2) digits(d) else whole(d) }
        },
        Regex("""\b(\d+)\.(\d{1,2})\b""") to { m -> whole(m.groupValues[1]) + " punt " + digits(m.groupValues[2]) },
        Regex("""\d{1,3}(?:\.\d{3})+|\d+""") to { m ->
            // ("MP3": the word stays apart from the letters round it.)
            val s = m.groupValues[0]; val w = if (s.length > 1 && s.startsWith("0")) digits(s) else whole(s); " $w "
        },
    )

    fun inWords(text: String): String = STEPS.fold(text) { t, (r, f) -> r.replace(t) { f(it) } }
        .replace(Regex("""\s+([.,:;!?)])"""), "$1").replace(Regex("""\s+"""), " ").replace("( ", "(").trim()
}
