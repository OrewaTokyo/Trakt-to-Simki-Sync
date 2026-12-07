package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.batch.CHUNK
import com.orewa.traktsimklsync.core.batch.buildBatch
import com.orewa.traktsimklsync.core.batch.failedKeys
import com.orewa.traktsimklsync.core.model.Play
import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.core.retry.Cooldown
import com.orewa.traktsimklsync.core.retry.RetryItem
import com.orewa.traktsimklsync.core.retry.RetryLadder
import com.orewa.traktsimklsync.core.retry.RetryTally
import com.orewa.traktsimklsync.core.retry.UnmatchedMeta
import com.orewa.traktsimklsync.core.util.labelOf
import com.orewa.traktsimklsync.core.util.nowSec
import com.orewa.traktsimklsync.core.util.nowStamp
import com.orewa.traktsimklsync.core.util.shiftDays
import com.orewa.traktsimklsync.data.store.IdSet
import com.orewa.traktsimklsync.data.store.StateFiles
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.auth.AccountCheck
import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.http.Guard
import com.orewa.traktsimklsync.net.http.SyncError
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.net.trakt.Trakt
import com.orewa.traktsimklsync.report.diag.Diag

/** The sync itself: read Trakt, send to Simkl, remember what happened. Runs on the engine's worker thread. */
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

    fun run(dryRun: Boolean, repair: Set<String>?): SyncResult {
        val isRepair = repair != null
        if (Store.traktClientId.isEmpty() || Store.simklClientId.isEmpty()) {
            throw SyncError("Fill in and save the Trakt and Simkl Client IDs first (Settings, at the bottom).")
        }
        Guard.traktReads.set(0)
        Simkl.posts.set(0)
        SyncEngine.progressDone = 0
        SyncEngine.progressTotal = 0
        log("Trakt is read-only here: this app can only read your watch history.")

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
            if (Store.simklAccountId.isEmpty()) {
                try {
                    AccountCheck.simkl()
                } catch (e: SyncError) {
                    if (e.transient) throw e
                } catch (e: Exception) {
                    // not essential
                }
            }
        }
        if (Store.simklPlan.isNotEmpty()) {
            log("Simkl plan: ${Store.simklPlan} (${Simkl.dailyQuota(Store.simklPlan)} requests a day).")
        }

        val synced = StateFiles.syncedSet()
        val unmatched = StateFiles.unmatchedSet()
        val titles = StateFiles.loadUnmatchedTitles()
        val meta = StateFiles.loadUnmatchedMeta()
        val overrides = StateFiles.loadOverrides()
        val modes = StateFiles.loadRetryModes()
        val rescueOn = Store.rescueAnime
        val now = nowSec()

        fun commit() {
            StateFiles.commitSynced(synced)
            StateFiles.commitUnmatched(unmatched)
            StateFiles.saveUnmatchedTitles(titles)
            StateFiles.saveUnmatchedMeta(meta)
        }

        // Step 1: one small read that tells us whether anything changed since the last complete sync.
        SyncEngine.checkStop()
        val savedStamp = Store.traktHistoryStamp
        val cursor = Store.traktCursor
        var t0 = System.currentTimeMillis()
        var stamp = ""
        if (!isRepair) {
            stamp = Trakt.historyStamp()
            Diag.stampMs = System.currentTimeMillis() - t0
            if (stamp.isEmpty()) {
                log("Trakt gave no 'last watched' marker, so the quick check is off (the date cache still works).")
            }
            if (cursor.isNotEmpty() && stamp.isNotEmpty() && stamp == savedStamp) {
                Diag.mode = "nothing-new"
                log("Nothing new on Trakt since your last sync (checked with 1 request).")
                if (!dryRun) {
                    Store.lastSync = nowStamp()
                    Store.lastMovies = 0L
                    Store.lastEpisodes = 0L
                }
                logRequests()
                return SyncResult(true, "Nothing new on Trakt since the last sync.", 0, 0, nothingNew = true)
            }
        }

        // Step 2: first sync reads everything once; later syncs read only plays since the cache marker.
        // A full read now and then (Settings > Deep check) also catches plays added on Trakt with an old date.
        val deepDays = Store.deepCheckDays
        val deepCheckDue = deepDays > 0 && now - Store.lastFullRead > deepDays * 86400L
        val incremental = !isRepair && cursor.isNotEmpty() && !deepCheckDue
        var fullRead = !incremental && !isRepair
        t0 = System.currentTimeMillis()
        var entries: List<Play>
        var skipped: Int
        var picked: Picked
        if (repair != null) {
            Diag.mode = "repair"
            log("Repair: reading your full Trakt history once, then re-sending the ${repair.size} title(s) Verify found gaps in.")
            val read = Trakt.history(null) { m -> log(m) }
            entries = read.plays
            skipped = read.skipped
            val sel = entries.filter { repair.contains(it.key) }.sortedBy { it.watchedAt }
            picked = Picked(sel, emptyList(), 0)
        } else {
            val read: com.orewa.traktsimklsync.net.trakt.HistoryRead
            if (incremental) {
                Diag.mode = "incremental"
                val since = shiftDays(cursor, -1)
                log("Reading only plays since $since. Your full history is already remembered.")
                read = Trakt.history(since) { m -> log(m) }
            } else if (cursor.isEmpty()) {
                Diag.mode = "first"
                log("First sync: reading your full Trakt history. It is remembered, so later syncs only read what is new.")
                read = Trakt.history(null) { m -> log(m) }
            } else {
                Diag.mode = "deep-check"
                log("Deep check: reading your full Trakt history once to catch back-dated plays.")
                read = Trakt.history(null) { m -> log(m) }
            }
            entries = read.plays
            skipped = read.skipped
            picked = pick(entries, synced, unmatched, meta, now, !incremental)
            if (incremental && picked.fresh.isEmpty() && stamp.isNotEmpty() && stamp != savedStamp) {
                Diag.mode = "fallback-full"
                log("Trakt reports a change but no newer plays. Checking the full list once (back-dated plays)...")
                val again = Trakt.history(null) { m -> log(m) }
                entries = again.plays
                skipped = again.skipped
                picked = pick(entries, synced, unmatched, meta, now, true)
                fullRead = true
            }
        }
        val fresh = picked.fresh
        Diag.readMs = System.currentTimeMillis() - t0
        Diag.playsRead = entries.size
        Diag.playsSent = fresh.size
        var newest = ""
        for (p in entries) if (p.watchedAt > newest) newest = p.watchedAt
        log(
            "Read ${entries.size} plays from Trakt; ${fresh.size} to send." +
                (if (picked.held > 0) " ${picked.held} held back (Simkl could not match them earlier; they are retried after a wait)." else "")
        )
        if (!dryRun && picked.newlyHeld.isNotEmpty()) {
            val ids = ArrayList<Long>()
            for (p in picked.newlyHeld) {
                ids.add(p.id)
                titles[p.label] = (titles[p.label] ?: 0) + 1
            }
            unmatched.addAll(ids)
            commit()
        }
        if (fresh.isEmpty()) log("Nothing to send - Simkl is already up to date.")

        // Step 3: send to Simkl in batches, at most 1 write per second (Simkl's rule).
        val tvdb = Store.useTvdbAnime
        val total = (fresh.size + CHUNK - 1) / CHUNK
        SyncEngine.progressTotal = total
        var movies = 0
        var episodes = 0
        var stoppedEarly = false
        var lastLeft: Int? = null
        val runNames = HashMap<String, Int>()
        val sent = LinkedHashMap<String, Int>()
        val preview = LinkedHashMap<String, Int>()
        val retryItems = ArrayList<RetryItem>()
        var rawLogged = false

        fun markUnmatched(key: String, label: String, hist: List<Long>) {
            var newPlays = 0
            for (h in hist) if (!unmatched.contains(h)) newPlays++
            unmatched.addAll(hist)
            titles[label] = (titles[label] ?: 0) + newPlays
            runNames[label] = (runNames[label] ?: 0) + hist.size
            meta[key] = Cooldown.failed(now, meta[key])
            modes.remove(key)
        }

        fun markFixed(key: String, label: String, hist: List<Long>) {
            var wasUnmatched = false
            for (h in hist) if (unmatched.contains(h)) wasUnmatched = true
            synced.addAll(hist)
            unmatched.removeAll(hist)
            if (meta.remove(key) != null || wasUnmatched) titles.remove(label)
        }

        var start = 0
        var n = 0
        while (start < fresh.size) {
            SyncEngine.checkStop()
            val chunk = fresh.subList(start, minOf(start + CHUNK, fresh.size))
            start += CHUNK
            n++
            val b = buildBatch(chunk, tvdb, overrides, modes)
            if (dryRun) {
                for ((key, c) in b.counts) {
                    val label = b.titles[key] ?: "Unknown title"
                    preview[label] = (preview[label] ?: 0) + c
                }
                movies += b.movies
                episodes += b.episodes
                SyncEngine.progressDone = n
                continue
            }
            if (b.movies + b.episodes == 0) {
                SyncEngine.progressDone = n
                continue
            }
            val sendStart = System.currentTimeMillis()
            val r = Simkl.postHistory(b.payload)
            Diag.sendMs = Diag.sendMs + (System.currentTimeMillis() - sendStart)
            val o = r.obj()
            if ((r.status != 200 && r.status != 201) || o == null) {
                throw SyncError("Simkl returned ${r.status}: ${r.body.take(200)}")
            }
            val added = o.optJSONObject("added")
                ?: throw SyncError(
                    "Simkl's answer had no 'added' section, so this batch was not marked as sent: " + r.body.take(200)
                )
            val addedMovies = added.optInt("movies", 0)
            val addedEpisodes = added.optInt("episodes", 0)
            movies += addedMovies
            episodes += addedEpisodes
            val f = failedKeys(o, b.index, b.titleIndex)
            val failedSet = HashSet<String>(f.keys)
            if (f.unmatched > 0) {
                // Some rejected items cannot be traced to a title: do not assume the rest of that kind worked.
                for (key in b.histByKey.keys) {
                    val kind = if (b.movieItems.containsKey(key)) "movie" else "show"
                    if (f.untracedKinds.contains(kind)) failedSet.add(key)
                }
                log("${f.unmatched} item(s) Simkl rejected could not be traced to a title, so the other ${f.untracedKinds.joinToString("/")} items in this batch are checked again instead of assumed done.")
            }
            if (!rawLogged && (f.keys.isNotEmpty() || f.unmatched > 0)) {
                // What Simkl really answered, so a stubborn title can be diagnosed from the log.
                log("Simkl not_found sample: " + (o.optJSONObject("not_found")?.toString()?.take(500) ?: "?"))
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
                                b.movieItems.containsKey(key), b.episodeIds[key] ?: emptyMap()
                            )
                        )
                    } else {
                        markUnmatched(key, label, hist)
                    }
                } else {
                    markFixed(key, label, hist)
                    sent[label] = (sent[label] ?: 0) + (b.counts[key] ?: 1)
                }
            }
            commit()
            SyncEngine.progressDone = n
            val left = r.header("x-ratelimit-remaining")?.toIntOrNull()
            if (left != null) lastLeft = left
            log(
                "Batch $n/$total: Simkl added $addedMovies movies, $addedEpisodes episodes" +
                    (if (left != null) " ($left Simkl requests left today)" else "")
            )
            if (left != null && left <= 2 && n < total) {
                log("Stopping early: Simkl's daily request limit is almost used up. Progress is saved. Tap Sync again after midnight US Eastern.")
                stoppedEarly = true
                break
            }
        }

        // Step 4: titles Simkl could not match get more tries, each one a form the Simkl docs describe.
        val rescuedNames = ArrayList<String>()
        if (!dryRun && !stoppedEarly && retryItems.isNotEmpty()) {
            log("Retrying ${retryItems.size} unmatched title(s) in other forms Simkl accepts...")
            val tally = RetryTally()
            val outcome = try {
                RetryLadder.run(retryItems, overrides, modes, tally) {
                    StateFiles.saveOverrides(overrides)
                    StateFiles.saveRetryModes(modes)
                }
            } finally {
                StateFiles.saveOverrides(overrides)
                StateFiles.saveRetryModes(modes)
            }
            movies += tally.movies
            episodes += tally.episodes
            val leftNow = tally.left
            if (leftNow != null) lastLeft = leftNow
            for ((ri, _) in outcome.fixed) {
                markFixed(ri.key, ri.title, ri.hist)
                rescuedNames.add(ri.title)
                sent[ri.title] = (sent[ri.title] ?: 0) + ri.eps
            }
            if (outcome.stopped) {
                // Titles not tried yet are left alone: the next sync sends them again.
                stoppedEarly = true
                log("Stopping early: Simkl's daily request limit is almost used up. Progress is saved.")
            } else {
                for (ri in outcome.failed) markUnmatched(ri.key, ri.title, ri.hist)
            }
            commit()
            StateFiles.saveRetryModes(modes)
            val fixed = rescuedNames.distinct()
            Diag.rescued = fixed.size
            if (fixed.isNotEmpty()) {
                log("Fixed ${fixed.size} title(s) with a retry: " + fixed.take(10).joinToString(", "))
                log("Please spot-check one of them on Simkl. Turn this off in Settings if episodes look wrong.")
            }
        }

        if (skipped > 0) log("$skipped play(s) had no usable date or ids and were skipped.")
        if (runNames.isNotEmpty()) {
            val topNames = top(runNames).take(10)
            log(
                "Simkl could not match ${runNames.size} title(s): " + topNames.joinToString(", ") { it.first } +
                    (if (runNames.size > topNames.size) ", ..." else "")
            )
            log("They are not re-sent on every sync: each one waits a few days before the next try. See Tools > Unmatched titles.")
        }

        var message = "Nothing to send"
        if (dryRun) {
            val list = top(preview)
            log("Preview: $movies movies and $episodes episodes in ${list.size} titles would be sent. Nothing is changed or saved.")
            for (e in list.take(40)) log("    ${e.first} - ${e.second}")
            if (list.size > 40) log("    ... and ${list.size - 40} more titles")
            if (fresh.isNotEmpty()) {
                log("    Watch dates: ${fresh[0].watchedAt} to ${fresh[fresh.size - 1].watchedAt}")
            }
            message = "Preview: $movies movies, $episodes episodes"
        } else {
            if (!stoppedEarly && !isRepair) {
                // Sync cache: remember how far we have read so the next sync only asks for newer plays.
                if (fullRead) Store.lastFullRead = nowSec()
                if (stamp.isNotEmpty()) Store.traktHistoryStamp = stamp
                if (newest.isNotEmpty()) {
                    val old = Store.traktCursor
                    Store.traktCursor = if (old.isNotEmpty() && old > newest) old else newest
                }
            }
            if (isRepair) {
                if (!stoppedEarly) {
                    // Remember which titles were re-sent, so Verify does not offer them again if the numbers still differ.
                    StateFiles.addGapTried(repair!!)
                    StateFiles.saveGapKeys(emptySet())
                }
                log("Repair done. Run Verify again to check the result.")
            } else {
                Store.lastSync = nowStamp()
                Store.lastMovies = movies.toLong()
                Store.lastEpisodes = episodes.toLong()
            }
            log("Done. Simkl added $movies movies and $episodes episodes.")
            if (movies + episodes == 0 && fresh.isNotEmpty()) {
                log("Note: Simkl ignores plays already marked watched, so their existing dates are kept.")
            }
            message = if (stoppedEarly) {
                "Stopped early at Simkl's daily limit: $movies movies, $episodes episodes sent"
            } else if (isRepair) {
                "Repair: $movies movies and $episodes episodes added"
            } else {
                "$movies movies and $episodes episodes added"
            }
        }
        logRequests()
        return SyncResult(
            true, message, movies, episodes,
            read = entries.size, toSend = fresh.size, unmatched = top(runNames),
            simklLeft = lastLeft, nothingNew = fresh.isEmpty(), sent = top(sent), rescued = rescuedNames.distinct()
        )
    }
}
