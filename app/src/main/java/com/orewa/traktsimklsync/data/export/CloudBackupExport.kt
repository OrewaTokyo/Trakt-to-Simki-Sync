package com.orewa.traktsimklsync.data.export

import android.content.Context
import com.orewa.traktsimklsync.data.store.FileIo
import java.io.File

/**
 * The last anime backup made by the app, kept in files/animebackup/ until you save it somewhere (Google Drive, the
 * phone, ...): backup.zip (every list as a JSON file inside) and info.txt (what is in it). Files named part-* are
 * the one being written right now and are deleted as soon as they are inside the zip.
 */
object CloudBackupExport {
    private lateinit var dir: File

    fun init(ctx: Context) {
        dir = File(ctx.applicationContext.filesDir, "animebackup")
        dir.mkdirs()
    }

    /** A list being written, before it goes into the zip. */
    fun part(name: String): File {
        dir.mkdirs()
        return File(dir, "part-$name")
    }

    /** The zip while it is being built. It replaces [zip] only when the backup worked. */
    fun tmpZip(): File {
        dir.mkdirs()
        return File(dir, "backup.zip.tmp")
    }

    fun zip(): File = File(dir, "backup.zip")

    private fun info() = File(dir, "info.txt")

    fun clearParts() {
        dir.listFiles()?.forEach { if (it.name.startsWith("part-")) it.delete() }
    }

    /** Puts the finished zip in place (replacing the previous backup) and writes what is in it. */
    fun commit(summary: String): Boolean {
        val tmp = tmpZip()
        zip().delete()
        if (!tmp.renameTo(zip())) return false
        return FileIo.tryWrite(info(), summary)
    }

    fun exists(): Boolean = zip().exists() && zip().length() > 0L

    fun summary(): String = FileIo.readText(info())

    fun sizeBytes(): Long = zip().length()

    fun mime(): String = "application/zip"

    fun fileName(stamp: String): String = "anime-backup-$stamp.zip"
}
