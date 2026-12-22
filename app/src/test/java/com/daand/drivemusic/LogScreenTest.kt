package com.daand.drivemusic

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class LogScreenTest {
    private fun texts(v: View): String = if (v is ViewGroup) (0 until v.childCount).joinToString("\n") { texts(v.getChildAt(it)) } else (v as? TextView)?.text?.toString().orEmpty()

    /** The log is read on a background thread: give it up to 5 s. */
    private fun shows(root: View, text: String): Boolean {
        val until = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < until) { ShadowLooper.idleMainLooper(); if (text in texts(root)) return true; Thread.sleep(20) }
        return false
    }

    /** 22 Dec 2026: the owner sent the log of a drive "just now" and it was the one of an hour before - the screen was still open. */
    @Test fun comingBackToTheOpenLogShowsWhatHappenedSince() {
        val screen = Robolectric.buildActivity(LogActivity::class.java)
        DriveLog.init(screen.get()); DriveLog.log("before the drive")
        screen.setup()
        val root = screen.get().window.decorView
        assertTrue(shows(root, "before the drive"))
        screen.pause().stop()
        DriveLog.log("the drive itself")
        screen.restart().resume()
        assertTrue(shows(root, "the drive itself"))
    }
}
