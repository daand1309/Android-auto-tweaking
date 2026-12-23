package com.daand.drivemusic.drive

import android.content.Context
import android.os.SystemClock
import com.daand.drivemusic.Prefs
import com.daand.drivemusic.roads.Trace
import java.io.File

/**
 * Records a drive's GPS fixes and the heading/speed the road was drawn with, so the road pipeline can be replayed on what
 * the phone and car really did (owner, 19 Dec 2026). Positions are kept - the owner switched it on, it is off
 * by default - in the app's private folder only (no backup), never logged, shared only when the owner taps Share and
 * then without the first and last [Trace.TRIM_M]. The last [KEEP] drives are kept, each at most [MAX_BYTES].
 */
object TraceRecorder {
    private const val KEEP = 3
    private const val MAX_BYTES = 600_000
    private const val MOTION_EVERY_MS = 250L

    private var out: java.io.Writer? = null
    private var file: File? = null
    private var from: Trace.Fix? = null
    /** Got far enough from its start to leave something once the ends are cut. */
    private var went = false
    private var bytes = 0
    private var t0 = 0L
    private var lastMotionAt = 0L

    private fun dir(ctx: Context) = File(ctx.filesDir, "traces")

    /** A new file, if the owner has the setting on (the previous drive's is closed). */
    @Synchronized fun begin(ctx: Context) {
        end()
        if (!Prefs(ctx).recordTraces) return
        val d = dir(ctx).apply { mkdirs() }
        val f = File(d, "trace-${System.currentTimeMillis()}.txt")
        val w = runCatching { f.bufferedWriter() }.getOrNull() ?: return
        file = f; from = null; went = false
        w.write(Trace.HEADER + "\n"); w.flush()
        out = w; bytes = Trace.HEADER.length + 1; t0 = SystemClock.elapsedRealtime(); lastMotionAt = 0L
    }

    /** A look at Drive Mode while parked is not a drive: gone again, so it can't push out a real one. */
    @Synchronized fun end() {
        runCatching { out?.close() }; out = null
        val f = file ?: return
        file = null
        if (!went) f.delete()
        f.parentFile?.listFiles()?.sortedBy { it.name }?.dropLast(KEEP)?.forEach { it.delete() }
    }

    @Synchronized fun fix(lat: Double, lon: Double, accM: Float, speedMs: Float, bearing: Float?, heading: Double?, hint: Int, turning: Int) {
        val f = Trace.Fix(SystemClock.elapsedRealtime() - t0, lat, lon, accM, speedMs, bearing, heading, hint, turning)
        write(Trace(listOf(f), emptyList()).toText().substringAfter('\n'))
        val a = from ?: f.also { from = it }
        if (!went) went = FloatArray(1).also { android.location.Location.distanceBetween(a.lat, a.lon, lat, lon, it) }[0] > 2 * Trace.TRIM_M
    }

    /** What the picture is drawn with, asked for every frame: written [MOTION_EVERY_MS] apart. */
    @Synchronized fun motion(headingDeg: Double, kmh: Int) {
        if (out == null) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastMotionAt < MOTION_EVERY_MS) return
        lastMotionAt = now
        write(Trace(emptyList(), listOf(Trace.Motion(now - t0, headingDeg, kmh))).toText().substringAfter('\n'))
    }

    private fun write(s: String) {
        val w = out ?: return
        if (bytes + s.length > MAX_BYTES) { end(); return }   // a very long drive: the start of it is kept
        runCatching { w.write(s); w.flush(); bytes += s.length }.onFailure { end() }
    }

    fun files(ctx: Context): List<File> = dir(ctx).listFiles()?.filter { it.length() > 0 }?.sortedBy { it.name }.orEmpty()

    @Synchronized fun clear(ctx: Context) { end(); dir(ctx).listFiles()?.forEach { it.delete() } }

    /**
     * The newest drive that has anything left after cutting its ends, written to the share folder: null if there is none.
     * Off the main thread (reads the file).
     */
    fun exportLast(ctx: Context): File? {
        end()
        for (f in files(ctx).asReversed()) {
            val t = Trace.parse(f.readText())?.trimmed() ?: continue
            val dst = File(File(ctx.cacheDir, "shared").apply { mkdirs() }, "bijrijder-gps-trace.txt")
            dst.writeText(t.toText())
            return dst
        }
        return null
    }
}
