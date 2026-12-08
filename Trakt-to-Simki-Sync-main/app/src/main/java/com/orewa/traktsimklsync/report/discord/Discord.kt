package com.orewa.traktsimklsync.report.discord

import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.http.Net
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Sends a short report to a Discord channel through a webhook after every sync.
 * Limits (Discord docs): embed title 256, description 4096, field value 1024, 25 fields, 6000 characters total.
 * Mentions are switched off so a title can never ping anyone.
 */
object Discord {
    private val URL_RE = Regex("^https://(discord|discordapp)\\.com/api/webhooks/\\d+/[A-Za-z0-9_-]+$")

    private const val GREEN = 3066993
    private const val AMBER = 15844367
    private const val RED = 15158332
    private const val GREY = 9807270
    private const val BLUE = 3447003

    fun isValid(url: String): Boolean = URL_RE.matches(url)

    fun configured(): Boolean = isValid(Store.discordWebhook)

    private fun cut(s: String, n: Int): String = if (s.length <= n) s else s.substring(0, n - 3) + "..."

    private fun field(name: String, value: String, inline: Boolean): JSONObject {
        val f = JSONObject()
        f.put("name", cut(name, 256))
        f.put("value", cut(if (value.isEmpty()) "-" else value, 1024))
        f.put("inline", inline)
        return f
    }

    private fun nowIso(): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date())
    }

    fun reportEmbed(source: String, r: SyncResult, seconds: Long, traktReads: Int, simklWrites: Int): JSONObject {
        val stopped = r.stopped
        val title: String
        val color: Int
        if (!r.ok) {
            title = if (stopped) "\u23F9 Sync stopped" else "\u274C Sync failed"
            color = if (stopped) AMBER else RED
        } else if (r.nothingNew) {
            title = "\u2705 Nothing new"
            color = GREY
        } else {
            title = "\u2705 Sync finished"
            color = GREEN
        }

        val fields = JSONArray()
        fields.put(field(if (r.accounts.size > 1) "Added to Simkl (all accounts)" else "Added to Simkl", "${r.movies} movies, ${r.episodes} episodes", true))
        fields.put(field("Trakt plays read", "${r.read} (${r.toSend} new)", true))
        fields.put(field("Requests", "Trakt $traktReads reads, Simkl $simklWrites writes", true))
        val left = r.simklLeft
        if (left != null && r.accounts.size <= 1) fields.put(field("Simkl requests left today", left.toString(), true))
        if (r.accounts.size > 1) {
            // One line per Simkl account, so a failure of one is easy to see.
            for (a in r.accounts) {
                val line = if (!a.ok) {
                    "\u274C " + a.message
                } else if (a.nothingNew) {
                    "Nothing new"
                } else {
                    "${a.movies} movies, ${a.episodes} episodes" + (if (a.simklLeft != null) " (${a.simklLeft} requests left)" else "")
                }
                fields.put(field("Simkl: " + a.label, line, false))
            }
        }
        if (r.unmatched.isNotEmpty()) {
            val sb = StringBuilder()
            for (u in r.unmatched.take(8)) {
                sb.append(u.first).append(" (").append(u.second).append(")\n")
            }
            if (r.unmatched.size > 8) sb.append("and ").append(r.unmatched.size - 8).append(" more")
            fields.put(field("Not matched on Simkl (${r.unmatched.size})", sb.toString().trim(), false))
        }

        if (r.sent.isNotEmpty()) {
            val sb = StringBuilder()
            for (u in r.sent.take(12)) {
                sb.append("\u2022 ").append(u.first).append(" - ").append(u.second).append("\n")
            }
            if (r.sent.size > 12) sb.append("and ").append(r.sent.size - 12).append(" more titles")
            fields.put(field("Sent to Simkl (${r.sent.size} titles)", sb.toString().trim(), false))
        }
        if (r.rescued.isNotEmpty()) {
            fields.put(field("Matched after a retry form", r.rescued.take(8).joinToString(", "), false))
        }

        val footer = JSONObject()
        footer.put("text", "$source - took ${seconds}s")
        val e = JSONObject()
        e.put("title", cut(title, 256))
        e.put("description", cut(r.message, 1000))
        e.put("color", color)
        e.put("fields", fields)
        e.put("footer", footer)
        e.put("timestamp", nowIso())
        return e
    }

    /** A plain report (used for the Verify result). */
    fun textEmbed(title: String, text: String, good: Boolean): JSONObject {
        val e = JSONObject()
        e.put("title", cut(title, 256))
        e.put("description", cut(text, 4000))
        e.put("color", if (good) GREEN else AMBER)
        e.put("timestamp", nowIso())
        return e
    }

    fun testEmbed(): JSONObject {
        val e = JSONObject()
        e.put("title", "Test message")
        e.put("description", "Your Trakt to Simkl sync will post a report here after every sync.")
        e.put("color", BLUE)
        e.put("timestamp", nowIso())
        return e
    }

    /** Returns null on success, or a short reason. Never throws. */
    fun post(embed: JSONObject): String? {
        val url = Store.discordWebhook
        if (!isValid(url)) return "no valid webhook is saved"
        return try {
            val payload = JSONObject()
            payload.put("username", "Trakt to Simkl")
            payload.put("allowed_mentions", JSONObject().put("parse", JSONArray()))
            payload.put("embeds", JSONArray().put(embed))
            val r = Net.call("POST", url, json = payload)
            if (r.status in 200..299) {
                null
            } else if (r.status == 404) {
                "the webhook was not found (was it deleted?)"
            } else if (r.status == 401 || r.status == 403) {
                "Discord refused the webhook (${r.status})"
            } else {
                "Discord returned ${r.status}"
            }
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
    }

    fun sendTest(): String? = post(testEmbed())
}
