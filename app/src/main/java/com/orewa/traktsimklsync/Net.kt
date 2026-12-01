package com.orewa.traktsimklsync

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

/** A problem we can explain to the user in one line. */
class SyncError(message: String) : Exception(message)

/** The user (or Android) asked the running sync to stop. Progress made so far is already saved. */
class StopRequested : Exception("Stopped")

class Resp(val status: Int, val body: String, private val headers: Map<String, String>) {
    fun header(name: String): String? = headers[name.lowercase()]

    private fun parsed(): Any? {
        val t = body.trim()
        if (t.isEmpty()) return null
        return try {
            JSONTokener(t).nextValue()
        } catch (e: Exception) {
            null
        }
    }

    fun obj(): JSONObject? = parsed() as? JSONObject
    fun arr(): JSONArray? = parsed() as? JSONArray
}

fun nowSec(): Long = System.currentTimeMillis() / 1000

/**
 * Read-only safeguard for Trakt. Every request in the app goes through Net.call, which runs this
 * check first, so nothing can write to or change a Trakt account:
 *  - api.trakt.tv: ONLY these reads: GET /sync/history, /sync/last_activities, /users/settings,
 *    /users/me/watched/movies and /users/me/watched/shows.
 *  - auth.trakt.tv: ONLY the sign-in calls (device code, device token, token refresh).
 *  - any other Trakt address, any non-https address, and any unknown host is blocked.
 * Simkl, and your own Discord webhook (POST /api/webhooks/... only), are the only other places it may talk to.
 * Note: Trakt cannot limit a login token to read-only, so this protection lives in this code.
 */
object Guard {
    val traktReads = AtomicInteger(0)

    fun check(method: String, url: String) {
        val u = URL(url)
        val m = method.uppercase()
        val host = u.host.lowercase()
        val path = u.path
        if (u.protocol != "https") throw SyncError("Blocked: only https requests are allowed.")
        if (host == "api.trakt.tv") {
            val readOnly = path == "/sync/history" || path == "/sync/last_activities" || path == "/users/settings" ||
                path == "/users/me/watched/movies" || path == "/users/me/watched/shows"
            if (m == "GET" && readOnly) {
                traktReads.incrementAndGet()
                return
            }
            throw SyncError("Blocked: this app is read-only on Trakt (tried $m $path).")
        }
        if (host == "auth.trakt.tv") {
            val signIn = path == "/oauth/device/code" || path == "/oauth/device/token" || path == "/oauth/token"
            if (m == "POST" && signIn) return
            throw SyncError("Blocked: this app only uses Trakt sign-in, not $m $path.")
        }
        if (host == "discord.com" || host == "discordapp.com") {
            if (m == "POST" && path.startsWith("/api/webhooks/")) return
            throw SyncError("Blocked: this app only posts reports to your Discord webhook.")
        }
        if (host.contains("trakt")) throw SyncError("Blocked: unexpected Trakt address $host.")
        if (host == "api.simkl.com") return
        throw SyncError("Blocked: the app only talks to Trakt (read-only), Simkl and your Discord webhook, not $host.")
    }
}

object Net {
    const val APP_NAME = "trakt-simkl-sync"
    const val APP_VERSION = "1.0"
    const val USER_AGENT = "trakt-simkl-sync/1.0"

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    fun form(vararg p: Pair<String, String>): String =
        p.joinToString("&") { enc(it.first) + "=" + enc(it.second) }

    /** Never throws on an HTTP status. Retries 429/5xx and network errors. */
    fun call(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        json: Any? = null,
        formBody: String? = null,
        retries: Int = 4
    ): Resp {
        Guard.check(method, url)
        for (attempt in 0..retries) {
            val t0 = System.nanoTime()
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 30000
                conn.readTimeout = 60000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", "application/json")
                for ((k, v) in headers) {
                    conn.setRequestProperty(k, v)
                }
                var payload: ByteArray? = null
                if (json != null) {
                    conn.setRequestProperty("Content-Type", "application/json")
                    payload = json.toString().toByteArray(Charsets.UTF_8)
                } else if (formBody != null) {
                    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    payload = formBody.toByteArray(Charsets.UTF_8)
                }
                val data: ByteArray? = payload
                if (data != null) {
                    conn.doOutput = true
                    conn.outputStream.use { it.write(data) }
                }
                val status = conn.responseCode
                val stream = if (status >= 400) conn.errorStream else conn.inputStream
                val text = if (stream == null) "" else stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val hdrs = HashMap<String, String>()
                for ((k, v) in conn.headerFields) {
                    if (k != null && v != null && v.isNotEmpty()) {
                        hdrs[k.lowercase()] = v[0]
                    }
                }
                Diag.http(method, url, status, (System.nanoTime() - t0) / 1000000L, text.length, attempt, "")
                // Simkl: a 429 naming a *_limit_exceeded error is the DAILY quota (hours away): never retry it.
                // A bare 429 is the per-second burst limit (clears in ~1s). 400 RATE_LIMIT is the short
                // per-user write lock. Trakt: honour Retry-After. Long waits are reported, not slept through.
                val isSimkl = url.contains("simkl.com")
                val dailyLimit = status == 429 && text.contains("limit_exceeded")
                val writeLock = status == 400 && isSimkl && text.contains("RATE_LIMIT")
                val retryable = !dailyLimit &&
                    (status == 429 || status == 502 || status == 503 || status == 504 || writeLock)
                if (retryable && attempt < retries) {
                    var wait = hdrs["retry-after"]?.toDoubleOrNull() ?: Math.pow(2.0, (attempt + 1).toDouble())
                    if (isSimkl && status == 429) wait = 1.5
                    if (writeLock) wait = 5.0
                    if (wait > 90.0) return Resp(status, text, hdrs)
                    Thread.sleep((wait * 1000).toLong())
                    continue
                }
                return Resp(status, text, hdrs)
            } catch (e: IOException) {
                Diag.http(method, url, -1, (System.nanoTime() - t0) / 1000000L, 0, attempt, e.javaClass.simpleName)
                // No internet: give up after one quick retry instead of waiting through every attempt.
                val tries = if (e is java.net.UnknownHostException) 1 else retries
                if (attempt < tries) {
                    Thread.sleep(1000L * (1 shl attempt))
                    continue
                }
                val host = URL(url).host
                val why = when (e) {
                    is java.net.UnknownHostException -> "no internet connection (could not reach $host)"
                    is java.net.SocketTimeoutException -> "timed out talking to $host"
                    else -> e.message ?: e.toString()
                }
                throw SyncError("Network problem: $why")
            } finally {
                conn.disconnect()
            }
        }
        throw SyncError("Request failed")
    }
}
