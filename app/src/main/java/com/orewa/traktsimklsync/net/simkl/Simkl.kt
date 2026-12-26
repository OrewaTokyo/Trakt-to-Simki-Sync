package com.orewa.traktsimklsync.net.simkl

import com.orewa.traktsimklsync.core.util.jstr
import com.orewa.traktsimklsync.core.util.nowSec
import com.orewa.traktsimklsync.data.accounts.SimklAccount
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.data.store.Usage
import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.http.Net
import com.orewa.traktsimklsync.net.http.Resp
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Simkl AUTH V2: device-code login, access token, refresh token. Every call names the [SimklAccount] it is for:
 * each account uses its own Client ID and login.
 */
object Simkl {
    const val BASE = "https://api.simkl.com"

    /**
     * Simkl allows 1 write (POST) per second per user; going over triggers a throttling block. Every account has its
     * own pace, so two accounts can be sent to at the same time. The gap grows when Simkl pushes back and shrinks again
     * after a run of clean answers.
     */
    private const val MIN_POST_GAP_MS = 1100L
    private const val MAX_POST_GAP_MS = 3000L

    private class Pace {
        @Volatile var lastMs = 0L
        @Volatile var gap = MIN_POST_GAP_MS
        @Volatile var clean = 0
    }

    private val paces = ConcurrentHashMap<String, Pace>()
    private fun paceOf(acc: SimklAccount): Pace = paces.getOrPut(acc.id) { Pace() }

    /** Write requests sent in the current sync (all accounts), and per account. */
    val posts = AtomicInteger(0)
    private val accPosts = ConcurrentHashMap<String, AtomicInteger>()

    /** Starts the request counters of a new run. */
    fun resetPosts() {
        posts.set(0)
        accPosts.clear()
    }

    /** Write requests this account got in the current run. */
    fun postsFor(accountId: String): Int = accPosts[accountId]?.get() ?: 0

    private fun counted(acc: SimklAccount) {
        posts.incrementAndGet()
        accPosts.getOrPut(acc.id) { AtomicInteger(0) }.incrementAndGet()
    }

    fun saveTokens(acc: SimklAccount, o: JSONObject) {
        val refresh = if (o.isNull("refresh_token")) "" else o.getString("refresh_token")
        // No expires_in in the answer = Simkl did not say: remember "unknown" (0) and use the login until Simkl answers 401.
        val expires = if (o.has("expires_in") && !o.isNull("expires_in")) nowSec() + o.optLong("expires_in", 604800L) else 0L
        acc.setTokens(o.getString("access_token"), refresh, expires)
    }

    fun ensureToken(acc: SimklAccount, force: Boolean = false): String = synchronized(Store.tokenLock) {
        val name = acc.label
        val access = acc.access
        if (access.isEmpty()) {
            if (acc.connected) {
                throw SyncError("The saved login of '$name' can't be read on this phone any more. Open Settings and tap Reconnect on it.")
            }
            throw SyncError("'$name' is not connected. Open Settings and tap Connect on it.")
        }
        val exp = acc.expires
        if (!force && (exp == 0L || exp - nowSec() > 86400L)) return@synchronized access
        val refresh = acc.refresh
        if (refresh.isEmpty()) {
            // Nothing to renew with: keep using the login while it is still valid; a 401 will say when it is not.
            if (!force && exp > nowSec()) return@synchronized access
            throw SyncError("The Simkl login of '$name' expired. Open Settings and tap Reconnect on it.")
        }
        val r = Usage.forAccount(acc.id) {
            Net.call(
                "POST", "$BASE/oauth2/token",
                formBody = Net.form(
                    "grant_type" to "refresh_token",
                    "client_id" to acc.clientId,
                    "refresh_token" to refresh
                )
            )
        }
        if (r.status >= 500 || r.status == 429) {
            throw SyncError("Simkl could not renew the login of '$name' right now (${r.status}). It will work again later.", transient = true)
        }
        val o = r.obj()
        if (r.status != 200 || o == null || !o.has("access_token")) {
            throw SyncError("The Simkl login of '$name' could not be renewed (${r.status}). Open Settings and tap Reconnect on it.")
        }
        saveTokens(acc, o)
        acc.access
    }

    /** Daily request allowance per user, by Simkl plan (AUTH V2). */
    fun dailyQuota(plan: String): Int {
        return when (plan) {
            "vip" -> 10000
            "pro" -> 1000
            else -> 500
        }
    }

    private fun pace(acc: SimklAccount) {
        val p = paceOf(acc)
        synchronized(p) {
            val gap = p.gap - (System.currentTimeMillis() - p.lastMs)
            if (gap > 0L) Cancel.sleep(gap)
            p.lastMs = System.currentTimeMillis()
        }
    }

    /** Learns from an answer: slower after a push back, faster again after 25 clean answers. */
    private fun adapt(acc: SimklAccount, status: Int) {
        val p = paceOf(acc)
        if (status == 429 || status == 412) {
            p.gap = minOf(p.gap + 500L, MAX_POST_GAP_MS)
            p.clean = 0
        } else {
            p.clean = p.clean + 1
            if (p.clean >= 25 && p.gap > MIN_POST_GAP_MS) {
                p.gap = maxOf(MIN_POST_GAP_MS, p.gap - 250L)
                p.clean = 0
            }
        }
    }

    /** (account id, plan) of the connected Simkl account, or null if Simkl doesn't say. */
    fun accountInfo(acc: SimklAccount): Pair<String, String>? {
        val token = ensureToken(acc)
        val url = BASE + "/users/settings?client_id=" + Net.enc(acc.clientId) +
            "&app-name=" + Net.APP_NAME + "&app-version=" + Net.APP_VERSION
        val auth = mapOf("Authorization" to "Bearer $token")
        // Simkl's docs list GET /users/settings (older docs used POST): ask with GET, and use POST only if Simkl says 405.
        var r = Usage.forAccount(acc.id) { Net.call("GET", url, auth) }
        if (r.status == 405) {
            pace(acc)
            counted(acc)
            r = Usage.forAccount(acc.id) { Net.call("POST", url, auth, json = JSONObject()) }
        }
        r.header("x-ratelimit-limit")?.toIntOrNull()?.let { acc.requestsLimit = it }
        r.header("x-ratelimit-remaining")?.toIntOrNull()?.let { acc.requestsLeft = it }
        val o = r.obj()
        if (r.status != 200 || o == null) return null
        val acc = o.optJSONObject("account") ?: return null
        val id = jstr(acc, "id") ?: return null
        return Pair(id, jstr(acc, "type") ?: "")
    }

    /** One Simkl POST with the required parameters, 1-per-second pacing, token renewal and limit handling. */
    private fun postApi(acc: SimklAccount, path: String, extraQuery: String, body: Any): Resp {
        for (attempt in 0..1) {
            val token = ensureToken(acc, attempt == 1)
            val url = BASE + path + "?client_id=" + Net.enc(acc.clientId) +
                "&app-name=" + Net.APP_NAME + "&app-version=" + Net.APP_VERSION + extraQuery
            Cancel.check()
            pace(acc)
            counted(acc)
            val r = Usage.forAccount(acc.id) { Net.call("POST", url, mapOf("Authorization" to "Bearer $token"), json = body) }
            adapt(acc, r.status)
            val left = r.header("x-ratelimit-remaining")?.toIntOrNull()
            if (left != null) acc.requestsLeft = left
            r.header("x-ratelimit-limit")?.toIntOrNull()?.let { acc.requestsLimit = it }
            if (r.status == 401 && attempt == 0) continue
            if (r.status == 429 && r.body.contains("limit_exceeded")) {
                val secs = r.header("retry-after")?.toLongOrNull()
                val when0 = if (secs != null) " Try again in about ${(secs + 1799L) / 3600L} hour(s)." else ""
                throw SyncError(
                    "Simkl's daily request limit is used up for '${acc.label}' (free accounts get 500 requests a day; it resets at " +
                        "midnight US Eastern). Your progress is saved.$when0"
                )
            }
            if (r.status == 412) {
                throw SyncError("Simkl refused the request (412) for '${acc.label}': its Client ID is wrong, or writes are temporarily throttled. Wait a few minutes and try again.")
            }
            return r
        }
        throw SyncError("Simkl rejected the login of '${acc.label}'. Open Settings and tap Reconnect on it.")
    }

    fun postHistory(acc: SimklAccount, body: JSONObject): Resp = postApi(acc, "/sync/history", "", body)

    fun postRemove(acc: SimklAccount, body: JSONObject): Resp = postApi(acc, "/sync/history/remove", "", body)

    /** Rates movies / shows (body: movies[], shows[] with rating 1-10, ids, rated_at). Re-rating overwrites. */
    fun postRatings(acc: SimklAccount, body: JSONObject): Resp = postApi(acc, "/sync/ratings", "", body)

    /** Puts movies / shows on a list (body items carry "to": "plantowatch" and ids). */
    fun postAddToList(acc: SimklAccount, body: JSONObject): Resp = postApi(acc, "/sync/add-to-list", "", body)

    /** A title found by [search]. [kind] is "movie", "tv" or "anime". */
    class SearchHit(val simkl: Int, val title: String, val year: Int, val kind: String)

    /**
     * Looks a title up in Simkl's catalog by name (public search: only the Client ID is needed). A movie is searched
     * among movies; a show among TV shows and anime. Returns an empty list when nothing is found or Simkl is not reachable.
     */
    fun search(acc: SimklAccount, query: String, movie: Boolean): List<SearchHit> {
        val out = ArrayList<SearchHit>()
        val kinds = if (movie) listOf("movie") else listOf("tv", "anime")
        for (kind in kinds) {
            Cancel.check()
            val url = BASE + "/search/" + kind + "?q=" + Net.enc(query) + "&limit=8&client_id=" + Net.enc(acc.clientId) +
                "&app-name=" + Net.APP_NAME + "&app-version=" + Net.APP_VERSION
            val r = Usage.forAccount(acc.id) { Net.call("GET", url) }
            val arr = r.arr() ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ids = o.optJSONObject("ids")
                var id = ids?.optInt("simkl", 0) ?: 0
                if (id <= 0) id = ids?.optInt("simkl_id", 0) ?: 0
                if (id <= 0) continue
                out.add(SearchHit(id, o.optString("title", ""), o.optInt("year", 0), kind))
            }
        }
        return out
    }

    /** Looks up watched status for up to 100 titles (Verify). Totals only, no per-episode detail. */
    fun lookupWatched(acc: SimklAccount, items: JSONArray): Resp = postApi(acc, "/sync/watched", "&extended=counters", items)
}
