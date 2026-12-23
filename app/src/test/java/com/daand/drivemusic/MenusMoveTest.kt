package com.daand.drivemusic

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.daand.drivemusic.ui.OnOff
import com.daand.drivemusic.ui.Sheet
import com.daand.drivemusic.ui.Stack
import com.daand.drivemusic.ui.pages.Page
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.util.concurrent.TimeUnit

/** The menus while they move: whatever happens halfway, the page ends as it should, and nothing starts over. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port-420dpi")
class MenusMoveTest {
    private lateinit var a: MainActivity
    private lateinit var screen: org.robolectric.android.controller.ActivityController<MainActivity>

    @Before fun open() {
        ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        // Nothing over the network: an answer would land in the middle of the next test.
        Prefs(androidx.test.core.app.ApplicationProvider.getApplicationContext()).apply { autoUpdateCheck = false; fuelPriceAuto = false }
        screen = Robolectric.buildActivity(MainActivity::class.java).setup(); a = screen.get()
        Motion.enabled = true
        pass(2000)
    }
    @After fun back() { screen.pause().stop().destroy(); Motion.enabled = true; ShadowChoreographer.setPaused(false) }

    private fun pass(ms: Int) = repeat(ms / 16 + 1) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun words(s: String, root: View = a.view) = all(root).filterIsInstance<TextView>().firstOrNull { it.text.toString() == s && it.isShown }
    private fun tap(s: String, root: View = a.view) {
        var v: View? = words(s, root) ?: error("\"$s\" isn't on the screen")
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        v!!.performClick()
    }
    private fun sheet() = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
    private fun help() = all(a.view).filterIsInstance<TextView>().first { it.text.startsWith("Keeps each drive's GPS points") }
    private fun shownPart(v: View) = (v.parent as Stack).part(v)

    @Test fun anExplanationUnfoldsAndARedrawHalfwayDoesNotStartItAgain() {
        a.prefs.realRoad = true
        java.io.File(a.filesDir, "roads-nl.bin").let { f ->
            javaClass.classLoader!!.getResourceAsStream("roads-test.bin")!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        }
        a.go(Page.DRIVE_MODE); pass(2000)
        assertEquals("folded to begin with", 0f, shownPart(help()))
        tap("Record my drives (GPS)"); pass(120)
        val halfway = shownPart(help())
        assertTrue("on its way: $halfway", halfway > 0f && halfway < 1f)
        a.refresh()
        assertEquals("goes on from there", halfway, shownPart(help()), 0.01f)
        pass(600)
        assertEquals(1f, shownPart(help()))
    }

    @Test fun aSwitchGoesOnSlidingWhenThePageIsBuiltAgain() {
        a.go(Page.MUSIC); pass(2000)
        fun switch() = all(a.view).filterIsInstance<OnOff>().first { it.contentDescription == "Pause when you leave the car" }
        val was = switch().on; val first = switch()
        first.performClick(); pass(60)
        a.refresh(); pass(60)
        assertTrue("the page was built again", first !== switch())
        assertEquals(!was, switch().on); assertEquals(!was, a.prefs.pauseOnDisconnect)
    }

    @Test fun backWhileAPageIsStillOpeningEndsOnTheRightPage() {
        a.go(Page.HOME, back = true); pass(2000)
        a.go(Page.MUSIC); pass(100)
        assertTrue(a.stageForTest.moving)
        @Suppress("DEPRECATION") a.onBackPressed(); pass(50)
        a.go(Page.THEMES); pass(2000)
        assertEquals(Page.THEMES, a.page)
        assertEquals("one page left", 1, a.stageForTest.childCount); assertFalse(a.stageForTest.moving)
        for (v in listOf<View>(a.view, a.view.scroll, a.view.name, a.view.icon)) { assertEquals(1f, v.alpha); assertEquals(1f, v.scaleX) }
        assertNotNull(words("Theme"))
    }

    @Test fun goingBackPutsYouWhereYouWere() {
        a.go(Page.DRIVE_MODE); pass(2000)
        a.view.scroll.scrollTo(0, 300); pass(100)
        a.go(Page.VOICE); pass(2000)
        a.go(Page.DRIVE_MODE, back = true); pass(2000)
        assertEquals(300, a.view.scroll.scrollY)
    }

    @Test fun withTheAppsAnimationsOffEverythingIsThereAtOnce() {
        Motion.enabled = false
        for (p in Page.values()) {
            a.go(p); ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            assertEquals("$p", 1, a.stageForTest.childCount)
            for (v in all(a.view.column)) if (v.isShown && v.javaClass.simpleName !in setOf("ImageView", "Bars")) assertTrue("$p: $v ${v.alpha}", v.alpha > 0.4f && v.translationY == 0f)
        }
        Sheet(a, "A question").button("Yes").show(); ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        assertNotNull(sheet())
        tap("Yes", sheet()!!); ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        assertEquals(null, sheet()); assertEquals(1f, a.stageForTest.scaleX)
    }

    @Test fun oneQuestionAfterTheOther() {
        val said = mutableListOf<String>()
        a.askText("First", "", "1") { one -> said += one; a.askText("Second", "", "2") { two -> said += two; a.askText("Third", "", "3") { said += it } } }
        for (q in listOf("First", "Second", "Third")) { pass(700); assertNotNull(q, words(q, sheet()!!)); tap("OK", sheet()!!) }
        pass(700)
        assertEquals(listOf("1", "2", "3"), said)
        assertEquals("all closed", null, sheet()); assertEquals("the page is back in place", 1f, a.stageForTest.scaleX)
    }

    @Test fun aSheetGoesWithItsScreen() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        Sheet(c.get(), "A question").button("Yes").show(); pass(100)
        val d = ShadowDialog.getLatestDialog()
        assertTrue(d.isShowing)
        c.pause().stop().destroy()
        assertFalse(d.isShowing)
        c.get().refresh()   // a lookup that comes back too late
        assertTrue("a closed screen isn't built again", c.get().isDestroyed)
    }

    /** Search opens a page at a heading: it has to be there under that name. */
    @Test fun searchLandsOnItsHeading() {
        a.prefs.obdEnabled = true
        for ((page, id, words) in listOf(Triple(Page.OBD, "car_data", listOf("battery", "fuel price", "bluetooth", "early warnings")), Triple(Page.VOICE, "voice", listOf("pitch")))) for (w in words) {
            val section = HomeFeatures.sectionFor(w, HomeFeatures.all.first { it.id == id })!!
            a.go(Page.HOME, back = true); pass(600)
            a.go(page, section = section); pass(2000)
            // The heading itself: "Battery" is also a tile in the car's picture.
            val heading = (0 until a.root.childCount).map { a.root.getChildAt(it) }.firstOrNull { (it as? TextView)?.text?.toString() == section } ?: error("no heading \"$section\" on $page")
            val at = IntArray(2).also { heading.getLocationInWindow(it) }[1]
            val end = !a.view.scroll.canScrollVertically(1)
            assertTrue("$w: \"$section\" at $at", at in 1 until 700 || end && at < a.view.height)
            // The line under the page's name is gone under the bar, also once the page has come in and when the line changes.
            val state = a.view.rest.last() as TextView
            assertTrue("scrolled: ${a.view.scroll.scrollY}", a.view.scroll.scrollY > 200)
            assertEquals(0f, state.alpha * state.transitionAlpha, 0f)
            Motion.swapText(state, "Another line"); pass(600)
            assertEquals(0f, state.alpha * state.transitionAlpha, 0f)
        }
    }

    /** Back while the panel is still sliding away is a second back: it must not wait for the first, and nothing may be tapped twice. */
    @Test fun drivesModesPanelIsGoneForTapsAtOnceAndSlidesAwayAfterwards() {
        val d = Robolectric.buildActivity(DriveModeActivity::class.java).setup().get()
        pass(600)
        val before = d.rootFrame.childCount
        d.showMoreForTest(); pass(700)
        assertEquals(before + 1, d.rootFrame.childCount)
        val panel = d.rootFrame.getChildAt(before)
        assertNotNull(words("Close", panel))
        @Suppress("DEPRECATION") d.onBackPressed(); pass(60)
        assertEquals("still sliding", before + 1, d.rootFrame.childCount); assertFalse(d.isFinishing)
        assertFalse(panel.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 500f, 2000f, 0)))
        pass(400)
        assertEquals(before, d.rootFrame.childCount)
        d.finish()
    }

    @Test fun aTabThatIsFilledAgainWhileItsRowsComeInGoesOnWithIt() {
        val d = Robolectric.buildActivity(DriveModeActivity::class.java).setup().get()
        pass(600)
        d.tabForTest(DriveModeActivity.TAB_RADIO).performClick(); pass(250)
        fun rows() = d.pagerForTest().getChildAt(DriveModeActivity.TAB_RADIO) as ViewGroup
        fun first() = (rows().getChildAt(0) as ViewGroup).getChildAt(0)
        val alpha = first().alpha
        assertTrue("on its way: $alpha", alpha > 0f && alpha < 1f)
        RadioPlayer.stop("a test"); d.pagerForTest().onPageChanged(DriveModeActivity.TAB_RADIO)   // fills the tab again
        assertEquals(alpha, first().alpha, 0.2f)
        pass(1500)
        assertTrue(all(rows()).all { it.alpha > 0.4f && it.translationY == 0f })
        d.finish()
    }

    /** The name in the bar and the back arrow stay apart, and large letters still fit on one line. */
    @Test @Config(qualifiers = "w320dp-h640dp-port-xhdpi", fontScale = 1.5f) fun everyTitleFitsOnASmallPhoneWithLargeLetters() {
        Motion.enabled = false
        for (p in Page.values()) {
            a.go(p); pass(50)
            if (!a.view.hasHead) continue
            val n = a.view.name
            assertEquals("${n.text}", 1, n.lineCount); assertEquals("${n.text}", 0, n.layout.getEllipsisCount(0))
            assertTrue("${n.text}", n.right <= (n.parent as View).width)
        }
    }
}
