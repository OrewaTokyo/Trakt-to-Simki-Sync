package com.orewa.traktsimklsync.core.retry

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure helpers that reshape ONE item of a Simkl POST /sync/history request into another form the Simkl
 * docs describe (https://api.simkl.org/api-reference/simkl/add-to-history and /guides/anime). Used only
 * after Simkl listed the item in `not_found`. No network here.
 *
 * Step names (also stored as the "mode" that worked, so later syncs send that form first):
 *  episode-ids, other-numbering (kept as a separate list, not a mode), no-specials, as-anime,
 *  only-imdb, only-tvdb, only-tmdb, title-year, anime-movie; and "<step>+flip" (see [FLIP]). A "+flip" step that
 *  worked is remembered as the plain step plus a numbering override.
 */
object RetryShape {
    const val FLAG = "use_tvdb_anime_seasons"

    /** Suffix of a step that is also sent with the other season numbering (the step's form AND the flag flipped). */
    const val FLIP = "+flip"

    /**
     * All steps in the order they are tried. A step ending in "+flip" is the same reshaping on top of the other
     * season numbering: a title can need BOTH (for example: specials dropped AND TVDB numbering), and trying one
     * change at a time never reached that combination.
     */
    val STEPS = listOf(
        "episode-ids", "other-numbering",
        "no-specials", "no-specials" + FLIP,
        "as-anime", "as-anime" + FLIP,
        "only-imdb", "only-tvdb", "only-tmdb",
        "title-year", "title-year" + FLIP,
        "anime-movie"
    )

    /**
     * The item cut down to ONE episode (the first regular one; specials only if there is nothing else): a cheap way to
     * ask Simkl "do you know this show in this form?" before sending a huge item. Null when the item has no episodes.
     */
    fun probeOf(item: JSONObject): JSONObject? {
        val seasons = item.optJSONArray("seasons") ?: return null
        var best: JSONObject? = null
        var bestNumber = Int.MAX_VALUE
        for (i in 0 until seasons.length()) {
            val s = seasons.optJSONObject(i) ?: continue
            val eps = s.optJSONArray("episodes")
            if (eps == null || eps.length() == 0) continue
            val n = s.optInt("number", -1)
            // regular seasons first (1, 2, ...), the specials season 0 last
            val rank = if (n == 0) Int.MAX_VALUE - 1 else n
            if (best == null || rank < bestNumber) {
                best = s
                bestNumber = rank
            }
        }
        val season = best ?: return null
        val first = season.optJSONArray("episodes")?.optJSONObject(0) ?: return null
        val out = JSONObject()
        val keys = item.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k != "seasons") out.put(k, item.get(k))
        }
        val so = JSONObject()
        so.put("number", season.optInt("number", 1))
        so.put("episodes", JSONArray().put(first))
        out.put("seasons", JSONArray().put(so))
        return out
    }

    /** Same item with the other season numbering: TVDB-style (flag on) <-> AniDB flat (flag off). */
    fun flipped(item: JSONObject): JSONObject {
        val c = copy(item)
        if (c.has(FLAG)) c.remove(FLAG) else c.put(FLAG, true)
        return c
    }

    /**
     * Every episode also carries its TVDB episode id (Trakt gives one per episode). Simkl documents that an
     * episode-level `ids.tvdb` takes precedence over `number`. [epIds] maps "season:number" -> tvdb id.
     * Null when none of the episodes has an id (the variant would be identical to the first try).
     */
    fun withEpisodeIds(item: JSONObject, epIds: Map<String, String>): JSONObject? {
        if (epIds.isEmpty()) return null
        val c = copy(item)
        val seasons = c.optJSONArray("seasons") ?: return null
        var tagged = 0
        for (i in 0 until seasons.length()) {
            val s = seasons.optJSONObject(i) ?: continue
            val sn = s.optInt("number", -1)
            val eps = s.optJSONArray("episodes") ?: continue
            for (j in 0 until eps.length()) {
                val e = eps.optJSONObject(j) ?: continue
                val id = epIds["$sn:" + e.optInt("number", -1)] ?: continue
                val n = id.toLongOrNull() ?: continue
                val ids = JSONObject()
                ids.put("tvdb", n)
                e.put("ids", ids)
                tagged++
            }
        }
        return if (tagged == 0) null else c
    }

    /**
     * Same item without season 0 (specials). Simkl's cross-mapping does not translate specials, so one
     * unknown special can get the whole show reported as not found. Null when the item has no specials,
     * or nothing else would be left to send.
     */
    fun withoutSpecials(item: JSONObject): JSONObject? {
        val c = copy(item)
        val seasons = c.optJSONArray("seasons") ?: return null
        val kept = JSONArray()
        var dropped = false
        for (i in 0 until seasons.length()) {
            val s = seasons.optJSONObject(i) ?: continue
            if (s.optInt("number", -1) == 0) {
                dropped = true
            } else {
                kept.put(s)
            }
        }
        if (!dropped || kept.length() == 0) return null
        c.put("seasons", kept)
        return c
    }

    /**
     * Only one of the item's ids ([kind] = imdb / tvdb / tmdb). If one id is wrong or points at another
     * title, Simkl can reject the whole item; sending a single id shows which one is good.
     * Null when the item lacks that id or has no other id (nothing would change).
     */
    fun withOnlyId(item: JSONObject, kind: String): JSONObject? {
        val ids = item.optJSONObject("ids") ?: return null
        val v = ids.optString(kind, "")
        if (v.isEmpty() || ids.length() <= 1) return null
        val c = copy(item)
        val only = JSONObject()
        only.put(kind, v)
        c.put("ids", only)
        return c
    }

    /** No ids at all: Simkl matches by title and year. Null when there is no title or no id to drop. */
    fun titleOnly(item: JSONObject): JSONObject? {
        val ids = item.optJSONObject("ids")
        if (ids == null || ids.length() == 0) return null
        if (item.optString("title", "").isEmpty()) return null
        val c = copy(item)
        c.remove("ids")
        return c
    }

    /**
     * A movie item re-sent in the anime list as a one-episode title ("Multi-part movies" and Path B in
     * the Simkl anime guide): anime films and specials are often filed as anime, not as movies.
     */
    fun asAnimeMovie(item: JSONObject): JSONObject {
        val c = copy(item)
        val watchedAt = c.optString("watched_at", "")
        c.remove("watched_at")
        val ep = JSONObject()
        ep.put("number", 1)
        if (watchedAt.isNotEmpty()) ep.put("watched_at", watchedAt)
        val eps = JSONArray()
        eps.put(ep)
        c.put("episodes", eps)
        return c
    }

    /** The item reshaped for [step], or null when that step does not apply to it. */
    fun apply(step: String, item: JSONObject, epIds: Map<String, String>, isMovie: Boolean): JSONObject? {
        if (step.endsWith(FLIP)) {
            if (isMovie) return null
            return apply(step.removeSuffix(FLIP), flipped(item), epIds, isMovie)
        }
        return when (step) {
            "episode-ids" -> if (isMovie) null else withEpisodeIds(item, epIds)
            "other-numbering" -> if (isMovie) null else flipped(item)
            "no-specials" -> if (isMovie) null else withoutSpecials(item)
            "as-anime" -> if (isMovie) null else copy(item)
            "only-imdb" -> withOnlyId(item, "imdb")
            "only-tvdb" -> if (isMovie) null else withOnlyId(item, "tvdb")
            "only-tmdb" -> withOnlyId(item, "tmdb")
            "title-year" -> titleOnly(item)
            "anime-movie" -> if (isMovie) asAnimeMovie(item) else null
            else -> null
        }
    }

    /** Which request list the reshaped item goes in: "movies", "shows" or "anime". */
    fun bucketFor(stepName: String, isMovie: Boolean): String {
        val step = stepName.removeSuffix(FLIP)
        if (step == "as-anime" || step == "anime-movie") return "anime"
        return if (isMovie) "movies" else "shows"
    }

    fun label(stepName: String): String {
        if (stepName.endsWith(FLIP)) return label(stepName.removeSuffix(FLIP)) + " and the other season numbering"
        return labelOf(stepName)
    }

    private fun labelOf(step: String): String = when (step) {
        "episode-ids" -> "with Trakt's TVDB episode ids"
        "other-numbering" -> "with the other season numbering"
        "no-specials" -> "without specials (season 0)"
        "as-anime" -> "in Simkl's anime list"
        "only-imdb" -> "with only the IMDb id"
        "only-tvdb" -> "with only the TVDB id"
        "only-tmdb" -> "with only the TMDB id"
        "title-year" -> "by title and year"
        else -> "as an anime movie"
    }

    fun copy(item: JSONObject): JSONObject = JSONObject(item.toString())
}
