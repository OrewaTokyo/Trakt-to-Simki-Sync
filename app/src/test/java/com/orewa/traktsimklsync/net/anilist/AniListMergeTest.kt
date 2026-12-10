package com.orewa.traktsimklsync.net.anilist

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AniListMergeTest {
    private fun list(name: String, vararg ids: Int): JSONObject {
        val entries = JSONArray()
        for (i in ids) entries.put(JSONObject().put("id", i))
        return JSONObject().put("name", name).put("entries", entries)
    }

    @Test
    fun aListSplitOverTwoChunksIsJoinedAndOthersAreKept() {
        val merged = LinkedHashMap<String, JSONObject>()
        AniList.mergeLists(merged, JSONArray().put(list("Watching", 1, 2)).put(list("Completed", 3)))
        AniList.mergeLists(merged, JSONArray().put(list("Watching", 4)).put(list("Dropped", 5)))
        assertEquals(listOf("Watching", "Completed", "Dropped"), merged.keys.toList())
        assertEquals(3, merged["Watching"]!!.getJSONArray("entries").length())
        assertEquals(1, merged["Completed"]!!.getJSONArray("entries").length())
    }

    @Test
    fun anEntryInACustomListIsCountedOnce() {
        val lists = JSONArray().put(list("Watching", 1, 2)).put(list("Favourites", 2, 3))
        assertEquals(3, AniList.countEntries(lists))
    }

    @Test
    fun noListsMeansNoEntries() {
        assertEquals(0, AniList.countEntries(JSONArray()))
    }
}
