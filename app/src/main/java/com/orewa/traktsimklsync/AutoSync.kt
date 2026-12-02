package com.orewa.traktsimklsync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build

/** Schedules the "about once a day" background sync (a framework job, no extra libraries). */
object AutoSync {
    const val JOB_ID = 7100

    /** [reschedule] replaces an existing job (needed when an option such as Wi-Fi only changes). */
    fun apply(ctx: Context, reschedule: Boolean = false) {
        try {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if (Store.autoSync) {
                if (reschedule || js.getPendingJob(JOB_ID) == null) {
                    val net = if (Store.autoWifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
                    val info = JobInfo.Builder(JOB_ID, ComponentName(ctx, AutoSyncJob::class.java))
                        .setRequiredNetworkType(net)
                        .setPeriodic(24L * 60L * 60L * 1000L)
                        .setPersisted(true)
                        .build()
                    js.schedule(info)
                }
            } else {
                js.cancel(JOB_ID)
            }
        } catch (e: Exception) {
            // Scheduling is best-effort; the manual Sync button always works.
        }
    }
}

/**
 * The daily job. It only runs an incremental sync (after your first full sync has finished): one cheap
 * Trakt check, and Simkl is only contacted when Trakt has new plays.
 */
class AutoSyncJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Store.init(this)
        Diag.init(this)
        val ready = Store.autoSync &&
            Store.traktAccess.isNotEmpty() &&
            Store.simklAccess.isNotEmpty() &&
            Store.traktCursor.isNotEmpty()
        Diag.line("job", "onStartJob ready=$ready syncRunning=${SyncEngine.running}")
        if (!ready || SyncEngine.running) return false
        val started = SyncEngine.start(false, "Auto-sync") { r ->
            if (!r.ok) {
                Notifier.result(this, "Auto-sync did not finish", r.message)
            } else if (r.movies + r.episodes > 0) {
                Notifier.result(this, "Auto-sync", r.message)
            }
            SyncWidget.refreshAll(this)
            // Retry soon only for temporary problems such as no internet.
            jobFinished(params, !r.ok && r.transient)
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
