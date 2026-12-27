package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.core.util.nowStamp
import com.orewa.traktsimklsync.data.store.AccountRun
import com.orewa.traktsimklsync.data.store.RunLog
import com.orewa.traktsimklsync.data.store.RunRecord
import com.orewa.traktsimklsync.data.store.StateFiles
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.data.store.Usage
import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.http.Guard
import com.orewa.traktsimklsync.net.http.StopRequested
import com.orewa.traktsimklsync.net.http.SyncError
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.report.diag.Diag
import com.orewa.traktsimklsync.report.discord.Discord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Runs one job at a time (sync, preview, verify, repair) on a worker thread and keeps the live log.
 * The jobs themselves are in SyncRun and VerifyRun.
 */
object SyncEngine {
    private val lock = Any()
    private val lines = ArrayList<String>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** Goes up with every log line; the screen redraws only when it changed. */
    @Volatile
    var logVersion: Int = 0
        private set

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    private var cancelRequested: Boolean = false

    /** "sync", "preview", "verify", "repair", "letterboxd" or "cloudbackup" while something is running. */
    @Volatile
    var runKind: String = ""
        private set

    @Volatile
    var progressDone: Int = 0

    @Volatile
    var progressTotal: Int = 0

    /** Filled by a preview: what a sync would send now. */
    @Volatile
    var review: List<ReviewRow> = emptyList()

    /** Filled by a scan: items deleted on Trakt that are still on Simkl. */
    @Volatile
    var pendingRemovals: List<RemovalPlan> = emptyList()

    /** Plays to leave out of the next manual sync only. */
    @Volatile
    var skipIds: Set<Long> = emptySet()

    internal fun takeSkip(notForThisRun: Boolean): Set<Long> {
        if (notForThisRun) return emptySet()
        val s = skipIds
        skipIds = emptySet()
        return s
    }

    /** Title keys the next repair is limited to; empty = every gap. */
    @Volatile
    var repairOnly: Set<String> = emptySet()

    internal fun takeRepairOnly(): Set<String> {
        val s = repairOnly
        repairOnly = emptySet()
        return s
    }

    @Volatile
    private var removeJob: Pair<List<RemovalPlan>, Boolean> = Pair(emptyList(), false)

    fun startScan(onDone: ((SyncResult) -> Unit)? = null): Boolean = launch("scan", "Scan", onDone)

    fun startRemove(plans: List<RemovalPlan>, undo: Boolean, onDone: ((SyncResult) -> Unit)? = null): Boolean {
        if (running) return false
        removeJob = Pair(plans, undo)
        return launch("remove", if (undo) "Undo" else "Removals", onDone)
    }

    fun addListener(l: () -> Unit) {
        if (!listeners.contains(l)) listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun notifyChange() {
        for (l in listeners) l()
    }

    /** The Simkl account the calling thread is working for: its log lines are tagged "[name]". */
    private val tag = ThreadLocal<String?>()

    /** Everything logged on this thread inside [block] gets the account [label] as a tag (null = no tag). */
    fun <T> withTag(label: String?, block: () -> T): T {
        val old = tag.get()
        tag.set(label)
        try {
            return block()
        } finally {
            tag.set(old)
        }
    }

    fun log(raw: String) {
        val label = tag.get()
        val msg = if (label != null && !raw.startsWith("[")) "[$label] $raw" else raw
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(lock) {
            lines.add("$t  $msg")
            if (lines.size > 450) lines.subList(0, lines.size - 400).clear()
            logVersion++
        }
        Diag.line("log", msg)
        notifyChange()
    }

    fun text(): String = synchronized(lock) { lines.joinToString("\n") }

    /** A copy of the live log lines (oldest first). */
    fun lines(): List<String> = synchronized(lock) { ArrayList(lines) }

    fun lastLine(): String = synchronized(lock) { if (lines.isEmpty()) "" else lines[lines.size - 1] }

    /** Asks the running job to stop now. Progress made so far is already saved. */
    fun cancel() {
        if (running && !cancelRequested) {
            cancelRequested = true
            log("Stopping...")
            Cancel.abort()
        }
    }

    /** Called between steps; throws when a stop was requested. */
    fun checkStop() {
        if (cancelRequested) throw StopRequested()
    }

    /** Sends the Discord report (if a webhook is set). Never throws; a failed report only adds a log line. */
    private fun reportToDiscord(source: String, r: SyncResult, startedMs: Long) {
        try {
            if (!Discord.configured()) return
            if (r.nothingNew && !Store.discordOnIdle) return
            val secs = (System.currentTimeMillis() - startedMs) / 1000L
            val embed = Discord.reportEmbed(source, r, secs, Guard.traktReads.get(), Simkl.posts.get())
            val err = Discord.post(embed)
            if (err == null) log("Discord report sent.") else log("Discord report failed: $err")
        } catch (e: Exception) {
            log("Discord report failed: " + (e.message ?: e.toString()))
        }
    }

    /** Adds the finished run to the dashboard history and saves the day's request counters. */
    private fun recordRun(kind: String, source: String, r: SyncResult, startedMs: Long) {
        try {
            val sent = kind == "sync" || kind == "repair"
            RunLog.append(
                RunRecord(
                    at = System.currentTimeMillis(), kind = kind, source = source, ok = r.ok, stopped = r.stopped,
                    message = r.message, movies = if (sent) r.movies else 0, episodes = if (sent) r.episodes else 0,
                    read = r.read, toSend = r.toSend, unmatched = r.unmatched.size, rescued = r.rescued.size,
                    traktReads = Guard.traktReads.get(), simklWrites = Simkl.posts.get(),
                    seconds = ((System.currentTimeMillis() - startedMs) / 1000L).toInt(), mode = Diag.mode,
                    accounts = if (sent) {
                        r.accounts.filter { it.id.isNotEmpty() }.map {
                            AccountRun(it.id, it.label, it.ok, it.movies, it.episodes, it.simkl, it.message)
                        }
                    } else {
                        emptyList()
                    }
                )
            )
            Usage.flush()
        } catch (e: Exception) {
            // the history is a convenience
        }
    }

    private fun reportBackup(r: SyncResult) {
        try {
            if (!Discord.configured()) return
            val text = if (r.detail.isEmpty()) r.message else r.message + "\n\n" + r.detail
            val err = Discord.post(Discord.textEmbed("Anime backup", text, r.ok))
            if (err == null) log("Discord report sent.") else log("Discord report failed: $err")
        } catch (e: Exception) {
            log("Discord report failed: " + (e.message ?: e.toString()))
        }
    }

    private fun reportVerify(r: SyncResult) {
        try {
            if (!Discord.configured() || r.detail.isEmpty()) return
            val good = r.ok && r.movies + r.episodes == 0
            val err = Discord.post(Discord.textEmbed("Verify: Trakt vs Simkl", r.detail, good))
            if (err == null) log("Discord report sent.") else log("Discord report failed: $err")
        } catch (e: Exception) {
            log("Discord report failed: " + (e.message ?: e.toString()))
        }
    }

    /**
     * False if something is already running. [source] ("Manual" / "Auto-sync") is shown in the Discord report.
     * [onDone] is called on the worker thread when it ends.
     */
    fun start(dryRun: Boolean, source: String = "Manual", onDone: ((SyncResult) -> Unit)? = null): Boolean =
        launch(if (dryRun) "preview" else "sync", source, onDone)

    /** Compares Trakt with every Simkl account. Changes nothing. */
    fun startVerify(onDone: ((SyncResult) -> Unit)? = null): Boolean = launch("verify", "Verify", onDone)

    /** Re-sends the titles Verify found gaps in, for each account that has some (reads the full Trakt history once). */
    fun startRepair(onDone: ((SyncResult) -> Unit)? = null): Boolean = launch("repair", "Repair", onDone)

    /** Makes the Letterboxd import file from the Trakt history. Reads Trakt only; Simkl is not used. */
    fun startLetterboxd(onDone: ((SyncResult) -> Unit)? = null): Boolean = launch("letterboxd", "Letterboxd", onDone)

    /** Makes the anime backup zip from AniList, MyAnimeList and Trakt data. Reads those services only; Simkl is not used. */
    /** Sends Trakt ratings ("ratings") or the watchlist ("watchlist") to every connected Simkl account. */
    fun startLibrary(kind: String, onDone: ((SyncResult) -> Unit)? = null): Boolean =
        launch(kind, if (kind == "ratings") "Ratings" else if (kind == "dropped") "Dropped" else "Watchlist", onDone)

    fun startCloudBackup(onDone: ((SyncResult) -> Unit)? = null): Boolean = launch("cloudbackup", "Anime backup", onDone)

    /** If the last sync/repair never finished (the app or Android stopped it), say so in the history and the log. */
    private fun noteInterruptedRun() {
        val prev = Store.interruptedRun
        if (prev.isEmpty()) return
        Store.interruptedRun = ""
        try {
            RunLog.append(
                RunRecord(
                    at = System.currentTimeMillis(), kind = prev, source = "Interrupted", ok = false, stopped = true,
                    message = "Interrupted: the app or Android ended it before it finished. Nothing was lost.",
                    movies = 0, episodes = 0, read = 0, toSend = 0, unmatched = 0, rescued = 0, traktReads = 0,
                    simklWrites = 0, seconds = 0, mode = ""
                )
            )
        } catch (e: Exception) {
            // the history is a convenience
        }
        log("The last $prev did not finish (the app or Android ended it). Continuing: everything already sent is remembered.")
    }

    private fun launch(kind: String, source: String, onDone: ((SyncResult) -> Unit)?): Boolean {
        synchronized(lock) {
            if (running) return false
            running = true
            cancelRequested = false
            Cancel.reset()
            runKind = kind
            lines.clear()
            logVersion++
        }
        val marked = kind == "sync" || kind == "repair"
        Thread {
            Cancel.worker = Thread.currentThread()
            // Written here, not on the calling (main) thread: the marker is saved straight to disk.
            if (marked) {
                noteInterruptedRun()
                Store.interruptedRun = kind
            }
            val startedMs = System.currentTimeMillis()
            var result = SyncResult(false, "Failed", 0, 0)
            try {
                Diag.beginRun(kind, source)
                try {
                    result = when (kind) {
                        "verify" -> VerifyRun.run()
                        "letterboxd" -> LetterboxdRun.run()
                        "cloudbackup" -> CloudBackupRun.run()
                        "ratings", "watchlist", "dropped" -> LibraryRun.run(kind)
                        "scan" -> RemoveRun.scan()
                        "remove" -> RemoveRun.remove(removeJob.first, removeJob.second)
                        "preview" -> SyncRun.run(true, false)
                        "repair" -> SyncRun.run(false, true)
                        else -> SyncRun.run(false, false, auto = source == "Auto-sync")
                    }
                } catch (e: StopRequested) {
                    log("Stopped. Progress is saved; tap Sync to continue where it left off.")
                    result = SyncResult(false, "Stopped. Progress is saved.", 0, 0, stopped = true)
                } catch (e: SyncError) {
                    val m = e.message ?: "Unknown error"
                    log("ERROR: $m")
                    result = SyncResult(false, m, 0, 0, transient = e.transient)
                } catch (e: Exception) {
                    log("ERROR: $e")
                    Diag.error("run", e)
                    result = SyncResult(false, e.toString(), 0, 0)
                }
                // Ratings and the watchlist can follow every good sync (Settings > Sync options).
                if (kind == "sync" && result.ok && !result.stopped) {
                    for (extra in listOf("ratings", "watchlist", "dropped")) {
                        val on = when (extra) {
                            "ratings" -> Store.syncRatingsWithSync
                            "watchlist" -> Store.syncWatchlistWithSync
                            else -> Store.syncDroppedWithSync
                        }
                        if (!on) continue
                        try {
                            val more = LibraryRun.run(extra, false)
                            if (!more.ok) log("The $extra sync had a problem: ${more.message}")
                        } catch (e: StopRequested) {
                            log("Stopped.")
                            break
                        } catch (e: Exception) {
                            log("The $extra sync failed: ${e.message ?: e.toString()}")
                        }
                    }
                }
                // The run is over: Stop must not cut short the report below.
                Cancel.reset()
                if (kind == "sync" || kind == "repair") reportToDiscord(source, result, startedMs)
                if (kind == "verify") reportVerify(result)
                if (kind == "cloudbackup" && !result.stopped) reportBackup(result)
                Diag.endRun(source, result, Guard.traktReads.get(), Simkl.posts.get())
                recordRun(kind, source, result, startedMs)
                if (kind != "preview") StateFiles.saveLastLog(text())
                if (kind == "sync" && !result.stopped) {
                    Store.lastMessage = if (result.ok) result.message else "Failed: " + result.message
                }
                if (kind == "cloudbackup" && !result.stopped) {
                    if (result.ok) Store.lastBackup = nowStamp()
                    Store.lastBackupMessage = if (result.ok) result.message else "Failed: " + result.message
                }
            } finally {
                // Only a run that really ended clears the marker; a killed app leaves it behind.
                if (marked) Store.interruptedRun = ""
                running = false
                cancelRequested = false
                Cancel.worker = null
                notifyChange()
            }
            if (onDone != null) onDone(result)
        }.start()
        return true
    }
}
