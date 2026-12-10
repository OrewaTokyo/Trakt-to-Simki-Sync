package com.orewa.traktsimklsync.net.mal

import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.http.Net
import com.orewa.traktsimklsync.net.http.Resp
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import org.json.JSONObject
import java.io.Writer

/** Reads a user's anime or manga list from the official MyAnimeList API v2. A public list needs only a Client ID. */
object Mal {
    const val BASE = "https://api.myanimelist.net/v2"

    const val ANIME_FIELDS = "list_status,num_episodes"
    const val MANGA_FIELDS = "list_status,num_volumes,num_chapters"

    /** Writes the list ("anime" or "manga") to [w] as one JSON object. Returns how many entries it holds. */
    fun write(user: String, clientId: String, kind: String, fields: String, w: Writer): Int {
        val all = readAll(user, clientId, kind, fields)
        val o = JSONObject()
        o.put("user", user)
        o.put("data", all)
        w.write(o.toString())
        return all.length()
    }

    private fun problem(r: Resp, user: String): SyncError = when (r.status) {
        401 -> SyncError("MyAnimeList refused the Client ID. Check it in Settings.")
        403 -> SyncError("MyAnimeList would not show the list of '$user'. It must be public (the API can't read private lists with only a Client ID).")
        404 -> SyncError("MyAnimeList user '$user' was not found.")
        429 -> SyncError("MyAnimeList is rate limiting this app. Try again in a few minutes.")
        else -> SyncError("MyAnimeList answered ${r.status}: ${r.body.take(150)}")
    }

    private fun readAll(user: String, clientId: String, kind: String, fields: String): JSONArray {
        val out = JSONArray()
        val name = Net.enc(user)
        val headers = mapOf("X-MAL-CLIENT-ID" to clientId)
        var url: String? = "$BASE/users/$name/${kind}list?fields=$fields&limit=1000&nsfw=true"
        var pages = 0
        while (url != null && pages < 500) {
            Cancel.check()
            val r = Net.call("GET", url, headers)
            val o = r.obj()
            if (r.status != 200 || o == null) throw problem(r, user)
            val data = o.optJSONArray("data") ?: JSONArray()
            for (i in 0 until data.length()) out.put(data.get(i))
            val next = o.optJSONObject("paging")?.optString("next", "") ?: ""
            url = if (next.isEmpty()) null else next
            pages++
            if (url != null) Cancel.sleep(300L)
        }
        return out
    }
}
