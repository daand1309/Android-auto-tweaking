package com.daand.drivemusic

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlinx.coroutines.launch

/** A new setting must be a decision: in the backup ([Prefs.restorable]) or left out on purpose ([Prefs.notBackedUp]). */
@RunWith(RobolectricTestRunner::class)
class BackupRoundTripTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private fun sp() = ctx.getSharedPreferences("drive_music", Context.MODE_PRIVATE)

    @Test fun everyKeyPrefsWritesIsBackedUpOrLeftOutOnPurpose() {
        val src = File("src/main/java/com/daand/drivemusic/Prefs.kt").readText()
        val keys = Regex("""sp\.(?:get|put)(?:Boolean|Int|Long|Float|String)\("([a-z0-9_]+)"""").findAll(src).map { it.groupValues[1] }.toSet()
        assertTrue("found only ${keys.size} keys: the scan is broken", keys.size > 100)
        val p = Prefs(ctx)
        val undecided = keys - p.restorable.keys - p.notBackedUp
        assertTrue("settings neither in the backup nor in notBackedUp: $undecided", undecided.isEmpty())
        assertEquals("a key can't be both", emptySet<String>(), p.restorable.keys.intersect(p.notBackedUp))
    }

    @Test fun everyRestorableKeyComesBackEqual() {
        val p = Prefs(ctx)
        val e = sp().edit()
        for ((k, t) in p.restorable) when (t) {
            "bool" -> e.putBoolean(k, true)
            "int" -> e.putInt(k, 7)
            "long" -> e.putLong(k, 123456789012L)
            "float" -> e.putFloat(k, 1.25f)
            else -> e.putString(k, "v-$k")
        }
        // Not in the backup, whatever it holds: personal or run-time state.
        e.putString("place_home", "x").putString("plate", "x").putString("azure_key", "x").commit()
        val before = sp().all.filterKeys { it in p.restorable }
        val json = p.exportJson()
        for (k in listOf("place_home", "plate", "azure_key")) assertTrue("$k leaked into the backup", !json.contains("\"$k\""))

        sp().edit().clear().commit()
        Prefs(ctx).importJson(json)
        val after = sp().all
        for ((k, v) in before) assertEquals("restored value of $k", v, after[k])
        assertEquals(before.size, after.size)
    }

    @Test fun changesAreAnnouncedByKey() {
        val seen = mutableListOf<String>()
        val job = kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { Prefs.changes.collect { seen += it } }
        Prefs(ctx).autoStart = false
        job.cancel()
        assertTrue(seen.contains("auto_start"))
    }
}
