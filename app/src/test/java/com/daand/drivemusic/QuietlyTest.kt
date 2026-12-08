package com.daand.drivemusic

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** quietly { }: the same result as runCatching, plus one log line the first time something fails. */
class QuietlyTest {
    private val lines = ArrayList<String>()
    private val before = Quietly.sink

    @Before fun setUp() { Quietly.resetForTest(); Quietly.sink = { lines += it } }
    @After fun tearDown() { Quietly.sink = before; Quietly.resetForTest() }

    @Test fun returnsTheValueAndSaysNothing() {
        assertEquals(42, quietly("answer") { 42 })
        assertEquals(emptyList<String>(), lines)
    }

    @Test fun aFailureIsLoggedOnceByKindOnlyAndCarriesOn() {
        repeat(5) { assertNull(quietly("saving the trip") { throw IllegalStateException("/data/secret/path Home Street 1") }) }
        assertEquals(listOf("QUIET: saving the trip failed - IllegalStateException"), lines)
        // Something else failing is its own line.
        quietly("map matching") { error("x") }
        assertEquals(2, lines.size)
    }
}
