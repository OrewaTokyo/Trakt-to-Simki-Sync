package com.orewa.traktsimklsync.background.surface

import com.orewa.traktsimklsync.R
import com.orewa.traktsimklsync.background.service.SyncService
import com.orewa.traktsimklsync.core.engine.SyncEngine
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.ui.MainActivity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews

/** Home-screen widget: last sync status and a Sync now / Stop button. */
class SyncWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        Store.init(context)
        val views = build(context)
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, views)
        }
    }

    companion object {
        /** Redraws every placed widget. Safe to call from anywhere; does nothing if none is placed. */
        fun refreshAll(ctx: Context) {
            try {
                val mgr = AppWidgetManager.getInstance(ctx)
                val ids = mgr.getAppWidgetIds(ComponentName(ctx, SyncWidget::class.java))
                if (ids.isEmpty()) return
                Store.init(ctx)
                val views = build(ctx)
                for (id in ids) {
                    mgr.updateAppWidget(id, views)
                }
            } catch (e: Exception) {
                // a widget must never break a sync
            }
        }

        private fun flags(): Int = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        private fun build(ctx: Context): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_sync)
            val ready = Store.traktConnected && SimklAccounts.anyConnected()
            val running = SyncEngine.running

            val status = if (!ready) {
                "Connect your accounts in the app."
            } else if (running) {
                val l = SyncEngine.lastLine()
                if (l.isEmpty()) "Working..." else l
            } else if (Store.lastSync.isEmpty()) {
                "Not synced yet."
            } else {
                "Last sync " + Store.lastSync + "\n" + Store.lastMovies + " movies, " + Store.lastEpisodes + " episodes added"
            }
            v.setTextViewText(R.id.widget_status, status)
            v.setTextViewText(R.id.widget_sync, if (running) "Stop" else if (ready) "Sync now" else "Open app")

            val openApp = PendingIntent.getActivity(ctx, 10, Intent(ctx, MainActivity::class.java), flags())
            v.setOnClickPendingIntent(R.id.widget_root, openApp)

            val action: PendingIntent
            if (running) {
                val stop = Intent(ctx, SyncService::class.java)
                stop.action = SyncService.ACTION_STOP
                action = PendingIntent.getService(ctx, 11, stop, flags())
            } else if (ready) {
                val start = Intent(ctx, SyncService::class.java)
                start.action = SyncService.ACTION_START
                start.putExtra(SyncService.EXTRA_PREVIEW, false)
                start.putExtra(SyncService.EXTRA_MODE, "sync")
                start.putExtra(SyncService.EXTRA_SOURCE, "Widget")
                action = if (Build.VERSION.SDK_INT >= 26) {
                    PendingIntent.getForegroundService(ctx, 12, start, flags())
                } else {
                    PendingIntent.getService(ctx, 12, start, flags())
                }
            } else {
                action = openApp
            }
            v.setOnClickPendingIntent(R.id.widget_sync, action)
            return v
        }
    }
}
