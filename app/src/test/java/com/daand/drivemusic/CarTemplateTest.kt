package com.daand.drivemusic

import androidx.car.app.model.ListTemplate
import com.daand.drivemusic.car.CarTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Builds the Android Auto screen with the real car library. The library enforces Android Auto's
 * template rules when building, so a rule violation (too many titled buttons, a coloured button,
 * too many rows...) fails here instead of crashing the car screen on the road.
 */
@RunWith(RobolectricTestRunner::class)
class CarTemplateTest {

    private val noop = CarTemplate.Callbacks({}, {}, {}, {}, {}, {}, {})

    private fun state(playing: Boolean, resume: Boolean) = CarTemplate.State(
        nowPlaying = "Freedom — Rage Against The Machine",
        playing = playing,
        autoResume = resume,
        infoTitle = "Weather",
        infoText = "Noordwijk: 4 degrees, overcast skies, rain 61%",
    )

    @Test fun buildsWithoutBreakingAndroidAutoRules() {
        for (playing in listOf(true, false)) for (resume in listOf(true, false)) {
            val t = CarTemplate.build(state(playing, resume), noop, "Mum · Anna", "Home · Work") as ListTemplate
            val rows = t.singleList!!.items.size
            assertTrue("$rows rows exceeds the driving limit", rows <= CarTemplate.MAX_ROWS)
            assertEquals(1, t.actionStrip!!.actions.size)
        }
    }

    /** Android Auto counts a list with a changed title as a new screen and allows five of those while driving. */
    @Test fun rowTitlesStayTheSameWhateverPlays() {
        fun titles(s: CarTemplate.State) = (CarTemplate.build(s, noop, "", "") as ListTemplate).singleList!!.items
            .map { (it as androidx.car.app.model.Row).title.toString() }
        assertEquals(titles(state(playing = true, resume = true)), titles(state(playing = false, resume = false)))
    }

    @Test fun subScreensBuildWithinTheRules() {
        val many = (1..9).map { CarTemplate.Item("Row $it", "text $it") {} } + CarTemplate.Item("Info only", "no tap")
        val t = CarTemplate.list("Find fuel", many) as ListTemplate
        assertTrue(t.singleList!!.items.size <= CarTemplate.MAX_ROWS)
        assertTrue((CarTemplate.list("Find fuel", emptyList(), loading = true) as ListTemplate).isLoading)
        CarTemplate.list("Call", emptyList())                       // empty: a message, no crash
        CarTemplate.list("", listOf(CarTemplate.Item("", "")))      // blank titles must not crash either
    }

    /** Proves the rules are really checked here: the old layout (two titled buttons) must be rejected. */
    @Test(expected = IllegalArgumentException::class)
    fun oldTwoButtonLayoutIsRejected() {
        val strip = androidx.car.app.model.ActionStrip.Builder()
            .addAction(androidx.car.app.model.Action.Builder().setTitle("Welcome").setOnClickListener {}.build())
            .addAction(androidx.car.app.model.Action.Builder().setTitle("Resume: On").setOnClickListener {}.build())
            .build()
        val list = androidx.car.app.model.ItemList.Builder()
            .addItem(androidx.car.app.model.Row.Builder().setTitle("x").build()).build()
        ListTemplate.Builder().setTitle("t").setSingleList(list).setActionStrip(strip).build()
    }

    @Test fun briefingScreenBuildsEvenWithAVeryLongBriefing() {
        val long = "Good morning Mr. Smith. " + "It's 4 degrees and cloudy with a chance of rain. ".repeat(60)
        val t = CarTemplate.briefing("Good morning Mr. Smith.", long) {}
        assertTrue(t is androidx.car.app.model.MessageTemplate)
        CarTemplate.briefing("", "") {}  // empty text must not crash either
    }

    @Test fun briefingSplitsIntoTitleAndBody() {
        assertEquals("Welcome back, Mr. Smith." to "It's 4 degrees. Drive safe!",
            Briefing.split("Welcome back, Mr. Smith. It's 4 degrees. Drive safe!"))
        assertEquals("Just one line" to "", Briefing.split("Just one line"))
        assertEquals("One sentence." to "", Briefing.split("One sentence."))
    }

    @Test fun briefingShowsTheWrittenNameNotThePhoneticOne() {
        assertEquals("Welcome, Mr. Veldhuis. Veldman is on.",
            Briefing.forScreen("Welcome, Mr. Velthuis. Veldman is on.", "Velthuis", "Veldhuis"))
        // Only whole words: a pronunciation that's part of another word is left alone.
        assertEquals("Welcome Dan. Dancing Queen is up.", Briefing.forScreen("Welcome Dan. Dancing Queen is up.", "Dan", "Dan"))
        assertEquals("Hi Daan, \$5 off.", Briefing.forScreen("Hi Dahn, \$5 off.", "Dahn", "Daan"))
        assertEquals("No name here.", Briefing.forScreen("No name here.", "", "Daan"))
    }
}
