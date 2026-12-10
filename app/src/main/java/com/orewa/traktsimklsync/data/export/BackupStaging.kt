package com.orewa.traktsimklsync.data.export

import android.content.Context
import java.io.File

/**
 * Where Cloud backup writes each file before uploading it (the app's cache folder). A file is deleted right after its
 * upload, and the folder is emptied at the start and the end of every backup, so nothing is left on the phone.
 */
object BackupStaging {
    private lateinit var dir: File

    fun init(ctx: Context) {
        dir = File(ctx.applicationContext.cacheDir, "cloudbackup")
        dir.mkdirs()
    }

    fun file(name: String): File {
        dir.mkdirs()
        return File(dir, name)
    }

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }
}
