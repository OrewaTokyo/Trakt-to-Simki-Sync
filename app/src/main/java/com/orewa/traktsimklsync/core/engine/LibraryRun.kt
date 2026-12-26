package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.batch.lookup
import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.core.util.jstr
import com.orewa.traktsimklsync.core.util.normTs
import com.orewa.traktsimklsync.data.accounts.SimklAccount
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.data.store.TitleRules
import com.orewa.traktsimklsync.net.http.Guard
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.net.trakt.TraktBackup
import org.json.JSONArray
import org.json.JSONObject
import java.io.StringWriter

/**
 * The rest of your Trakt library: RATINGS (1-10) and the WATCHLIST, sent to every connected Simkl account.
 * Trakt is only read. Each account remembers what it already got, so only new or changed items are sent
 * (a re-rated title is sent again; Simkl overwrites the old rating). Watchlist titles go to "Plan to watch".
 * Titles you ignored are skipped; titles you matched by hand are sent with their Simkl id.
 */
internal object LibraryRun {
    private const val CHUNK = 300

    private fun log(m: String) = SyncEngine.log(m)

    /** Ids the way Simkl names them: imdb, tmdb, tvdb and the Trakt slug as "traktslug". */
    internal fun idsOf(o: JSONObject?): JSONObject {
        val out = JSONObject()
        if (o == null) return out
        for (k in listOf("imdb", "tmdb", "tvdb")) {
            val v = jstr(o, k)
            if (v != null && v != "0" && v.isNotEmpty()) out.put(k, v)
        }
        val slug = jstr(o, "slug")
        if (slug != null && slug.isNotEmpty()) out.put("traktslug", slug)
        return out
    }

    /** One title of a Trakt list that is ready to send. */
    internal class Entry(val key: String, val movie: Boolean, val rating: Int, val ratedAt: String, val title: String, val year: Int, val ids: JSONObject)

    /** Reads the "movie" / "show" entries of a Trakt list answer (seasons and episodes are not sent). */
    internal fun entriesOf(
        arr: JSONArray, ratings: Boolean, matches: Map<String, Int>, ignored: Set<String>, dropped: Boolean = false
    ): List<Entry> {
        val out = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val type = e.optString("type", "").ifEmpty { if (dropped && e.has("show")) "show" else "" }
            val isMovie = type == "movie"
            if (!isMovie && type != "show") continue
            val m = e.optJSONObject(type) ?: continue
            val traktId = m.optJSONObject("ids")?.optInt("trakt", 0) ?: 0
            if (traktId <= 0) continue
            val key = (if (isMovie) "movie:" else "show:") + traktId
            if (ignored.contains(key)) continue
            val rating = if (ratings) e.optInt("rating", 0) else 0
            if (ratings && (rating < 1 || rating > 10)) continue
            val ids = if (matches.containsKey(key)) JSONObject().put("simkl", matches.getValue(key)) else idsOf(m.optJSONObject("ids"))
            if (ids.length() == 0) continue
            out.add(Entry(key, isMovie, rating, normTs(e.optString(if (ratings) "rated_at" else if (dropped) "hidden_at" else "listed_at", "")) ?: "", m.optString("title", ""), m.optInt("year", 0), ids))
        }
        return out
    }

    private fun itemJson(e: Entry, ratings: Boolean, dropped: Boolean): JSONObject {
        val o = JSONObject()
        o.put("ids", e.ids)
        if (e.title.isNotEmpty()) o.put("title", e.title)
        if (e.year > 0) o.put("year", e.year)
        if (ratings) {
            o.put("rating", e.rating)
            if (e.ratedAt.isNotEmpty()) o.put("rated_at", e.ratedAt)
        } else {
            o.put("to", if (dropped) "dropped" else "plantowatch")
        }
        return o
    }

    private fun sentKey(e: Entry, ratings: Boolean, dropped: Boolean): String =
        if (ratings) e.key + "|" + e.rating else if (dropped) e.key + "|" + e.ratedAt else e.key

    /** [fresh] = start new request counters (false when this runs right after a sync, which keeps counting). */
    fun run(kind: String, fresh: Boolean = true): SyncResult {
        val ratings = kind == "ratings"
        val dropped = kind == "dropped"
        val what = if (ratings) "ratings" else if (dropped) "dropped shows" else "watchlist"
        if (!Store.traktConnected) throw com.orewa.traktsimklsync.net.http.SyncError("Connect Trakt first.")
        val accounts = SimklAccounts.all().filter { it.connected && (!dropped || it.filter.shows || it.filter.anime) }
        if (accounts.isEmpty()) throw com.orewa.traktsimklsync.net.http.SyncError("Connect a Simkl account first.")
        if (fresh) {
            Guard.traktReads.set(0)
            Simkl.resetPosts()
        }

        log("Reading your Trakt $what...")
        val sw = StringWriter()
        TraktBackup.streamArray(
            if (ratings) "/users/me/ratings" else if (dropped) "/users/hidden/dropped?type=show" else "/users/me/watchlist", sw
        )
        val all = entriesOf(JSONArray(sw.toString()), ratings, TitleRules.matchIds(), TitleRules.ignoredKeys(), dropped)
        log("${all.size} movie/show $what on Trakt.")
        SyncEngine.progressDone = 0
        SyncEngine.progressTotal = accounts.size

        var sentTotal = 0
        var failedAccounts = 0
        val notes = StringBuilder()
        for (acc in accounts) {
            SyncEngine.checkStop()
            val label = if (accounts.size > 1) acc.label else null
            try {
                val n = SyncEngine.withTag(label) { sendTo(acc, all, ratings, dropped, what) }
                sentTotal += n
                notes.append(acc.label).append(": ").append(n).append(" sent\n")
            } catch (e: com.orewa.traktsimklsync.net.http.StopRequested) {
                throw e
            } catch (e: Exception) {
                failedAccounts++
                notes.append(acc.label).append(": failed - ").append(e.message ?: e.toString()).append("\n")
                SyncEngine.withTag(label) { log("ERROR: " + (e.message ?: e.toString())) }
            }
            SyncEngine.progressDone = SyncEngine.progressDone + 1
        }
        val detail = notes.toString().trim()
        val m = if (failedAccounts == 0) {
            "Sent $sentTotal $what to ${accounts.size} Simkl account(s)."
        } else {
            "Sent $sentTotal $what; $failedAccounts account(s) failed (see the log)."
        }
        log(m)
        return SyncResult(failedAccounts == 0, m, 0, 0, detail = detail)
    }

    /** Sends what this account has not got yet. Returns how many items were accepted. */
    private fun sendTo(acc: SimklAccount, all: List<Entry>, ratings: Boolean, dropped: Boolean, what: String): Int {
        val fileName = if (ratings) "ratings_sent.txt" else if (dropped) "dropped_sent.txt" else "watchlist_sent.txt"
        val done = acc.files.loadLibrarySet(fileName)
        val todo = all.filter { !done.contains(sentKey(it, ratings, dropped)) }
        if (todo.isEmpty()) {
            log("Nothing new to send.")
            return 0
        }
        log("Sending ${todo.size} $what...")
        var accepted = 0
        var start = 0
        while (start < todo.size) {
            SyncEngine.checkStop()
            val part = todo.subList(start, minOf(start + CHUNK, todo.size))
            start += CHUNK
            val movies = JSONArray()
            val shows = JSONArray()
            val idx = HashMap<String, String>()
            val byKey = HashMap<String, Entry>()
            for (e in part) {
                (if (e.movie) movies else shows).put(itemJson(e, ratings, dropped))
                byKey[e.key] = e
                val ks = e.ids.keys()
                while (ks.hasNext()) {
                    val k = ks.next()
                    idx[(if (e.movie) "movie" else "show") + "|" + k + "|" + e.ids.get(k)] = e.key
                }
            }
            val body = JSONObject()
            if (movies.length() > 0) body.put("movies", movies)
            if (shows.length() > 0) body.put("shows", shows)
            val r = if (ratings) Simkl.postRatings(acc, body) else Simkl.postAddToList(acc, body)
            val o = r.obj()
            if ((r.status != 200 && r.status != 201) || o == null) {
                throw com.orewa.traktsimklsync.net.http.SyncError("Simkl answered ${r.status}: ${r.body.take(150)}")
            }
            val refused = HashSet<String>()
            val nf = o.optJSONObject("not_found")
            if (nf != null) {
                for (bucket in listOf("movies", "shows")) {
                    val list = nf.optJSONArray(bucket) ?: continue
                    for (j in 0 until list.length()) {
                        val x = list.optJSONObject(j) ?: continue
                        val key = lookup(x.optJSONObject("ids"), if (bucket == "movies") "movie" else "show", idx)
                        if (key != null) refused.add(key)
                    }
                }
            }
            for (e in part) {
                if (refused.contains(e.key)) continue
                done.add(sentKey(e, ratings, dropped))
                accepted++
            }
            if (refused.isNotEmpty()) log("Simkl could not find ${refused.size} title(s); they are tried again next time.")
            acc.files.saveLibrarySet(fileName, done)
        }
        return accepted
    }
}
