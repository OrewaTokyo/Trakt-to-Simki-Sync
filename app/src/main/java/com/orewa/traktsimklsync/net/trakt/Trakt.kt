package com.orewa.traktsimklsync.net.trakt

import com.orewa.traktsimklsync.core.model.Play
import com.orewa.traktsimklsync.core.model.WatchedTitle
import com.orewa.traktsimklsync.core.util.jstr
import com.orewa.traktsimklsync.core.util.nowSec
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.http.Net
import com.orewa.traktsimklsync.net.http.Resp
import com.orewa.traktsimklsync.net.http.StreamResult
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import org.json.JSONObject

/** What a history read returned: the usable plays, how many entries Trakt sent, and how many were unusable. */
class HistoryRead(val plays: List<Play>, val raw: Int, val skipped: Int, val expected: Int? = null)

/** Read-only Trakt access. See Guard: only a few GET reads are allowed on the data API. */
object Trakt {
    const val API = "https://api.trakt.tv"

    /** Every OAuth route (sign-in, refresh) lives on the auth host. */
    const val AUTH = "https://auth.trakt.tv"

    /** What a Trakt status means for the person, or null when there is nothing clearer to say than the number. */
    fun problem(status: Int): String? = when (status) {
        403 -> "Trakt refused this app (403). Check the Client ID, and that your GitHub account is linked at developer.trakt.tv/apps."
        420 -> "Your Trakt account is over one of its limits (420). Check your list and history sizes on Trakt."
        423 -> "Your Trakt account is locked (423). Contact Trakt support."
        426 -> "Trakt only allows this with VIP (426)."
        else -> null
    }

    fun headers(token: String? = null): Map<String, String> {
        val h = HashMap<String, String>()
        h["trakt-api-version"] = "2"
        h["trakt-api-key"] = Store.traktClientId
        if (token != null) {
            h["Authorization"] = "Bearer $token"
        }
        return h
    }

    /** Trakt deprecated the client secret (new apps have none). Send it only if an older app still has one. */
    fun withOptionalSecret(body: JSONObject): JSONObject {
        val secret = Store.traktClientSecret
        if (secret.isNotEmpty()) {
            body.put("client_secret", secret)
        }
        return body
    }

    fun saveTokens(o: JSONObject) {
        val created = o.optLong("created_at", nowSec())
        // Refresh tokens are single-use: always keep the newest one. Saved in one write.
        val refresh = if (o.isNull("refresh_token")) "" else o.getString("refresh_token")
        Store.setTraktTokens(o.getString("access_token"), refresh, created + o.optLong("expires_in", 86400L))
    }

    fun ensureToken(force: Boolean = false): String = synchronized(Store.tokenLock) {
        val access = Store.traktAccess
        if (access.isEmpty()) {
            if (Store.traktConnected) {
                throw SyncError("The saved Trakt login can't be read on this phone any more. Tap 'Connect Trakt' again.")
            }
            throw SyncError("Trakt is not connected. Tap 'Connect Trakt'.")
        }
        val exp = Store.traktExpires
        if (!force && (exp == 0L || exp - nowSec() > 3600L)) return@synchronized access
        val refresh = Store.traktRefresh
        if (refresh.isEmpty()) throw SyncError("Trakt login expired. Tap 'Connect Trakt' again.")
        val body = JSONObject()
        body.put("refresh_token", refresh)
        body.put("client_id", Store.traktClientId)
        body.put("grant_type", "refresh_token")
        // A login from the browser sign-in renews with its own redirect address and never with a secret.
        val own = Store.traktTokenRedirect
        val redirect = own.ifEmpty { Store.traktRedirect }
        if (redirect.isNotEmpty()) {
            body.put("redirect_uri", redirect)
        }
        val r = Net.call("POST", "$AUTH/oauth/token", headers(), json = if (own.isEmpty()) withOptionalSecret(body) else body)
        if (r.status >= 500 || r.status == 429) {
            throw SyncError("Trakt could not renew the login right now (${r.status}). It will work again later.", transient = true)
        }
        val o = r.obj()
        if (r.status != 200 || o == null || !o.has("access_token")) {
            throw SyncError(
                problem(r.status) ?: "Trakt login could not be renewed (${r.status}). Tap 'Connect Trakt' again. " +
                    "If this keeps happening, enter your Trakt app's redirect URI under API keys."
            )
        }
        saveTokens(o)
        Store.traktAccess
    }

    // Trakt allows about 500 GET calls per 5 minutes per app. Every Trakt read goes through [throttle], which waits
    // when 450 have been made in the last 5 minutes, so a big library plus a backup never runs into a 429.
    private const val WINDOW_MS = 300000L
    private const val MAX_IN_WINDOW = 450
    private val recent = java.util.ArrayDeque<Long>()

    private fun throttle() {
        var warned = false
        while (true) {
            Cancel.check()
            var wait = 0L
            synchronized(recent) {
                val now = System.currentTimeMillis()
                while (recent.isNotEmpty() && now - recent.peekFirst() >= WINDOW_MS) recent.pollFirst()
                if (recent.size < MAX_IN_WINDOW) {
                    recent.addLast(now)
                } else {
                    wait = WINDOW_MS - (now - recent.peekFirst()) + 50L
                }
            }
            if (wait == 0L) return
            if (!warned) {
                warned = true
                com.orewa.traktsimklsync.core.engine.SyncEngine.log(
                    "Waiting up to ${wait / 1000L} s: Trakt allows about 500 reads per 5 minutes and this app is near that."
                )
            }
            Cancel.sleep(minOf(wait, 5000L))
        }
    }

    private fun get(path: String): Resp {
        for (attempt in 0..1) {
            throttle()
            val token = ensureToken(attempt == 1)
            val r = Net.call("GET", API + path, headers(token))
            if (r.status == 401 && attempt == 0) continue
            if (r.status == 429) {
                val wait = r.header("retry-after") ?: "a few"
                throw SyncError("Trakt is rate limiting this app (Trakt allows about 500 reads per 5 minutes). Try again in $wait seconds.", transient = true)
            }
            if (r.status != 200) throw SyncError(problem(r.status) ?: "Trakt $path returned ${r.status}: ${r.body.take(200)}", transient = r.status >= 500)
            return r
        }
        throw SyncError("Trakt rejected the login. Tap 'Connect Trakt' again.")
    }

    /**
     * One read for the anime backup: login renewal and rate-limit handling like [get], but the answer is returned whatever
     * its status is, so the caller can react (for example retry with a smaller page size).
     */
    /** Your totals (plays, minutes watched, ratings...) from Trakt, or null when Trakt does not answer. One read. */
    fun stats(): org.json.JSONObject? {
        val r = readRaw("/users/me/stats")
        return if (r.status == 200) r.obj() else null
    }

    fun readRaw(path: String): Resp {
        for (attempt in 0..1) {
            throttle()
            val token = ensureToken(attempt == 1)
            val r = Net.call("GET", API + path, headers(token))
            if (r.status == 401 && attempt == 0) continue
            if (r.status == 429) {
                val wait = r.header("retry-after") ?: "a few"
                throw SyncError("Trakt is rate limiting this app (Trakt allows about 500 reads per 5 minutes). Try again in $wait seconds.", transient = true)
            }
            return r
        }
        throw SyncError("Trakt rejected the login. Tap 'Connect Trakt' again.")
    }

    /** One streamed GET with login renewal and rate-limit handling. Returns the answer with its pagination header. */
    private fun <T> getStreamPage(path: String, parse: (java.io.InputStream) -> T): StreamResult<T> {
        for (attempt in 0..1) {
            throttle()
            val token = ensureToken(attempt == 1)
            val r = Net.getStream(API + path, headers(token), parse)
            if (r.status == 401 && attempt == 0) continue
            if (r.status == 429) {
                val wait = r.retryAfter ?: "a few"
                throw SyncError("Trakt is rate limiting this app (Trakt allows about 500 reads per 5 minutes). Try again in $wait seconds.", transient = true)
            }
            if (r.status != 200 || r.value == null) throw SyncError(problem(r.status) ?: "Trakt $path returned ${r.status}", transient = r.status >= 500)
            return r
        }
        throw SyncError("Trakt rejected the login. Tap 'Connect Trakt' again.")
    }

    /**
     * Reads every page of one of Trakt's "watched" lists. Since July 2026 these answers are paginated (a request
     * without page/limit returns only the first 100 items) and Trakt caps the page size, so the loop follows the
     * X-Pagination-Page-Count header and stops on an empty page. Titles are de-duplicated by key.
     */
    private fun pagedWatched(path: String, limit: Int, extra: String, isMovie: Boolean): List<WatchedTitle> {
        val out = LinkedHashMap<String, WatchedTitle>()
        var page = 1
        while (page <= 2000) {
            Cancel.check()
            val r = getStreamPage("$path?page=$page&limit=$limit$extra") { WatchedParser.parse(it, isMovie) }
            val items = r.value ?: emptyList()
            for (w in items) {
                var k = w.key
                if (k.endsWith(":")) k = k + "#" + out.size // no id at all: keep it, never merge it with another
                out[k] = w
            }
            val pages = r.pageCount ?: 1
            if (items.isEmpty() || page >= pages) break
            page++
            Cancel.sleep(200L)
        }
        return ArrayList(out.values)
    }

    /** Account name, used to notice when you connect a different Trakt account. "" if Trakt doesn't say. */
    fun accountName(): String {
        val o = get("/users/settings").obj() ?: return ""
        val u = o.optJSONObject("user") ?: return ""
        return jstr(u, "username") ?: jstr(u.optJSONObject("ids"), "slug") ?: ""
    }

    /**
     * One small read that says whether the watch history changed (Trakt's recommended way to avoid
     * re-downloading it). Returns "" if Trakt's answer has no watched markers, which turns the check off.
     */
    fun historyStamp(): String {
        val o = get("/sync/last_activities").obj() ?: return ""
        val m = jstr(o.optJSONObject("movies"), "watched_at") ?: ""
        val e = jstr(o.optJSONObject("episodes"), "watched_at") ?: ""
        if (m.isEmpty() && e.isEmpty()) return ""
        return "$m|$e"
    }

    /** Everything you have watched, one entry per movie (Verify). Read-only, streamed. */
    /** Episodes of your shows airing from [date] (yyyy-MM-dd) for [days] days. */
    fun calendar(date: String, days: Int): JSONArray = get("/calendars/my/shows/$date/$days").arr() ?: JSONArray()

    fun watchedMovies(): List<WatchedTitle> = pagedWatched("/users/me/watched/movies", 250, "", true)

    /** Everything you have watched, one entry per show with its episode count (Verify). Read-only, streamed. */
    fun watchedShows(): List<WatchedTitle> = pagedWatched("/users/me/watched/shows", 100, "&extended=progress", false)

    /**
     * Every play in the account (or since [startAt]), all pages. Each page is reduced to lean [Play] objects
     * right away. Duplicates (a play can shift between pages if the history changes mid-read) are dropped.
     */
    /** [full] adds genres and runtimes. [endAt] limits the read to plays before it. */
    fun history(startAt: String?, log: (String) -> Unit, full: Boolean = false, endAt: String? = null): HistoryRead {
        val out = ArrayList<Play>()
        val seen = HashSet<Long>()
        var raw = 0
        var skipped = 0
        var page = 1
        var expected: Int? = null
        val extra = (if (endAt != null) "&end_at=" + Net.enc(endAt) else "") + (if (full) "&extended=full" else "")
        while (true) {
            Cancel.check()
            val since = if (startAt != null) "&start_at=" + Net.enc(startAt) else ""
            val r = get("/sync/history?page=$page&limit=250$since$extra")
            if (page == 1) expected = r.header("x-pagination-item-count")?.toIntOrNull()
            val arr = r.arr() ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                raw++
                val p = Play.fromJson(o)
                if (p == null) {
                    skipped++
                } else if (seen.add(p.id)) {
                    out.add(p)
                }
            }
            val pages = r.header("x-pagination-page-count")?.toIntOrNull() ?: 1
            log("Trakt history page $page/$pages (${out.size} plays so far)")
            if (page >= pages) break
            page++
            Cancel.sleep(250L)
        }
        return HistoryRead(out, raw, skipped, expected)
    }
}
