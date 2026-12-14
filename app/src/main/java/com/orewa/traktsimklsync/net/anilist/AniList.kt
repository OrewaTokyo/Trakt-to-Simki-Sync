package com.orewa.traktsimklsync.net.anilist

import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.http.Net
import com.orewa.traktsimklsync.net.http.Resp
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import org.json.JSONObject
import java.io.Writer

/**
 * Reads a user's anime or manga list from AniList (GraphQL) for the anime backup. Public lists need only the username;
 * an access token adds the private entries. The app only ever sends the one fixed list query below.
 */
object AniList {
    const val URL = "https://graphql.anilist.co"

    private val QUERY = """
        query(${'$'}user: String, ${'$'}type: MediaType, ${'$'}chunk: Int, ${'$'}perChunk: Int) {
          MediaListCollection(userName: ${'$'}user, type: ${'$'}type, chunk: ${'$'}chunk, perChunk: ${'$'}perChunk) {
            hasNextChunk
            lists {
              name
              status
              isCustomList
              entries {
                id status score(format: POINT_100) progress progressVolumes repeat
                private notes hiddenFromStatusLists customLists
                startedAt { year month day }
                completedAt { year month day }
                updatedAt createdAt
                media { id idMal type format title { romaji english native } }
              }
            }
          }
        }
    """.trimIndent()

    // AniList's docs say 90 requests a minute, but the API has been running "degraded" at 30. Stay under the lower
    // figure (and under whatever its X-RateLimit-Limit header says), across both lists of one backup.
    private const val MIN_GAP_MS = 2100L
    @Volatile private var gapMs = MIN_GAP_MS
    @Volatile private var lastCallMs = 0L

    private fun pace() {
        val wait = gapMs - (System.currentTimeMillis() - lastCallMs)
        if (wait > 0L) Cancel.sleep(wait)
        lastCallMs = System.currentTimeMillis()
    }

    /** Writes the list of [type] ("ANIME" or "MANGA") to [w] as one JSON object. Returns how many entries it holds. */
    fun write(user: String, token: String, type: String, w: Writer): Int {
        val o = fetchType(user, token, type)
        w.write(o.toString())
        return countEntries(o.getJSONArray("lists"))
    }

    /** Adds the lists of one answer chunk to [into]; a list that was already seen gets the new entries appended. */
    internal fun mergeLists(into: LinkedHashMap<String, JSONObject>, lists: JSONArray) {
        for (i in 0 until lists.length()) {
            val l = lists.getJSONObject(i)
            val key = l.optString("name")
            val existing = into[key]
            if (existing == null) {
                into[key] = l
            } else {
                val to = existing.getJSONArray("entries")
                val from = l.getJSONArray("entries")
                for (j in 0 until from.length()) to.put(from.get(j))
            }
        }
    }

    /** Different entries across all lists (an entry in a custom list is also in its status list: counted once). */
    internal fun countEntries(lists: JSONArray): Int {
        val ids = HashSet<Long>()
        var withoutId = 0
        for (i in 0 until lists.length()) {
            val entries = lists.getJSONObject(i).optJSONArray("entries") ?: continue
            for (j in 0 until entries.length()) {
                val e = entries.optJSONObject(j) ?: continue
                if (e.has("id")) ids.add(e.optLong("id")) else withoutId++
            }
        }
        return ids.size + withoutId
    }

    private fun problem(r: Resp, user: String): SyncError {
        val o = r.obj()
        val errors = o?.optJSONArray("errors")
        val msg = errors?.optJSONObject(0)?.optString("message", "") ?: ""
        if (r.status == 404) return SyncError("AniList user '$user' was not found.")
        if (r.status == 401 || r.status == 400 && msg.contains("token", true)) {
            return SyncError("AniList refused the access token. Paste a new one, or leave it empty to read public entries only.")
        }
        if (r.status == 429) return SyncError("AniList is rate limiting this app. Try again in a minute.")
        val detail = if (msg.isNotEmpty()) msg else r.body.take(150)
        return SyncError("AniList answered ${r.status}: $detail")
    }

    private fun fetchType(user: String, token: String, type: String): JSONObject {
        val headers = HashMap<String, String>()
        if (token.isNotEmpty()) headers["Authorization"] = "Bearer $token"
        val merged = LinkedHashMap<String, JSONObject>()
        var chunk = 1
        while (chunk <= 200) {
            Cancel.check()
            val vars = JSONObject()
            vars.put("user", user)
            vars.put("type", type)
            vars.put("chunk", chunk)
            vars.put("perChunk", 500)
            val payload = JSONObject()
            payload.put("query", QUERY)
            payload.put("variables", vars)
            pace()
            val r = Net.call("POST", URL, headers, json = payload)
            lastCallMs = System.currentTimeMillis()
            val limit = r.header("x-ratelimit-limit")?.toIntOrNull()
            if (limit != null && limit > 0) gapMs = maxOf(MIN_GAP_MS, 60000L / limit + 100L)
            val o = r.obj()
            if (r.status != 200 || o == null || o.isNull("data")) throw problem(r, user)
            val coll = o.getJSONObject("data").optJSONObject("MediaListCollection")
                ?: throw SyncError("AniList sent no list for '$user'.")
            mergeLists(merged, coll.optJSONArray("lists") ?: JSONArray())
            if (!coll.optBoolean("hasNextChunk", false)) break
            chunk++
        }
        val out = JSONObject()
        out.put("user", user)
        out.put("type", type)
        out.put("lists", JSONArray(merged.values.toList()))
        return out
    }
}
