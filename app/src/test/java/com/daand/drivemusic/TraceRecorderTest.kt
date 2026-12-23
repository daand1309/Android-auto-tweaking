package com.daand.drivemusic

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.daand.drivemusic.drive.TraceRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TraceRecorderTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    /** One recording, [metres] northwards in 50 m steps (0 = a look at Drive Mode while parked). */
    private fun record(metres: Int) {
        TraceRecorder.begin(ctx)
        for (m in 0..metres step 50) repeat(if (metres == 0) 20 else 1) { TraceRecorder.fix(52.0 + m / 111_195.0, 4.0, 5f, 10f, 0f, 0.0, 0, 0) }
        TraceRecorder.end()
        Thread.sleep(2)   // the files are named after the time
    }

    @Test fun lookingAtDriveModeWhileParkedKeepsTheRealDrives() {
        Prefs(ctx).recordTraces = true
        TraceRecorder.clear(ctx)
        repeat(4) { record(1_000) }
        val drives = TraceRecorder.files(ctx).map { it.name }
        assertEquals("the last three", 3, drives.size)
        repeat(3) { record(0) }
        assertEquals(drives, TraceRecorder.files(ctx).map { it.name })
        assertNotNull(TraceRecorder.exportLast(ctx))
    }
}
