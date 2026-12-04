package com.orewa.traktsimklsync.rescue

import com.orewa.traktsimklsync.buildBatch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests for the retry forms of a Simkl history item (pure logic, no network). */
class RetryShapeTest {
    private fun ep(id: Long, watched: String, season: Int, number: Int, tvdb: Long?): JSONObject {
        val epIds = if (tvdb == null) "" else ""","ids":{"trakt":$id,"tvdb":$tvdb}"""
        return JSONObject(
            """{"id":$id,"watched_at":"$watched","type":"episode",
                "episode":{"season":$season,"number":$number$epIds},
                "show":{"title":"One Piece","year":1999,"ids":{"trakt":5,"imdb":"tt0388629","tvdb":81797,"tmdb":37854,"slug":"one-piece"}}}"""
        )
    }

    private fun sampleItem(): JSONObject {
        val entries = listOf(
            ep(1, "2025-01-01T10:00:00.000Z", 0, 1, 111),
            ep(2, "2025-01-02T10:00:00.000Z", 1, 1, 222),
            ep(3, "2025-01-03T10:00:00.000Z", 1, 2, 333)
        )
        return buildBatch(entries, true).showItems.getValue("show:5")
    }

    @Test
    fun buildBatch_remembersEpisodeTvdbIds() {
        val b = buildBatch(listOf(ep(1, "2025-01-01T10:00:00.000Z", 1, 1, 222), ep(2, "2025-01-01T11:00:00.000Z", 1, 2, null)), true)
        val ids = b.episodeIds.getValue("show:5")
        assertEquals("222", ids["1:1"])
        assertFalse(ids.containsKey("1:2"))
    }

    @Test
    fun flipped_togglesTheTvdbSeasonFlagAndLeavesTheOriginalAlone() {
        val item = sampleItem()
        assertTrue(item.optBoolean(RetryShape.FLAG, false))
        val other = RetryShape.flipped(item)
        assertFalse(other.has(RetryShape.FLAG))
        assertTrue(item.has(RetryShape.FLAG))
        assertTrue(RetryShape.flipped(other).has(RetryShape.FLAG))
    }

    @Test
    fun withEpisodeIds_addsTvdbIdToEachEpisodeThatHasOne() {
        val b = buildBatch(
            listOf(ep(1, "2025-01-01T10:00:00.000Z", 1, 1, 222), ep(2, "2025-01-01T11:00:00.000Z", 1, 2, null)),
            true
        )
        val item = b.showItems.getValue("show:5")
        val out = RetryShape.withEpisodeIds(item, b.episodeIds.getValue("show:5"))
        assertNotNull(out)
        val eps = out!!.getJSONArray("seasons").getJSONObject(0).getJSONArray("episodes")
        assertEquals(222L, eps.getJSONObject(0).getJSONObject("ids").getLong("tvdb"))
        assertFalse(eps.getJSONObject(1).has("ids"))
        assertEquals(1, eps.getJSONObject(0).getInt("number")) // season/number stay
        // the original item is untouched
        assertFalse(item.getJSONArray("seasons").getJSONObject(0).getJSONArray("episodes").getJSONObject(0).has("ids"))
    }

    @Test
    fun withEpisodeIds_isNullWhenNoEpisodeHasAnId() {
        val b = buildBatch(listOf(ep(1, "2025-01-01T10:00:00.000Z", 1, 1, null)), true)
        assertNull(RetryShape.withEpisodeIds(b.showItems.getValue("show:5"), b.episodeIds.getValue("show:5")))
        assertNull(RetryShape.withEpisodeIds(b.showItems.getValue("show:5"), emptyMap()))
    }

    @Test
    fun withoutSpecials_dropsSeasonZeroOnly() {
        val item = sampleItem()
        val out = RetryShape.withoutSpecials(item)
        assertNotNull(out)
        val seasons = out!!.getJSONArray("seasons")
        assertEquals(1, seasons.length())
        assertEquals(1, seasons.getJSONObject(0).getInt("number"))
        assertEquals(2, item.getJSONArray("seasons").length()) // original untouched
    }

    @Test
    fun withoutSpecials_isNullWithNoSpecialsOrNothingElse() {
        val noSpecials = buildBatch(listOf(ep(1, "2025-01-01T10:00:00.000Z", 1, 1, 1)), true).showItems.getValue("show:5")
        assertNull(RetryShape.withoutSpecials(noSpecials))
        val onlySpecials = buildBatch(listOf(ep(1, "2025-01-01T10:00:00.000Z", 0, 1, 1)), true).showItems.getValue("show:5")
        assertNull(RetryShape.withoutSpecials(onlySpecials))
    }

    @Test
    fun asAnimeMovie_becomesAOneEpisodeTitle() {
        val movie = JSONObject(
            """{"ids":{"imdb":"tt1","tmdb":"2"},"watched_at":"2025-03-01T10:00:00Z","title":"Some Film","year":2023}"""
        )
        val out = RetryShape.asAnimeMovie(movie)
        assertFalse(out.has("watched_at"))
        val e = out.getJSONArray("episodes").getJSONObject(0)
        assertEquals(1, e.getInt("number"))
        assertEquals("2025-03-01T10:00:00Z", e.getString("watched_at"))
        assertEquals("tt1", out.getJSONObject("ids").getString("imdb"))
        assertEquals("Some Film", out.getString("title"))
    }

    @Test
    fun buildBatch_sendsARememberedModeFromTheStart() {
        val entries = listOf(
            ep(1, "2025-01-01T10:00:00.000Z", 0, 1, 111),
            ep(2, "2025-01-02T10:00:00.000Z", 1, 1, 222)
        )
        val withIds = buildBatch(entries, true, emptySet(), mapOf("show:5" to "episode-ids"))
        val sent = withIds.payload.getJSONArray("shows").getJSONObject(0)
        val e0 = sent.getJSONArray("seasons").getJSONObject(0).getJSONArray("episodes").getJSONObject(0)
        assertEquals(111L, e0.getJSONObject("ids").getLong("tvdb"))

        val noSpecials = buildBatch(entries, true, emptySet(), mapOf("show:5" to "no-specials"))
        val sent2 = noSpecials.payload.getJSONArray("shows").getJSONObject(0)
        assertEquals(1, sent2.getJSONArray("seasons").length())

        // the base item kept for later retries is the plain one
        assertEquals(2, withIds.showItems.getValue("show:5").getJSONArray("seasons").length())
    }
}
