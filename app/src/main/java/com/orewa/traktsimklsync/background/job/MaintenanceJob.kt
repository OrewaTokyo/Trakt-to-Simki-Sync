package com.orewa.traktsimklsync.background.job

import com.orewa.traktsimklsync.core.engine.Reports
import java.util.TimeZone
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.orewa.traktsimklsync.background.notify.Notifier
import com.orewa.traktsimklsync.core.engine.SyncEngine
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.backup.Backup
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.GitHub
import com.orewa.traktsimklsync.net.http.SyncError
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.net.trakt.Trakt
import com.orewa.traktsimklsync.report.diag.Diag
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Once a day: automatic backup, a login health check and a look for a newer build. */
class MaintenanceJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Store.init(this)
        Diag.init(this)
        val ctx = applicationContext
        Thread {
            for (task in listOf({ Maintenance.autoBackup(ctx, false) }, { Maintenance.checkLogins(ctx) }, { Maintenance.checkUpdate(ctx) }, { Maintenance.checkEpisodes(ctx) })) {
                try {
                    task()
                } catch (e: Exception) {
                    Diag.error("maintenance", e)
                }
            }
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    companion object {
        private const val JOB_ID = 7200

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if (js.getPendingJob(JOB_ID) != null) return
            js.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(ctx, MaintenanceJob::class.java))
                    .setPeriodic(24L * 60L * 60L * 1000L)
                    .setPersisted(true)
                    .build()
            )
        }
    }
}

object Maintenance {
    private const val PREFIX = "trakt-simkl-auto-"
    private const val KEEP = 5

    /** Writes a backup into the chosen folder when one is due (or [force]). Returns a line for the person. */
    fun autoBackup(ctx: Context, force: Boolean): String {
        val folder = Store.backupFolder
        if (folder.isEmpty()) return "Choose a backup folder first."
        val days = Store.backupEveryDays
        val now = System.currentTimeMillis() / 1000L
        if (!force && (days == 0 || now - Store.lastAutoBackup < days * 86400L - 3600L)) return "Not due yet."
        if (SyncEngine.running) return "A job is running; try again when it has finished."
        return try {
            val tree = Uri.parse(folder)
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val dir = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
            val name = PREFIX + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".json"
            val cr = ctx.contentResolver
            val data = Backup.export().toByteArray(Charsets.UTF_8)
            val doc = DocumentsContract.createDocument(cr, dir, "application/json", name)
                ?: throw IllegalStateException("could not create the file")
            (cr.openOutputStream(doc) ?: throw IllegalStateException("could not open the file")).use { it.write(data) }
            Store.lastAutoBackup = now
            prune(ctx, tree, rootId)
            "Backup saved: $name"
        } catch (e: Exception) {
            val m = "Automatic backup failed: ${e.message ?: e}. Choose the folder again in Settings."
            if (!force) Notifier.note(ctx, 43, "Backup failed", m, null)
            m
        }
    }

    /** Keeps the newest few automatic backups; only files this app named are ever deleted. */
    private fun prune(ctx: Context, tree: Uri, rootId: String) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId)
        val found = ArrayList<Pair<String, String>>()
        ctx.contentResolver.query(children, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                if (name.startsWith(PREFIX)) found.add(Pair(name, c.getString(1)))
            }
        }
        for ((_, id) in found.sortedByDescending { it.first }.drop(KEEP)) {
            DocumentsContract.deleteDocument(ctx.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, id))
        }
    }

    /** Tries each login while auto-sync is on, so a revoked one is reported before a sync quietly fails. */
    fun checkLogins(ctx: Context) {
        if (!Store.loginWarnings || !Store.autoSync || SyncEngine.running) return
        val problems = ArrayList<String>()
        fun attempt(name: String, block: () -> Unit) {
            try {
                block()
            } catch (e: SyncError) {
                if (!e.transient) problems.add("$name: ${e.message}")
            }
        }
        if (Store.traktConnected) attempt("Trakt") { Trakt.accountName() }
        for (acc in SimklAccounts.all()) {
            if (!acc.connected) continue
            // A rejected token answers with no account; a forced renewal then tells whether the login is dead.
            attempt(acc.label) { if (Simkl.accountInfo(acc) == null) Simkl.ensureToken(acc, true) }
        }
        if (problems.isNotEmpty()) {
            Notifier.note(ctx, 44, "Sign in again: auto-sync will fail", problems.joinToString("\n"), null)
        }
    }

    /** One notification a day listing the episodes of your shows that air today. */
    fun checkEpisodes(ctx: Context) {
        if (!Store.episodeAlerts || !Store.traktConnected || SyncEngine.running) return
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val today = fmt.format(Date())
        if (Store.lastEpisodeAlert == today) return
        // Trakt's dates are UTC, so ask from yesterday and keep what falls on today here.
        val from = fmt.format(Date(System.currentTimeMillis() - 86400000L))
        val list = Reports.airingOn(Trakt.calendar(from, 3), TimeZone.getDefault(), today)
        Store.lastEpisodeAlert = today
        if (list.isNotEmpty()) Notifier.note(ctx, 46, "New today: ${list.size} episode(s)", list.joinToString("\n"), null)
    }

    fun currentBuild(ctx: Context): Int {
        @Suppress("DEPRECATION")
        return ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode
    }

    fun checkUpdate(ctx: Context) {
        if (!Store.updateCheck) return
        val r = GitHub.latest() ?: return
        if (r.build > currentBuild(ctx) && r.build.toLong() != Store.notifiedBuild) {
            Store.notifiedBuild = r.build.toLong()
            Notifier.note(ctx, 45, "New version available", "Build ${r.build} is out. Tap to open it on GitHub.", r.url)
        }
    }
}
