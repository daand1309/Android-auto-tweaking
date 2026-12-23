package com.daand.drivemusic.obd

import android.text.Html
import android.util.Xml
import com.daand.drivemusic.EuropeHttp
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.URI
import java.net.URLEncoder

/**
 * What the web says about a fault code: Bing's result feed and the questions of Mechanics Stack Exchange, both without
 * an account or key. Only the code and the kind of car are sent, and only when you ask for it. What comes back is
 * someone else's text: shown, never spoken, and it never changes how serious the app calls something.
 */
object FaultSearch {
    data class Hit(val title: String, val url: String, val text: String) {
        val site: String get() = runCatching { URI(url).host.removePrefix("www.") }.getOrDefault("")
    }

    private const val CAR = "Mitsubishi ASX 1.6"
    private const val AGENT = "DriveMusic"
    private const val MAX = 7
    /** The feed knows next to nothing about these two; "system voltage low" is the same story. */
    private val SAME_AS = mapOf("P0620" to "P0562", "P0622" to "P0562")
    private val OURS = Regex("""mitsubishi|\basx\b|outlander|lancer|\brvr\b""", RegexOption.IGNORE_CASE)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")   // (Bing takes a + for a word)

    /** All that is sent, to Bing and in the browser (the forum gets the code only). */
    fun query(topic: String) = "${SAME_AS[topic] ?: topic} $CAR"

    fun browserUrl(topic: String) = "https://www.google.com/search?q=" + enc(query(topic))

    /** On a background thread. Throws when neither site answers. */
    fun search(topic: String): List<Hit> {
        val code = SAME_AS[topic] ?: topic
        fun bing(q: String) = web(EuropeHttp.get("https://www.bing.com/search?format=rss&q=" + enc(q), AGENT), code)
        // The car's name leads the rarer codes astray: then without it.
        val web = runCatching { bing(query(topic)).ifEmpty { bing("$code trouble code") } }
        val forum = runCatching {
            forum(EuropeHttp.get("https://api.stackexchange.com/2.3/search/advanced?order=desc&sort=relevance&site=mechanics&pagesize=10&q=" + enc(code), AGENT), code)
        }
        if (web.isFailure && forum.isFailure) throw web.exceptionOrNull()!!
        return pick(web.getOrDefault(emptyList()), forum.getOrDefault(emptyList()))
    }

    /** Pages about this car first, and never only one of the two sources when both have something. */
    fun pick(web: List<Hit>, forum: List<Hit>): List<Hit> {
        val (ours, others) = (web + forum).distinctBy { it.url }.partition { OURS.containsMatchIn(it.title + " " + it.text) }
        return (ours + others.filter { it in web }.take(MAX - 2) + others.filter { it in forum } + others).distinct().take(MAX)
    }

    private fun hit(code: String, title: String, url: String, text: String): Hit? {
        // A page that doesn't name the code isn't about it (for rare codes the feed fills up with car dealers).
        if (!(title + text).contains(code, ignoreCase = true) || !url.startsWith("https://")) return null
        return Hit(plain(title, 120), url, plain(text, 220)).takeIf { it.title.isNotEmpty() && it.site.isNotEmpty() }
    }

    private fun plain(s: String, max: Int) =
        Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().replace(Regex("""\s+"""), " ").trim().let { if (it.length > max) it.take(max).trimEnd() + "…" else it }

    fun web(rss: String, code: String): List<Hit> {
        val out = ArrayList<Hit>()
        try {
            val p = Xml.newPullParser().apply { setInput(StringReader(rss)) }
            var item: HashMap<String, String>? = null
            while (p.next() != XmlPullParser.END_DOCUMENT) when {
                p.eventType == XmlPullParser.START_TAG && p.name == "item" -> item = HashMap()
                p.eventType == XmlPullParser.START_TAG && p.name in setOf("title", "link", "description") -> item?.let { it[p.name] = p.nextText() }
                p.eventType == XmlPullParser.END_TAG && p.name == "item" -> {
                    item?.let { hit(code, it["title"].orEmpty(), it["link"].orEmpty(), it["description"].orEmpty()) }?.let { out += it }
                    item = null
                }
            }
        } catch (e: org.xmlpull.v1.XmlPullParserException) { /* cut off or not a feed: what was read so far */ }
        return out
    }

    fun forum(json: String, code: String): List<Hit> {
        val items = JSONObject(json).optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val o = items.optJSONObject(i) ?: return@mapNotNull null
            val answers = o.optInt("answer_count")
            if (answers == 0) null
            else hit(code, o.optString("title"), o.optString("link"), "$answers ${if (answers == 1) "answer" else "answers"}")
        }
    }
}
