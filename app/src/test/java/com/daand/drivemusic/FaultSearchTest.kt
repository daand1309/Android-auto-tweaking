package com.daand.drivemusic

import com.daand.drivemusic.obd.FaultSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)  // the XML parser, org.json
class FaultSearchTest {
    private fun item(title: String, url: String, text: String) = "<item><title>$title</title><link>$url</link><description>$text</description><pubDate>x</pubDate></item>"
    private fun feed(vararg items: String) = "<?xml version=\"1.0\"?><rss><channel><title>Bing: P0171</title><link>http://www.bing.com/</link>${items.joinToString("")}</channel></rss>"

    @Test fun onlyPagesAboutTheCodeAreKept() {
        val hits = FaultSearch.web(feed(
            item("P0171 &amp; lean: causes", "https://www.example.com/p0171/", "Too much air &lt;b&gt;or&lt;/b&gt;  too little fuel."),
            item("Mitsubishi ASX for sale", "https://dealer.example/", "Cheap cars"),
            item("P0171 again", "http://insecure.example/", "p0171"),
            item("P0171 nasty", "javascript:alert(1)", "p0171")), "P0171")
        assertEquals(listOf("P0171 & lean: causes"), hits.map { it.title })
        assertEquals("example.com", hits.single().site)
        assertEquals("Too much air or too little fuel.", hits.single().text)
    }

    @Test fun aCutOffFeedGivesWhatItHad() {
        val whole = feed(item("P0171 one", "https://a.example/", "P0171"), item("P0171 two", "https://b.example/", "P0171"))
        assertEquals(1, FaultSearch.web(whole.take(whole.indexOf("two")), "P0171").size)
        assertTrue(FaultSearch.web("<html><body>Blocked & sorry", "P0171").isEmpty())
        assertTrue(FaultSearch.web("", "P0171").isEmpty())
    }

    @Test fun answeredForumQuestions() {
        val json = """{"items":[{"title":"How to diagnose P0421 &amp; more","link":"https://mechanics.stackexchange.com/q/1","answer_count":2},
            {"title":"P0421 nobody knows","link":"https://mechanics.stackexchange.com/q/2","answer_count":0},{"title":"Tyres","link":"https://mechanics.stackexchange.com/q/3","answer_count":4}]}"""
        val hit = FaultSearch.forum(json, "P0421").single()
        assertEquals("How to diagnose P0421 & more" to "2 answers", hit.title to hit.text)
        assertTrue(FaultSearch.forum("{}", "P0421").isEmpty())
    }

    @Test fun thisCarFirstAndBothSourcesHeard() {
        fun hit(n: Int, t: String = "P0171 page") = FaultSearch.Hit(t, "https://a.example/$n", "")
        val web = List(10) { hit(it) } + hit(10, "P0171 on a Mitsubishi")
        val got = FaultSearch.pick(web, List(4) { hit(20 + it, "P0171 question") })
        assertEquals("P0171 on a Mitsubishi", got.first().title)
        assertEquals(7, got.size)
        assertTrue("the forum is heard too", got.any { it.title == "P0171 question" })
    }

    @Test fun onlyTheCodeAndTheKindOfCarAreSent() {
        assertEquals("https://www.google.com/search?q=P0171%20Mitsubishi%20ASX%201.6", FaultSearch.browserUrl("P0171"))
        assertFalse(FaultSearch.browserUrl("P0171").contains("+"))
    }
}
