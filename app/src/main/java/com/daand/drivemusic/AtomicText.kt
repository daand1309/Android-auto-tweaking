package com.daand.drivemusic

import android.util.AtomicFile
import java.io.File

/** Stored text files: a crash or flat battery mid-write leaves the old file (or its backup), never half a file. */
object AtomicText {
    fun write(f: File, text: String) {
        val a = AtomicFile(f)
        val out = a.startWrite()
        try { out.write(text.toByteArray()); a.finishWrite(out) } catch (e: Throwable) { a.failWrite(out); throw e }
    }

    /** Same file name and content as before; also recovers the backup a killed write left behind. */
    fun read(f: File): String = AtomicFile(f).readFully().toString(Charsets.UTF_8)
}
