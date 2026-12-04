package com.daand.drivemusic.roads

import com.daand.drivemusic.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadPackStoreTest {
    @Test fun downloadsOnlyFromGithubOverHttps() {
        assertTrue(Updater.isAllowedHost(RoadPackStore.PACK_URL))
        assertTrue(Updater.isAllowedHost(RoadPackStore.SHA_URL))
        // The redirect target GitHub uses for release assets.
        assertTrue(Updater.isAllowedHost("https://objects.githubusercontent.com/github-production-release-asset/1"))
        assertFalse(Updater.isAllowedHost("http://github.com/x"))
        assertFalse(Updater.isAllowedHost("https://example.com/roads-nl.bin"))
        assertEquals("https://github.com/daand1309/Android-auto-tweaking/releases/download/roads/roads-nl.bin", RoadPackStore.PACK_URL)
    }

    @Test fun checksForANewerMapAtMostMonthly() {
        val day = 24L * 3600 * 1000
        val now = 1_800_000_000_000L
        assertTrue(RoadPackStore.due(0, now))
        assertFalse(RoadPackStore.due(now - 29 * day, now))
        assertTrue(RoadPackStore.due(now - 30 * day, now))
        assertTrue(RoadPackStore.due(now + day, now))   // clock went backwards: check again
    }
}
