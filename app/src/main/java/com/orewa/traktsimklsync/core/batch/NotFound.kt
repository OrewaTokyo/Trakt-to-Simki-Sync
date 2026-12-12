package com.orewa.traktsimklsync.core.batch

import com.orewa.traktsimklsync.core.util.jstr
import org.json.JSONObject

/**
 * Which of our items did Simkl put in not_found?
 * [unmatched] counts rejected items that could not be traced back to one of ours; [untracedKinds] says
 * whether they were movies or shows, so the caller does not assume the rest of that kind worked.
 */
class Failed(
    val keys: Set<String>,
    val notes: List<String>,
    val unmatched: Int,
    val untracedKinds: Set<String> = emptySet()
)

internal fun lookup(ids: JSONObject?, kind: String, index: Map<String, String>): String? {
    if (ids == null) return null
    val other = if (kind == "movie") "show" else "movie"
    val names = ArrayList<String>()
    val it = ids.keys()
    while (it.hasNext()) names.add(it.next())
    for (name in names) {
        val v = jstr(ids, name) ?: continue
        val hit = index["$kind|$name|$v"]
        if (hit != null) return hit
    }
    // The same id can be filed under the other kind; TMDB ids overlap between movies and shows, so skip those.
    for (name in names) {
        if (name == "tmdb") continue
        val v = jstr(ids, name) ?: continue
        val hit = index["$other|$name|$v"]
        if (hit != null) return hit
    }
    return null
}

/** Reads every list inside not_found (whatever it is called: movies, shows, episodes, anime...). */
fun failedKeys(resp: JSONObject?, index: Map<String, String>, titleIndex: Map<String, String> = emptyMap()): Failed {
    val keys = HashSet<String>()
    val notes = ArrayList<String>()
    val kinds = HashSet<String>()
    var unmatched = 0
    val nf = resp?.optJSONObject("not_found") ?: return Failed(keys, notes, 0)
    val buckets = ArrayList<String>()
    val bit = nf.keys()
    while (bit.hasNext()) buckets.add(bit.next())
    for (bucket in buckets) {
        val arr = nf.optJSONArray(bucket) ?: continue
        val kind = if (bucket == "movies") "movie" else "show"
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val showObj = item.optJSONObject("show")
            val movieObj = item.optJSONObject("movie")
            val ids = item.optJSONObject("ids") ?: showObj?.optJSONObject("ids") ?: movieObj?.optJSONObject("ids")
            val title = jstr(item, "title") ?: jstr(showObj, "title") ?: jstr(movieObj, "title")
            var hit = lookup(ids, kind, index)
            if (hit == null && title != null) hit = titleIndex["$kind|" + title.lowercase()]
            notes.add(title ?: (ids?.toString() ?: "unknown item"))
            if (hit != null) {
                keys.add(hit)
            } else {
                unmatched++
                kinds.add(kind)
            }
        }
    }
    return Failed(keys, notes, unmatched, kinds)
}
