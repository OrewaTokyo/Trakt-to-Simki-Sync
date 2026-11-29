package com.orewa.traktsimklsync

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A problem we can explain to the user in one line. */
class SyncError(message: String) : Exception(message)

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
        json: JSONObject? = null,
        formBody: String? = null,
        retries: Int = 4
    ): Resp {
        for (attempt in 0..retries) {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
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
                val retryable = status == 429 || status == 502 || status == 503 || status == 504
                if (retryable && attempt < retries) {
                    val wait = hdrs["retry-after"]?.toDoubleOrNull() ?: Math.pow(2.0, (attempt + 1).toDouble())
                    Thread.sleep((minOf(wait, 60.0) * 1000).toLong())
                    continue
                }
                return Resp(status, text, hdrs)
            } catch (e: IOException) {
                if (attempt < retries) {
                    Thread.sleep(1000L * (1 shl attempt))
                    continue
                }
                throw SyncError("Network error: " + (e.message ?: e.toString()))
            } finally {
                conn.disconnect()
            }
        }
        throw SyncError("Request failed")
    }
}
