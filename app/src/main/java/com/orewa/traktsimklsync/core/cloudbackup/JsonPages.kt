package com.orewa.traktsimklsync.core.cloudbackup

import org.json.JSONArray
import java.io.Writer

/** Helpers for joining the pages of a long answer into ONE JSON array, written straight to a file. */
object JsonPages {
    /**
     * Writes the objects of [page] to [w] as items of the big array being built (a comma first when [countSoFar] is
     * above 0). Returns the new item count. Items that are not objects are skipped.
     */
    fun appendObjects(w: Writer, page: JSONArray, countSoFar: Int): Int {
        var n = countSoFar
        for (i in 0 until page.length()) {
            val o = page.optJSONObject(i) ?: continue
            if (n > 0) w.write(",")
            w.write(o.toString())
            n++
        }
        return n
    }
}
