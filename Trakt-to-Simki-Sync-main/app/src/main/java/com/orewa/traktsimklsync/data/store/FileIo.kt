package com.orewa.traktsimklsync.data.store

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Safe file helpers. A file is replaced by writing a temp file, flushing it to disk and renaming it over the
 * old one, so a crash or kill in the middle can never leave a half-written or empty state file.
 */
object FileIo {
    private fun tmpOf(f: File): File = File(f.parentFile, f.name + ".tmp")

    @Throws(IOException::class)
    fun writeAtomic(f: File, text: String) {
        val tmp = tmpOf(f)
        FileOutputStream(tmp).use {
            it.write(text.toByteArray(Charsets.UTF_8))
            it.flush()
            it.fd.sync()
        }
        if (!tmp.renameTo(f)) {
            f.delete()
            if (!tmp.renameTo(f)) throw IOException("Could not replace ${f.name}")
        }
    }

    /** Like [writeAtomic] but never throws; false when the write failed. */
    fun tryWrite(f: File, text: String): Boolean {
        return try {
            writeAtomic(f, text)
            true
        } catch (e: Exception) {
            false
        }
    }

    @Throws(IOException::class)
    fun appendLines(f: File, lines: List<String>) {
        if (lines.isEmpty()) return
        val sb = StringBuilder()
        for (l in lines) sb.append(l).append('\n')
        FileOutputStream(f, true).use {
            it.write(sb.toString().toByteArray(Charsets.UTF_8))
            it.flush()
            it.fd.sync()
        }
    }

    /** Lines of the file; empty when it does not exist. Recovers a finished temp file left by an interrupted replace. */
    fun readLines(f: File): List<String> {
        try {
            if (!f.exists()) {
                val tmp = tmpOf(f)
                if (tmp.exists()) tmp.renameTo(f)
            }
            return if (f.exists()) f.readLines() else emptyList()
        } catch (e: Exception) {
            return emptyList()
        }
    }

    fun readText(f: File): String {
        return try {
            if (f.exists()) f.readText() else ""
        } catch (e: Exception) {
            ""
        }
    }
}
