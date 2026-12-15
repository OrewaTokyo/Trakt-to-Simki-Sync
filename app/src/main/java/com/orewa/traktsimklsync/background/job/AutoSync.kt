package com.orewa.traktsimklsync.background.job

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import com.orewa.traktsimklsync.data.store.Store

/** Schedules the background sync (every 6, 12 or 24 hours; a framework job, no extra libraries). */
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
                        .setPeriodic(Store.autoIntervalHours * 60L * 60L * 1000L)
                        .setRequiresCharging(Store.autoCharging)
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
