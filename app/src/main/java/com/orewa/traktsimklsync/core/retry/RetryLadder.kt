package com.orewa.traktsimklsync.core.retry

import com.orewa.traktsimklsync.core.batch.failedKeys
import com.orewa.traktsimklsync.core.engine.SyncEngine
import com.orewa.traktsimklsync.core.util.jstr
import com.orewa.traktsimklsync.data.accounts.SimklAccount
import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.report.diag.Diag
import org.json.JSONArray
import org.json.JSONObject

/** A title Simkl could not match, queued to be retried in other forms. */
class RetryItem(
    val key: String,
    val hist: List<Long>,
    /** The base item (the form every first try uses). */
    val item: JSONObject,
    val title: String,
    val eps: Int,
    val isMovie: Boolean,
    val epIds: Map<String, String>,
    /** "season:number" -> Trakt history ids of the plays of that episode (used to keep the parts that do match). */
    val epHist: Map<String, List<Long>> = emptyMap()
)

/** One item reshaped for a retry step, and the request list it goes in ("movies", "shows" or "anime"). */
class Attempt(val ri: RetryItem, val item: JSONObject, val bucket: String)

class SendResult(val failed: Set<String>, val attempted: Set<String>, val stopped: Boolean)

class RetryOutcome(val fixed: List<Pair<RetryItem, String>>, val failed: List<RetryItem>, val stopped: Boolean)

class RetryTally {
    var movies = 0
    var episodes = 0
    var left: Int? = null

    /** Simkl requests spent by the retry steps and the piece check in this run (they share a cap). */
    var requests = 0
}

/**
 * Re-sends titles Simkl put in not_found, one step at a time (see RetryShape.STEPS); only titles that still
 * fail go on to the next step. A step that worked is remembered so later syncs send that form first.
 */
object RetryLadder {
    fun run(
        acc: SimklAccount,
        items: List<RetryItem>,
        overrides: MutableSet<String>,
        modes: MutableMap<String, String>,
        tally: RetryTally,
        /** Called after every step so what was learned survives a Stop or an error. */
        persist: () -> Unit
    ): RetryOutcome {
        val fixed = ArrayList<Pair<RetryItem, String>>()
        var pending: List<RetryItem> = items
        var stopped = false
        for (step in RetryShape.STEPS) {
            if (pending.isEmpty() || stopped) break
            if (tally.requests >= MAX_REQUESTS) {
                SyncEngine.log("The retry steps used $MAX_REQUESTS Simkl requests this run; the rest wait for the next try.")
                break
            }
            val attempts = ArrayList<Attempt>()
            val flip = step.endsWith(RetryShape.FLIP)
            for (ri in pending) {
                if (!flip && modes[ri.key] == step) continue // the normal send already used this form
                val shaped = RetryShape.apply(step, ri.item, ri.epIds, ri.isMovie) ?: continue
                attempts.add(Attempt(ri, shaped, RetryShape.bucketFor(step, ri.isMovie)))
            }
            if (attempts.isEmpty()) continue
            SyncEngine.log("Retry ${RetryShape.label(step)}: ${attempts.size} title(s)...")
            val res = sendStep(acc, attempts, tally)
            val next = ArrayList<RetryItem>()
            var ok = 0
            for (ri in pending) {
                if (!res.attempted.contains(ri.key) || res.failed.contains(ri.key)) {
                    next.add(ri)
                    continue
                }
                ok++
                fixed.add(Pair(ri, step))
                if (step == "other-numbering") {
                    if (overrides.contains(ri.key)) overrides.remove(ri.key) else overrides.add(ri.key)
                    modes.remove(ri.key)
                } else if (flip) {
                    // The other numbering AND this form: remember both for the next syncs.
                    if (overrides.contains(ri.key)) overrides.remove(ri.key) else overrides.add(ri.key)
                    modes[ri.key] = step.removeSuffix(RetryShape.FLIP)
                } else {
                    modes[ri.key] = step
                }
            }
            SyncEngine.log("  $ok of ${attempts.size} matched")
            pending = next
            if (res.stopped) stopped = true
            persist()
        }
        return RetryOutcome(fixed, pending, stopped)
    }

    private const val GROUP_EPISODES = 600
    private const val PROBE_MIN_EPISODES = 30

    /** Most Simkl requests the retry steps may use per account and run (the daily allowance is 500 on a free account). */
    const val MAX_REQUESTS = 40

    /**
     * Sends one step. A step with more than 600 episodes in all would need several Simkl requests, and most of those
     * titles fail this form anyway. So the big titles are first asked about with ONE episode each (all in one request);
     * only the ones Simkl knows in this form are then sent in full. A title that fails the probe is counted as not
     * matched. This saves requests from Simkl's daily allowance.
     */
    private fun sendStep(acc: SimklAccount, attempts: List<Attempt>, tally: RetryTally): SendResult {
        var total = 0
        for (a in attempts) total += a.ri.eps
        if (total <= GROUP_EPISODES) return sendAttempts(acc, attempts, tally)
        val probes = ArrayList<Attempt>()
        val probedKeys = HashSet<String>()
        for (a in attempts) {
            if (a.ri.isMovie || a.ri.eps <= PROBE_MIN_EPISODES) continue
            val p = RetryShape.probeOf(a.item) ?: continue
            val small = RetryItem(a.ri.key, a.ri.hist, a.ri.item, a.ri.title, 1, a.ri.isMovie, a.ri.epIds)
            probes.add(Attempt(small, p, a.bucket))
            probedKeys.add(a.ri.key)
        }
        if (probes.size < 2) return sendAttempts(acc, attempts, tally)
        SyncEngine.log("  Checking ${probes.size} large title(s) with one episode each before sending them in full...")
        val pr = sendAttempts(acc, probes, tally)
        if (pr.stopped) return SendResult(pr.failed, pr.attempted, true)
        val full = ArrayList<Attempt>()
        for (a in attempts) if (!probedKeys.contains(a.ri.key) || !pr.failed.contains(a.ri.key)) full.add(a)
        val skipped = attempts.size - full.size
        if (skipped > 0) SyncEngine.log("  $skipped title(s) are not known in this form: not sent in full (saves Simkl requests).")
        val fr = if (full.isEmpty()) SendResult(emptySet(), emptySet(), false) else sendAttempts(acc, full, tally)
        val failed = HashSet<String>(fr.failed)
        val attempted = HashSet<String>(fr.attempted)
        for (a in attempts) {
            if (probedKeys.contains(a.ri.key) && pr.failed.contains(a.ri.key)) {
                failed.add(a.ri.key)
                attempted.add(a.ri.key)
            }
        }
        return SendResult(failed, attempted, fr.stopped)
    }

    private fun kindOf(bucket: String): String = if (bucket == "movies") "movie" else "show"

    /**
     * Sends attempts in groups of at most 600 episodes. Never throws on a bad answer: the group just counts as
     * not matched. An item only counts as matched when Simkl answered properly and did not list it in not_found.
     */
    private fun sendAttempts(acc: SimklAccount, attempts: List<Attempt>, tally: RetryTally): SendResult {
        val failed = HashSet<String>()
        val attempted = HashSet<String>()
        var stopped = false
        var rawLogged = false
        var i = 0
        while (i < attempts.size) {
            Cancel.check()
            val group = ArrayList<Attempt>()
            var eps = 0
            while (i < attempts.size && (group.isEmpty() || eps + attempts[i].ri.eps <= GROUP_EPISODES)) {
                group.add(attempts[i])
                eps += attempts[i].ri.eps
                i++
            }
            val buckets = LinkedHashMap<String, JSONArray>()
            val idx = HashMap<String, String>()
            val titleSeen = HashMap<String, String>()
            val titleAmbiguous = HashSet<String>()
            for (a in group) {
                var arr = buckets[a.bucket]
                if (arr == null) {
                    arr = JSONArray()
                    buckets[a.bucket] = arr
                }
                arr.put(a.item)
                val kind = kindOf(a.bucket)
                val ids = a.item.optJSONObject("ids")
                if (ids != null) {
                    val ks = ids.keys()
                    while (ks.hasNext()) {
                        val k = ks.next()
                        val v = jstr(ids, k)
                        if (v != null) idx["$kind|$k|$v"] = a.ri.key
                    }
                }
                val t = a.item.optString("title", "")
                if (t.isNotEmpty()) {
                    val tk = "$kind|" + t.lowercase()
                    val old = titleSeen[tk]
                    if (old == null) titleSeen[tk] = a.ri.key else if (old != a.ri.key) titleAmbiguous.add(tk)
                }
            }
            val titleIdx = HashMap<String, String>()
            for ((t, k) in titleSeen) if (!titleAmbiguous.contains(t)) titleIdx[t] = k
            val payload = JSONObject()
            for ((name, arr) in buckets) payload.put(name, arr)
            val sendStart = System.currentTimeMillis()
            tally.requests++
            val r = Simkl.postHistory(acc, payload)
            Diag.sendMs = Diag.sendMs + (System.currentTimeMillis() - sendStart)
            val o = r.obj()
            for (a in group) attempted.add(a.ri.key)
            if ((r.status != 200 && r.status != 201) || o == null || o.optJSONObject("added") == null) {
                SyncEngine.log(
                    "Simkl answered ${r.status} (or in an unexpected shape) for ${group.size} title(s) in this step; " +
                        "counted as not matched. " + r.body.take(160)
                )
                for (a in group) failed.add(a.ri.key)
                continue
            }
            val added = o.optJSONObject("added")
            tally.movies += added?.optInt("movies", 0) ?: 0
            tally.episodes += added?.optInt("episodes", 0) ?: 0
            val f = failedKeys(o, idx, titleIdx)
            failed.addAll(f.keys)
            if (f.unmatched > 0) {
                SyncEngine.log("  (${f.unmatched} not-found item(s) could not be traced to a title; not counting that kind as matched)")
                for (a in group) if (f.untracedKinds.contains(kindOf(a.bucket))) failed.add(a.ri.key)
            }
            if (!rawLogged && (f.keys.isNotEmpty() || f.unmatched > 0)) {
                SyncEngine.log("  Simkl not_found sample: " + (o.optJSONObject("not_found")?.toString()?.take(300) ?: "?"))
                rawLogged = true
            }
            val left = r.header("x-ratelimit-remaining")?.toIntOrNull()
            if (left != null) tally.left = left
            if (left != null && left <= 2 && i < attempts.size) {
                stopped = true
                break
            }
        }
        return SendResult(failed, attempted, stopped)
    }
}
