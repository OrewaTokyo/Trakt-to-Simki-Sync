package com.orewa.traktsimklsync.background.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.orewa.traktsimklsync.R
import com.orewa.traktsimklsync.background.service.SyncService
import com.orewa.traktsimklsync.ui.MainActivity

/** Notifications for the background sync (progress with a Stop button) and for results. */
object Notifier {
    const val CH_SYNC = "sync_progress"
    const val CH_RESULT = "sync_result"

    /** Failures get their own, louder channel so a broken daily sync is not missed. */
    const val CH_ALERT = "sync_alert"
    private const val RESULT_ID = 42

    fun ensureChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_SYNC, "Sync progress", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_RESULT, "Sync results", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Sync problems", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    private fun builder(ctx: Context, channel: String): Notification.Builder {
        return if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channel) else Notification.Builder(ctx)
    }

    private fun openApp(ctx: Context): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
        return PendingIntent.getActivity(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun progress(ctx: Context, text: String, done: Int, total: Int): Notification {
        val stop = Intent(ctx, SyncService::class.java)
        stop.action = SyncService.ACTION_STOP
        val stopPi = PendingIntent.getService(ctx, 1, stop, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = builder(ctx, CH_SYNC)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle("Syncing Trakt to Simkl")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(ctx))
            .addAction(R.drawable.ic_stat_sync, "Stop", stopPi)
        if (total > 0) {
            b.setProgress(total, done, false)
        } else {
            b.setProgress(0, 0, true)
        }
        return b.build()
    }

    /** A separate alert; [url] opens in the browser when tapped, otherwise the app opens. */
    fun note(ctx: Context, id: Int, title: String, text: String, url: String?) {
        try {
            ensureChannels(ctx)
            val tap = if (url == null) openApp(ctx) else PendingIntent.getActivity(
                ctx, id, Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = builder(ctx, CH_ALERT)
                .setSmallIcon(R.drawable.ic_stat_sync)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(tap)
                .build()
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(id, n)
        } catch (e: Exception) {
        }
    }

    fun result(ctx: Context, title: String, text: String, problem: Boolean = false) {
        try {
            ensureChannels(ctx)
            val n = builder(ctx, if (problem) CH_ALERT else CH_RESULT)
                .setSmallIcon(R.drawable.ic_stat_sync)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp(ctx))
                .build()
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(RESULT_ID, n)
        } catch (e: Exception) {
            // Notifications are a convenience; never let them break a sync.
        }
    }
}
