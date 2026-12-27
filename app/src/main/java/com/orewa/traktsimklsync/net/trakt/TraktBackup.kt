package com.orewa.traktsimklsync.net.trakt

import com.orewa.traktsimklsync.core.cloudbackup.JsonPages
import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import java.io.StringWriter
import java.io.Writer

/**
 * Read-only reads of your own Trakt lists for the anime backup. Every page is written straight to the file as part of one
 * JSON array, so even a huge history is never held in memory. Only GET requests the Guard allows are made.
 */
object TraktBackup {
    /** The first page size to try; Trakt answers 400/422 if it is above its limit, then [SAFE_LIMIT] is used. */
    private const val FIRST_LIMIT = 1000
    private const val SAFE_LIMIT = 100

    /** Writes every page of [path] to [w] as one JSON array ("[...]"). Returns how many entries it holds. */
    fun streamArray(path: String, w: Writer): Int {
        val glue = if (path.contains("?")) "&" else "?"
        var limit = FIRST_LIMIT
        var page = 1
        var count = 0
        w.write("[")
        while (page <= 5000) {
            Cancel.check()
            var r = Trakt.readRaw("$path${glue}page=$page&limit=$limit")
            if (page == 1 && (r.status == 400 || r.status == 422) && limit != SAFE_LIMIT) {
                limit = SAFE_LIMIT
                r = Trakt.readRaw("$path${glue}page=$page&limit=$limit")
            }
            if (r.status != 200) throw SyncError(Trakt.problem(r.status) ?: "Trakt $path returned ${r.status}: ${r.body.take(150)}")
            val arr = r.arr() ?: throw SyncError("Trakt $path did not answer with a list.")
            val before = count
            count = JsonPages.appendObjects(w, arr, count)
            val pages = r.header("x-pagination-page-count")?.toIntOrNull() ?: 1
            if (count == before || page >= pages) break
            page++
            Cancel.sleep(250L)
        }
        w.write("]")
        return count
    }

    /** Writes your custom lists with their items: [{"list": {...}, "items": [...]}, ...]. Returns the number of lists. */
    fun writeLists(w: Writer): Int {
        val meta = StringWriter()
        streamArray("/users/me/lists", meta)
        val lists = JSONArray(meta.toString())
        w.write("[")
        for (i in 0 until lists.length()) {
            Cancel.check()
            val l = lists.getJSONObject(i)
            val id = l.optJSONObject("ids")?.optInt("trakt", 0) ?: 0
            if (i > 0) w.write(",")
            w.write("{\"list\":")
            w.write(l.toString())
            w.write(",\"items\":")
            if (id > 0) streamArray("/users/me/lists/$id/items", w) else w.write("[]")
            w.write("}")
        }
        w.write("]")
        return lists.length()
    }
}
