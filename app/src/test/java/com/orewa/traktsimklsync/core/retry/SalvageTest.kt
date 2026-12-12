package com.orewa.traktsimklsync.core.retry

import com.orewa.traktsimklsync.core.TestPlays.onePieceJson
import com.orewa.traktsimklsync.core.TestPlays.plays
import com.orewa.traktsimklsync.core.batch.buildBatch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure parts of Salvage: cutting a show item into pieces and reading Simkl's echo of a refused piece. */
class SalvageTest {
    private fun item(vararg e: JSONObject): RetryItem {
        val b = buildBatch(plays(*e), true)
        return RetryItem(
            "show:5", b.histByKey.getValue("show:5"), b.showItems.getValue("show:5"), "One Piece (1999)",
            b.counts.getValue("show:5"), false, b.episodeIds.getValue("show:5"), b.episodeHist.getValue("show:5")
        )
    }

    private fun sample() = item(
        onePieceJson(1, "2025-01-01T10:00:00.000Z", 0, 1, null),
        onePieceJson(2, "2025-01-02T10:00:00.000Z", 1, 1, null),
        onePieceJson(3, "2025-01-03T10:00:00.000Z", 1, 2, null),
        onePieceJson(4, "2025-01-04T10:00:00.000Z", 1, 3, null),
        onePieceJson(5, "2025-01-05T10:00:00.000Z", 1, 4, null),
        onePieceJson(6, "2025-01-06T10:00:00.000Z", 1, 5, null)
    )

    @Test
    fun seasonSegs_makesOnePiecePerSeasonWithSortedEpisodes() {
        val segs = Salvage.seasonSegs(sample())
        assertEquals(2, segs.size)
        assertEquals(0, segs[0].season)
        assertEquals(listOf(1), segs[0].numbers)
        assertEquals(1, segs[1].season)
        assertEquals(listOf(1, 2, 3, 4, 5), segs[1].numbers)
        assertEquals("show:5|1|1", segs[1].id)
    }

    @Test
    fun halves_cutsInTwoAndStopsAtASingleEpisode() {
        val seg = Salvage.seasonSegs(sample())[1]
        val h = Salvage.halves(seg)
        assertEquals(2, h.size)
        assertEquals(listOf(1, 2), h[0].numbers)
        assertEquals(listOf(3, 4, 5), h[1].numbers)
        assertEquals("show:5|1|3", h[1].id)
        assertTrue(Salvage.halves(Salvage.seasonSegs(sample())[0]).isEmpty())
    }

    @Test
    fun segItem_keepsIdsAndFlagAndOnlyThePiecesEpisodes() {
        val ri = sample()
        val seg = Salvage.halves(Salvage.seasonSegs(ri)[1])[1] // S1 E3-5
        val eps = HashMap<String, JSONObject>()
        val seasons = ri.item.getJSONArray("seasons")
        for (i in 0 until seasons.length()) {
            val s = seasons.getJSONObject(i)
            val list = s.getJSONArray("episodes")
            for (j in 0 until list.length()) eps[s.getInt("number").toString() + ":" + list.getJSONObject(j).getInt("number")] = list.getJSONObject(j)
        }
        val out = Salvage.segItem(seg, eps)
        assertEquals("One Piece", out.getString("title"))
        assertEquals("81797", out.getJSONObject("ids").getString("tvdb"))
        assertTrue(out.optBoolean(RetryShape.FLAG, false))
        val s = out.getJSONArray("seasons")
        assertEquals(1, s.length())
        assertEquals(1, s.getJSONObject(0).getInt("number"))
        val list = s.getJSONObject(0).getJSONArray("episodes")
        assertEquals(3, list.length())
        assertEquals(3, list.getJSONObject(0).getInt("number"))
        assertEquals("2025-01-04T10:00:00Z", list.getJSONObject(0).getString("watched_at"))
        assertEquals(2, ri.item.getJSONArray("seasons").length()) // the original item is untouched
    }

    @Test
    fun segIdOf_readsTheEchoedSeasonAndFirstEpisode() {
        val echo = JSONObject("""{"ids":{"tvdb":"81797"},"title":"One Piece","seasons":[{"number":1,"episodes":[{"number":3,"watched_at":"x"},{"number":4}]}]}""")
        assertEquals("show:5|1|3", Salvage.segIdOf("show:5", echo))
        assertNull(Salvage.segIdOf("show:5", JSONObject("""{"ids":{"tvdb":"1"}}""")))
        assertNull(Salvage.segIdOf("show:5", JSONObject("""{"seasons":[{"number":1}]}""")))
        assertNull(Salvage.segIdOf("show:5", JSONObject("""{"seasons":[{"episodes":[{"number":2}]}]}""")))
    }

    @Test
    fun rangesText_joinsRunsAndLimitsTheList() {
        assertEquals("S1E5-7, S1E9, S22E3", Salvage.rangesText(listOf("1:5", "1:6", "22:3", "1:7", "1:9")))
        assertEquals("S0E1", Salvage.rangesText(listOf("0:1")))
        assertEquals("", Salvage.rangesText(emptyList()))
        val many = (1..20).map { "1:" + (it * 2) } // 20 separate episodes
        val text = Salvage.rangesText(many, 3)
        assertEquals("S1E2, S1E4, S1E6, ... (+17 more)", text)
        assertFalse(text.contains("S1E8"))
    }
}
