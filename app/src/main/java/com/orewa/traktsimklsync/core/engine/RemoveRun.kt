package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.batch.CHUNK
import com.orewa.traktsimklsync.core.batch.failedKeys
import com.orewa.traktsimklsync.core.model.Play
import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.data.store.TitleRules
import com.orewa.traktsimklsync.net.http.SyncError
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.net.trakt.Trakt

/** Things that can be taken off one Simkl account, waiting for the person to tick them. */
class RemovalPlan(val accountId: String, val label: String, val plays: List<Play>)

/** Finds plays deleted on Trakt, and removes chosen items from Simkl (also used by Undo). Trakt is only read. */
internal object RemoveRun {
    private fun log(m: String) = SyncEngine.log(m)

    fun scan(): SyncResult {
        val accounts = SimklAccounts.usable()
        if (!Store.traktConnected) throw SyncError("Connect Trakt first.")
        if (accounts.isEmpty()) throw SyncError("Connect a Simkl account first.")
        log("Reading your full Trakt history...")
        val read = Trakt.history(null, { m -> log(m) })
        val expected = read.expected
        if (expected != null && read.raw < expected) {
            throw SyncError("Trakt sent ${read.raw} of $expected plays, so nothing was compared. Try again.")
        }
        val current = read.plays.map { it.id }.toHashSet()
        val plans = ArrayList<RemovalPlan>()
        var unknown = 0
        for (acc in accounts) {
            SyncEngine.checkStop()
            val synced = acc.files.syncedSet()
            val ledger = acc.files.loadLedger()
            if (read.plays.isEmpty() && ledger.isNotEmpty()) {
                throw SyncError("Trakt returned an empty history, so nothing was compared.")
            }
            for (p in read.plays) {
                if (synced.contains(p.id) && !ledger.containsKey(p.id)) ledger[p.id] = LedgerEntry(p, 0L)
            }
            acc.files.saveLedger(ledger)
            unknown += synced.toSet().count { it !in current && !ledger.containsKey(it) }
            val missing = Ledger.missing(ledger.values, read.plays)
            if (missing.isNotEmpty()) plans.add(RemovalPlan(acc.id, acc.label, missing))
        }
        SyncEngine.pendingRemovals = plans
        val found = plans.sumOf { it.plays.size }
        var m = "Sync record updated. $found item(s) on Simkl were deleted from Trakt."
        if (unknown > 0) m += " $unknown older deleted play(s) were sent before this record existed and can't be identified."
        log(m)
        return SyncResult(true, m, 0, 0, read = read.plays.size)
    }

    /** [undo] keeps the ids marked as sent, so the next sync does not put the items straight back. */
    fun remove(plans: List<RemovalPlan>, undo: Boolean): SyncResult {
        var movies = 0
        var episodes = 0
        var skipped = 0
        SyncEngine.progressDone = 0
        SyncEngine.progressTotal = plans.sumOf { (it.plays.size + CHUNK - 1) / CHUNK }
        for (plan in plans) {
            val acc = SimklAccounts.get(plan.accountId) ?: continue
            val overrides = acc.files.loadOverrides()
            val modes = acc.files.loadRetryModes()
            // Titles that Simkl only took in another shape can't be removed reliably.
            val plays = plan.plays.filter { it.key !in modes }.sortedBy { it.key }
            skipped += plan.plays.size - plays.size
            for (chunk in plays.chunked(CHUNK)) {
                SyncEngine.checkStop()
                val (b, body) = removalBody(chunk, Store.useTvdbAnime, overrides, TitleRules.matchIds())
                if (body.length() == 0) continue
                val r = Simkl.postRemove(acc, body)
                val o = r.obj()
                val deleted = o?.optJSONObject("deleted")
                if ((r.status != 200 && r.status != 201) || o == null || deleted == null) {
                    throw SyncError("Simkl returned ${r.status}: ${r.body.take(150)}", transient = r.status >= 500)
                }
                movies += deleted.optInt("movies", 0)
                episodes += deleted.optInt("episodes", 0)
                // Episodes Simkl does not know are not on it, so there is nothing left to remove for them.
                o.optJSONObject("not_found")?.remove("episodes")
                val failed = failedKeys(o, b.index, b.titleIndex)
                val bad = HashSet(failed.keys)
                if (failed.unmatched > 0) {
                    for (p in chunk) if ((if (p.isMovie) "movie" else "show") in failed.untracedKinds) bad.add(p.key)
                }
                val done = chunk.filter { it.key !in bad }.map { Ledger.itemKey(it) }.toHashSet()
                skipped += chunk.size - done.size
                val ledger = acc.files.loadLedger()
                val ids = ledger.values.filter { Ledger.itemKey(it.play) in done }.map { it.play.id }
                for (id in ids) ledger.remove(id)
                acc.files.saveLedger(ledger)
                if (undo) {
                    acc.files.addUndone(ids)
                } else {
                    val synced = acc.files.syncedSet()
                    synced.removeAll(ids)
                    acc.files.commitSynced(synced)
                }
                SyncEngine.progressDone = SyncEngine.progressDone + 1
            }
        }
        var m = "Removed from Simkl: $movies movies, $episodes episodes."
        if (skipped > 0) m += " $skipped item(s) could not be removed; take them off on simkl.com."
        if (undo) m += " They stay held back until you choose 'Send undone items again'."
        log(m)
        return SyncResult(true, m, 0, 0)
    }

    /** Keeps these plays from being sent, until "Send undone again". */
    fun holdBack(ids: List<Long>) {
        for (acc in SimklAccounts.usable()) {
            val synced = acc.files.syncedSet()
            synced.addAll(ids)
            acc.files.commitSynced(synced)
            acc.files.addUndone(ids)
        }
    }

    fun releaseUndone(): Int {
        var n = 0
        for (acc in SimklAccounts.all()) {
            val ids = acc.files.loadUndone()
            if (ids.isEmpty()) continue
            n += ids.size
            val synced = acc.files.syncedSet()
            synced.removeAll(ids)
            acc.files.commitSynced(synced)
            acc.files.clearUndone()
            acc.resetCursor()
        }
        return n
    }
}
