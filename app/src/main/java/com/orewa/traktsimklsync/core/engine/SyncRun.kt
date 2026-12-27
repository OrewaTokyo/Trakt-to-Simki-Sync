package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.batch.CHUNK
import com.orewa.traktsimklsync.core.batch.buildBatch
import com.orewa.traktsimklsync.core.batch.failedKeys
import com.orewa.traktsimklsync.core.model.AccountResult
import com.orewa.traktsimklsync.core.model.Play
import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.core.retry.Cooldown
import com.orewa.traktsimklsync.core.retry.RetryItem
import com.orewa.traktsimklsync.core.retry.RetryLadder
import com.orewa.traktsimklsync.core.retry.Salvage
import com.orewa.traktsimklsync.core.retry.SalvageResult
import com.orewa.traktsimklsync.core.retry.RetryTally
import com.orewa.traktsimklsync.core.retry.UnmatchedMeta
import com.orewa.traktsimklsync.core.util.nowSec
import com.orewa.traktsimklsync.core.util.nowStamp
import com.orewa.traktsimklsync.data.accounts.SimklAccount
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.IdSet
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.data.store.TitleRules
import com.orewa.traktsimklsync.net.auth.AccountCheck
import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.http.Guard
import com.orewa.traktsimklsync.net.http.StopRequested
import com.orewa.traktsimklsync.net.http.SyncError
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.net.trakt.HistoryRead
import com.orewa.traktsimklsync.net.trakt.Trakt
import com.orewa.traktsimklsync.report.diag.Diag
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The sync itself: read Trakt ONCE, then send what is new to EVERY Simkl account, remembering for each account
 * what it already has. Runs on the engine's worker thread.
 *
 * Each account keeps its own memory (plays sent, unmatched titles, how far Trakt was read), so an account that was
 * added later, or that failed last time, catches up by itself while the others stay untouched. If one account
 * fails (login expired, daily limit...), the others are still synced and the failure is reported separately.
 */
internal object SyncRun {
    private fun log(m: String) = SyncEngine.log(m)

    private fun logRequests() {
        log(
            "Requests this run: Trakt ${Guard.traktReads.get()} read(s), Simkl ${Simkl.posts.get()} write(s). " +
                "0 changes made to your Trakt account."
        )
    }

    private fun top(m: Map<String, Int>): List<Pair<String, Int>> =
        m.entries.sortedByDescending { it.value }.map { Pair(it.key, it.value) }

    class Picked(val fresh: List<Play>, val newlyHeld: List<Play>, val held: Int)

    /** Most Simkl accounts sent to at the same time. */
    private const val MAX_PARALLEL = 2

    /** Batches finished by all accounts together (accounts may be sent to at the same time). */
    private val progressCounter = AtomicInteger(0)

    /** The plays without the titles you chose to ignore (Tools > Unmatched titles). */
    private fun visible(list: List<Play>): List<Play> {
        val ig = TitleRules.ignoredKeys()
        return if (ig.isEmpty()) list else list.filter { !ig.contains(it.key) }
    }

    private fun showProgress(v: Int) {
        val total = SyncEngine.progressTotal
        SyncEngine.progressDone = if (total > 0 && v > total) total else v
    }

    private fun bump(r: AccRun) {
        r.batchesDone++
        showProgress(progressCounter.incrementAndGet())
    }

    /**
     * Which plays to send. Plays already sent are skipped. Plays of a title Simkl could not match are held back
     * (not re-sent every sync); they are tried again only on a full read, once the title's wait is over.
     */
    fun pick(
        plays: List<Play>,
        synced: IdSet,
        unmatched: IdSet,
        meta: Map<String, UnmatchedMeta>,
        now: Long,
        fullRead: Boolean
    ): Picked {
        val fresh = ArrayList<Play>()
        val newlyHeld = ArrayList<Play>()
        var held = 0
        for (p in plays) {
            if (synced.contains(p.id)) continue
            val m = meta[p.key]
            val known = unmatched.contains(p.id)
            if (known || m != null) {
                val due = fullRead && Cooldown.due(m, now)
                if (!due) {
                    held++
                    if (!known) newlyHeld.add(p)
                    continue
                }
            }
            fresh.add(p)
        }
        fresh.sortBy { it.watchedAt }
        return Picked(fresh, newlyHeld, held)
    }

    /** Everything one account needs during one run, and what happened to it. */
    private class AccRun(val acc: SimklAccount) {
        val savedStamp: String = acc.traktHistoryStamp
        val cursor: String = acc.traktCursor
        var nothingNew = false

        // what was read from Trakt for this account
        var entries: List<Play> = emptyList()
        var skipped = 0
        var readFull = false
        var picked = Picked(emptyList(), emptyList(), 0)
        var newest = ""
        var planned = 0
        var deferred = false
        var repairing: Set<String> = emptySet()
        val filter = acc.filter
        val ledger = acc.files.loadLedger()

        // this account's sync memory (loaded when its plays are picked)
        val synced: IdSet = acc.files.syncedSet()
        val unmatched: IdSet = acc.files.unmatchedSet()
        val titles = acc.files.loadUnmatchedTitles()
        val keys = acc.files.loadUnmatchedKeys()
        val meta = acc.files.loadUnmatchedMeta()
        val overrides = acc.files.loadOverrides()
        val modes = acc.files.loadRetryModes()

        // outcome
        var movies = 0
        var episodes = 0
        var stoppedEarly = false
        var lastLeft: Int? = null
        val runNames = HashMap<String, Int>()
        val sent = LinkedHashMap<String, Int>()
        val preview = LinkedHashMap<String, Int>()
        val rescuedNames = ArrayList<String>()
        var failure: String? = null
        var transient = false
        var message = ""
        var finished = false
        var batchesDone = 0
    }

    private fun mergeCounts(into: MutableMap<String, Int>, from: Map<String, Int>) {
        for ((k, v) in from) into[k] = (into[k] ?: 0) + v
    }

    /**
     * [isRepair]: re-send only the titles Verify found gaps in (each account has its own list).
     * [auto]: the daily job; accounts that never finished a first full sync are left for a manual sync.
     */
    fun run(dryRun: Boolean, isRepair: Boolean, auto: Boolean = false): SyncResult {
        if (Store.traktClientId.isEmpty()) {
            throw SyncError("Fill in and save the Trakt Client ID first (Settings, API keys).")
        }
        val configured = SimklAccounts.all()
        if (configured.isEmpty()) {
            throw SyncError("Add at least one Simkl account first (Settings > Simkl accounts).")
        }
        Guard.traktReads.set(0)
        Simkl.resetPosts()
        SyncEngine.progressDone = 0
        SyncEngine.progressTotal = 0
        log("Trakt is read-only here: this app can only read your watch history.")

        // ---- which accounts take part ----
        val runs = ArrayList<AccRun>()
        val early = ArrayList<AccountResult>() // accounts that cannot be used at all this time
        val reasons = ArrayList<String>()
        for (acc in configured) {
            val name = acc.label
            if (acc.clientId.isEmpty()) {
                log("$name: no Client ID saved, skipped.")
                reasons.add("$name has no Client ID")
            } else if (!acc.connected) {
                log("$name: not connected, skipped.")
                reasons.add("$name is not connected")
            } else if (acc.unreadable) {
                val m = "The saved login of '$name' can't be read on this phone any more. Open Settings and tap Reconnect on it."
                log("ERROR: $m")
                early.add(AccountResult(name, false, m, id = acc.id))
                reasons.add(m)
            } else if (auto && acc.traktCursor.isEmpty()) {
                log("$name: waits for its first manual sync, skipped.")
                reasons.add("$name has not finished its first sync")
            } else if (isRepair && acc.files.loadGapKeys().isEmpty()) {
                log("$name: no gaps to repair, skipped.")
                reasons.add("$name has no gaps to repair")
            } else {
                runs.add(AccRun(acc))
            }
        }
        if (runs.isEmpty()) {
            if (early.isNotEmpty()) throw SyncError(early[0].message)
            throw SyncError("No Simkl account is ready: " + reasons.joinToString("; ") + ".")
        }
        val multi = runs.size > 1
        fun alog(r: AccRun, m: String) = log(if (multi) "[${r.acc.label}] $m" else m)
        if (multi) log("Syncing ${runs.size} Simkl accounts: " + runs.joinToString(", ") { it.acc.label } + ".")

        // Learn which accounts these are (once), so switching accounts later resets the sync memory.
        if (!dryRun) {
            if (Store.traktAccountId.isEmpty()) {
                try {
                    AccountCheck.trakt()
                } catch (e: SyncError) {
                    if (e.transient) throw e
                } catch (e: Exception) {
                    // not essential
                }
            }
            for (r in runs) {
                if (r.acc.simklUserId.isEmpty()) {
                    try {
                        AccountCheck.simkl(r.acc)
                    } catch (e: SyncError) {
                        if (e.transient) throw e
                    } catch (e: Exception) {
                        // not essential
                    }
                }
            }
        }
        for (r in runs) {
            if (r.acc.plan.isNotEmpty()) alog(r, "Simkl plan: ${r.acc.plan} (${Simkl.dailyQuota(r.acc.plan)} requests a day).")
        }

        val now = nowSec()
        val skip = SyncEngine.takeSkip(dryRun || auto || isRepair)
        val only = if (isRepair) SyncEngine.takeRepairOnly() else emptySet()
        SyncEngine.review = emptyList()

        // ---- Step 1: one small read that tells us whether anything changed since each account's last complete sync ----
        SyncEngine.checkStop()
        var t0 = System.currentTimeMillis()
        var stamp = ""
        if (!isRepair) {
            stamp = Trakt.historyStamp()
            Diag.stampMs = System.currentTimeMillis() - t0
            if (stamp.isEmpty()) {
                log("Trakt gave no 'last watched' marker, so the quick check is off (the date cache still works).")
            }
        }
        // One decision for all accounts: who needs nothing, whether to read everything, or from which date.
        val plan = ReadPlanner.plan(
            runs.map { AccountMarks(it.cursor, it.savedStamp, it.acc.lastFullRead) },
            stamp, now, Store.deepCheckDays, isRepair
        )
        for (i in runs.indices) runs[i].nothingNew = plan.nothingNew[i]
        val active = runs.filter { !it.nothingNew }
        val results = ArrayList<AccountResult>()
        results.addAll(early)
        if (active.isEmpty()) {
            Diag.mode = "nothing-new"
            log("Nothing new on Trakt since your last sync (checked with 1 request).")
            if (!dryRun) {
                val t = nowStamp()
                for (r in runs) {
                    r.acc.lastSync = t
                    r.acc.lastMessage = "Nothing new on Trakt since the last sync."
                    r.acc.lastMovies = 0L
                    r.acc.lastEpisodes = 0L
                }
                Store.lastSync = t
                Store.lastMovies = 0L
                Store.lastEpisodes = 0L
            }
            logRequests()
            for (r in runs) results.add(AccountResult(r.acc.label, true, "Nothing new on Trakt since the last sync.", nothingNew = true, id = r.acc.id))
            val ok = early.isEmpty()
            return SyncResult(
                ok, if (ok) "Nothing new on Trakt since the last sync." else early[0].message, 0, 0,
                nothingNew = ok, accounts = results
            )
        }
        for (r in runs) {
            if (r.nothingNew) {
                alog(r, "Nothing new on Trakt since the last sync.")
                results.add(AccountResult(r.acc.label, true, "Nothing new on Trakt since the last sync.", nothingNew = true, id = r.acc.id))
                if (!dryRun) {
                    r.acc.lastSync = nowStamp()
                    r.acc.lastMessage = "Nothing new on Trakt since the last sync."
                    r.acc.lastMovies = 0L
                    r.acc.lastEpisodes = 0L
                }
            }
        }

        // ---- Step 2: read Trakt ONCE for all accounts. A first sync (or a due deep check) of any account reads everything;
        // otherwise only plays since the oldest marker are read. ----
        val genres = active.any { it.filter.needsGenres }
        fun wanted(r: AccRun, list: List<Play>) = visible(list).filter { r.filter.accepts(it) }
        var fullCache: HistoryRead? = null
        fun readFull(): HistoryRead {
            var c = fullCache
            if (c == null) {
                c = Trakt.history(null, { m -> log(m) }, genres)
                fullCache = c
            }
            return c
        }
        val needFull = plan.needFull
        t0 = System.currentTimeMillis()
        val read: HistoryRead
        if (isRepair) {
            Diag.mode = "repair"
            log("Repair: reading your full Trakt history once, then re-sending the titles Verify found gaps in.")
            read = readFull()
        } else if (needFull) {
            val firstOnes = active.filter { it.cursor.isEmpty() }
            if (firstOnes.isNotEmpty()) {
                Diag.mode = "first"
                val who = if (multi) " for " + firstOnes.joinToString(", ") { it.acc.label } else ""
                log("First sync$who: reading your full Trakt history. It is remembered, so later syncs only read what is new.")
            } else {
                Diag.mode = "deep-check"
                log("Deep check: reading your full Trakt history once to catch back-dated plays.")
            }
            read = readFull()
        } else {
            Diag.mode = "incremental"
            val since = plan.since
            log("Reading only plays since $since. Your full history is already remembered.")
            read = Trakt.history(since, { m -> log(m) }, genres)
        }
        var newest = ""
        for (p in read.plays) if (p.watchedAt > newest) newest = p.watchedAt
        log("Read ${read.plays.size} plays from Trakt.")

        // ---- pick, for each account, the plays it does not have yet ----
        for (r in active) {
            r.entries = read.plays
            r.skipped = read.skipped
            r.readFull = needFull
            r.newest = newest
            if (isRepair) {
                val keys = r.acc.files.loadGapKeys().filter { only.isEmpty() || it in only }.toSet()
                r.repairing = keys
                val sel = wanted(r, r.entries).filter { keys.contains(it.key) }.sortedBy { it.watchedAt }
                r.picked = Picked(sel, emptyList(), 0)
                alog(r, "Repair: re-sending ${keys.size} title(s) Verify found gaps in.")
            } else {
                r.picked = pick(wanted(r, r.entries), r.synced, r.unmatched, r.meta, now, r.readFull)
                // "No newer plays" is judged before the filter: a filtered-out watch is not a back-dated one.
                if (!r.readFull && r.picked.fresh.isEmpty() && stamp.isNotEmpty() && stamp != r.savedStamp &&
                    pick(visible(r.entries), r.synced, r.unmatched, r.meta, now, false).fresh.isEmpty()
                ) {
                    Diag.mode = "fallback-full"
                    alog(r, "Trakt reports a change but no newer plays. Checking the full list once (back-dated plays)...")
                    val again = readFull()
                    r.entries = again.plays
                    r.skipped = again.skipped
                    r.picked = pick(wanted(r, r.entries), r.synced, r.unmatched, r.meta, now, true)
                    r.readFull = true
                }
            }
            if (!dryRun && r.readFull) {
                var added = false
                for (p in r.entries) {
                    if (r.synced.contains(p.id) && !r.ledger.containsKey(p.id)) {
                        r.ledger[p.id] = LedgerEntry(p, 0L)
                        added = true
                    }
                }
                if (added) r.acc.files.saveLedger(r.ledger)
            }
            if (skip.isNotEmpty()) {
                val kept = r.picked.fresh.filter { it.id !in skip }
                if (kept.size < r.picked.fresh.size) {
                    r.deferred = true
                    r.picked = Picked(kept, r.picked.newlyHeld, r.picked.held)
                }
            }
            val fresh = r.picked.fresh
            r.planned = fresh.size
            alog(
                r,
                "${fresh.size} to send." +
                    (if (r.picked.held > 0) " ${r.picked.held} held back (Simkl could not match them earlier; they are retried after a wait)." else "")
            )
            if (!dryRun && r.picked.newlyHeld.isNotEmpty()) {
                val ids = ArrayList<Long>()
                for (p in r.picked.newlyHeld) {
                    ids.add(p.id)
                    r.titles[p.label] = (r.titles[p.label] ?: 0) + 1
                }
                r.unmatched.addAll(ids)
                r.acc.files.commitSynced(r.synced)
                r.acc.files.commitUnmatched(r.unmatched)
                r.acc.files.saveUnmatchedTitles(r.titles)
                r.acc.files.saveUnmatchedMeta(r.meta)
            }
            if (fresh.isEmpty()) alog(r, "Nothing to send - this Simkl account is already up to date.")
        }
        if (dryRun) {
            SyncEngine.review = active.flatMap { it.picked.fresh }.distinctBy { it.id }.groupBy { it.key }.map { (key, l) ->
                val episodes = l.groupBy { Ledger.itemKey(it) }.values
                    .sortedWith(compareBy({ it[0].season }, { it[0].number }))
                    .map { p ->
                        ReviewEpisode("S%02dE%02d".format(p[0].season, p[0].number), p.map { it.id })
                    }
                ReviewRow(key, l[0].label, l[0].isMovie, episodes)
            }.sortedBy { it.label.lowercase() }
        }
        Diag.readMs = System.currentTimeMillis() - t0
        Diag.playsRead = read.plays.size
        Diag.playsSent = active.sumOf { it.picked.fresh.size }

        // ---- Step 3 and 4: send to every account. Each account has its own Simkl limits (1 write a second, a daily
        // allowance), so with more than one account they are sent to at the same time unless that is turned off. ----
        var totalBatches = 0
        for (r in active) totalBatches += (r.picked.fresh.size + CHUNK - 1) / CHUNK
        SyncEngine.progressTotal = totalBatches
        progressCounter.set(0)

        /** Sends to ONE account. An error is kept on the account; Stop is passed on to the caller. */
        fun sendOne(r: AccRun) {
            val batches = (r.picked.fresh.size + CHUNK - 1) / CHUNK
            var attempt = 0
            while (true) {
                SyncEngine.checkStop()
                try {
                    SyncEngine.withTag(if (multi) r.acc.label else null) {
                        sendToAccount(r, dryRun, isRepair, now, stamp, ::alog)
                    }
                    break
                } catch (e: StopRequested) {
                    throw e
                } catch (e: SyncError) {
                    if (e.transient && attempt < 2 && !dryRun) {
                        // A short connection problem: wait, then carry on with what is not sent yet.
                        attempt++
                        alog(r, "Connection problem (${e.message}). Trying again in 10 seconds; what was already sent is saved.")
                        Cancel.sleep(10000L)
                        r.picked = Picked(
                            r.picked.fresh.filter { !r.synced.contains(it.id) && !r.unmatched.contains(it.id) },
                            r.picked.newlyHeld, r.picked.held
                        )
                        continue
                    }
                    r.failure = e.message ?: "Unknown error"
                    r.transient = e.transient
                    alog(r, "ERROR: ${r.failure}")
                    break
                } catch (e: Exception) {
                    r.failure = e.toString()
                    alog(r, "ERROR: $e")
                    Diag.error("run", e)
                    break
                }
            }
            val left = batches - r.batchesDone
            if (left > 0) showProgress(progressCounter.addAndGet(left))
        }

        if (Store.parallelAccounts && active.size > 1 && !dryRun) {
            // At most 2 accounts at the same time, started 0.8 s apart: Simkl flags 3 or more requests per second from
            // one connection as a burst and can block writes, and it asks apps not to parallelize more than needed.
            log("Sending to ${active.size} Simkl accounts, at most $MAX_PARALLEL at the same time (each account has its own Simkl limits).")
            val stopHit = AtomicBoolean(false)
            val gate = Semaphore(MAX_PARALLEL)
            val threads = ArrayList<Thread>()
            try {
                for ((i, r) in active.withIndex()) {
                    val t = Thread({
                        val me = Thread.currentThread()
                        Cancel.addHelper(me)
                        try {
                            while (!gate.tryAcquire(200L, TimeUnit.MILLISECONDS)) SyncEngine.checkStop()
                            try {
                                sendOne(r)
                            } finally {
                                gate.release()
                            }
                        } catch (e: StopRequested) {
                            stopHit.set(true)
                        } catch (e: Exception) {
                            r.failure = e.toString()
                        } finally {
                            Cancel.removeHelper(me)
                        }
                    }, "sync-" + r.acc.label)
                    threads.add(t)
                    t.start()
                    if (i < active.size - 1) Cancel.sleep(800L)
                }
            } finally {
                for (t in threads) t.join()
            }
            if (stopHit.get()) throw StopRequested()
        } else {
            for (r in active) sendOne(r)
        }

        // ---- wrap up ----
        var rescuedTotal = 0
        val allNames = HashMap<String, Int>()
        val allSent = LinkedHashMap<String, Int>()
        val allRescued = ArrayList<String>()
        var movies = 0
        var episodes = 0
        var toSend = 0
        var anyOk = false
        var anyTransient = false
        var anyStopped = false
        var allFreshEmpty = true
        var minLeft: Int? = null
        for (r in active) {
            if (r.failure != null) {
                // Whatever was sent before the failure is saved and still counted.
                movies += r.movies
                episodes += r.episodes
                results.add(AccountResult(r.acc.label, false, r.failure ?: "Failed", r.movies, r.episodes, simklLeft = r.lastLeft, id = r.acc.id, simkl = Simkl.postsFor(r.acc.id)))
                if (r.transient) anyTransient = true
                if (!dryRun && !isRepair) r.acc.lastMessage = "Failed: " + r.failure
                continue
            }
            anyOk = true
            movies += r.movies
            episodes += r.episodes
            toSend += r.planned
            if (r.planned > 0) allFreshEmpty = false
            if (r.stoppedEarly) anyStopped = true
            mergeCounts(allNames, r.runNames)
            mergeCounts(allSent, r.sent)
            allRescued.addAll(r.rescuedNames)
            rescuedTotal += r.rescuedNames.distinct().size
            val left = r.lastLeft
            if (left != null && (minLeft == null || left < minLeft)) minLeft = left
            results.add(
                AccountResult(
                    r.acc.label, true, r.message, r.movies, r.episodes, simklLeft = left,
                    nothingNew = r.planned == 0, id = r.acc.id, simkl = Simkl.postsFor(r.acc.id)
                )
            )
        }
        Diag.rescued = rescuedTotal
        if (!dryRun && !isRepair && anyOk) {
            Store.lastSync = nowStamp()
            Store.lastMovies = movies.toLong()
            Store.lastEpisodes = episodes.toLong()
        }
        logRequests()

        val failedAccounts = results.filter { !it.ok }
        val ok = failedAccounts.isEmpty()
        val message = if (results.size == 1) {
            results[0].message
        } else {
            results.joinToString("; ") { it.label + ": " + (if (it.ok) it.message else "failed - " + it.message) }
        }
        return SyncResult(
            ok, message, movies, episodes,
            read = read.plays.size, toSend = toSend, unmatched = top(allNames),
            simklLeft = minLeft, nothingNew = ok && allFreshEmpty, transient = anyTransient,
            sent = top(allSent), rescued = allRescued.distinct(), stopped = false,
            accounts = results
        )
    }

    /** Sends the picked plays of ONE account, retries titles Simkl could not match, and saves that account's memory. */
    private fun sendToAccount(
        r: AccRun,
        dryRun: Boolean,
        isRepair: Boolean,
        now: Long,
        stamp: String,
        alog: (AccRun, String) -> Unit
    ) {
        val acc = r.acc
        val files = acc.files
        val fresh = r.picked.fresh
        val synced = r.synced
        val unmatched = r.unmatched
        val titles = r.titles
        val keys = r.keys
        val meta = r.meta
        val overrides = r.overrides
        val modes = r.modes
        val rescueOn = Store.rescueAnime
        val tvdb = Store.useTvdbAnime
        val total = (fresh.size + CHUNK - 1) / CHUNK

        fun commit() {
            files.commitSynced(synced)
            files.commitUnmatched(unmatched)
            files.saveUnmatchedTitles(titles)
            files.saveUnmatchedKeys(keys)
            files.saveUnmatchedMeta(meta)
            var added = false
            for (p in fresh) {
                if (synced.contains(p.id) && !r.ledger.containsKey(p.id)) {
                    r.ledger[p.id] = LedgerEntry(p, now)
                    added = true
                }
            }
            if (added) files.saveLedger(r.ledger)
        }

        val retryItems = ArrayList<RetryItem>()
        var rawLogged = false

        fun markUnmatched(key: String, label: String, hist: List<Long>) {
            var newPlays = 0
            for (h in hist) if (!unmatched.contains(h)) newPlays++
            unmatched.addAll(hist)
            titles[label] = (titles[label] ?: 0) + newPlays
            keys[key] = label
            r.runNames[label] = (r.runNames[label] ?: 0) + hist.size
            meta[key] = Cooldown.failed(now, meta[key])
            modes.remove(key)
        }

        /** Some episodes of a title were accepted and some were not: keep the accepted ones as sent. */
        fun markPartial(key: String, label: String, okHist: List<Long>, badHist: List<Long>) {
            var wasUnmatched = 0
            for (h in okHist) if (unmatched.contains(h)) wasUnmatched++
            synced.addAll(okHist)
            unmatched.removeAll(okHist)
            if (wasUnmatched > 0) {
                val left = (titles[label] ?: 0) - wasUnmatched
                if (left > 0) titles[label] = left else titles.remove(label)
            }
            if (badHist.isNotEmpty()) {
                markUnmatched(key, label, badHist)
            } else {
                if (meta.remove(key) != null) titles.remove(label)
                keys.remove(key)
            }
        }

        fun markFixed(key: String, label: String, hist: List<Long>) {
            var wasUnmatched = false
            for (h in hist) if (unmatched.contains(h)) wasUnmatched = true
            synced.addAll(hist)
            unmatched.removeAll(hist)
            if (meta.remove(key) != null || wasUnmatched) titles.remove(label)
            keys.remove(key)
        }

        var start = 0
        var n = 0
        while (start < fresh.size) {
            SyncEngine.checkStop()
            val chunk = fresh.subList(start, minOf(start + CHUNK, fresh.size))
            start += CHUNK
            n++
            val b = buildBatch(chunk, tvdb, overrides, modes, TitleRules.matchIds())
            if (dryRun) {
                for ((key, c) in b.counts) {
                    val label = b.titles[key] ?: "Unknown title"
                    r.preview[label] = (r.preview[label] ?: 0) + c
                }
                r.movies += b.movies
                r.episodes += b.episodes
                bump(r)
                continue
            }
            if (b.movies + b.episodes == 0) {
                bump(r)
                continue
            }
            val sendStart = System.currentTimeMillis()
            val resp = Simkl.postHistory(acc, b.payload)
            Diag.sendMs = Diag.sendMs + (System.currentTimeMillis() - sendStart)
            val o = resp.obj()
            if ((resp.status != 200 && resp.status != 201) || o == null) {
                throw SyncError(
                    "Simkl returned ${resp.status}: ${resp.body.take(200)}",
                    transient = resp.status >= 500 || resp.status == 429
                )
            }
            val added = o.optJSONObject("added")
                ?: throw SyncError(
                    "Simkl's answer had no 'added' section, so this batch was not marked as sent: " + resp.body.take(200)
                )
            val addedMovies = added.optInt("movies", 0)
            val addedEpisodes = added.optInt("episodes", 0)
            r.movies += addedMovies
            r.episodes += addedEpisodes
            val f = failedKeys(o, b.index, b.titleIndex)
            val failedSet = HashSet<String>(f.keys)
            if (f.unmatched > 0) {
                // Some rejected items cannot be traced to a title: do not assume the rest of that kind worked.
                for (key in b.histByKey.keys) {
                    val kind = if (b.movieItems.containsKey(key)) "movie" else "show"
                    if (f.untracedKinds.contains(kind)) failedSet.add(key)
                }
                alog(r, "${f.unmatched} item(s) Simkl rejected could not be traced to a title, so the other ${f.untracedKinds.joinToString("/")} items in this batch are checked again instead of assumed done.")
            }
            if (!rawLogged && (f.keys.isNotEmpty() || f.unmatched > 0)) {
                // What Simkl really answered, so a stubborn title can be diagnosed from the log.
                alog(r, "Simkl not_found sample: " + (o.optJSONObject("not_found")?.toString()?.take(500) ?: "?"))
                rawLogged = true
            }
            for ((key, hist) in b.histByKey) {
                val label = b.titles[key] ?: "Unknown title"
                if (failedSet.contains(key)) {
                    val item = b.showItems[key] ?: b.movieItems[key]
                    if (rescueOn && item != null) {
                        // Decide after the retry steps below.
                        retryItems.add(
                            RetryItem(
                                key, hist, item, label, b.counts[key] ?: 0,
                                b.movieItems.containsKey(key), b.episodeIds[key] ?: emptyMap(),
                                b.episodeHist[key] ?: emptyMap()
                            )
                        )
                    } else {
                        markUnmatched(key, label, hist)
                    }
                } else {
                    markFixed(key, label, hist)
                    r.sent[label] = (r.sent[label] ?: 0) + (b.counts[key] ?: 1)
                }
            }
            commit()
            bump(r)
            val left = resp.header("x-ratelimit-remaining")?.toIntOrNull()
            if (left != null) r.lastLeft = left
            alog(
                r,
                "Batch $n/$total: Simkl added $addedMovies movies, $addedEpisodes episodes" +
                    (if (left != null) " ($left Simkl requests left today)" else "")
            )
            if (left != null && left <= 2 && n < total) {
                alog(r, "Stopping early: Simkl's daily request limit is almost used up. Progress is saved. Tap Sync again after midnight US Eastern.")
                r.stoppedEarly = true
                break
            }
        }

        // Titles Simkl could not match get more tries, each one a form the Simkl docs describe. When the day's allowance
        // is nearly used up the extra tries wait for tomorrow, so new plays can still be sent.
        val lowQuota = (r.lastLeft ?: Int.MAX_VALUE) < 40
        if (!dryRun && !r.stoppedEarly && retryItems.isNotEmpty() && lowQuota) {
            alog(r, "Only ${r.lastLeft} Simkl requests are left today, so the retry steps for ${retryItems.size} title(s) wait for tomorrow.")
            for (ri in retryItems) markUnmatched(ri.key, ri.title, ri.hist)
            commit()
        } else if (!dryRun && !r.stoppedEarly && retryItems.isNotEmpty()) {
            alog(r, "Retrying ${retryItems.size} unmatched title(s) in other forms Simkl accepts...")
            val tally = RetryTally()
            val outcome = try {
                RetryLadder.run(acc, retryItems, overrides, modes, tally) {
                    files.saveOverrides(overrides)
                    files.saveRetryModes(modes)
                }
            } finally {
                files.saveOverrides(overrides)
                files.saveRetryModes(modes)
            }
            // Titles Simkl refuses as a whole in every form: find the seasons / episodes it does accept.
            var salvage: SalvageResult? = null
            val stubborn = ArrayList<RetryItem>()
            if (!outcome.stopped) {
                for (ri in outcome.failed) if (!ri.isMovie && ri.epHist.isNotEmpty()) stubborn.add(ri)
                if (stubborn.isNotEmpty()) {
                    alog(r, "Checking which parts of ${stubborn.size} stubborn title(s) Simkl does accept (season by season, then episode by episode)...")
                    salvage = Salvage.run(acc, stubborn, tally)
                }
            }
            r.movies += tally.movies
            r.episodes += tally.episodes
            val leftNow = tally.left
            if (leftNow != null) r.lastLeft = leftNow
            for ((ri, _) in outcome.fixed) {
                markFixed(ri.key, ri.title, ri.hist)
                r.rescuedNames.add(ri.title)
                r.sent[ri.title] = (r.sent[ri.title] ?: 0) + ri.eps
            }
            if (outcome.stopped) {
                // Titles not tried yet are left alone: the next sync sends them again.
                r.stoppedEarly = true
                alog(r, "Stopping early: Simkl's daily request limit is almost used up. Progress is saved.")
            } else {
                val stubbornKeys = HashSet<String>()
                for (ri in stubborn) stubbornKeys.add(ri.key)
                for (ri in outcome.failed) if (!stubbornKeys.contains(ri.key)) markUnmatched(ri.key, ri.title, ri.hist)
                val sv = salvage
                if (sv != null) {
                    for (ri in stubborn) {
                        val ok = sv.matched[ri.key] ?: emptySet<String>()
                        val bad = sv.failed[ri.key] ?: emptySet<String>()
                        val okHist = ArrayList<Long>()
                        val badHist = ArrayList<Long>()
                        val covered = HashSet<Long>()
                        for ((ep, ids) in ri.epHist) {
                            covered.addAll(ids)
                            if (ok.contains(ep)) okHist.addAll(ids) else if (bad.contains(ep)) badHist.addAll(ids)
                        }
                        // Plays without a season/episode of their own, and (when Simkl's limit stopped us) plays not tried.
                        if (!sv.stopped) for (h in ri.hist) if (!covered.contains(h)) badHist.add(h)
                        if (okHist.isEmpty() && badHist.isEmpty()) continue
                        markPartial(ri.key, ri.title, okHist, badHist)
                        if (okHist.isNotEmpty()) r.sent[ri.title] = (r.sent[ri.title] ?: 0) + ok.size
                        if (okHist.isNotEmpty() && badHist.isEmpty()) r.rescuedNames.add(ri.title)
                        val shownOk = ok.size
                        val total = ri.eps
                        if (bad.isEmpty()) {
                            alog(r, "  ${ri.title}: all $shownOk episode(s) accepted piece by piece.")
                        } else {
                            alog(r, "  ${ri.title}: $shownOk of $total episode(s) accepted; Simkl would not take " + Salvage.rangesText(bad))
                        }
                    }
                    if (sv.stopped) {
                        r.stoppedEarly = true
                        alog(r, "Stopping early: Simkl's daily request limit is almost used up. Progress is saved.")
                    }
                }
            }
            commit()
            files.saveRetryModes(modes)
            val fixed = r.rescuedNames.distinct()
            if (fixed.isNotEmpty()) {
                alog(r, "Fixed ${fixed.size} title(s) with a retry: " + fixed.take(10).joinToString(", "))
                alog(r, "Please spot-check one of them on Simkl. Turn this off in Settings if episodes look wrong.")
            }
        }

        if (r.skipped > 0) alog(r, "${r.skipped} play(s) had no usable date or ids and were skipped.")
        if (r.runNames.isNotEmpty()) {
            val topNames = top(r.runNames).take(10)
            alog(
                r,
                "Simkl could not match ${r.runNames.size} title(s): " + topNames.joinToString(", ") { it.first } +
                    (if (r.runNames.size > topNames.size) ", ..." else "")
            )
            alog(r, "They are not re-sent on every sync: each one waits a few days before the next try. See Tools > Unmatched titles.")
        }

        if (dryRun) {
            val list = top(r.preview)
            alog(r, "Preview: ${r.movies} movies and ${r.episodes} episodes in ${list.size} titles would be sent. Nothing is changed or saved.")
            for (e in list.take(40)) log("    ${e.first} - ${e.second}")
            if (list.size > 40) log("    ... and ${list.size - 40} more titles")
            if (fresh.isNotEmpty()) {
                log("    Watch dates: ${fresh[0].watchedAt} to ${fresh[fresh.size - 1].watchedAt}")
            }
            r.message = "Preview: ${r.movies} movies, ${r.episodes} episodes"
        } else {
            if (!r.stoppedEarly && !isRepair && !r.deferred) {
                // Sync cache: remember how far we have read so the next sync only asks for newer plays.
                if (r.readFull) acc.lastFullRead = nowSec()
                if (stamp.isNotEmpty()) acc.traktHistoryStamp = stamp
                if (r.newest.isNotEmpty()) {
                    val old = acc.traktCursor
                    acc.traktCursor = if (old.isNotEmpty() && old > r.newest) old else r.newest
                }
            }
            if (isRepair) {
                if (!r.stoppedEarly) {
                    // Remember which titles were re-sent, so Verify does not offer them again if the numbers still differ.
                    files.addGapTried(r.repairing)
                    files.saveGapKeys(files.loadGapKeys() - r.repairing)
                }
                alog(r, "Repair done. Run Verify again to check the result.")
            } else {
                acc.lastSync = nowStamp()
                acc.lastMovies = r.movies.toLong()
                acc.lastEpisodes = r.episodes.toLong()
            }
            alog(r, "Done. Simkl added ${r.movies} movies and ${r.episodes} episodes.")
            if (r.movies + r.episodes == 0 && fresh.isNotEmpty()) {
                alog(r, "Note: Simkl ignores plays already marked watched, so their existing dates are kept.")
            }
            r.message = if (r.stoppedEarly) {
                "Stopped early at Simkl's daily limit: ${r.movies} movies, ${r.episodes} episodes sent"
            } else if (isRepair) {
                "Repair: ${r.movies} movies and ${r.episodes} episodes added"
            } else {
                "${r.movies} movies and ${r.episodes} episodes added"
            }
            if (!isRepair) acc.lastMessage = r.message
        }
        r.finished = true
    }
}
