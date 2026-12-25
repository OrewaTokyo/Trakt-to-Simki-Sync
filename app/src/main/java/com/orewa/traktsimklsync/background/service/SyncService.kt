package com.orewa.traktsimklsync.background.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.orewa.traktsimklsync.background.notify.Notifier
import com.orewa.traktsimklsync.background.surface.SyncWidget
import com.orewa.traktsimklsync.core.engine.SyncEngine
import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.report.diag.Diag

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

        /** [mode] is "sync", "repair", "letterboxd" or "cloudbackup". [source] is the label shown in the Discord report. */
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
    private var runMode = "sync"
    private var runSource = "Manual"
    private var previewRun = false

    /** This service instance is running a job right now. */
    private var owning = false
    private val listener: () -> Unit = { updateNotification(false) }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Android 15+: a dataSync foreground service may run 6 hours in 24. When that is used up Android calls this and the
     * service has a few seconds to stop (otherwise the app is killed). Progress is saved after every batch.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Diag.line("service", "onTimeout: the 6-hour foreground limit was reached")
        SyncEngine.cancel()
        stopSelf()
    }

    private fun goForeground() {
        val first = Notifier.progress(this, "Starting...", SyncEngine.progressDone, SyncEngine.progressTotal)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, first)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && intent.action == ACTION_STOP) {
            SyncEngine.cancel()
            if (!SyncEngine.running) stopSelf()
            return START_NOT_STICKY
        }
        Store.init(this)
        Diag.init(this)
        Diag.line("service", "onStartCommand owning=$owning")
        Notifier.ensureChannels(this)
        try {
            goForeground()
        } catch (e: Exception) {
            // Android 15+: when the 6 hours a day for syncs are used up, Android refuses a new foreground service.
            Diag.line("service", "could not start in the foreground: $e")
            Notifier.result(
                this, "Sync could not start",
                "Android allows background syncs 6 hours a day and that is used up. Open the app and tap Sync now.",
                problem = true
            )
            stopSelf()
            return START_NOT_STICKY
        }
        if (owning) {
            // A second start while this service is already syncing: leave the running sync alone.
            return START_NOT_STICKY
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val w = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "traktsimkl:sync")
        w.setReferenceCounted(false)
        w.acquire(2L * 60L * 60L * 1000L)
        releaseWake()
        wake = w

        previewRun = intent?.getBooleanExtra(EXTRA_PREVIEW, false) ?: false
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: "sync"
        val source = intent?.getStringExtra(EXTRA_SOURCE) ?: "Manual"
        SyncEngine.addListener(listener)
        SyncWidget.refreshAll(this)
        owning = true
        runMode = mode
        runSource = source
        val started = if (mode == "repair") {
            SyncEngine.startRepair { r -> finish(r) }
        } else if (mode == "letterboxd") {
            SyncEngine.startLetterboxd { r -> finish(r) }
        } else if (mode == "cloudbackup") {
            SyncEngine.startCloudBackup { r -> finish(r) }
        } else if (mode == "ratings" || mode == "watchlist") {
            SyncEngine.startLibrary(mode) { r -> finish(r) }
        } else {
            SyncEngine.start(previewRun, source) { r -> finish(r) }
        }
        if (!started) {
            // Another sync is already running (for example the daily auto-sync). Nothing to do here.
            owning = false
            cleanup()
        }
        return START_NOT_STICKY
    }

    private fun releaseWake() {
        val w = wake
        if (w != null && w.isHeld) w.release()
        wake = null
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
        owning = false
        cleanup()
        if (!previewRun) {
            val okTitle: String
            val badTitle: String
            if (runMode == "letterboxd") {
                okTitle = "Letterboxd file ready"
                badTitle = "Letterboxd file failed"
            } else if (runMode == "cloudbackup") {
                okTitle = "Anime backup ready"
                badTitle = "Anime backup did not finish"
            } else if (runMode == "ratings" || runMode == "watchlist") {
                okTitle = (if (runMode == "ratings") "Ratings" else "Watchlist") + " sent"
                badTitle = (if (runMode == "ratings") "Ratings" else "Watchlist") + " did not finish"
            } else {
                okTitle = "Sync finished"
                badTitle = "Sync did not finish"
            }
            val quiet = Store.autoQuietNoChange && runSource == "Auto-sync" && runMode == "sync" && r.ok && r.movies + r.episodes == 0
            if (r.ok) {
                if (!quiet) Notifier.result(this, okTitle, r.message)
            } else if (!r.stopped) {
                Notifier.result(this, badTitle, r.message, problem = true)
            }
        }
    }

    private fun cleanup() {
        SyncEngine.removeListener(listener)
        SyncWidget.refreshAll(this)
        releaseWake()
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        Diag.line("service", "onDestroy")
        SyncEngine.removeListener(listener)
        releaseWake()
        super.onDestroy()
    }
}
