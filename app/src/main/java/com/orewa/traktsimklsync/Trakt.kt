package com.orewa.traktsimklsync

import org.json.JSONArray
import org.json.JSONObject

object Trakt {
    const val BASE = "https://api.trakt.tv"

    fun headers(token: String? = null): Map<String, String> {
        val h = HashMap<String, String>()
        h["trakt-api-version"] = "2"
        h["trakt-api-key"] = Store.traktClientId
        if (token != null) {
            h["Authorization"] = "Bearer $token"
        }
        return h
    }

    fun saveTokens(o: JSONObject) {
        val created = o.optLong("created_at", nowSec())
        Store.traktAccess = o.getString("access_token")
        Store.traktRefresh = if (o.isNull("refresh_token")) "" else o.getString("refresh_token")
        Store.traktExpires = created + o.optLong("expires_in", 86400L)
    }

    fun ensureToken(force: Boolean = false): String = synchronized(Store.tokenLock) {
        val access = Store.traktAccess
        if (access.isEmpty()) throw SyncError("Trakt is not connected. Tap 'Connect Trakt'.")
        if (!force && Store.traktExpires - nowSec() > 300L) return@synchronized access
        val refresh = Store.traktRefresh
        if (refresh.isEmpty()) throw SyncError("Trakt login expired. Tap 'Connect Trakt' again.")
        val body = JSONObject()
        body.put("refresh_token", refresh)
        body.put("client_id", Store.traktClientId)
        body.put("client_secret", Store.traktClientSecret)
        body.put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob")
        body.put("grant_type", "refresh_token")
        val r = Net.call("POST", "$BASE/oauth/token", headers(), json = body)
        val o = r.obj()
        if (r.status != 200 || o == null || !o.has("access_token")) {
            throw SyncError("Trakt token refresh failed (${r.status}). Tap 'Connect Trakt' again.")
        }
        saveTokens(o)
        Store.traktAccess
    }

    private fun get(path: String): Resp {
        for (attempt in 0..1) {
            val token = ensureToken(attempt == 1)
            val r = Net.call("GET", BASE + path, headers(token))
            if (r.status == 401 && attempt == 0) continue
            if (r.status != 200) throw SyncError("Trakt $path returned ${r.status}: ${r.body.take(200)}")
            return r
        }
        throw SyncError("Trakt rejected the login. Tap 'Connect Trakt' again.")
    }

    /** Every play in the account, all pages. */
    fun history(log: (String) -> Unit): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var page = 1
        while (true) {
            val r = get("/sync/history?page=$page&limit=1000")
            val arr = r.arr() ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i)
                if (o != null) out.add(o)
            }
            val pages = r.header("x-pagination-page-count")?.toIntOrNull() ?: 1
            log("Trakt history page $page/$pages (${out.size} plays so far)")
            if (page >= pages) break
            page++
        }
        return out
    }
}
