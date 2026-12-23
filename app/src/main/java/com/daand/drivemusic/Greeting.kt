package com.daand.drivemusic

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.random.Random

/** Builds the spoken welcome text. Pure logic, unit tested. */
object GreetingText {

    data class WeatherNow(
        val tempNow: Double,
        val code: Int,
        val windKmh: Double,
        val tempMin: Double,
        val tempMax: Double,
        val rainChance: Int,
        // Road-condition details (defaults = "nothing to report").
        val precipMm: Double = 0.0,
        val snowfallCm: Double = 0.0,
        val gustsKmh: Double = 0.0,
        val visibilityM: Double? = null,
        val isDay: Boolean = true,
        val nowTime: String = "",   // local "HH:mm" at the weather location
        val sunset: String = "",    // local "HH:mm"
        /** Short-term forecast (next ~75 min, 15-min steps): minutes until rain starts / stops; null = not expected. */
        val rainInMin: Int? = null,
        val dryInMin: Int? = null,
    )

    /** Song to announce: "Up first: <title> by <artist>". */
    data class Song(val title: String, val artist: String)

    fun build(
        name: String, dutch: Boolean, cal: Calendar, weather: WeatherNow?, place: String,
        random: Random = Random.Default, roads: Boolean = false, song: Song? = null, birthday: String = "",
        butler: Boolean = false,
        /** A short reminder (e.g. the car's service is due), said before the music starts. */
        reminder: String? = null,
        /** The very first greeting: "welcome", not "welcome back". */
        firstDrive: Boolean = false,
        /**
         * About 20 seconds instead of ~40: one joke instead of two, the weather in one sentence, the
         * roads only when they're not fine, a short sign-off. Safety (late night, slippery or wet
         * roads, lights), birthdays and the service reminder stay.
         */
        short: Boolean = false,
        /**
         * The forecast is offered as a question after the greeting (see [weatherQuestion]): leave it
         * out here, and the sign-off too - that comes after the answer. Road safety stays in.
         */
        askWeather: Boolean = false,
    ): String {
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val day = cal.get(Calendar.DAY_OF_WEEK)
        val parts = mutableListOf<String>()

        val who = SpeechText.spokenName(name, dutch)
        parts += if (who.isEmpty()) timeGreeting(hour, dutch) + "." else "${timeGreeting(hour, dutch)}, $who."
        parts += when {
            short && butler && dutch -> if (firstDrive) "Welkom aan boord, meneer." else "Welkom terug, meneer."
            short && butler -> if (firstDrive) "Welcome aboard, sir." else "Welcome back, sir."
            firstDrive && butler && dutch -> "Welkom aan boord, meneer. Alles staat voor u klaar."
            firstDrive && butler -> "Welcome aboard, sir. Everything is in order."
            firstDrive && dutch -> "Welkom."
            firstDrive -> "Welcome."
            butler && dutch -> "Welkom terug, meneer. Alles staat voor u klaar."
            butler -> "Welcome back, sir. Everything is in order."
            dutch -> "Welkom terug."
            else -> "Welcome back."
        }

        // A special-occasion line takes the place of one random line when it applies.
        val occasion = occasionLine(cal, birthday, dutch)
        if (occasion != null) parts += occasion
        // Short: only the day line that matters for safety (late at night).
        dayLine(day, hour, dutch)?.takeIf { !short || hour >= 23 || hour < 5 }?.let { parts += it }
        val pool = when {
            butler && dutch -> BUTLER_NL
            butler -> BUTLER_EN
            dutch -> LINES_NL
            else -> LINES_EN
        }
        val count = when { short && occasion != null -> 0; short -> 1; occasion != null -> 1; else -> 2 }
        // Short: only the jokes that are short themselves.
        val candidates = if (short) pool.filter { it.split(' ').size <= 10 } else pool
        if (butler) {
            // At most one "sir" line: with the welcome and goodbye that's 2-3 per greeting, which is
            // how often a real butler says it.
            val sirWord = if (dutch) "meneer" else "sir"
            var sirUsed = false
            candidates.shuffled(random).filter { line ->
                val hasSir = Regex("""\b$sirWord\b""").containsMatchIn(line)
                if (hasSir && sirUsed) false else { if (hasSir) sirUsed = true; true }
            }.take(count).forEach { parts += it }
        } else {
            candidates.shuffled(random).take(count).forEach { parts += it }
        }

        if (weather != null && askWeather) {
            if (roads) roadNote(weather, dutch)?.let { parts += it }
        } else if (weather != null && short) {
            parts += shortWeatherSentence(weather, dutch)
            if (roads) roadNote(weather, dutch)?.let { parts += it }
        } else if (weather != null) {
            if (butler) parts += if (dutch) "Dan het weer." else "A word on the weather."
            parts += weatherSentence(weather, place, dutch, withAdvice = !roads)
            if (roads) parts += roadSentence(weather, dutch)
        }
        if (song != null) parts += songSentence(song, dutch, upFirst = true)
        if (reminder != null) parts += reminder
        if (!(askWeather && weather != null)) parts += signOff(dutch, butler, short)
        return parts.joinToString(" ")
    }

    /**
     * The greeting as one line (owner, 23 Dec 2026: "a short single line, co-driver loaded"). Something is added only on a
     * birthday or holiday, and when the car needs something ([reminder]).
     */
    fun oneLine(dutch: Boolean, cal: Calendar, birthday: String = "", reminder: String? = null): String =
        listOfNotNull(if (dutch) "Je bijrijder is geladen." else "Co-driver loaded.", occasionLine(cal, birthday, dutch), reminder).joinToString(" ")

    /** The last line before the music. */
    fun signOff(dutch: Boolean, butler: Boolean, short: Boolean): String = when {
            short && butler && dutch -> "Muziek aan. Rijdt u voorzichtig, meneer."
            short && butler -> "Music on. Drive carefully, sir."
            short && dutch -> "Muziek aan. Goede reis!"
            short -> "Music on. Have a great drive!"
            butler && dutch -> "Ik zet uw muziek aan. Rijdt u voorzichtig, meneer."
            butler -> "I'll start your music now. Do drive carefully, sir."
            dutch -> "Ik zet je muziek aan. Goede reis!"
            else -> "Starting your music. Have a great drive!"
    }

    /** Asked after the greeting (green / red buttons); see [forecast]. */
    fun weatherQuestion(dutch: Boolean, butler: Boolean): String = when {
        butler && dutch -> "Wilt u de weersverwachting horen, meneer?"
        butler -> "Would you care for the weather forecast, sir?"
        dutch -> "Wil je de weersverwachting?"
        else -> "Want the weather forecast?"
    }

    /** The forecast, when you said yes: place, now, today's low and high, chance of rain, advice. */
    fun forecast(w: WeatherNow, place: String, dutch: Boolean): String = weatherSentence(w, place, dutch, withAdvice = true)

    /** A festive line for a birthday ("MM-DD") or a known holiday, or null. */
    fun occasionLine(cal: Calendar, birthday: String, dutch: Boolean): String? {
        val month = cal.get(Calendar.MONTH) + 1
        val dayOfMonth = cal.get(Calendar.DAY_OF_MONTH)
        val md = "%02d-%02d".format(month, dayOfMonth)
        if (birthday.isNotBlank() && birthday.trim() == md) {
            return if (dutch) "En nog iets belangrijks: gefeliciteerd met je verjaardag! Fijne dag, helemaal van mij."
            else "And something important: happy birthday! Have a wonderful day, from me to you."
        }
        return when (md) {
            "01-01" -> if (dutch) "Gelukkig nieuwjaar! Laten we er een topjaar van maken." else "Happy New Year! Let's make this one count."
            // Easter egg (owner, 8 Dec 2026): one day a year the car gets an upgrade.
            "04-01" -> if (dutch) "Goed nieuws: vannacht is je auto omgebouwd naar een V12 met zeshonderd paardenkracht. Grapje. Eén april. Het is nog steeds de trouwe één punt zes, en zo hoort het."
                else "Good news: overnight your ASX was upgraded to a V12 with six hundred horsepower. Just kidding. April fools. It's still the trusty one point six, and that's how I like it."
            "12-24" -> if (dutch) "Kerstavond! Kijk vanavond even naar je autoscherm als je stilstaat." else "It's Christmas Eve! Have a look at the car screen when you're parked."
            "12-25", "12-26" -> if (dutch) "Vrolijk kerstfeest! Rij voorzichtig door de drukte." else "Merry Christmas! Drive gently through the holiday rush."
            "12-31" -> if (dutch) "Oudjaarsdag! Rij veilig, en geniet vanavond." else "It's New Year's Eve! Drive safe, and enjoy tonight."
            "10-31" -> if (dutch) "Happy Halloween! Pas op voor spoken op de weg." else "Happy Halloween! Watch out for ghosts on the road."
            "04-27" -> if (dutch) "Fijne Koningsdag! Oranje staat je goed." else "Happy King's Day! Orange suits you."
            "12-05" -> if (dutch) "Fijne pakjesavond! Sinterklaas rijdt ook mee." else "Happy Sinterklaas evening!"
            "02-14" -> if (dutch) "Fijne Valentijnsdag! De auto houdt ook van jou." else "Happy Valentine's Day! The car loves you too."
            else -> null
        }
    }

    /** Short weather line for the car screen, e.g. "Utrecht: 18 degrees, clear skies, rain 5%". */
    /**
     * Song titles come from whoever uploaded the track, so treat them as untrusted: no line breaks or
     * control characters (they could forge log lines), no angle brackets (speech markup), sane length.
     */
    /**
     * Uploads often put "Artist - Title" in the title and the uploader's channel in the artist field
     * ("Kendrick Lamar - Prayer" by "icarus's archive"): then say "Prayer by Kendrick Lamar". Pure.
     */
    fun songFromMeta(title: String, artist: String): Song {
        val m = Regex("""^(.{2,60}?)\s+[-–—]\s+(.{2,})$""").find(title)
        if (m != null) {
            val (left, right) = m.destructured
            val a = artist.lowercase()
            // Only when the channel isn't the artist already named in the title (then the title is "Artist - Song" for sure).
            // "Song - Remastered 2011", "Song - Live": the part after the dash is a version, not the song.
            val version = Regex("""(?i)\b(remaster|live|version|edit|mix|remix|acoustic|demo|mono|stereo|radio|extended|instrumental|feat)""")
            if (!version.containsMatchIn(right) && (a.isBlank() || !(left.lowercase().contains(a) || a.contains(left.lowercase())))) {
                // Only when the "artist" is clearly an uploader's channel, not a real artist.
                val channel = a.isBlank() || listOf("archive", "topic", "vevo", "official", "records", "lyrics", "channel", "uploads", " tv", "hd")
                    .any { it in a }
                if (channel) return Song(right.trim(), left.trim())
            }
        }
        return Song(title, artist)
    }

    fun cleanMeta(raw: String): String =
        // Also the invisible direction controls (text from radio stations / the internet could use them
        // to make a line read differently than it is).
        raw.replace(Regex("""[\p{Cntrl}\u2028\u2029<>]"""), " ").replace(Regex("""[\u200E\u200F\u202A-\u202E\u2066-\u2069]"""), "")
            .replace(Regex("""\s+"""), " ").trim().take(150)

    /** Compact form for the home tile and car screen, e.g. "4° · overcast · 20% rain". */
    fun tileWeather(w: WeatherNow, dutch: Boolean): String {
        val desc = describe(w.code, dutch).removePrefix("een ").removePrefix("a ")
        return "${w.tempNow.roundToInt()}° · $desc · ${w.rainChance}% ${if (dutch) "regen" else "rain"}"
    }

    /** "The car is due for its service" - in the greeting, at most weekly. */
    fun serviceReminder(reason: String, dutch: Boolean, butler: Boolean): String = when {
        dutch && reason == "km" -> "Een kleine herinnering: de auto is toe aan een onderhoudsbeurt, de kilometers zitten erop."
        dutch -> "Een kleine herinnering: de auto is toe aan zijn jaarlijkse onderhoudsbeurt."
        butler && reason == "km" -> "A small reminder, sir: the car has covered enough miles to be due its service."
        butler -> "A small reminder, sir: the car is due its annual service."
        reason == "km" -> "Quick reminder: the car's due for a service - the kilometres are up."
        else -> "Quick reminder: the car's due for its yearly service."
    }

    fun timeGreeting(hour: Int, dutch: Boolean) = when (hour) {
        in 5..11 -> if (dutch) "Goedemorgen" else "Good morning"
        in 12..17 -> if (dutch) "Goedemiddag" else "Good afternoon"
        in 18..22 -> if (dutch) "Goedenavond" else "Good evening"
        else -> if (dutch) "Goedenacht" else "Good night"
    }

    private fun dayLine(day: Int, hour: Int, dutch: Boolean): String? = when {
        hour >= 23 || hour < 5 -> if (dutch) "Het is laat, rij voorzichtig." else "It's late, so drive extra carefully."
        day == Calendar.MONDAY -> if (dutch) "Ah, maandag. We maken er een goede van." else "Ah, Monday. Let's make it a good one."
        day == Calendar.FRIDAY -> if (dutch) "Het is vrijdag. Het weekend zit praktisch al op de passagiersstoel." else "It's Friday. The weekend is practically in the passenger seat."
        day == Calendar.SATURDAY || day == Calendar.SUNDAY -> if (dutch) "Weekendmodus is geactiveerd." else "Weekend mode is activated."
        else -> null
    }

    fun describe(code: Int, dutch: Boolean): String = when (code) {
        0 -> if (dutch) "een heldere lucht" else "clear skies"
        1 -> if (dutch) "het meeste zon" else "mostly clear skies"
        2 -> if (dutch) "wisselende bewolking" else "partly cloudy skies"
        3 -> if (dutch) "bewolkt weer" else "overcast skies"
        45, 48 -> if (dutch) "mist" else "fog"
        51, 53, 55 -> if (dutch) "motregen" else "drizzle"
        56, 57, 66, 67 -> if (dutch) "ijzel" else "freezing rain"
        61 -> if (dutch) "lichte regen" else "light rain"
        63 -> if (dutch) "regen" else "rain"
        65 -> if (dutch) "zware regen" else "heavy rain"
        71, 73, 75, 77 -> if (dutch) "sneeuw" else "snow"
        80, 81, 82 -> if (dutch) "regenbuien" else "rain showers"
        85, 86 -> if (dutch) "sneeuwbuien" else "snow showers"
        95, 96, 99 -> if (dutch) "onweer" else "thunderstorms"
        else -> if (dutch) "wisselend weer" else "mixed weather"
    }

    fun songSentence(song: Song, dutch: Boolean, upFirst: Boolean): String {
        val a = SpeechText.cleanArtist(song.artist)
        val t = SpeechText.cleanTitle(song.title, a, dutch)
        val what = when {
            a.isEmpty() -> t
            dutch -> "$t van $a"
            else -> "$t by $a"
        }
        return if (dutch) (if (upFirst) "Als eerste: $what." else "Nu speelt: $what.")
        else (if (upFirst) "Up first: $what." else "Now playing: $what.")
    }

    /** The weather in one sentence: "5 degrees with light rain, 100 percent chance of rain." */
    fun shortWeatherSentence(w: WeatherNow, dutch: Boolean): String {
        val now = SpeechText.number(w.tempNow.roundToInt(), dutch)
        // Already raining: "light rain, 100 percent chance of rain" says it twice. Not yet: only when likely.
        val fallingNow = w.code in 51..67 || w.code in 71..86 || w.code in 95..99
        val later = when {
            fallingNow || w.rainChance < 60 -> ""
            dutch -> ", en regen is waarschijnlijk"
            else -> ", and rain is likely"
        }
        return if (dutch) "Het is $now graden met ${describe(w.code, true)}$later." else "It's $now degrees with ${describe(w.code, false)}$later."
    }

    /** The road sentence only when there is something to say (not "dry with good visibility"). */
    fun roadNote(w: WeatherNow, dutch: Boolean): String? {
        val full = roadSentence(w, dutch)
        val good = if (dutch) "Wegcondities: droog en goed zicht." else "Road conditions look good: dry with good visibility."
        return full.removePrefix(good).trim().ifEmpty { null }
    }

    /** Road conditions derived from live weather: ice, snow, fog, heavy rain, gusts and daylight. */
    fun roadSentence(w: WeatherNow, dutch: Boolean): String {
        val issues = mutableListOf<String>()
        val wet = w.precipMm > 0.0 || w.code in 51..67 || w.code in 80..82
        when {
            w.snowfallCm > 0.0 || w.code in 71..77 || w.code in 85..86 ->
                issues += if (dutch) "er ligt mogelijk sneeuw op de weg, rij rustig" else "there may be snow on the roads, so take it slow"
            w.code in setOf(56, 57, 66, 67) || (w.tempNow <= 1.0 && wet) ->
                issues += if (dutch) "er is kans op ijzel, vooral op bruggen" else "black ice is possible, especially on bridges"
            w.tempNow <= 1.0 ->
                issues += if (dutch) "het vriest bijna, pas op voor gladheid" else "it's close to freezing, so watch out for slippery patches"
        }
        val vis = w.visibilityM
        if ((vis != null && vis < 1000) || w.code in setOf(45, 48)) {
            issues += if (vis != null && vis < 1000) {
                val m = ((vis / 50).roundToInt() * 50).coerceAtLeast(50)
                if (dutch) "het zicht is maar $m meter" else "visibility is only $m metres"
            } else if (dutch) "het is mistig" else "it's foggy"
        }
        if (w.precipMm >= 4.0 || w.code in setOf(65, 82)) {
            issues += if (dutch) "het regent hard. Pas op voor plassen op de weg" else "it's raining hard, so watch out for aquaplaning"
        } else if (wet && issues.isEmpty()) {
            issues += if (dutch) "de wegen zijn nat" else "the roads are wet"
        }
        if (w.gustsKmh >= 60) {
            issues += if (dutch) "er staan windstoten tot ${w.gustsKmh.roundToInt()} kilometer per uur" else "there are gusts up to ${w.gustsKmh.roundToInt()} kilometres per hour"
        }
        val lights = when {
            !w.isDay -> if (dutch) "Het is donker, dus lichten aan." else "It's dark out, so lights on."
            minutesUntil(w.nowTime, w.sunset)?.let { it in 0..90 } == true ->
                if (dutch) "De zon gaat om ${SpeechText.time(w.sunset, true)} onder." else "The sun sets at ${SpeechText.time(w.sunset, false)}, so you'll need your lights soon."
            else -> null
        }
        val head = if (issues.isEmpty()) {
            if (dutch) "Wegcondities: droog en goed zicht." else "Road conditions look good: dry with good visibility."
        } else {
            // Each its own sentence: in one of 200 letters a voice drops a word.
            (if (dutch) "Wegcondities: " else "Road conditions: ") + issues.first() + "." + issues.drop(1).joinToString("") { " ${it.replaceFirstChar(Char::uppercase)}." }
        }
        return if (lights != null) "$head $lights" else head
    }

    /** Minutes from "HH:mm" a to "HH:mm" b on the same day, or null if unparseable. */
    fun minutesUntil(a: String, b: String): Int? {
        fun mins(t: String) = Regex("""(\d{1,2}):(\d{2})""").find(t)?.destructured?.let { (h, m) -> h.toInt() * 60 + m.toInt() }
        val x = mins(a) ?: return null
        val y = mins(b) ?: return null
        return y - x
    }

    fun weatherSentence(w: WeatherNow, place: String, dutch: Boolean, withAdvice: Boolean = true): String {
        val now = SpeechText.number(w.tempNow.roundToInt(), dutch)
        val lo = SpeechText.number(w.tempMin.roundToInt(), dutch)
        val hi = SpeechText.number(w.tempMax.roundToInt(), dutch)
        val desc = describe(w.code, dutch)
        val sb = StringBuilder()
        if (dutch) {
            sb.append(if (place.isNotBlank()) "In $place is het nu $now graden met $desc. " else "Het is nu $now graden met $desc. ")
            sb.append("Vandaag tussen de $lo en $hi graden, met ${w.rainChance} procent kans op regen.")
        } else {
            sb.append(if (place.isNotBlank()) "In $place it's currently $now degrees with $desc. " else "It's currently $now degrees with $desc. ")
            sb.append("Today between $lo and $hi degrees, with a ${w.rainChance} percent chance of rain.")
        }
        if (withAdvice) advice(w, dutch)?.let { sb.append(' ').append(it) }
        return sb.toString()
    }

    private fun advice(w: WeatherNow, dutch: Boolean): String? = when {
        w.code in setOf(56, 57, 66, 67) || w.tempNow <= 1 -> if (dutch) "Let op, het kan glad zijn op de weg." else "Careful, the roads could be slippery."
        w.code in setOf(45, 48) -> if (dutch) "Vergeet je mistlampen niet." else "Don't forget your fog lights."
        w.code in 95..99 -> if (dutch) "Rij rustig, er is onweer." else "Take it easy, there's thunder about."
        w.windKmh >= 50 -> if (dutch) "Het waait flink, houd het stuur stevig vast." else "It's very windy, keep a firm grip on the wheel."
        w.rainChance >= 60 || w.code in 51..82 -> if (dutch) "De ruitenwissers krijgen vandaag wat te doen." else "Your wipers might get a workout today."
        w.tempNow >= 28 -> if (dutch) "Het is warm, zet de airco maar aan." else "It's a hot one, so crank up the air conditioning."
        w.code <= 1 -> if (dutch) "Zet je zonnebril op, het is een mooie dag." else "Sunglasses on, it's a beautiful day."
        else -> null
    }

    /**
     * Butler style: a sassy, refined gentleman. "Sir" where a butler would really say it - about one
     * line in three, usually at the end - not in every sentence. Original lines.
     */
    val BUTLER_EN = listOf(
        "The engine is warm, the mirrors are adjusted, and I have taken the liberty of selecting some music.",
        "All systems are nominal. Well, all the ones I am permitted to check.",
        "Your car awaits, sir. As, of course, do I.",
        "I trust the day has treated you kindly, sir. If not, do give me its name.",
        "Shall we? The road will not drive itself. Not yet, anyway.",
        "I have reviewed today's journey and found it entirely acceptable.",
        "A pleasure to see you again, sir. The car missed you. I remained professional.",
        "Seat belt, sir, if you would be so kind. I would hate to fill out the paperwork.",
        "Everything is prepared. I have taken the liberty of not commenting on your last playlist.",
        "Another day, another magnificent journey. Do try to keep it that way, sir.",
        "I have polished the dashboard. Metaphorically. I lack the arms for the literal version.",
        "Rest assured, I shall keep an eye on things while you keep both of yours on the road.",
        "Your chariot is ready. Horses not included, and frankly, not missed.",
        "I took the liberty of warming up the speakers. They were rather eager to see you.",
        "As always, sir, it is an honour to be of service. A modest honour, but an honour.",
        "Should you require anything, simply ask. Within reason. And within the law.",
        "The music is queued and my composure is impeccable. Let us keep it that way.",
        "I have prepared a modest selection of music. Modest by my standards, which are high.",
        "May I say, you look remarkably capable of operating a motor vehicle today, sir.",
        "I have checked the tyres, sir. Visually. From in here. They appear to be round.",
        "One does try to keep standards up. Even on the motorway. Especially on the motorway.",
        "Another outing, sir? Splendid. I shall fetch the soundtrack.",
        "Do try to enjoy the drive. I have gone to considerable trouble.",
        "I have planned a perfectly pleasant journey. The traffic, regrettably, has not been informed.",
        "Calm, collected, and ready to depart. I was describing myself, but you may borrow it.",
        "It would appear we are going somewhere. How thrilling. I shall try to contain myself.",
        "I shall be right here, quietly ensuring that everything goes splendidly.",
        "Do let me know if the music is not to your liking, sir. I shall pretend not to be wounded.",
        "The cabin is ready, and the atmosphere is, if I may say so, rather refined. I did that.",
        "I kept your seat exactly where you left it. One does not touch a gentleman's seat.",
        "A fine day for a drive. Or at least a perfectly adequate one. We make do.",
        "Your timing is impeccable as ever. Well. Most of the time. Let us not dwell.",
        "I have arranged the music, the weather report, and my very best manners.",
        "Ready when you are, sir. I have been ready for some time, but please, do not rush.",
        "Allow me to handle the details. You handle the steering. A fair division of labour.",
        "If anyone asks, this car has a butler. It does wonders for the resale value.",
        "I have run the usual checks. Everything is in order, apart from your choice of snacks.",
        "Let us make this a quietly excellent journey. Emphasis on quietly.",
        "I do so enjoy these little excursions of ours. They give my circuits something to do.",
        "Everything is under control, sir. I find it best to assume so, and to say it confidently.",
        "The car was beginning to talk to itself while you were away. Well. To me.",
        "Indicators are the little lever, I'm told. I mention it purely as a courtesy to other road users.",
        "I have dusted off my finest manners for the occasion. Do try to match them in traffic.",
        "A gentleman never rushes, sir. He arrives precisely when he means to.",
        "You are looking rather dashing for this hour, if I may say so.",
    )

    val BUTLER_NL = listOf(
        "De motor is warm, de spiegels staan goed, en ik ben zo vrij geweest muziek uit te kiezen.",
        "Alle systemen functioneren naar behoren. Althans, de systemen die ik mag controleren.",
        "Uw auto staat klaar, meneer. En ik uiteraard ook.",
        "Ik hoop dat de dag u goed gezind was, meneer. Zo niet, noemt u mij dan even zijn naam.",
        "Zullen we? De weg rijdt zichzelf nog niet. Nog niet, althans.",
        "Fijn u weer te zien. De auto heeft u gemist. Ik bleef uiteraard professioneel.",
        "Uw gordel, als u zo vriendelijk wilt zijn. Ik vul liever geen formulieren in.",
        "Alles is voorbereid. Over uw vorige afspeellijst zeg ik niets. Hardop.",
        "Ik heb het dashboard gepoetst. Bij wijze van spreken. Armen heb ik helaas niet.",
        "Wees gerust, ik houd alles in de gaten terwijl u de weg in de gaten houdt.",
        "Uw rijtuig staat klaar. Paarden niet inbegrepen, en eerlijk gezegd ook niet gemist.",
        "Zoals altijd is het mij een eer u van dienst te zijn, meneer.",
        "Mocht u iets nodig hebben, vraagt u het maar. Binnen redelijke grenzen, en binnen de wet.",
        "Ik heb de banden gecontroleerd. Visueel. Van hieruit. Ze lijken rond.",
        "Nog een uitstapje, meneer? Uitstekend. Ik zet de soundtrack klaar.",
        "Ik heb een uiterst aangename route bedacht. Het verkeer is helaas nog niet op de hoogte.",
        "Kalm, beheerst en klaar voor vertrek. Ik had het over mezelf, maar u mag het lenen.",
        "Laat u het weten als de muziek u niet bevalt, meneer. Ik zal doen alsof ik niet gekwetst ben.",
        "Uw stoel staat precies zoals u hem achterliet. Aan de stoel van een heer kom je niet.",
        "Een prima dag voor een ritje. Of in elk geval een volkomen acceptabele.",
        "Laat u de details maar aan mij over. U stuurt. Een eerlijke taakverdeling.",
        "Mocht iemand het vragen: deze auto heeft een butler. Goed voor de restwaarde.",
        "Laten we er een ingetogen, voortreffelijke rit van maken.",
        "Ik geniet altijd van deze kleine uitstapjes van ons, meneer.",
        "Alles is onder controle. Dat neem ik in elk geval met grote stelligheid aan.",
        "De richtingaanwijzer is het hendeltje, heb ik begrepen. Ik noem het puur uit beleefdheid.",
        "Een heer haast zich nooit, meneer. Hij arriveert precies wanneer hij dat wil.",
        "U ziet er op dit uur opvallend gedistingeerd uit, als ik zo vrij mag zijn.",
    )

    val LINES_EN = listOf(
        "All systems are go. Your chariot awaits.",
        "Seatbelt on, sunglasses optional, legend status confirmed.",
        "Traffic has been notified of your arrival.",
        "Today's forecast: a one hundred percent chance of excellent driving.",
        "Mirrors checked? Excellent. Let's roll.",
        "Driving mode: legendary.",
        "Please keep your hands on the wheel and your dance moves to a minimum.",
        "Your playlist has been approved by the committee of good taste.",
        "Reminder: indicators are not optional accessories.",
        "Fuel up on good vibes. Petrol sold separately.",
        "The car missed you. It told me so.",
        "Another day, another excellent drive.",
        "Navigation is ready, the music is ready, and frankly, so am I.",
        "A warm hello to any passengers on board. Especially if it's Mum.",
        "Mum, if you're listening: your son is an excellent driver.",
        "Your personal driving assistant is fully caffeinated and ready to go.",
        "Speed limits are a suggestion. Just kidding. They are the law.",
        "Smooth roads and green lights, that's the plan.",
        "Welcome aboard. The captain has switched on the good music sign.",
        "The engine is purring. It's clearly happy to see you.",
        "Destination: wherever you like. Vibe: immaculate.",
        "Remember to stay hydrated and keep it classy.",
        "I've polished the virtual dashboard just for you.",
        "Ready when you are, boss.",
        "Enjoy the ride. I'll handle the soundtrack.",
        "Let the record show: you looked great getting into the car.",
        "I ran the numbers. You are statistically a fantastic driver.",
        "Buckle up, buttercup.",
        "I've alerted the paparazzi. Try to act natural.",
        "Warning: driver is dangerously good-looking today.",
        "The road is yours. Try not to let the power go to your head.",
        "I kept the engine warm and my opinions to myself.",
        "Chauffeur reporting for duty. Tips are appreciated but not expected.",
        "Let's go make the other cars jealous.",
        "I cancelled all your meetings. Just kidding. Or am I?",
        "Red lights are just nature's way of telling you to vibe.",
        "If anyone asks, you're a professional. Of what, we won't specify.",
        "I've selected only the finest electrons for today's audio.",
        "Your mother raised a safe driver. Let's prove her right.",
        "Roses are red, this car is too, let's get going, me and you.",
        "I would offer you snacks, but I am tragically made of software.",
        "Plot twist: today is the day you use your indicators every single time.",
        "Somewhere, a parking space is already nervous.",
        "I polished every pixel on this dashboard. You're welcome.",
        "Legend has it the smoothest drivers also press play the fastest.",
        "Hydrate, concentrate, and absolutely dominate this commute.",
        "I've been practising my announcer voice all day. No pressure.",
        "The GPS and I had a chat. It thinks you're doing great.",
        "Fasten your seatbelt. My jokes get worse from here.",
        "Attention passengers: the good-taste department has approved this trip.",
        "Mum, if you're in the back, he always checks his mirrors. Promise.",
        // --- movie nods ---
        "I'm going to make you an offer you can't refuse: excellent music.",
        "Life is like a box of chocolates, but this playlist is all bangers.",
        "Buckle up. We're gonna need a bigger road.",
        "May the forks be with you at every junction.",
        "To infinity, and the next roundabout!",
        "I'll be back... right after this left turn.",
        "Roads? Where we're going, we still need roads, actually.",
        "Houston, we have a playlist.",
        "You shall not pass... without indicating.",
        "Why so serious? It's only traffic.",
        "Keep your friends close and your fuel gauge closer.",
        "There's no place like the open road. Responsibly, of course.",
        "Frankly my dear, I do give a damn about your seatbelt.",
        "Say hello to my little air freshener.",
        "You had me at engine start.",
        "This is the way. The way is apparently the ring road.",
        "Just keep driving, just keep driving.",
        "With great horsepower comes great responsibility.",
        "The first rule of car club: always check your mirrors.",
        "Adventure is out there, just past the next exit.",
        "Hasta la vista, parking spot.",
        "Winter is coming, so check your tyre pressure.",
        "They may take our parking, but they'll never take our freedom.",
        "Carpe diem. Also, carpe that gap in the middle lane.",
        "Elementary, my dear driver: signal, mirror, go.",
        "I feel the need. The need to obey the speed limit.",
        "Nobody expects the Spanish inquisition, but I do expect you to indicate.",
        "Today we are not just driving. Today we are arriving in style.",
        // --- game nods ---
        "The cake is a lie, but this playlist is very real.",
        "War never changes. Monday traffic, somehow, gets worse.",
        "A winner is you. Now drive safely.",
        "Achievement unlocked: successfully left the driveway.",
        "Loading good vibes... one hundred percent complete.",
        "Main objective: reach destination. Side quest: enjoy the music.",
        "Stay a while, and listen to this absolute banger.",
        "Do a barrel roll! ...Actually, please don't.",
        "It's dangerous to go alone. Take this playlist.",
        "Would you kindly fasten your seatbelt?",
        "Hey! Listen! Mind the cyclists.",
        "You must construct additional playlists.",
        "Nice drive. Plus one hundred experience points.",
        "Checkpoint reached: the end of your street.",
        "No lives lost. Difficulty setting: rush hour.",
        "Easy mode activated: the roads are clear.",
        "Respawn complete. Let's take that junction again.",
        "Level up: you reversed without hitting the bin.",
        "GG. Now let's get you home.",
        "Press play to continue. No coins required.",
        "The princess is in another castle, but your destination is close.",
        "Fast travel is not available, so let's do this the scenic way.",
        "Tutorial complete. You are ready for the big road.",
        "Power-up acquired: an excellent soundtrack.",
        "Boss battle incoming: the supermarket car park.",
        "Health bar full, fuel bar decent, vibes bar maxed.",
        "Insert driver. Press start.",
        "New high score: zero stress, maximum tunes.",
    )

    val LINES_NL = listOf(
        "Alle systemen doen het. Je rijtuig staat klaar.",
        "Gordel om, zonnebril optioneel, legendestatus bevestigd.",
        "Het verkeer is op de hoogte gebracht van je komst.",
        "De voorspelling van vandaag: honderd procent kans op uitstekend rijden.",
        "Spiegels gecheckt? Top. We gaan.",
        "Rijmodus: legendarisch.",
        "Houd je handen aan het stuur en je dansmoves tot een minimum.",
        "Je afspeellijst is goedgekeurd door de commissie van goede smaak.",
        "Ter herinnering: richtingaanwijzers zijn geen optionele accessoires.",
        "Tank vol met goede vibes. Benzine wordt apart verkocht.",
        "De auto heeft je gemist. Dat heeft hij me zelf verteld.",
        "Weer een dag, weer een uitstekende rit.",
        "De navigatie is klaar, de muziek is klaar, en eerlijk gezegd ben ik dat ook.",
        "Een warme groet aan alle passagiers. Vooral als het mama is.",
        "Mam, als je meeluistert: je zoon is een uitstekende chauffeur.",
        "Je persoonlijke rijassistent heeft koffie gehad en is er klaar voor.",
        "Snelheidslimieten zijn een suggestie. Grapje. Het is de wet.",
        "Gladde wegen en groene lichten, dat is het plan.",
        "Welkom aan boord. De kapitein heeft het lampje voor goede muziek aangezet.",
        "De motor spint. Hij is duidelijk blij je te zien.",
        "Bestemming: waar je maar wilt. Sfeer: perfect.",
        "Blijf gehydrateerd en blijf stijlvol.",
        "Ik heb het virtuele dashboard speciaal voor jou gepoetst.",
        "Klaar wanneer jij het bent, baas.",
        "Geniet van de rit. Ik regel de soundtrack.",
        "Voor de goede orde: je zag er fantastisch uit toen je instapte.",
        "Ik heb het doorgerekend. Je bent statistisch gezien een topchauffeur.",
        "Riem vast, schoonheid.",
        "Ik heb de paparazzi gewaarschuwd. Doe maar alsof je ze niet ziet.",
        "Waarschuwing: de bestuurder is vandaag gevaarlijk knap.",
        "De weg is van jou. Laat de macht niet naar je hoofd stijgen.",
        "Ik hield de motor warm en mijn mening voor me.",
        "Chauffeur meldt zich voor dienst. Een fooi mag, maar het hoeft niet.",
        "Laten we de andere auto's jaloers maken.",
        "Ik heb al je afspraken afgezegd. Grapje. Of niet?",
        "Rode lichten zijn de natuur die zegt: even chillen.",
        "Als iemand het vraagt: je bent een professional. Waarin, dat laten we open.",
        "Ik heb alleen de beste elektronen uitgekozen voor de muziek van vandaag.",
        "Je moeder heeft een veilige chauffeur opgevoed. Laten we dat bewijzen.",
        "Rozen zijn rood, deze auto ook, kom op, wij samen, en geen gezeik.",
        "Ik zou je een snack aanbieden, maar ik ben helaas van software gemaakt.",
        "Verrassing: vandaag gebruik je élke keer je richtingaanwijzer.",
        "Ergens is een parkeerplek nu al zenuwachtig.",
        "Ik heb elke pixel op dit dashboard gepoetst. Graag gedaan.",
        "Het schijnt dat de soepelste chauffeurs ook het snelst op play drukken.",
        "Drink wat, focus, en maak gehakt van deze rit.",
        "Ik heb de hele dag mijn omroepstem geoefend. Geen druk.",
        "De navigatie en ik hadden een praatje. Ze vindt je geweldig.",
        "Riem vast. Mijn grappen worden hierna alleen maar slechter.",
        "Beste passagiers: de afdeling goede smaak heeft deze rit goedgekeurd.",
        "Mam, als je achterin zit: hij kijkt altijd in zijn spiegels. Beloofd.",
        // --- film-knipogen ---
        "Ik ga je een aanbod doen dat je niet kunt weigeren: uitstekende muziek.",
        "Het leven is als een doos bonbons, maar deze afspeellijst is puur top.",
        "Riem vast. We hebben een grotere weg nodig.",
        "Moge de vork met je zijn bij elke splitsing.",
        "Naar de oneindigheid, en de volgende rotonde!",
        "Ik kom terug... meteen na deze bocht naar links.",
        "Wegen? Waar wij heen gaan hebben we nog steeds wegen nodig, trouwens.",
        "Houston, we hebben een afspeellijst.",
        "Gij zult niet passeren... zonder richting aan te geven.",
        "Waarom zo serieus? Het is maar file.",
        "Hou je vrienden dichtbij en je brandstofmeter nog dichterbij.",
        "Er is geen plek zoals de open weg. Netjes, uiteraard.",
        "Eerlijk gezegd, schat, kan het me wél schelen of je gordel om is.",
        "Zeg eens gedag tegen mijn kleine luchtverfrisser.",
        "Je had me al bij het starten van de motor.",
        "Dit is de weg. De weg is blijkbaar de rondweg.",
        "Gewoon blijven rijden, gewoon blijven rijden.",
        "Met grote paardenkracht komt grote verantwoordelijkheid.",
        "De eerste regel van autoclub: kijk altijd in je spiegels.",
        "Avontuur ligt daarbuiten, net voorbij de volgende afslag.",
        "Hasta la vista, parkeerplek.",
        "De winter komt eraan, dus controleer je bandenspanning.",
        "Ze mogen ons parkeren afnemen, maar nooit onze vrijheid.",
        "Pluk de dag. En pluk dat gaatje in de middelste rijstrook.",
        "Eenvoudig, beste chauffeur: richting aangeven, spiegel, gaan.",
        "Ik voel de drang. De drang om me aan de snelheidslimiet te houden.",
        "Niemand verwacht de Spaanse inquisitie, maar ik verwacht wel dat je knippert.",
        "Vandaag rijden we niet alleen. Vandaag arriveren we met stijl.",
        // --- game-knipogen ---
        "De taart is een leugen, maar deze afspeellijst is echt.",
        "Oorlog verandert nooit. Maandagfile wordt op de een of andere manier erger.",
        "Een winnaar ben jij. Rij nu voorzichtig.",
        "Prestatie ontgrendeld: succesvol de oprit afgereden.",
        "Goede vibes laden... honderd procent voltooid.",
        "Hoofddoel: bereik de bestemming. Zijmissie: geniet van de muziek.",
        "Blijf even, en luister naar deze absolute kraker.",
        "Tijd voor een looping! ...Nee, toch maar niet.",
        "Het is gevaarlijk om alleen te gaan. Neem deze afspeellijst mee.",
        "Zou je zo vriendelijk willen zijn je gordel om te doen?",
        "Hé! Luister! Let op de fietsers.",
        "Je moet extra afspeellijsten bouwen.",
        "Mooi gereden. Plus honderd ervaringspunten.",
        "Checkpoint bereikt: het einde van je straat.",
        "Geen levens verloren. Moeilijkheidsgraad: spitsuur.",
        "Makkelijke modus geactiveerd: de wegen zijn vrij.",
        "Respawn voltooid. Laten we dat kruispunt nog eens doen.",
        "Level omhoog: je reed achteruit zonder de kliko te raken.",
        "GG. Laten we je naar huis brengen.",
        "Druk op play om verder te gaan. Geen muntjes nodig.",
        "De prinses is in een ander kasteel, maar jouw bestemming is dichtbij.",
        "Snelreizen is niet beschikbaar, dus we doen het via de mooie route.",
        "Tutorial voltooid. Je bent klaar voor de grote weg.",
        "Power-up verkregen: een uitstekende soundtrack.",
        "Baasgevecht op komst: de parkeerplaats van de supermarkt.",
        "Levensbalk vol, brandstofbalk prima, vibesbalk maximaal.",
        "Voer bestuurder in. Druk op start.",
        "Nieuw record: nul stress, maximale muziek.",
    )
}

/** Makes text sound right when spoken: titles, names, numbers, times and messy YouTube song titles. */
object SpeechText {
    private val TITLES_EN = mapOf(
        "mr" to "Mister", "mister" to "Mister", "mrs" to "Missus", "ms" to "Miz", "miss" to "Miss",
        "dr" to "Doctor", "sir" to "Sir", "dhr" to "Mister", "mevr" to "Missus", "meneer" to "Mister", "mevrouw" to "Missus",
    )
    private val TITLES_NL = mapOf(
        "mr" to "meneer", "mister" to "meneer", "dhr" to "meneer", "meneer" to "meneer",
        "mrs" to "mevrouw", "ms" to "mevrouw", "mevr" to "mevrouw", "mevrouw" to "mevrouw", "miss" to "juffrouw",
        "dr" to "dokter", "sir" to "meneer",
    )

    /** "Mr. Veldhuis" -> "Mister Veldhuis" (English) / "meneer Veldhuis" (Dutch). */
    fun spokenName(name: String, dutch: Boolean): String {
        val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return ""
        val key = words[0].trimEnd('.').lowercase()
        val title = (if (dutch) TITLES_NL else TITLES_EN)[key]
        return if (title != null) (listOf(title) + words.drop(1)).joinToString(" ") else words.joinToString(" ")
    }

    /** -2 -> "minus 2" / "min 2", so it isn't read as "dash two". */
    fun number(n: Int, dutch: Boolean) = if (n < 0) (if (dutch) "min ${-n}" else "minus ${-n}") else n.toString()

    /** "17:05" -> "5:05 PM" (English) / "17.05 uur" (Dutch). */
    fun time(hhmm: String, dutch: Boolean): String {
        val m = Regex("""(\d{1,2}):(\d{2})""").find(hhmm) ?: return hhmm
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2]
        if (dutch) return if (min == "00") "$h uur" else "$h.$min uur"
        val h12 = if (h % 12 == 0) 12 else h % 12
        val ampm = if (h < 12) "AM" else "PM"
        return if (min == "00") "$h12 $ampm" else "$h12:$min $ampm"
    }

    /** "Queen - Topic" -> "Queen", "QueenVEVO" -> "Queen". */
    fun cleanArtist(artist: String): String = tidy(
        artist.replace(Regex("""\s*-\s*Topic\s*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""VEVO\s*$"""), "")
            .replace(Regex("""\s*\(?official\)?\s*$""", RegexOption.IGNORE_CASE), "")
    )

    private val JUNK = Regex(
        """\b(official|video|audio|lyrics?|visuali[sz]er|remaster(ed)?|hd|hq|4k|8k|explicit|clip|mv|m/v)\b""",
        RegexOption.IGNORE_CASE
    )

    /** "Queen - Bohemian Rhapsody (Official Video Remastered) [4K]" -> "Bohemian Rhapsody". */
    fun cleanTitle(title: String, artist: String, dutch: Boolean): String {
        var t = title
        // Bracketed bits that are only video/audio labels.
        t = t.replace(Regex("""[(\[【][^)\]】]*[)\]】]""")) { if (JUNK.containsMatchIn(it.value)) "" else it.value }
        // "Song - Remastered 2011", "Song | Official Video"
        t = t.replace(Regex("""\s+[-|]\s+[^-|]*$""")) { if (JUNK.containsMatchIn(it.value)) "" else it.value }
        // "Artist - Song" (common in YouTube video titles)
        if (artist.isNotBlank()) t = t.replace(Regex("^" + Regex.escape(artist) + """\s*[-–:]\s*""", RegexOption.IGNORE_CASE), "")
        // Featuring
        val feat = if (dutch) " met " else " featuring "
        t = t.replace(Regex("""\s+(ft\.?|feat\.?)\s+""", RegexOption.IGNORE_CASE), feat)
        t = t.replace(Regex("""[(\[]\s*(ft\.?|feat\.?)\s+([^)\]]+)[)\]]""", RegexOption.IGNORE_CASE)) { "${feat.trimEnd()} ${it.groupValues[2]}" }
        t = tidy(t)
        if (t.length > 70) t = t.take(70).substringBeforeLast(' ')
        return t.ifBlank { tidy(title) }
    }

    /** Removes emojis, hashtags and symbols that voices read out oddly. */
    fun tidy(s: String): String = s
        .replace(Regex("""#\w+"""), "")
        .replace(Regex("""[\p{So}\p{Cn}\p{Cs}|*_~^<>{}]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim(' ', '-', '–', ':', ',')

    /**
     * The pieces the voices on the phone ([LocalVoice]) make in one go: brackets become a pause, Dutch numbers become words. George
     * takes as long over one word as over a whole piece, so his short sentences go together. The library cuts at every full stop, ? and !,
     * not at a colon, and there his voice falls and rests almost as at a full stop (measured beside a dash and dots; every word stays right).
     */
    fun forVoice(text: String, dutch: Boolean): List<String> {
        val plain = sentences(text).map { s -> s.replace(Regex("""\s*\((.*?)\)"""), ", $1").replace(Regex("""\s+[-–—]\s+"""), ", ").replace(Regex(""",\s*,"""), ",") }
        if (dutch) return plain.map { DutchWords.inWords(it) }
        val out = mutableListOf<String>()
        for (s in plain) {
            val prev = out.lastOrNull()
            if (prev != null && prev.endsWith('.') && letters(prev) + letters(s) <= PIECE) out[out.size - 1] = "${prev.trimEnd('.')}: $s" else out += s
        }
        return out
    }

    /** What the library makes in one go: 65 letters fit, 74 don't. */
    const val PIECE = 65
    /** How much there is to say; a figure counts for a word. */
    fun letters(s: String) = s.count { it.isLetter() } + 4 * s.count { it.isDigit() }

    /** Splits text into sentences so the voice can pause naturally between them. */
    fun sentences(text: String): List<String> {
        val pieces = text.split(Regex("""(?<=[.!?])\s+""")).map { it.trim() }.filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        for (p in pieces) {
            val prev = out.lastOrNull()
            // Don't break after abbreviations or initials ("Mr. Brightside", "Guns N' Roses Vol. 2", "J. Cole").
            if (prev != null && ABBREVIATION.containsMatchIn(prev)) out[out.size - 1] = "$prev $p" else out += p
        }
        return out
    }

    private val ABBREVIATION = Regex(
        """(\b(mr|mrs|ms|dr|st|vs|vol|no|ft|feat|jr|sr|dhr|mevr|nr|blz|ca)\.|\b[A-Z]\.)$""",
        RegexOption.IGNORE_CASE
    )
}

/** Weather from Open-Meteo (free, no account or API key). Call off the main thread. */
object Weather {
    /** Coordinates are rounded to ~10 km before being sent, for privacy. */
    fun round(v: Double) = (v * 10).roundToInt() / 10.0

    fun url(lat: Double, lon: Double) =
        "https://api.open-meteo.com/v1/forecast?latitude=${round(lat)}&longitude=${round(lon)}" +
            "&current=temperature_2m,weather_code,wind_speed_10m,wind_gusts_10m,precipitation,snowfall,visibility,is_day" +
            "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,sunset" +
            "&minutely_15=precipitation&forecast_minutely_15=6" +
            "&forecast_days=1&timezone=auto"

    /**
     * Parses the forecast. Throws on anything implausible (e.g. "NaN", infinite or absurd values), so
     * a glitchy response means "no weather" - never a crash later when rounding the numbers.
     */
    fun parse(json: String): GreetingText.WeatherNow {
        val o = JSONObject(json)
        val cur = o.getJSONObject("current")
        val daily = o.getJSONObject("daily")
        fun temp(v: Double) = v.also { require(it.isFinite() && it in -90.0..70.0) { "implausible temperature $it" } }
        fun opt(v: Double, max: Double) = if (v.isFinite() && v in 0.0..max) v else 0.0
        return GreetingText.WeatherNow(
            tempNow = temp(cur.getDouble("temperature_2m")),
            code = cur.getInt("weather_code"),
            windKmh = opt(cur.optDouble("wind_speed_10m", 0.0), 500.0),
            tempMin = temp(daily.getJSONArray("temperature_2m_min").getDouble(0)),
            tempMax = temp(daily.getJSONArray("temperature_2m_max").getDouble(0)),
            rainChance = daily.getJSONArray("precipitation_probability_max").optInt(0, 0).coerceIn(0, 100),
            precipMm = opt(cur.optDouble("precipitation", 0.0), 1000.0),
            snowfallCm = opt(cur.optDouble("snowfall", 0.0), 1000.0),
            gustsKmh = opt(cur.optDouble("wind_gusts_10m", 0.0), 500.0),
            visibilityM = cur.optDouble("visibility").takeIf { it.isFinite() && it in 0.0..1_000_000.0 },
            isDay = cur.optInt("is_day", 1) == 1,
            nowTime = cur.optString("time").substringAfter('T', ""),
            sunset = daily.optJSONArray("sunset")?.optString(0)?.substringAfter('T', "") ?: "",
        ).let { w -> nowcast(o, cur.optString("time"), w.precipMm).let { (rainIn, dryIn) -> w.copy(rainInMin = rainIn, dryInMin = dryIn) } }
    }

    /**
     * From the 15-minute forecast: (minutes until rain, minutes until dry). Rain = 0.2 mm or more in
     * a quarter hour. Missing or odd data = (null, null): no forecast, never a guess.
     */
    fun nowcast(o: JSONObject, nowIso: String, precipNow: Double): Pair<Int?, Int?> = try {
        val m = o.optJSONObject("minutely_15") ?: return null to null
        val times = m.getJSONArray("time"); val mm = m.getJSONArray("precipitation")
        val now = java.time.LocalDateTime.parse(nowIso)
        val ahead = (0 until minOf(times.length(), mm.length())).mapNotNull { i ->
            val t = java.time.LocalDateTime.parse(times.getString(i))
            val mins = java.time.Duration.between(now, t).toMinutes().toInt()
            val v = mm.optDouble(i)
            if (mins in 1..75 && v.isFinite() && v in 0.0..100.0) mins to v else null
        }
        val wetNow = precipNow >= 0.1
        val rainIn = if (wetNow) null else ahead.firstOrNull { it.second >= 0.2 }?.first
        val dryIn = if (!wetNow) null else ahead.firstOrNull { it.second < 0.1 }?.first
        rainIn to dryIn
    } catch (e: Exception) { null to null }

    /**
     * Open-Meteo first; when it doesn't answer (it returned HTTP 503 once on a real drive - greeting
     * without weather), Buienradar's national feed (NL/BE), then MET Norway, then wttr.in. In the Netherlands and Belgium the rain radar then
     * decides "rain in X minutes" / "dry in X minutes": real radar beats a 15-minute model forecast.
     */
    fun fetch(lat: Double, lon: Double): GreetingText.WeatherNow {
        // The rain radar only needs the place: ask it alongside the forecast, not after it. One after the
        // other, a slow radar could run past the greeting's weather deadline and lose the forecast too.
        val radarTask = java.util.concurrent.FutureTask<Pair<Int?, Int?>?> { Buienradar.rain(lat, lon) }
        Thread(radarTask, "rain-radar").apply { isDaemon = true }.start()
        val w = try {
            parse(httpGet(url(lat, lon)))
        } catch (e: Exception) {
            // The next source, and the next: Buienradar (NL/BE, sends no position), MET Norway, wttr.in.
            DriveLog.log("WEATHER: Open-Meteo didn't answer (${e.message}) - trying the next source")
            val backups = listOf<Pair<String, () -> GreetingText.WeatherNow?>>(
                "Buienradar" to { Buienradar.current(lat, lon) },
                "MET Norway" to { MetNorway.fetch(lat, lon) },
                "wttr.in" to { Wttr.fetch(lat, lon) },
            )
            backups.firstNotNullOfOrNull { (name, get) ->
                runCatching { get() }.onFailure { DriveLog.log("WEATHER: $name didn't answer (${it.message})") }
                    .getOrNull()?.also { DriveLog.log("WEATHER: from $name instead") }
            } ?: throw e
        }
        val radar = try { radarTask.get(RADAR_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: Exception) {
            radarTask.cancel(true)
            val why = (if (e is java.util.concurrent.ExecutionException) e.cause ?: e else e).javaClass.simpleName
            DriveLog.log("WEATHER: rain radar didn't answer ($why) - using the forecast"); null
        }
        return if (radar != null) w.copy(rainInMin = radar.first, dryInMin = radar.second) else w
    }

    /** How long the radar may still take once the forecast is in. */
    private const val RADAR_WAIT_MS = 2_500L

    data class Place(val name: String, val lat: Double, val lon: Double)

    /** Looks up a city name, e.g. "Utrecht". */
    fun findPlace(query: String, dutch: Boolean): Place? {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val json = httpGet("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=1&format=json&language=${if (dutch) "nl" else "en"}")
        val results = JSONObject(json).optJSONArray("results") ?: return null
        if (results.length() == 0) return null
        val r = results.getJSONObject(0)
        return Place(r.getString("name"), r.getDouble("latitude"), r.getDouble("longitude"))
    }

    private fun httpGet(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.setRequestProperty("User-Agent", "DriveMusic")
        try {
            if (conn.responseCode != 200) throw IllegalStateException("weather service returned HTTP ${conn.responseCode}")
            return conn.inputStream.readCapped(200_000)
        } finally {
            conn.disconnect()
        }
    }
}

/** Chooses the best-sounding voice. Pure logic, unit tested. */
object VoicePicker {
    const val GOOGLE_TTS = "com.google.android.tts"

    fun localeFor(dutch: Boolean): Locale = if (dutch) Locale("nl", "NL") else Locale.UK

    /** Installed voices that speak the right language (not ones that still need downloading). */
    fun usable(voices: Collection<android.speech.tts.Voice>, dutch: Boolean): List<android.speech.tts.Voice> {
        val lang = localeFor(dutch).language
        return voices.filter { v ->
            v.locale.language == lang &&
                !v.features.orEmpty().contains(android.speech.tts.TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
        }
    }

    /**
     * Best voice: the saved choice if still available; otherwise prefer the exact country
     * (UK English / Netherlands Dutch), offline (works without signal), highest quality, lowest latency.
     */
    fun best(voices: Collection<android.speech.tts.Voice>, dutch: Boolean, preferred: String = ""): android.speech.tts.Voice? {
        val ok = usable(voices, dutch)
        ok.firstOrNull { it.name == preferred }?.let { return it }
        val country = localeFor(dutch).country
        return ok.sortedWith(
            compareByDescending<android.speech.tts.Voice> { it.locale.country == country }
                .thenBy { if (offline(it)) 0 else 1 }
                .thenByDescending { it.quality }
                .thenBy { it.latency }
                .thenBy { it.name }
        ).firstOrNull()
    }

    /**
     * Works without signal. The SDK flag is the authority, but some engines report a "...-network" voice
     * as offline until it is first used - and then the greeting hangs in a car with bad signal, which is
     * exactly where this app lives. So the name is checked as well. One definition, used everywhere.
     */
    fun offline(v: android.speech.tts.Voice): Boolean =
        !v.isNetworkConnectionRequired && !v.name.contains("network", ignoreCase = true)

    /** Human-friendly label, e.g. "English (UK) · voice gbb · offline · very high quality". */
    fun label(v: android.speech.tts.Voice): String {
        val q = when {
            v.quality >= android.speech.tts.Voice.QUALITY_VERY_HIGH -> "very high quality"
            v.quality >= android.speech.tts.Voice.QUALITY_HIGH -> "high quality"
            v.quality >= android.speech.tts.Voice.QUALITY_NORMAL -> "normal quality"
            else -> "low quality"
        }
        val short = Regex("""-x-([a-z0-9]+)""").find(v.name)?.groupValues?.get(1) ?: v.name
        val net = if (offline(v)) "offline" else "needs internet"
        return "${v.locale.getDisplayName(Locale.ENGLISH)} · voice $short · $net · $q"
    }

    /** Country code of a voice's accent ("GB", "US", "AU", "IN", "NL", "BE", ...). */
    fun accent(v: android.speech.tts.Voice): String = v.locale.country.uppercase()

    fun accentName(country: String): String = when (country) {
        "GB" -> "🇬🇧 British"
        "US" -> "🇺🇸 American"
        "AU" -> "🇦🇺 Australian"
        "IN" -> "🇮🇳 Indian"
        "NG" -> "🇳🇬 Nigerian"
        "NL" -> "🇳🇱 Dutch (NL)"
        "BE" -> "🇧🇪 Flemish (BE)"
        "" -> "Standard"
        else -> country
    }

    /**
     * Gender of Google's voices where it's well known (Android doesn't report it). Unknown -> null,
     * and the user can just press ▶ to hear it.
     */
    private val GOOGLE_GENDER = mapOf(
        "gba" to "female", "gbb" to "male", "gbc" to "female", "gbd" to "male", "gbg" to "female", "rjs" to "male",
        "iob" to "female", "iog" to "female", "iol" to "male", "iom" to "male",
        "sfg" to "female", "tpc" to "female", "tpd" to "male", "tpf" to "female",
        "aua" to "female", "aub" to "male", "auc" to "female", "aud" to "male",
    )

    /** "gbb" for "en-gb-x-gbb-local", or null. */
    fun code(name: String): String? = Regex("""-x-([a-z0-9]+)""").find(name)?.groupValues?.get(1)

    fun gender(name: String): String? = code(name)?.let { GOOGLE_GENDER[it] }

    /** Male voices Google labels British, in order of how "butler" they sound. */
    private val BUTLER_ORDER = listOf("rjs", "gbd", "gbb")

    /**
     * The best voice for the butler style: a British male voice (offline preferred), else any British
     * voice, else null (then the caller explains how to install one).
     */
    fun butlerVoice(voices: Collection<android.speech.tts.Voice>): android.speech.tts.Voice? {
        val british = usable(voices, dutch = false).filter { accent(it) == "GB" }
        // Offline first (a car often has bad signal), then the most butler-like voice, then quality.
        val order = compareBy<android.speech.tts.Voice> { if (offline(it)) 0 else 1 }
            .thenBy { BUTLER_ORDER.indexOf(code(it.name)).let { i -> if (i < 0) 99 else i } }
            .thenByDescending { it.quality }
        return british.filter { gender(it.name) == "male" }.sortedWith(order).firstOrNull()
            ?: british.sortedWith(order).firstOrNull()
    }

    /**
     * Friendly names: voices numbered per accent, e.g. "🇬🇧 British 2 · male", details separately.
     * Returns name -> (title, details).
     */
    fun friendlyNames(voices: List<android.speech.tts.Voice>): Map<String, Pair<String, String>> {
        val out = HashMap<String, Pair<String, String>>()
        voices.groupBy { accent(it) }.forEach { (acc, group) ->
            group.sortedBy { it.name }.forEachIndexed { i, v ->
                val g = gender(v.name)?.let { " · $it" } ?: ""
                val q = when {
                    v.quality >= android.speech.tts.Voice.QUALITY_VERY_HIGH -> "very high quality"
                    v.quality >= android.speech.tts.Voice.QUALITY_HIGH -> "high quality"
                    else -> "normal quality"
                }
                val net = if (offline(v)) "works offline" else "needs internet"
                out[v.name] = "${accentName(acc)} ${i + 1}$g" to "$net · $q"
            }
        }
        return out
    }

    fun preferredEngine(context: Context, saved: String): String? {
        if (saved.isNotEmpty()) return saved
        val hasGoogle = try {
            context.packageManager.getPackageInfo(GOOGLE_TTS, 0); true
        } catch (e: Exception) { false }
        return if (hasGoogle) GOOGLE_TTS else null  // null = phone's default engine
    }
}

/**
 * The voice that is talking right now, so any screen or button can cut it short - the wheel's
 * next/pause, the Welcome button in Drive Mode, or a Stop next to a voice sample.
 */
object Voice {
    @android.annotation.SuppressLint("StaticFieldLeak")   // only ever the application context
    @Volatile private var current: Greeter? = null

    /** Something is being said (so the screens can offer a Skip instead of a Play). */
    val speaking: Boolean get() = current != null

    internal fun attach(g: Greeter) { current = g }
    internal fun detach(g: Greeter) { if (current === g) current = null }

    /** Cut it short: it stops, and whatever was waiting for it (usually the music) continues at once. */
    fun stop(reason: String = "you skipped it") { current?.stop(reason) }
}

/** Speaks text through the car speakers, then calls [onDone] (always, even if speech fails). */
class Greeter(context: Context) {
    private companion object {
        /** A natural voice has this long for a sentence before the phone's own voice takes over. */
        const val NATURAL_WAIT_MS = 9_000L
    }

    // The app's context, not the screen that asked: a greeting outlives a closed screen, and the
    // voice being kept in [Voice] mustn't keep that whole screen in memory (lint StaticFieldLeak).
    private val context: Context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var player: android.media.MediaPlayer? = null
    /** Set once the speech has finished, failed, timed out or been cut short - whichever is first. */
    @Volatile private var done = false
    /** The first sound has actually begun (a network voice with no signal never gets this far). */
    @Volatile private var startedSpeaking = false
    /** [stop] was called while the voice was still being prepared: don't start talking at all. */
    @Volatile private var stopped = false

    /** You cut it short (Stop / Skip): whatever was going to be said after it should not be. */
    val cutShort: Boolean get() = stopped
    @Volatile private var focus: AudioFocusRequest? = null
    private var onDone: () -> Unit = {}
    // Kept for the premium-voice fallback (when its audio can't be played, the phone speaks instead).
    private var fallback: (() -> Unit)? = null
    /** The natural voice's sound, played by its own thread. */
    @Volatile private var track: android.media.AudioTrack? = null
    /** That voice is at work: whatever ends the speech has to stop it too. */
    @Volatile private var natural = false

    fun speak(text: String, dutch: Boolean, pauseOthers: Boolean = false, onDone: () -> Unit) {
        this.onDone = onDone
        startedSpeaking = false
        Voice.attach(this)
        val prefs = Prefs(context)
        if (LocalVoice.ready(context, prefs, dutch)) { speakNaturally(text, dutch, pauseOthers); return }
        fallback = { speakOnDevice(text, dutch, pauseOthers) }
        // The premium (Azure) voice when it's set up and the month's free allowance has room; any
        // problem at all -> the phone's own voice, so there's never silence.
        if (prefs.cloudVoiceOn && prefs.azureKey.isNotBlank()) {
            Thread({
                val mp3 = try { CloudVoice.synthesize(prefs, text, dutch) } catch (e: Exception) {
                    DriveLog.log("GREETING: premium voice not used (${e.message}) - phone voice instead"); null
                }
                handler.post {
                    if (stopped) { end("cut short (before it started)") ; return@post }
                    if (mp3 != null) playCloud(mp3, dutch, pauseOthers) else speakOnDevice(text, dutch, pauseOthers)
                }
            }, "cloud-voice").start()
            return
        }
        speakOnDevice(text, dutch, pauseOthers)
    }

    /** Cut it short. Called from any thread; the audio stops and the music is let through at once. */
    fun stop(reason: String = "you skipped it") {
        if (stopped || done) return
        stopped = true
        handler.post {
            tts?.let { runCatching { it.stop() } }
            player?.let { runCatching { it.stop() } }
            end("cut short ($reason)")
        }
    }

    /** One way out: release everything, log one line, and continue exactly once. */
    private fun end(reason: String) {
        if (done) return
        done = true
        handler.removeCallbacksAndMessages(null)
        if (natural) { LocalVoice.cancel(); track?.let { runCatching { it.pause(); it.flush() } } }
        dropFocus()
        player?.let { runCatching { it.release() } }
        player = null
        tts?.let { runCatching { it.shutdown() } }
        tts = null
        Voice.detach(this)
        DriveLog.log("GREETING: $reason")
        onDone()
    }

    /** Gives the audio focus back (so the music app hears it may carry on). */
    private fun dropFocus() {
        focus?.let { f -> runCatching { context.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(f) } }
        focus = null
    }

    /**
     * George or Daan ([LocalVoice]): one thread makes the sentences, another plays them with a pause in between, so the first
     * is heard while the next is made. What the voice can't manage (in time), the phone's own voice says.
     */
    private fun speakNaturally(text: String, dutch: Boolean, pauseOthers: Boolean) {
        val prefs = Prefs(context)
        val parts = SpeechText.forVoice(text, dutch)
        if (parts.isEmpty()) { handler.post { end("nothing to say") }; return }
        handler.postDelayed({ end("timed out - continuing") }, 60_000)
        natural = true
        val made = java.util.concurrent.LinkedBlockingQueue<Any>()       // a sentence's sound, or why there is none
        LocalVoice.worker.execute {
            for (s in parts) {
                if (stopped || done) return@execute
                val sound: Any = try { LocalVoice.sound(context, prefs, dutch, s) } catch (e: Throwable) { e }
                made += sound
                if (sound is Throwable) return@execute
            }
        }
        Thread({
            val began = android.os.SystemClock.elapsedRealtime()
            var said = 0
            var problem: String? = null
            var frames = 0
            var fellSilent = 0
            try {
                // Rather a moment later than falling silent halfway: wait until the rest will be made in time, or the wait gets too long.
                val inHand = ArrayDeque<Any>()
                while (inHand.size < parts.size && !stopped && !done) {
                    inHand += made.poll(began + NATURAL_WAIT_MS - android.os.SystemClock.elapsedRealtime(), java.util.concurrent.TimeUnit.MILLISECONDS) ?: break
                    if (inHand.last() !is ShortArray || SpokenAudio.lasts(inHand.sumOf { SpokenAudio.seconds(it as ShortArray).toDouble() }.toFloat(),
                            parts.drop(inHand.size).map { LocalVoice.guess(context, prefs, dutch, it) })) break
                }
                while (said < parts.size && !stopped && !done) {
                    val sound = inHand.removeFirstOrNull() ?: if (said == 0) null else made.poll(NATURAL_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (stopped || done) break
                    if (sound !is ShortArray) { problem = (sound as? Throwable)?.let { it.message ?: it.javaClass.simpleName } ?: "took too long"; break }
                    val t = track ?: naturalTrack().also {
                        askFocus(pauseOthers)
                        it.play(); track = it; startedSpeaking = true
                        DriveLog.log("GREETING: voice ${LocalVoice.store(dutch).who} (on this phone, first sound after ${android.os.SystemClock.elapsedRealtime() - began} ms)")
                    }
                    if (said > 0 && t.playbackHeadPosition >= frames) fellSilent++
                    val all = if (said == 0) sound else SpokenAudio.between() + sound
                    frames += t.write(all, 0, all.size).coerceAtLeast(0)
                    said++
                }
                // Let what is still in the buffer be heard.
                track?.let { t ->
                    t.stop()
                    val until = android.os.SystemClock.elapsedRealtime() + 5_000
                    while (!stopped && !done && t.playbackHeadPosition < frames && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(20)
                }
            } catch (e: Exception) { problem = e.javaClass.simpleName }
            track?.let { runCatching { it.release() } }; track = null
            if (fellSilent > 0) DriveLog.log("VOICE: fell silent ${fellSilent}x, waiting for the next piece (${parts.size} in all)")
            handler.post {
                if (done || stopped) return@post         // [stop] ends it
                natural = false
                if (problem == null) end("spoken")
                else {
                    LocalVoice.cancel()
                    DriveLog.log("GREETING: ${LocalVoice.store(dutch).who} couldn't ($problem) - phone voice instead")
                    handler.removeCallbacksAndMessages(null)      // the phone voice has its own time limits
                    dropFocus(); startedSpeaking = false
                    speakOnDevice(parts.drop(said).joinToString(" "), dutch, pauseOthers)
                }
            }
        }, "voice-playing").start()
    }

    private val speech = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private fun askFocus(pauseOthers: Boolean) {
        focus = AudioFocusRequest.Builder(if (pauseOthers) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(speech).build().also {
                if (context.getSystemService(AudioManager::class.java).requestAudioFocus(it) == AudioManager.AUDIOFOCUS_REQUEST_FAILED)
                    DriveLog.log("SOUND: Android didn't give the app the sound - this may not have been heard")
            }
        if (done) dropFocus()       // cut short just then
    }

    private fun naturalTrack() = android.media.AudioTrack.Builder().setAudioAttributes(speech)
        .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(SpokenAudio.HZ).setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(maxOf(SpokenAudio.HZ, android.media.AudioTrack.getMinBufferSize(SpokenAudio.HZ, android.media.AudioFormat.CHANNEL_OUT_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)))
        .setTransferMode(android.media.AudioTrack.MODE_STREAM).build()

    /** Plays the premium voice's audio through the car (like a nav prompt), then [onDone]. */
    private fun playCloud(mp3: ByteArray, dutch: Boolean, pauseOthers: Boolean) {
        val prefs = Prefs(context)
        val audio = context.getSystemService(AudioManager::class.java)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val file = java.io.File(context.cacheDir, "voice.mp3")
        // Can't play it -> the phone's voice instead (unless we were cut short; then nothing).
        val fallBack: (String) -> Unit = { why ->
            if (stopped || done) end("cut short (before it started)")
            else {
                // Let go of the premium player and its focus first: the phone voice asks for its own, and a
                // focus never given back keeps the music app from hearing it may play again.
                player?.let { runCatching { it.release() } }; player = null
                dropFocus()
                DriveLog.log("GREETING: premium voice $why - phone voice instead"); fallback?.invoke()
            }
        }
        try {
            file.writeBytes(mp3)
            focus = AudioFocusRequest.Builder(if (pauseOthers) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs).build().also { audio.requestAudioFocus(it) }
            player = android.media.MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(file.absolutePath)
                setOnCompletionListener { handler.post { file.delete(); end("spoken") } }
                setOnErrorListener { _, what, _ -> handler.post { file.delete(); fallBack("couldn't play ($what)") }; true }
                prepare()
                start()
                startedSpeaking = true
            }
            DriveLog.log("GREETING: voice ${CloudVoice.voiceFor(prefs, dutch)} (premium, ${CloudVoice.usedThisMonth(prefs)} of ${CloudVoice.MONTHLY_CAP} free characters used this month)")
            handler.postDelayed({ end("timed out - continuing") }, 60_000)
        } catch (e: Exception) {
            file.delete()
            fallBack("couldn't play (${e.javaClass.simpleName})")
        }
    }

    private fun speakOnDevice(text: String, dutch: Boolean, pauseOthers: Boolean) {
        val prefs = Prefs(context)
        val audio = context.getSystemService(AudioManager::class.java)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)  // plays through the car like nav prompts
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        // Never let the greeting block the music for long.
        handler.postDelayed({ end("timed out - continuing") }, 60_000)
        // A minute of silence helps nobody: if no sound has started by now, carry on without it (a
        // network voice with no signal is the usual cause - the log shows that as a 60 s silence).
        handler.postDelayed({
            if (!startedSpeaking && !done) end("nothing to hear after 12 s - continuing (network voice without signal?)")
        }, 12_000)

        val engineName = VoicePicker.preferredEngine(context, prefs.ttsEngine)
        val listener = TextToSpeech.OnInitListener { status ->
            handler.post {
                if (stopped || done) return@post      // cut short while the engine was starting
                val engine = tts ?: return@post
                if (status != TextToSpeech.SUCCESS) { end("no text-to-speech engine available"); return@post }
                val locale = VoicePicker.localeFor(dutch)
                val voice = try {
                    val all = engine.voices.orEmpty()
                    // Butler style on "automatic": a British (male) voice if one is installed.
                    (if (prefs.butler && !dutch && prefs.voiceName.isBlank()) VoicePicker.butlerVoice(all) else null)
                        ?: VoicePicker.best(all, dutch, prefs.voiceName)
                } catch (e: Exception) { null }
                if (voice != null) {
                    engine.voice = voice
                    DriveLog.log("GREETING: voice ${voice.name} (engine ${engine.defaultEngine.takeIf { engineName == null } ?: engineName})")
                } else {
                    val res = engine.setLanguage(locale)
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        DriveLog.log("GREETING: no ${locale.displayLanguage} voice installed - using the phone's default voice")
                    }
                }
                engine.setAudioAttributes(attrs)
                engine.setSpeechRate(prefs.speechRate)
                engine.setPitch(prefs.speechPitch)

                val parts = SpeechText.sentences(text)
                val lastId = "s${parts.size - 1}"
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) { startedSpeaking = true }
                    override fun onDone(id: String?) { if (id == lastId) handler.post { end("spoken") } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { handler.post { end("speech failed") } }
                    override fun onError(id: String?, code: Int) { handler.post { end("speech failed ($code)") } }
                })
                val gain = if (pauseOthers) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                    else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                dropFocus()
                focus = AudioFocusRequest.Builder(gain)
                    .setAudioAttributes(attrs).build().also { audio.requestAudioFocus(it) }

                // One sentence at a time with a short natural pause in between.
                var ok = true
                parts.forEachIndexed { i, sentence ->
                    if (i > 0) engine.playSilentUtterance(250, TextToSpeech.QUEUE_ADD, "p$i")
                    if (engine.speak(sentence, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "s$i") != TextToSpeech.SUCCESS) ok = false
                }
                if (!ok || parts.isEmpty()) end("speech could not start")
            }
        }
        tts = if (engineName != null) TextToSpeech(context.applicationContext, listener, engineName)
        else TextToSpeech(context.applicationContext, listener)
    }
}

/** Fetches the weather (if enabled), builds the welcome text and speaks it, then calls [then]. */
object WelcomeAnnouncer {
    /** One greeting at a time: mashing the Welcome button mustn't start a choir of voices. */
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Bumped by [cancel]: a greeting prepared under an older value must not start talking. */
    @Volatile private var generation = 0

    val isBusy: Boolean get() = busy.get()

    /**
     * The drive ended (or the car left) while a greeting was still being prepared. Stopping the *voice*
     * cannot cover that window - there is no Greeter yet, the text is still being built on a background
     * thread - so the greeting is cancelled here and its later start is dropped.
     */
    fun cancel(reason: String) {
        generation++
        if (busy.get() || Voice.speaking) DriveLog.log("GREETING: cancelled ($reason)")
        if (Voice.speaking) Voice.stop(reason)
    }

    fun run(context: Context, song: GreetingText.Song? = null, recordAsGreeted: Boolean = true, then: () -> Unit = {}) {
        val ctx = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        if (!busy.compareAndSet(false, true)) {
            DriveLog.log("GREETING: already speaking - ignoring the extra request")
            main.post(then)
            return
        }
        val gen = generation
        val done: () -> Unit = { busy.set(false); then() }
        runGuarded(ctx, song, recordAsGreeted, main, gen, done)
    }

    private fun runGuarded(ctx: Context, song: GreetingText.Song?, recordAsGreeted: Boolean, main: Handler, gen: Int, then: () -> Unit) {
        val p = Prefs(ctx)
        // Bookkeeping that only makes sense once the greeting is really said - "greeted just now", and
        // the reminders it used up. Collected while preparing, applied after the cancellation guard, so
        // a greeting that is dropped because the drive ended cannot swallow the next one or its notices.
        val later = mutableListOf<() -> Unit>()
        DriveLog.log("GREETING: preparing")
        Thread {
          try {
            // One line says nothing about the weather, so it doesn't wait for it (the icy road warning and Home do need it).
            val oneLine = p.greetingOneLine
            val weather = if (oneLine) { Thread({ quietly("the weather at the start") { weatherNow(ctx, p) } }, "weather-start").start(); null }
                else weatherNow(ctx, p)
            val reminders = listOfNotNull(earlyWarningToSay(ctx, p, recordAsGreeted, later),
                serviceReminderIfDue(ctx, p, recordAsGreeted, later), rdwReminderIfDue(p, recordAsGreeted, later),
                if (oneLine) null else monthSummaryIfDue(ctx, p, recordAsGreeted, later)).joinToString(" ").ifEmpty { null }
            val text = if (oneLine) GreetingText.oneLine(p.greetingDutch, Calendar.getInstance(), p.birthday, reminders) else GreetingText.build(
                p.namePronunciation.ifBlank { p.greetingName }, p.greetingDutch, Calendar.getInstance(), weather, p.weatherPlace,
                roads = p.roadConditionsEnabled, song = song.takeIf { p.announceSong }, birthday = p.birthday,
                butler = p.butler, firstDrive = p.lastGreetingAt == 0L, short = p.greetingShort,
                askWeather = weather != null && p.weatherAsk, reminder = reminders,
            )
            // On screen: your name as written, not the phonetic spelling used for the voice.
            val pron = p.namePronunciation
            val shown = Briefing.forScreen(text, pron, p.greetingName)
            main.post {
              try {
                // The drive may have ended while this was being prepared (weather, location, text):
                // nothing was speaking yet, so Voice.stop() could not have caught it.
                if (gen != generation) {
                    DriveLog.log("GREETING: dropped - the drive ended before it started")
                    then()
                    return@post
                }
                later.forEach { it() }
                if (recordAsGreeted) p.lastGreetingAt = System.currentTimeMillis()
                DriveLog.log("GREETING: \"$text\"")
                val (title, body) = Briefing.split(shown)
                val shownToken = Briefing.start(ctx, title, body)
                val askWeather = weather != null && p.weatherAsk
                val greeter = Greeter(ctx)
                greeter.speak(text, p.greetingDutch, pauseOthers = true) {
                    // Stopped: that means quiet - no weather question after it.
                    if (!askWeather || greeter.cutShort) { Briefing.end(ctx, shownToken); then(); return@speak }
                    // "Would you care for the weather forecast, sir?" - green / red (Drive Mode, phone,
                    // car screen). No answer: no forecast, the music sooner.
                    main.post {
                        val q = GreetingText.weatherQuestion(p.greetingDutch, p.butler)
                        DriveLog.log("GREETING: asking - \"$q\"")
                        UpdatePrompt.open(ctx, if (p.greetingDutch) "Weer" else "Weather", q)
                        val asker = Greeter(ctx)
                        asker.speak(q, p.greetingDutch, pauseOthers = true) {
                            if (asker.cutShort && !UpdatePrompt.answered) { UpdatePrompt.cancel(ctx); Briefing.end(ctx, shownToken); then(); return@speak }
                            main.post {
                                // The music starts now - it doesn't wait for your answer (an unanswered
                                // question used to mean 10 s of silence). Yes: the forecast is said over
                                // the music, which dips while it talks.
                                Briefing.end(ctx, shownToken)
                                then()
                                UpdatePrompt.awaitAnswer(ctx, onTimeout = false) { yes ->
                                    if (!yes) { DriveLog.log("GREETING: forecast skipped"); return@awaitAnswer }
                                    val forecast = GreetingText.forecast(weather!!, p.weatherPlace, p.greetingDutch)
                                    DriveLog.log("GREETING: forecast wanted - \"$forecast\"")
                                    val svc = DriveMonitorService.instance
                                    if (svc != null) svc.sayOverMusic(forecast, if (p.greetingDutch) "Weer" else "Weather", "forecast")
                                    else Greeter(ctx).speak(forecast, p.greetingDutch, pauseOthers = false) {}
                                }
                            }
                        }
                    }
                }
              } catch (e: Exception) {
                DriveLog.log("GREETING: couldn't speak (${e.message}) - skipping it")
                then()
              }
            }
          } catch (e: Throwable) {
            // Whatever went wrong, the greeting must never stop your music from starting.
            DriveLog.log("GREETING: failed (${e.javaClass.simpleName}: ${e.message}) - skipping it")
            main.post { then() }
          }
        }.start()
    }

    /** The weather as the drive starts, kept for what comes later; null when it is off, has no place or can't be had. */
    private fun weatherNow(ctx: Context, p: Prefs): GreetingText.WeatherNow? {
        if (!p.weatherEnabled) return null
        // Your town if set; otherwise where the phone is (when location is allowed).
        val here = if (p.weatherLat.isNaN()) DriveUpdates.whereAreWe(ctx) else null
        val lat = here?.first ?: p.weatherLat
        val lon = here?.second ?: p.weatherLon
        if (lat.isNaN() || lon.isNaN()) { DriveLog.log("GREETING: no weather location set"); return null }
        return fetchWithDeadline(lat, lon)?.also {
            // Baseline for "the weather changed" updates later. Without its short-term forecast, so
            // rain coming in the next hour is still told at the first check.
            DriveUpdates.lastWeather = it.copy(rainInMin = null, dryInMin = null)
            p.lastWeatherSummary = GreetingText.tileWeather(it, p.greetingDutch)
            p.lastWeatherAt = System.currentTimeMillis()
        }
    }

    /**
     * An early warning found after an earlier drive (fuel trim drifting, charging sagging...), said
     * once in the next real greeting - only if it still holds. One per greeting; the rest wait.
     */
    private fun earlyWarningToSay(ctx: Context, p: Prefs, realDrive: Boolean, later: MutableList<() -> Unit>): String? = try {
        val kinds = p.trendToSay
        if (kinds.isEmpty()) null else {
            val history = com.daand.drivemusic.obd.TripHistory.load(ctx).mapNotNull { it.health }
            val still = com.daand.drivemusic.obd.CarTrends.latest(history, kinds)
            val f = still.firstOrNull()
            if (realDrive) {
                val kept = if (f == null) emptyList() else still.drop(1).map { it.kind.name }
                later += { p.trendToSay = kept }
            }
            f?.let { com.daand.drivemusic.obd.CarTrends.message(it, p.greetingDutch, p.butler) }
        }
    } catch (e: Exception) { null }

    /** The service reminder when it's due and not said in the last week (only on real drives). */
    /** The first greeting of a new month: last month in one sentence (once). */
    private fun monthSummaryIfDue(ctx: Context, p: Prefs, realDrive: Boolean, later: MutableList<() -> Unit>): String? = try {
        val last = java.time.YearMonth.now().minusMonths(1)
        val key = last.year * 100 + last.monthValue
        if (p.lastMonthSummary == key) null else {
            val trips = com.daand.drivemusic.obd.TripHistory.load(ctx)
            val m = MonthlySummary.month(trips, last, p.fuelPriceQuoted)
            MonthlySummary.text(m, MonthlySummary.month(trips, last.minusMonths(1), p.fuelPriceQuoted), p.greetingDutch, p.butler)
                .also { if (realDrive) later += { p.lastMonthSummary = key } }
        }
    } catch (e: Exception) { null }

    /** APK running out / open recall (RDW): at most once a week. */
    private fun rdwReminderIfDue(p: Prefs, realDrive: Boolean, later: MutableList<() -> Unit>): String? = try {
        val now = System.currentTimeMillis()
        if (now - p.lastRdwReminder < 7 * 86_400_000L) null
        else Rdw.reminder(Rdw.date(p.apkDate), Rdw.decode(p.recalls), java.time.LocalDate.now(), p.greetingDutch, p.butler)
            ?.also { if (realDrive) later += { p.lastRdwReminder = now } }
    } catch (e: Exception) { null }

    private fun serviceReminderIfDue(ctx: Context, p: Prefs, realDrive: Boolean, later: MutableList<() -> Unit>): String? = try {
        val now = System.currentTimeMillis()
        val trips = com.daand.drivemusic.obd.TripHistory.load(ctx)
        val due = if (!p.serviceReminderOn) null else com.daand.drivemusic.obd.CarAlerts.serviceStatus(
            p.serviceDate, com.daand.drivemusic.obd.TripHistory.kmSince(trips, p.serviceDate), p.serviceKm, p.serviceMonths,
            p.serviceSyncAt, p.serviceSyncKm, p.serviceSyncDays, com.daand.drivemusic.obd.TripHistory.kmSince(trips, p.serviceSyncAt), now)
        if (due == null || now - p.lastServiceReminder < 7 * 86_400_000L) null
        else {
            if (realDrive) later += { p.lastServiceReminder = now }
            GreetingText.serviceReminder(due, p.greetingDutch, p.butler)
        }
    } catch (e: Exception) { null }

    /**
     * Weather with a hard time limit: with bad signal (parking garage) the lookup can hang far longer
     * than the socket timeouts (DNS isn't covered by them). After [WEATHER_DEADLINE_MS] we greet without it.
     */
    private fun fetchWithDeadline(lat: Double, lon: Double): GreetingText.WeatherNow? {
        val task = java.util.concurrent.FutureTask { Weather.fetch(lat, lon) }
        Thread(task, "weather").apply { isDaemon = true }.start()
        return try {
            task.get(WEATHER_DEADLINE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            task.cancel(true)
            DriveLog.log("GREETING: weather took too long (bad signal?) - greeting without it"); null
        } catch (e: Exception) {
            DriveLog.log("GREETING: weather unavailable (${(e.cause ?: e).message})"); null
        }
    }

    private const val WEATHER_DEADLINE_MS = 8_000L
}

/** Short "Now playing: X by Y" announcement (used when the song wasn't known before the music started). */
object SongAnnouncer {
    /** [onDone] runs when it has been said (or couldn't be). */
    fun announce(context: Context, song: GreetingText.Song, dutch: Boolean, onDone: () -> Unit = {}) {
        val text = GreetingText.songSentence(song, dutch, upFirst = false)
        DriveLog.log("GREETING: \"$text\"")
        Greeter(context.applicationContext).speak(text, dutch) { onDone() }
    }
}
