package com.daand.drivemusic

import com.daand.drivemusic.GreetingText.WeatherNow
import com.daand.drivemusic.drive.Remark
import com.daand.drivemusic.obd.Body
import com.daand.drivemusic.obd.CarAlerts
import com.daand.drivemusic.obd.CarAlerts.Kind
import com.daand.drivemusic.obd.CarSnapshot
import com.daand.drivemusic.obd.CarStatusText
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.Calendar
import java.util.GregorianCalendar

/**
 * Everything the app can say, in both languages and styles. Pins what makes a voice stumble; with -Pspeech=<folder> it also
 * writes the sentences there (en.txt, nl.txt, jokes-en.txt, jokes-nl.txt), to have the phone's voices speak them and listen.
 */
class SpokenLinesTest {
    private fun lines(nl: Boolean): Set<String> {
        val out = LinkedHashSet<String>()
        val winter = WeatherNow(-3.0, 71, 55.0, -6.0, 1.0, 80, 5.0, 1.0, 75.0, 300.0, false, "16:05", "16:31", rainInMin = 20)
        val summer = WeatherNow(23.4, 1, 8.0, 14.0, 29.0, 5, nowTime = "20:40", sunset = "21:58")
        val wet = WeatherNow(8.0, 65, 20.0, 5.0, 10.0, 100, 6.0, dryInMin = 45, nowTime = "12:00", sunset = "18:00")
        val songs = listOf(GreetingText.Song("Bohemian Rhapsody", "Queen"), GreetingText.Song("Ik neem je mee", "Gers Pardoel"), GreetingText.Song("0% Angel", "Mr.Kitty"))
        for (b in listOf(true, false)) {
            val cal = GregorianCalendar(2026, Calendar.MARCH, 10, 9, 0)
            out += GreetingText.oneLine(nl, cal)
            for (r in listOf("km", "year")) out += GreetingText.serviceReminder(r, nl, b)
            for (md in listOf(0 to 1, 3 to 1, 3 to 27, 9 to 31, 11 to 5, 11 to 24, 11 to 25, 11 to 31, 1 to 14, 5 to 5))
                GreetingText.occasionLine(GregorianCalendar(2026, md.first, md.second), "06-05", nl)?.let { out += it }
            fun say(k: Kind, v: Double? = null, codes: List<String> = emptyList()) { out += CarAlerts.message(CarAlerts.Alert(k, false, v, codes), nl, b) }
            say(Kind.OVERHEAT, 114.0); say(Kind.ICY_ROAD, -3.0); say(Kind.ICY_ROAD, 2.0); say(Kind.LOW_BATTERY, 11.6); say(Kind.WEAK_CHARGING, 12.9)
            say(Kind.READY_TO_DRIVE); say(Kind.THERMOSTAT, 68.0); say(Kind.ENGINE_WARM); say(Kind.BATTERY_CHECK_READY); say(Kind.WEAK_CRANK, 8.7)
            say(Kind.LOW_FUEL, 12.0, listOf("65")); say(Kind.LOW_FUEL, 9.0)
            say(Kind.CHECK_ENGINE); say(Kind.CHECK_ENGINE, codes = listOf("P0301", "P0420")); say(Kind.EARLY_CODE, codes = listOf("P0171"))
            for (w in listOf(winter, summer, wet)) {
                out += GreetingText.forecast(w, "Leiden", nl); out += GreetingText.roadSentence(w, nl); out += GreetingText.shortWeatherSentence(w, nl)
                out += DriveUpdates.forecastLines(null, w, nl, b)
            }
            for ((x, y) in listOf(summer to winter, winter to summer, summer to wet, wet to summer.copy(code = 96), summer to summer.copy(code = 45), winter.copy(code = 45) to summer, summer to summer.copy(code = 66)))
                out += DriveUpdates.changes(x, y, nl, b)
            out += GreetingText.weatherQuestion(nl, b); out += DriveUpdates.askLine(nl, b); out += DriveUpdates.askLine(nl, b, true); out += DriveUpdates.declinedLine(nl, b)
            DriveUpdates.compose(emptyList(), null, nl, b, "", followed = News.Item(if (nl) "Kabinet trekt 1,2 miljard euro uit voor de A4" else "Dutch cabinet spends 1.2 billion euros on roads", "", 0L, source = "NOS"), source = "NOS")?.let { out += it }
            for (short in listOf(true, false)) out += GreetingText.signOff(nl, b, short)
            val ok = CarSnapshot(0, coolantC = 90, volts = 14.1, fuelPct = 48, checkEngine = false)
            out += CarStatusText.spoken(ok, nl, b, 312, false); out += CarStatusText.spoken(null, nl, b)
            out += CarStatusText.spoken(ok.copy(coolantC = 45, checkEngine = true), nl, b, null, true); out += CarStatusText.spoken(ok.copy(codes = listOf("P0420")), nl, b)
            out += CarStatusText.spoken(ok.copy(coolantC = 114), nl, b); out += CarStatusText.spoken(ok.copy(rpm = 0, speedKmh = 0, volts = 11.2), nl, b); out += CarStatusText.spoken(ok.copy(pendingCodes = listOf("P0171")), nl, b)
            val open = Body(driverOpen = true, tailgateOpen = true)
            for (r in listOf(Remark.JamOnRoad(0, 2100f, 660), Remark.JamOnRoad(0, 800f, 0), Remark.JamOnRoad(0, 5200f, 1500), Remark.Open(0, open), Remark.NoLights(0), Remark.LightsLeftOn(0),
                Remark.Break(0, 2), Remark.Break(0, 4), Remark.Arrived(0, 18.2, 2.40), Remark.Arrived(0, 112.0, 14.05), Remark.Arrived(0, 3.0, 0.0)) +
                listOf(Body(tailgateOpen = true), Body(bonnetOpen = true), Body(driverOpen = true), Body(passengerOpen = true), Body(rearLeftOpen = true), Body(rearRightOpen = true)).map { Remark.Open(0, it) }) out += r.text(nl, b)
            out += Remark.cheapest(2.089, 3.2, nl); out += Remark.cheapest(1.995, 0.6, nl)
        }
        songs.forEach { out += GreetingText.songSentence(it, nl, true); out += GreetingText.songSentence(it, nl, false) }
        for (hour in listOf(9, 14, 20, 2)) out += GreetingText.timeGreeting(hour, nl) + "."
        return out.flatMapTo(LinkedHashSet()) { SpeechText.forVoice(it, nl) }
    }

    @Test
    fun nothingAVoiceStumblesOver() {
        val jokes = mapOf(false to GreetingText.BUTLER_EN + GreetingText.LINES_EN, true to GreetingText.BUTLER_NL + GreetingText.LINES_NL)
        for (nl in listOf(false, true)) {
            val said = lines(nl)
            for (w in said + jokes.getValue(nl).flatMap { SpeechText.forVoice(it, nl) }) {
                assertEquals("odd characters in: $w", "", w.filterNot { it.isLetter() || (!nl && it.isDigit()) || it in " .,:;!?'-%" })
            }
            System.getProperty("speech")?.let { dir ->
                val lang = if (nl) "nl" else "en"
                File(dir, "$lang.txt").writeText(said.joinToString("\n"))
                File(dir, "jokes-$lang.txt").writeText(jokes.getValue(nl).flatMap { SpeechText.forVoice(it, nl) }.distinct().joinToString("\n"))
            }
        }
    }
}
