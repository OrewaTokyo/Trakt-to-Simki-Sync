package com.orewa.traktsimklsync.data.export

import android.content.Context
import com.orewa.traktsimklsync.core.letterboxd.LetterboxdFile
import com.orewa.traktsimklsync.data.store.FileIo
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The last Letterboxd import file made by the app, kept in files/letterboxd/ until you save it somewhere:
 * part-1.csv, part-2.csv... (more than one only for a very big history) and info.txt (what is in them).
 */
object LetterboxdExport {
    private lateinit var dir: File

    fun init(ctx: Context) {
        dir = File(ctx.applicationContext.filesDir, "letterboxd")
        dir.mkdirs()
    }

    private fun part(i: Int) = File(dir, "part-$i.csv")
    private fun info() = File(dir, "info.txt")

    /** Replaces the previous export. Each file is written atomically (see FileIo). */
    fun save(f: LetterboxdFile, summary: String): Boolean {
        clear()
        for ((i, text) in f.parts.withIndex()) {
            if (!FileIo.tryWrite(part(i + 1), text)) return false
        }
        return FileIo.tryWrite(info(), summary)
    }

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    fun partCount(): Int {
        var n = 0
        while (part(n + 1).exists()) n++
        return n
    }

    fun exists(): Boolean = partCount() > 0

    fun summary(): String = FileIo.readText(info())

    /** One CSV when it fits Letterboxd's 1 MB limit; otherwise a .zip with the complete files to upload one by one. */
    fun isZip(): Boolean = partCount() > 1

    fun mime(): String = if (isZip()) "application/zip" else "text/csv"

    fun fileName(stamp: String): String =
        if (isZip()) "letterboxd-import-$stamp.zip" else "letterboxd-import-$stamp.csv"

    fun bytes(): ByteArray {
        val n = partCount()
        if (n == 0) return ByteArray(0)
        if (n == 1) return part(1).readBytes()
        val bos = ByteArrayOutputStream()
        val zos = ZipOutputStream(bos)
        for (i in 1..n) {
            zos.putNextEntry(ZipEntry("letterboxd-import-part-$i-of-$n.csv"))
            zos.write(part(i).readBytes())
            zos.closeEntry()
        }
        zos.close()
        return bos.toByteArray()
    }
}
