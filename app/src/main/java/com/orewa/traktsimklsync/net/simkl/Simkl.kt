package com.orewa.traktsimklsync.net.simkl

import com.orewa.traktsimklsync.core.util.jstr
import com.orewa.traktsimklsync.core.util.nowSec
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.http.Net
import com.orewa.traktsimklsync.net.http.Resp
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/** Simkl AUTH V2: device-code login, access token, refresh token. */
object Simkl {
    const val BASE = "https://api.simkl.com"

    /** Simkl allows 1 write (POST) per second; going over triggers a throttling block. */
    private const val MIN_POST_GAP_MS = 1100L
    private val postLock = Any()
    private var lastPostMs = 0L

    /** Write requests sent in the current sync. */
    val posts = AtomicInteger(0)

    fun saveTokens(o: JSONObject) {
        val refresh = if (o.isNull("refresh_token")) "" else o.getString("refresh_token")
        // No expires_in in the answer = Simkl did not say: remember "unknown" (0) and use the login until Simkl answers 401.
        val expires = if (o.has("expires_in") && !o.isNull("expires_in")) nowSec() + o.optLong("expires_in", 604800L) else 0L
        Store.setSimklTokens(o.getString("access_token"), refresh, expires)
    }

    fun ensureToken(force: Boolean = false): String = synchronized(Store.tokenLock) {
        val access = Store.simklAccess
        if (access.isEmpty()) {
            if (Store.simklConnected) {
                throw SyncError("The saved Simkl login can't be read on this phone any more. Tap 'Connect Simkl' again.")
            }
            throw SyncError("Simkl is not connected. Tap 'Connect Simkl'.")
        }
        val exp = Store.simklExpires
        if (!force && (exp == 0L || exp - nowSec() > 86400L)) return@synchronized access
        val refresh = Store.simklRefresh
        if (refresh.isEmpty()) {
            // Nothing to renew with: keep using the login while it is still valid; a 401 will say when it is not.
            if (!force && exp > nowSec()) return@synchronized access
            throw SyncError("Simkl login expired. Tap 'Connect Simkl' again.")
        }
        val r = Net.call(
            "POST", "$BASE/oauth2/token",
            formBody = Net.form(
                "grant_type" to "refresh_token",
                "client_id" to Store.simklClientId,
                "refresh_token" to refresh
            )
        )
        val o = r.obj()
        if (r.status != 200 || o == null || !o.has("access_token")) {
            throw SyncError("Simkl token refresh failed (${r.status}). Tap 'Connect Simkl' again.")
        }
        saveTokens(o)
        Store.simklAccess
    }

    /** Daily request allowance per user, by Simkl plan (AUTH V2). */
    fun dailyQuota(plan: String): Int {
        return when (plan) {
            "vip" -> 10000
            "pro" -> 1000
            else -> 500
        }
    }

    private fun pace() {
        synchronized(postLock) {
            val gap = MIN_POST_GAP_MS - (System.currentTimeMillis() - lastPostMs)
            if (gap > 0L) Cancel.sleep(gap)
            lastPostMs = System.currentTimeMillis()
        }
    }

    /** (account id, plan) of the connected Simkl account, or null if Simkl doesn't say. */
    fun accountInfo(): Pair<String, String>? {
        val token = ensureToken()
        val url = BASE + "/users/settings?client_id=" + Net.enc(Store.simklClientId) +
            "&app-name=" + Net.APP_NAME + "&app-version=" + Net.APP_VERSION
        pace()
        posts.incrementAndGet()
        val r = Net.call("POST", url, mapOf("Authorization" to "Bearer $token"), json = JSONObject())
        val o = r.obj()
        if (r.status != 200 || o == null) return null
        val acc = o.optJSONObject("account") ?: return null
        val id = jstr(acc, "id") ?: return null
        return Pair(id, jstr(acc, "type") ?: "")
    }

    /** One Simkl POST with the required parameters, 1-per-second pacing, token renewal and limit handling. */
    private fun postApi(path: String, extraQuery: String, body: Any): Resp {
        for (attempt in 0..1) {
            val token = ensureToken(attempt == 1)
            val url = BASE + path + "?client_id=" + Net.enc(Store.simklClientId) +
                "&app-name=" + Net.APP_NAME + "&app-version=" + Net.APP_VERSION + extraQuery
            Cancel.check()
            pace()
            posts.incrementAndGet()
            val r = Net.call("POST", url, mapOf("Authorization" to "Bearer $token"), json = body)
            val left = r.header("x-ratelimit-remaining")?.toIntOrNull()
            if (left != null) Store.simklLeft = left
            if (r.status == 401 && attempt == 0) continue
            if (r.status == 429 && r.body.contains("limit_exceeded")) {
                val secs = r.header("retry-after")?.toLongOrNull()
                val when0 = if (secs != null) " Try again in about ${(secs + 1799L) / 3600L} hour(s)." else ""
                throw SyncError(
                    "Simkl's daily request limit is used up (free accounts get 500 requests a day; it resets at " +
                        "midnight US Eastern). Your progress is saved.$when0"
                )
            }
            if (r.status == 412) {
                throw SyncError("Simkl refused the request (412): the Client ID is wrong, or writes are temporarily throttled. Wait a few minutes and try again.")
            }
            return r
        }
        throw SyncError("Simkl rejected the login. Tap 'Connect Simkl' again.")
    }

    fun postHistory(body: JSONObject): Resp = postApi("/sync/history", "", body)

    /** Looks up watched status for up to 100 titles (Verify). Totals only, no per-episode detail. */
    fun lookupWatched(items: JSONArray): Resp = postApi("/sync/watched", "&extended=counters", items)
}
