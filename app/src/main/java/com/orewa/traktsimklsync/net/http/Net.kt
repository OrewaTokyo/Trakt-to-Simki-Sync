package com.orewa.traktsimklsync.net.http

import com.orewa.traktsimklsync.report.diag.Diag
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class StreamResult<T>(val status: Int, val value: T?, val retryAfter: String?, val pageCount: Int? = null)

object Net {
    const val APP_NAME = "trakt-simkl-sync"
    const val APP_VERSION = "1.1"
    const val USER_AGENT = "trakt-simkl-sync/1.1"

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    fun form(vararg p: Pair<String, String>): String =
        p.joinToString("&") { enc(it.first) + "=" + enc(it.second) }

    private fun networkError(e: IOException, url: String): SyncError {
        val host = URL(url).host
        val why = when (e) {
            is java.net.UnknownHostException -> "no internet connection (could not reach $host)"
            is java.net.SocketTimeoutException -> "timed out talking to $host"
            else -> e.message ?: e.toString()
        }
        return SyncError("Network problem: $why", transient = true)
    }

    /** Never throws on an HTTP status. Retries 429/5xx and network errors. Stop ends it within a moment. */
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
            Cancel.check()
            val t0 = System.nanoTime()
            val conn = URL(url).openConnection() as HttpURLConnection
            Cancel.register(conn)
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
                    Cancel.sleep((wait * 1000).toLong())
                    continue
                }
                return Resp(status, text, hdrs)
            } catch (e: IOException) {
                if (Cancel.stopping()) throw StopRequested()
                Diag.http(method, url, -1, (System.nanoTime() - t0) / 1000000L, 0, attempt, e.javaClass.simpleName)
                // No internet: give up after one quick retry instead of waiting through every attempt.
                val tries = if (e is java.net.UnknownHostException) 1 else retries
                if (attempt < tries) {
                    Cancel.sleep(1000L * (1 shl attempt))
                    continue
                }
                throw networkError(e, url)
            } finally {
                Cancel.unregister(conn)
                conn.disconnect()
            }
        }
        throw SyncError("Request failed")
    }

    /**
     * POST whose body is [head] + the content of [file] + [tail], streamed from disk so a big backup file is never held
     * in memory. Used for the Google Drive upload. Retries 429 and 5xx a few times; never throws on an HTTP status.
     */
    fun postFile(url: String, headers: Map<String, String>, contentType: String, head: ByteArray, file: File, tail: ByteArray): Resp {
        Guard.check("POST", url)
        val total = head.size.toLong() + file.length() + tail.size.toLong()
        for (attempt in 0..3) {
            Cancel.check()
            val t0 = System.nanoTime()
            val conn = URL(url).openConnection() as HttpURLConnection
            Cancel.register(conn)
            try {
                conn.requestMethod = "POST"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 30000
                conn.readTimeout = 120000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", "application/json")
                for ((k, v) in headers) conn.setRequestProperty(k, v)
                conn.setRequestProperty("Content-Type", contentType)
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(total)
                conn.outputStream.use { out ->
                    out.write(head)
                    file.inputStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            Cancel.check()
                        }
                    }
                    out.write(tail)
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
                Diag.http("POST", url, status, (System.nanoTime() - t0) / 1000000L, text.length, attempt, "")
                val retryable = status == 429 || status == 500 || status == 502 || status == 503 || status == 504
                if (retryable && attempt < 3) {
                    val wait = hdrs["retry-after"]?.toDoubleOrNull() ?: Math.pow(2.0, (attempt + 1).toDouble())
                    if (wait > 90.0) return Resp(status, text, hdrs)
                    Cancel.sleep((wait * 1000).toLong())
                    continue
                }
                return Resp(status, text, hdrs)
            } catch (e: IOException) {
                if (Cancel.stopping()) throw StopRequested()
                Diag.http("POST", url, -1, (System.nanoTime() - t0) / 1000000L, 0, attempt, e.javaClass.simpleName)
                if (attempt < 2 && e !is java.net.UnknownHostException) {
                    Cancel.sleep(1000L * (1 shl attempt))
                    continue
                }
                throw networkError(e, url)
            } finally {
                Cancel.unregister(conn)
                conn.disconnect()
            }
        }
        throw SyncError("Upload failed")
    }

    /**
     * GET whose body is read as a stream by [parse] (for very large answers, so the whole text is never held
     * in memory). Retries 429 and 5xx a few times; any other status is returned without calling [parse].
     */
    fun <T> getStream(url: String, headers: Map<String, String>, parse: (InputStream) -> T): StreamResult<T> {
        Guard.check("GET", url)
        for (attempt in 0..3) {
            Cancel.check()
            val t0 = System.nanoTime()
            val conn = URL(url).openConnection() as HttpURLConnection
            Cancel.register(conn)
            try {
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 30000
                conn.readTimeout = 120000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", "application/json")
                for ((k, v) in headers) conn.setRequestProperty(k, v)
                val status = conn.responseCode
                val retryAfter = conn.getHeaderField("Retry-After")
                val pageCount = conn.getHeaderField("X-Pagination-Page-Count")?.trim()?.toIntOrNull()
                if (status == 200) {
                    val value = conn.inputStream.use { parse(it) }
                    Diag.http("GET", url, status, (System.nanoTime() - t0) / 1000000L, 0, attempt, "")
                    return StreamResult(status, value, retryAfter, pageCount)
                }
                Diag.http("GET", url, status, (System.nanoTime() - t0) / 1000000L, 0, attempt, "")
                val retryable = status == 429 || status == 502 || status == 503 || status == 504
                val wait = retryAfter?.toDoubleOrNull() ?: Math.pow(2.0, (attempt + 1).toDouble())
                if (retryable && attempt < 3 && wait <= 90.0) {
                    Cancel.sleep((wait * 1000).toLong())
                    continue
                }
                return StreamResult(status, null, retryAfter)
            } catch (e: IOException) {
                if (Cancel.stopping()) throw StopRequested()
                Diag.http("GET", url, -1, (System.nanoTime() - t0) / 1000000L, 0, attempt, e.javaClass.simpleName)
                if (attempt < 2 && e !is java.net.UnknownHostException) {
                    Cancel.sleep(1000L * (1 shl attempt))
                    continue
                }
                throw networkError(e, url)
            } finally {
                Cancel.unregister(conn)
                conn.disconnect()
            }
        }
        throw SyncError("Request failed")
    }
}
