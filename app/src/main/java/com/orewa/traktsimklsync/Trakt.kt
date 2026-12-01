package com.orewa.traktsimklsync

import org.json.JSONArray
import org.json.JSONObject

/** Read-only Trakt access. See Guard in Net.kt: only GET /sync/history is allowed on the data API. */
object Trakt {
    /** Data API. The app only ever reads /sync/history from here. */
    const val API = "https://api.trakt.tv"

    /** Every OAuth route (sign-in, refresh) lives on the auth host. */
    const val AUTH = "https://auth.trakt.tv"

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
        if (access.isEmpty()) throw SyncError("Trakt is not connected. Tap 'Connect Trakt'.")
        if (!force && Store.traktExpires - nowSec() > 3600L) return@synchronized access
        val refresh = Store.traktRefresh
        if (refresh.isEmpty()) throw SyncError("Trakt login expired. Tap 'Connect Trakt' again.")
        val body = JSONObject()
        body.put("refresh_token", refresh)
        body.put("client_id", Store.traktClientId)
        body.put("grant_type", "refresh_token")
        if (Store.traktRedirect.isNotEmpty()) {
            body.put("redirect_uri", Store.traktRedirect)
        }
        val r = Net.call("POST", "$AUTH/oauth/token", headers(), json = withOptionalSecret(body))
        val o = r.obj()
        if (r.status != 200 || o == null || !o.has("access_token")) {
            throw SyncError(
                "Trakt login could not be renewed (${r.status}). Tap 'Connect Trakt' again. " +
                    "If this keeps happening, enter your Trakt app's redirect URI under API keys."
            )
        }
        saveTokens(o)
        Store.traktAccess
    }

    private fun get(path: String): Resp {
        for (attempt in 0..1) {
            val token = ensureToken(attempt == 1)
            val r = Net.call("GET", API + path, headers(token))
            if (r.status == 401 && attempt == 0) continue
            if (r.status == 429) {
                val wait = r.header("retry-after") ?: "a few"
                throw SyncError("Trakt is rate limiting this app (about 1000 reads per 5 minutes). Try again in $wait seconds.")
            }
            if (r.status != 200) throw SyncError("Trakt $path returned ${r.status}: ${r.body.take(200)}")
            return r
        }
        throw SyncError("Trakt rejected the login. Tap 'Connect Trakt' again.")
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

    /** Everything you have watched, one entry per movie (Verify). Read-only. */
    fun watchedMovies(): JSONArray = get("/users/me/watched/movies").arr() ?: JSONArray()

    /** Everything you have watched, one entry per show with its watched episodes (Verify). Read-only. */
    fun watchedShows(): JSONArray = get("/users/me/watched/shows").arr() ?: JSONArray()

    /** Every play in the account, all pages. Read-only. */
    fun history(startAt: String?, log: (String) -> Unit): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var page = 1
        while (true) {
            SyncEngine.checkStop()
            val since = if (startAt != null) "&start_at=" + Net.enc(startAt) else ""
            val r = get("/sync/history?page=$page&limit=1000$since")
            val arr = r.arr() ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i)
                if (o != null) out.add(o)
            }
            val pages = r.header("x-pagination-page-count")?.toIntOrNull() ?: 1
            log("Trakt history page $page/$pages (${out.size} plays so far)")
            if (page >= pages) break
            page++
            Thread.sleep(250L)
        }
        return out
    }
}
