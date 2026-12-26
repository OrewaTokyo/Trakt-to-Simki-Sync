package com.orewa.traktsimklsync.core.model

import com.orewa.traktsimklsync.core.util.jstr
import com.orewa.traktsimklsync.core.util.labelOf
import com.orewa.traktsimklsync.core.util.normTs
import org.json.JSONObject

/** Ids in the form Simkl understands (skips zero ids, adds the Trakt slug as "traktslug"). */
fun simklIds(ids: JSONObject?): LinkedHashMap<String, String> {
    val out = LinkedHashMap<String, String>()
    for (k in listOf("imdb", "tmdb", "tvdb")) {
        val v = jstr(ids, k)
        if (v != null && v != "0") out[k] = v
    }
    val slug = jstr(ids, "slug")
    if (slug != null) out["traktslug"] = slug
    return out
}

/**
 * One Trakt play, reduced to the few fields the sync needs. Parsing a history page into these (and
 * dropping the JSON) keeps memory small even for very large libraries.
 */
class Play(
    val id: Long,
    /** Normalised UTC time (YYYY-MM-DDTHH:MM:SSZ); sorts correctly as text. */
    val watchedAt: String,
    val isMovie: Boolean,
    val title: String?,
    val year: Int,
    val ids: Map<String, String>,
    /** "movie:<trakt id>" or "show:<trakt id>" - the same key the batch builder uses. */
    val key: String,
    val season: Int,
    val number: Int,
    /** Trakt's TVDB id for this episode, if any. */
    val epTvdb: String?,
    val anime: Boolean = false,
    val runtime: Int = 0
) {
    val label: String get() = labelOf(title, year)

    companion object {
        /** Null when the play has no usable date, id or type (such plays are skipped and counted). */
        private fun isAnime(o: JSONObject): Boolean {
            val g = o.optJSONArray("genres") ?: return false
            return (0 until g.length()).any { g.optString(it) == "anime" }
        }

        fun fromJson(e: JSONObject): Play? {
            val ts = normTs(jstr(e, "watched_at"))
            val type = jstr(e, "type")
            val id = e.optLong("id", -1L)
            if (ts == null || id < 0L || (type != "movie" && type != "episode")) return null
            if (type == "movie") {
                val m = e.optJSONObject("movie") ?: return null
                val ids = m.optJSONObject("ids")
                val tid = jstr(ids, "trakt") ?: jstr(ids, "imdb") ?: return null
                return Play(
                    id, ts, true, jstr(m, "title"), m.optInt("year", 0), simklIds(ids), "movie:$tid", 0, 0, null,
                    isAnime(m), m.optInt("runtime", 0)
                )
            }
            val s = e.optJSONObject("show") ?: return null
            val ep = e.optJSONObject("episode") ?: return null
            if (ep.isNull("season") || ep.isNull("number")) return null
            val ids = s.optJSONObject("ids")
            val tid = jstr(ids, "trakt") ?: jstr(ids, "imdb") ?: return null
            var epTvdb = jstr(ep.optJSONObject("ids"), "tvdb")
            if (epTvdb == "0") epTvdb = null
            return Play(
                id, ts, false, jstr(s, "title"), s.optInt("year", 0), simklIds(ids), "show:$tid",
                ep.optInt("season", 0), ep.optInt("number", 0), epTvdb, isAnime(s), ep.optInt("runtime", 0)
            )
        }
    }
}

/** A title from Trakt's "watched" lists (used by Verify). */
class WatchedTitle(
    val title: String?,
    val year: Int,
    val ids: Map<String, String>,
    val isMovie: Boolean,
    /** Watched episodes, specials (season 0) not counted. Always 1 for movies. */
    val episodes: Int
) {
    val label: String get() = labelOf(title, year)
    val key: String
        get() {
            val tid = ids["trakt"] ?: ids["imdb"] ?: ""
            return (if (isMovie) "movie:" else "show:") + tid
        }
}
