package com.orewa.traktsimklsync.core.util

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Seconds since 1970 (UTC). */
fun nowSec(): Long = System.currentTimeMillis() / 1000

/** String value of a JSON field, or null when missing / null / empty. */
fun jstr(o: JSONObject?, k: String): String? {
    if (o == null || o.isNull(k)) return null
    val v = o.opt(k)?.toString() ?: return null
    return if (v.isEmpty()) null else v
}

private val TS_RE = Regex("""^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(\.\d+)?Z$""")

/** Trakt watched_at (UTC, may carry milliseconds) -> Simkl's documented YYYY-MM-DDTHH:MM:SSZ. */
fun normTs(s: String?): String? {
    if (s == null) return null
    val m = TS_RE.find(s.trim()) ?: return null
    return m.groupValues[1] + "Z"
}

/** Moves a UTC timestamp (YYYY-MM-DDTHH:MM:SSZ) by whole days. Returns it unchanged if it can't be parsed. */
fun shiftDays(ts: String, days: Int): String {
    return try {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        val d = f.parse(ts)
        if (d == null) ts else f.format(Date(d.time + days * 86400000L))
    } catch (e: Exception) {
        ts
    }
}

fun labelOf(title: String?, year: Int): String {
    val t = if (title.isNullOrEmpty()) "Unknown title" else title
    return if (year > 0) "$t ($year)" else t
}

/** Local time as shown in the app ("2026-12-06 14:30"). */
fun nowStamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
