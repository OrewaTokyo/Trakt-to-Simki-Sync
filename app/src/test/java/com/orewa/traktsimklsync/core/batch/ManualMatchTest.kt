package com.orewa.traktsimklsync.core.batch

import com.orewa.traktsimklsync.core.TestPlays.onePieceJson
import com.orewa.traktsimklsync.core.TestPlays.plays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualMatchTest {
    private val list = plays(
        onePieceJson(1, "2025-01-01T10:00:00.000Z", 1, 1, null),
        onePieceJson(2, "2025-01-02T10:00:00.000Z", 1, 2, null)
    )

    @Test
    fun aTitleMatchedByHandIsSentWithItsSimklIdOnly() {
        val b = buildBatch(list, true, emptySet(), emptyMap(), mapOf("show:5" to 49108))
        val ids = b.showItems.getValue("show:5").getJSONObject("ids")
        assertEquals(49108, ids.getInt("simkl"))
        assertEquals(1, ids.length())
        // the episodes and the numbering flag are still sent
        assertEquals(1, b.showItems.getValue("show:5").getJSONArray("seasons").length())
        assertTrue(b.showItems.getValue("show:5").optBoolean("use_tvdb_anime_seasons", false))
    }

    @Test
    fun otherTitlesKeepTheirTraktIds() {
        val b = buildBatch(list, true, emptySet(), emptyMap(), mapOf("show:99" to 1))
        val ids = b.showItems.getValue("show:5").getJSONObject("ids")
        assertFalse(ids.has("simkl"))
        assertEquals("81797", ids.getString("tvdb"))
    }
}
