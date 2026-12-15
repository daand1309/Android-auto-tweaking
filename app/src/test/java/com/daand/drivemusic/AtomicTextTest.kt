package com.daand.drivemusic

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AtomicTextTest {
    @Test fun writesAndReadsBackAndReadsAnOldPlainFile() {
        val f = File.createTempFile("atomic", ".txt")
        f.writeText("old code wrote this")
        assertEquals("old code wrote this", AtomicText.read(f))
        AtomicText.write(f, "new ✓")
        assertEquals("new ✓", AtomicText.read(f))
        assertEquals("new ✓", f.readText())
    }
}
