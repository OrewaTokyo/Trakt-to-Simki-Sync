package com.orewa.traktsimklsync

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Runs a real sync as a foreground service, so it keeps going when you leave the app or switch the
 * screen off. Shows a progress notification with a Stop button.
 */
class SyncService : Service() {
    companion object {
        const val ACTION_START = "com.orewa.traktsimklsync.START"
        const val ACTION_STOP = "com.orewa.traktsimklsync.STOP"
        const val EXTRA_PREVIEW = "preview"
        const val EXTRA_MODE = "mode"
        const val EXTRA_SOURCE = "source"
        private const val NOTIF_ID = 41

        /** [mode] is "sync" or "repair". [source] is the label shown in the Discord report. */
        fun start(ctx: Context, preview: Boolean, mode: String = "sync", source: String = "Manual") {
            val i = Intent(ctx, SyncService::class.java)
            i.action = ACTION_START
            i.putExtra(EXTRA_PREVIEW, preview)
            i.putExtra(EXTRA_MODE, mode)
            i.putExtra(EXTRA_SOURCE, source)
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i)
            } else {
                ctx.startService(i)
            }
        }
    }

    private var wake: PowerManager.WakeLock? = null
    private var lastNotifyMs = 0L
    private var previewRun = false
    private val listener: () -> Unit = { updateNotification(false) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && intent.action == ACTION_STOP) {
            SyncEngine.cancel()
            if (!SyncEngine.running) stopSelf()
            return START_NOT_STICKY
        }
        Store.init(this)
        Diag.init(this)
        Diag.line("service", "onStartCommand")
        Notifier.ensureChannels(this)
        val first = Notifier.progress(this, "Starting...", 0, 0)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, first)
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val w = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "traktsimkl:sync")
        w.setReferenceCounted(false)
        w.acquire(30L * 60L * 1000L)
        wake = w

        previewRun = intent?.getBooleanExtra(EXTRA_PREVIEW, false) ?: false
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: "sync"
        val source = intent?.getStringExtra(EXTRA_SOURCE) ?: "Manual"
        SyncEngine.addListener(listener)
        SyncWidget.refreshAll(this)
        val started = if (mode == "repair") {
            SyncEngine.startRepair { r -> finish(r) }
        } else {
            SyncEngine.start(previewRun, source) { r -> finish(r) }
        }
        if (!started) {
            // Another sync is already running (for example the daily auto-sync). Nothing to do here.
            cleanup()
        }
        return START_NOT_STICKY
    }

    private fun updateNotification(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifyMs < 1000L) return
        lastNotifyMs = now
        try {
            val n = Notifier.progress(this, SyncEngine.lastLine(), SyncEngine.progressDone, SyncEngine.progressTotal)
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, n)
            SyncWidget.refreshAll(this)
        } catch (e: Exception) {
            // ignore
        }
    }

    private fun finish(r: SyncResult) {
        Diag.line("service", "finish ok=${r.ok}")
        cleanup()
        if (!previewRun) {
            if (r.ok) {
                Notifier.result(this, "Sync finished", r.message)
            } else {
                Notifier.result(this, "Sync did not finish", r.message)
            }
        }
    }

    private fun cleanup() {
        SyncEngine.removeListener(listener)
        SyncWidget.refreshAll(this)
        val w = wake
        if (w != null && w.isHeld) w.release()
        wake = null
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        Diag.line("service", "onDestroy")
        SyncEngine.removeListener(listener)
        val w = wake
        if (w != null && w.isHeld) w.release()
        super.onDestroy()
    }
}
