package com.orewa.traktsimklsync.core.retry

import com.orewa.traktsimklsync.core.batch.lookup
import com.orewa.traktsimklsync.core.engine.SyncEngine
import com.orewa.traktsimklsync.core.util.jstr
import com.orewa.traktsimklsync.data.accounts.SimklAccount
import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.simkl.Simkl
import org.json.JSONArray
import org.json.JSONObject
import java.util.TreeMap
import java.util.TreeSet

/** Some episodes of ONE season of a show item, sent on their own. */
class Seg(val ri: RetryItem, val season: Int, val numbers: List<Int>) {
    /** Unique within one request: the item, the season and its first episode (Simkl echoes these back in not_found). */
    val id: String get() = ri.key + "|" + season + "|" + numbers[0]
}

/**
 * What [Salvage] found. [matched] and [failed] map an item key to "season:number" episodes. Episodes in neither were
 * not tried (Simkl's daily limit was almost used up): leave them alone for the next sync.
 */
class SalvageResult(
    val matched: Map<String, Set<String>>,
    val failed: Map<String, Set<String>>,
    val stopped: Boolean
)

/**
 * For a show Simkl refuses as a whole in every form: find which seasons, and then which episodes, Simkl does accept.
 * One episode or season Simkl cannot map can get the whole show reported as not found, so a long-running anime with a
 * brand new episode would stay unmatched forever even though 99% of it is fine. The show is sent again in pieces,
 * season by season; a piece Simkl refuses is cut in half and both halves are sent again, and so on down to single
 * episodes. A show with no accepted piece in the first two rounds is given up on (it is probably not in Simkl at all),
 * so a title Simkl does not know costs only two sends. The pieces keep the item's own ids, numbering and watch dates,
 * so nothing is marked on Simkl that the normal send would not have marked.
 */
object Salvage {
    private const val MAX_ROUNDS = 12
    private const val GROUP_EPISODES = 600

    /** Most Simkl requests one salvage run may use (Simkl's daily limit is shared with the normal sync). */
    private const val MAX_REQUESTS = 40

    internal fun seasonSegs(ri: RetryItem): List<Seg> {
        val out = ArrayList<Seg>()
        val seasons = ri.item.optJSONArray("seasons") ?: return out
        for (i in 0 until seasons.length()) {
            val s = seasons.optJSONObject(i) ?: continue
            val sn = s.optInt("number", -1)
            if (sn < 0) continue
            val eps = s.optJSONArray("episodes") ?: continue
            val nums = ArrayList<Int>()
            for (j in 0 until eps.length()) {
                val e = eps.optJSONObject(j) ?: continue
                val n = e.optInt("number", -1)
                if (n >= 0) nums.add(n)
            }
            if (nums.isNotEmpty()) {
                nums.sort()
                out.add(Seg(ri, sn, nums))
            }
        }
        return out
    }

    /** The piece cut into two non-empty halves, or an empty list when it is a single episode. */
    internal fun halves(sg: Seg): List<Seg> {
        if (sg.numbers.size < 2) return emptyList()
        val mid = sg.numbers.size / 2
        return listOf(
            Seg(sg.ri, sg.season, sg.numbers.subList(0, mid).toList()),
            Seg(sg.ri, sg.season, sg.numbers.subList(mid, sg.numbers.size).toList())
        )
    }

    private fun epMap(ri: RetryItem): Map<String, JSONObject> {
        val m = HashMap<String, JSONObject>()
        val seasons = ri.item.optJSONArray("seasons") ?: return m
        for (i in 0 until seasons.length()) {
            val s = seasons.optJSONObject(i) ?: continue
            val sn = s.optInt("number", -1)
            val eps = s.optJSONArray("episodes") ?: continue
            for (j in 0 until eps.length()) {
                val e = eps.optJSONObject(j) ?: continue
                m[sn.toString() + ":" + e.optInt("number", -1)] = e
            }
        }
        return m
    }

    /** The show item with only this piece's episodes (same ids, title, year and numbering flag). */
    internal fun segItem(sg: Seg, eps: Map<String, JSONObject>): JSONObject {
        val c = JSONObject()
        val keys = sg.ri.item.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k != "seasons") c.put(k, sg.ri.item.get(k))
        }
        val epArr = JSONArray()
        for (n in sg.numbers) {
            val e = eps[sg.season.toString() + ":" + n]
            if (e != null) epArr.put(e)
        }
        val so = JSONObject()
        so.put("number", sg.season)
        so.put("episodes", epArr)
        val sa = JSONArray()
        sa.put(so)
        c.put("seasons", sa)
        return c
    }

    /** The piece id of a not_found entry that Simkl echoed back (item key + season + first episode), or null. */
    internal fun segIdOf(key: String, entry: JSONObject): String? {
        val seasons = entry.optJSONArray("seasons") ?: return null
        val s0 = seasons.optJSONObject(0) ?: return null
        val sn = s0.optInt("number", -1)
        val eps = s0.optJSONArray("episodes") ?: return null
        val e0 = eps.optJSONObject(0) ?: return null
        val en = e0.optInt("number", -1)
        if (sn < 0 || en < 0) return null
        return key + "|" + sn + "|" + en
    }

    /** "S1E5-9, S22E3" from "season:number" keys (at most [limit] parts shown). */
    fun rangesText(keys: Collection<String>, limit: Int = 8): String {
        val bySeason = TreeMap<Int, TreeSet<Int>>()
        for (k in keys) {
            val p = k.split(":")
            if (p.size != 2) continue
            val s = p[0].toIntOrNull() ?: continue
            val n = p[1].toIntOrNull() ?: continue
            var set = bySeason[s]
            if (set == null) {
                set = TreeSet<Int>()
                bySeason[s] = set
            }
            set.add(n)
        }
        val parts = ArrayList<String>()
        for ((s, set) in bySeason) {
            var start = -1
            var prev = -1
            for (n in set) {
                if (start < 0) {
                    start = n
                    prev = n
                } else if (n == prev + 1) {
                    prev = n
                } else {
                    parts.add(part(s, start, prev))
                    start = n
                    prev = n
                }
            }
            if (start >= 0) parts.add(part(s, start, prev))
        }
        val shown = parts.take(limit).joinToString(", ")
        return if (parts.size > limit) shown + ", ... (+" + (parts.size - limit) + " more)" else shown
    }

    private fun part(season: Int, from: Int, to: Int): String =
        if (from == to) "S${season}E$from" else "S${season}E$from-$to"

    private class Round(val failed: Set<String>, val sent: Set<String>, val stopped: Boolean, val capped: Boolean)

    /** Sends the pieces in groups of at most 600 episodes and says which ones Simkl refused. Never throws on a bad answer. */
    private fun sendSegs(
        acc: SimklAccount,
        segs: List<Seg>,
        eps: Map<String, Map<String, JSONObject>>,
        tally: RetryTally,
        budget: IntArray
    ): Round {
        val failed = HashSet<String>()
        val sent = HashSet<String>()
        var stopped = false
        var capped = false
        var i = 0
        while (i < segs.size) {
            Cancel.check()
            if (budget[0] <= 0) {
                capped = true
                break
            }
            val group = ArrayList<Seg>()
            var n = 0
            while (i < segs.size && (group.isEmpty() || n + segs[i].numbers.size <= GROUP_EPISODES)) {
                group.add(segs[i])
                n += segs[i].numbers.size
                i++
            }
            val arr = JSONArray()
            val idx = HashMap<String, String>()
            val titleSeen = HashMap<String, String>()
            val titleAmbiguous = HashSet<String>()
            val groupIds = HashSet<String>()
            val keysInGroup = HashSet<String>()
            for (sg in group) {
                arr.put(segItem(sg, eps.getValue(sg.ri.key)))
                groupIds.add(sg.id)
                keysInGroup.add(sg.ri.key)
                val ids = sg.ri.item.optJSONObject("ids")
                if (ids != null) {
                    val ks = ids.keys()
                    while (ks.hasNext()) {
                        val k = ks.next()
                        val v = jstr(ids, k)
                        if (v != null) idx["show|$k|$v"] = sg.ri.key
                    }
                }
                val t = sg.ri.item.optString("title", "")
                if (t.isNotEmpty()) {
                    val tk = "show|" + t.lowercase()
                    val old = titleSeen[tk]
                    if (old == null) titleSeen[tk] = sg.ri.key else if (old != sg.ri.key) titleAmbiguous.add(tk)
                }
            }
            val payload = JSONObject()
            payload.put("shows", arr)
            budget[0] = budget[0] - 1
            tally.requests++
            val r = Simkl.postHistory(acc, payload)
            val o = r.obj()
            for (sg in group) sent.add(sg.id)
            if ((r.status != 200 && r.status != 201) || o == null || o.optJSONObject("added") == null) {
                SyncEngine.log(
                    "  Simkl answered ${r.status} (or in an unexpected shape) for ${group.size} piece(s); counted as not matched. " +
                        r.body.take(120)
                )
                for (sg in group) failed.add(sg.id)
                continue
            }
            val added = o.optJSONObject("added")
            tally.movies += added?.optInt("movies", 0) ?: 0
            tally.episodes += added?.optInt("episodes", 0) ?: 0

            var untraced = false
            val failAllKeys = HashSet<String>()
            val nf = o.optJSONObject("not_found")
            if (nf != null) {
                val buckets = ArrayList<String>()
                val bit = nf.keys()
                while (bit.hasNext()) buckets.add(bit.next())
                for (b in buckets) {
                    val list = nf.optJSONArray(b) ?: continue
                    for (j in 0 until list.length()) {
                        val e = list.optJSONObject(j) ?: continue
                        val showObj = e.optJSONObject("show")
                        val ids = e.optJSONObject("ids") ?: showObj?.optJSONObject("ids")
                        val title = jstr(e, "title") ?: jstr(showObj, "title")
                        var key = lookup(ids, "show", idx)
                        if (key == null && title != null) {
                            val tk = "show|" + title.lowercase()
                            if (!titleAmbiguous.contains(tk)) key = titleSeen[tk]
                        }
                        if (key == null) {
                            untraced = true
                            continue
                        }
                        val sid = segIdOf(key, e)
                        if (sid != null && groupIds.contains(sid)) failed.add(sid) else failAllKeys.add(key)
                    }
                }
            }
            if (untraced) {
                // Cannot tell which piece it was: do not assume the others worked.
                for (sg in group) failed.add(sg.id)
            } else {
                for (sg in group) if (failAllKeys.contains(sg.ri.key)) failed.add(sg.id)
            }
            val left = r.header("x-ratelimit-remaining")?.toIntOrNull()
            if (left != null) tally.left = left
            if (left != null && left <= 2 && i < segs.size) {
                stopped = true
                break
            }
        }
        return Round(failed, sent, stopped, capped)
    }

    fun run(acc: SimklAccount, items: List<RetryItem>, tally: RetryTally): SalvageResult {
        val eps = HashMap<String, Map<String, JSONObject>>()
        for (ri in items) eps[ri.key] = epMap(ri)
        val matched = HashMap<String, HashSet<String>>()
        val failed = HashMap<String, HashSet<String>>()
        val anyOk = HashSet<String>()
        val budget = intArrayOf(MAX_REQUESTS)

        fun add(into: HashMap<String, HashSet<String>>, sg: Seg) {
            var set = into[sg.ri.key]
            if (set == null) {
                set = HashSet<String>()
                into[sg.ri.key] = set
            }
            for (n in sg.numbers) set.add(sg.season.toString() + ":" + n)
        }

        val firstSegs = ArrayList<Seg>()
        for (ri in items) firstSegs.addAll(seasonSegs(ri))
        var segs: List<Seg> = firstSegs
        var stopped = false
        var round = 1
        while (segs.isNotEmpty() && round <= MAX_ROUNDS && !stopped) {
            SyncEngine.log("  Piece check, round $round: ${segs.size} piece(s)...")
            val res = sendSegs(acc, segs, eps, tally, budget)
            val next = ArrayList<Seg>()
            var okPieces = 0
            for (sg in segs) {
                if (!res.sent.contains(sg.id)) {
                    // Never sent: out of requests for this run (give up on it) or Simkl's daily limit (leave it for later).
                    if (res.capped) add(failed, sg)
                    continue
                }
                if (res.failed.contains(sg.id)) {
                    val canSplit = sg.numbers.size > 1 && (round <= 2 || anyOk.contains(sg.ri.key))
                    if (canSplit) next.addAll(halves(sg)) else add(failed, sg)
                } else {
                    add(matched, sg)
                    anyOk.add(sg.ri.key)
                    okPieces++
                }
            }
            SyncEngine.log("    $okPieces piece(s) accepted, ${next.size} cut in half for the next round")
            if (res.stopped) stopped = true
            segs = next
            round++
        }
        if (!stopped) for (sg in segs) add(failed, sg)
        return SalvageResult(matched, failed, stopped)
    }
}
