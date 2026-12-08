package com.orewa.traktsimklsync.background.job

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.orewa.traktsimklsync.background.notify.Notifier
import com.orewa.traktsimklsync.background.surface.SyncWidget
import com.orewa.traktsimklsync.core.engine.SyncEngine
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.report.diag.Diag

/**
 * The daily job. It only runs an incremental sync (after your first full sync has finished): one cheap
 * Trakt check, and Simkl is only contacted when Trakt has new plays. Every Simkl account that finished its
 * first sync is updated; an account added later waits for its first manual sync.
 */
class AutoSyncJob : JobService() {
    private val main = Handler(Looper.getMainLooper())

    override fun onStartJob(params: JobParameters): Boolean {
        Store.init(this)
        Diag.init(this)
        val ready = Store.autoSync &&
            Store.traktConnected &&
            SimklAccounts.usable().any { it.traktCursor.isNotEmpty() }
        Diag.line("job", "onStartJob ready=$ready syncRunning=${SyncEngine.running}")
        if (!ready || SyncEngine.running) return false
        val started = SyncEngine.start(false, "Auto-sync") { r ->
            if (!r.ok && !r.stopped) {
                Notifier.result(this, "Auto-sync did not finish", r.message, problem = true)
            } else if (r.ok && r.movies + r.episodes > 0) {
                Notifier.result(this, "Auto-sync", r.message)
            }
            SyncWidget.refreshAll(this)
            // Posted to the main thread so it can never run before onStartJob has returned.
            // Retry soon only for temporary problems such as no internet.
            main.post { jobFinished(params, !r.ok && r.transient) }
        }
        return started
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val why = if (Build.VERSION.SDK_INT >= 31) params.stopReason else -1
        Diag.line("job", "onStopJob stopReason=$why")
        SyncEngine.cancel()
        return true
    }
}
