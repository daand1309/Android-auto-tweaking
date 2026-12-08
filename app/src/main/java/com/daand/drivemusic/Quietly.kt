package com.daand.drivemusic

/**
 * Like `runCatching { }`, but a failure leaves a trace: the first time [what] fails it is written to the drive log as
 * `QUIET: <what> failed - <kind of error>` (only the error's kind - its message could hold a path or a name). Then the
 * app carries on exactly as before. Once per [what] per run of the app, so a failure in a loop can't flood the log.
 * For things that must not stop the app but should not fail silently either (saving a trip, a live-screen update,
 * pressing play, map matching). Plain parsers keep `runCatching { }.getOrNull()`: bad input there is normal.
 */
inline fun <T> quietly(what: String, block: () -> T): T? =
    try { block() } catch (e: Throwable) { Quietly.failed(what, e); null }

object Quietly {
    private val told = HashSet<String>()
    /** Where the line goes (the drive log; tests catch it here). */
    @Volatile var sink: (String) -> Unit = { DriveLog.log(it) }

    fun failed(what: String, e: Throwable) {
        synchronized(told) { if (!told.add(what)) return }
        runCatching { sink("QUIET: $what failed - ${e.javaClass.simpleName}") }
    }

    internal fun resetForTest() = synchronized(told) { told.clear() }
}
