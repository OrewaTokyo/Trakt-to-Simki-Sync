package com.orewa.traktsimklsync.rescue

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure helpers that reshape ONE item of a Simkl POST /sync/history request into another form the Simkl
 * docs describe (https://api.simkl.org/api-reference/simkl/add-to-history and /guides/anime). Used only
 * after Simkl listed the item in `not_found`. No network here.
 */
object RetryShape {
    const val FLAG = "use_tvdb_anime_seasons"

    /** Same item with the other season numbering: TVDB-style (flag on, the documented way for Trakt data) <-> AniDB flat (flag off). */
    fun flipped(item: JSONObject): JSONObject {
        val c = copy(item)
        if (c.has(FLAG)) c.remove(FLAG) else c.put(FLAG, true)
        return c
    }

    /**
     * Every episode also carries its TVDB episode id (Trakt gives one per episode). Simkl documents that an
     * episode-level `ids.tvdb` takes precedence over `number`, which fixes shows whose season/episode
     * numbers differ between Trakt and Simkl, and specials. [epIds] maps "season:number" -> tvdb id.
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
     * Same item without season 0 (specials). Simkl's per-episode cross-mapping does not translate specials,
     * so one unknown special can get the whole show reported as not found. Null when the item has no
     * specials, or nothing else would be left to send.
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
     * A movie item re-sent in the anime envelope as a one-episode title ("Multi-part movies" and Path B in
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

    private fun copy(item: JSONObject): JSONObject = JSONObject(item.toString())
}
