package com.orewa.traktsimklsync.data.store

import android.content.Context
import java.io.File

/**
 * Files shared by every account: the request counters (Usage), the run history (RunLog) and the log of the
 * last run (last_log.txt). The sync memory of each Simkl account is NOT here: see data/accounts/AccountFiles.
 */
object StateFiles {
    private lateinit var dir: File

    fun init(ctx: Context) {
        dir = ctx.applicationContext.filesDir
        Usage.init(dir)
        RunLog.init(dir)
    }

    private fun f(name: String): File = File(dir, name)

    // ---- log of the last run ----
    fun saveLastLog(text: String) {
        FileIo.tryWrite(f("last_log.txt"), text)
    }

    fun loadLastLog(): String = FileIo.readText(f("last_log.txt"))
}
