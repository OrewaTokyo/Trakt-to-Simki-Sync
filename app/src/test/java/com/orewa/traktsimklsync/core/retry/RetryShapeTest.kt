package com.orewa.traktsimklsync.core.retry

import com.orewa.traktsimklsync.core.TestPlays.onePieceJson
import com.orewa.traktsimklsync.core.TestPlays.plays
import com.orewa.traktsimklsync.core.batch.buildBatch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests for the retry forms of a Simkl history item (pure logic, no network). */
class RetryShapeTest {
    private fun sampleBatch() = buildBatch(
        plays(
            onePieceJson(1, "2025-01-01T10:00:00.000Z", 0, 1, 111),
            onePieceJson(2, "2025-01-02T10:00:00.000Z", 1, 1, 222),
            onePieceJson(3, "2025-01-03T10:00:00.000Z", 1, 2, 333)
        ),
        true
    )

    private fun sampleItem(): JSONObject = sampleBatch().showItems.getValue("show:5")

    @Test
    fun buildBatch_remembersEpisodeTvdbIds() {
        val b = buildBatch(
            plays(onePieceJson(1, "2025-01-01T10:00:00.000Z", 1, 1, 222), onePieceJson(2, "2025-01-01T11:00:00.000Z", 1, 2, null)),
            true
        )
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
            plays(onePieceJson(1, "2025-01-01T10:00:00.000Z", 1, 1, 222), onePieceJson(2, "2025-01-01T11:00:00.000Z", 1, 2, null)),
            true
        )
        val item = b.showItems.getValue("show:5")
        val out = RetryShape.withEpisodeIds(item, b.episodeIds.getValue("show:5"))
        assertNotNull(out)
        val eps = out!!.getJSONArray("seasons").getJSONObject(0).getJSONArray("episodes")
        assertEquals(222L, eps.getJSONObject(0).getJSONObject("ids").getLong("tvdb"))
        assertFalse(eps.getJSONObject(1).has("ids"))
        assertEquals(1, eps.getJSONObject(0).getInt("number")) // season/number stay
        assertFalse(item.getJSONArray("seasons").getJSONObject(0).getJSONArray("episodes").getJSONObject(0).has("ids"))
    }

    @Test
    fun withEpisodeIds_isNullWhenNoEpisodeHasAnId() {
        val b = buildBatch(plays(onePieceJson(1, "2025-01-01T10:00:00.000Z", 1, 1, null)), true)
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
        assertEquals(2, item.getJSONArray("seasons").length())
    }

    @Test
    fun withoutSpecials_isNullWithNoSpecialsOrNothingElse() {
        val noSpecials = buildBatch(plays(onePieceJson(1, "2025-01-01T10:00:00.000Z", 1, 1, 1)), true).showItems.getValue("show:5")
        assertNull(RetryShape.withoutSpecials(noSpecials))
        val onlySpecials = buildBatch(plays(onePieceJson(1, "2025-01-01T10:00:00.000Z", 0, 1, 1)), true).showItems.getValue("show:5")
        assertNull(RetryShape.withoutSpecials(onlySpecials))
    }

    @Test
    fun withOnlyId_keepsExactlyOneId() {
        val item = sampleItem()
        val imdb = RetryShape.withOnlyId(item, "imdb")!!
        assertEquals(1, imdb.getJSONObject("ids").length())
        assertEquals("tt0388629", imdb.getJSONObject("ids").getString("imdb"))
        val tvdb = RetryShape.withOnlyId(item, "tvdb")!!
        assertEquals("81797", tvdb.getJSONObject("ids").getString("tvdb"))
        assertEquals(2, imdb.getJSONArray("seasons").length()) // the rest of the item stays
        assertTrue(item.getJSONObject("ids").length() > 1) // original untouched
    }

    @Test
    fun withOnlyId_isNullWhenThereIsNothingToDrop() {
        val one = JSONObject("""{"ids":{"imdb":"tt1"},"title":"A"}""")
        assertNull(RetryShape.withOnlyId(one, "imdb"))
        val two = JSONObject("""{"ids":{"imdb":"tt1","tmdb":"2"},"title":"A"}""")
        assertNull(RetryShape.withOnlyId(two, "tvdb"))
        assertNull(RetryShape.withOnlyId(JSONObject("""{"title":"A"}"""), "imdb"))
    }

    @Test
    fun titleOnly_dropsAllIds() {
        val out = RetryShape.titleOnly(sampleItem())!!
        assertFalse(out.has("ids"))
        assertEquals("One Piece", out.getString("title"))
        assertEquals(1999, out.getInt("year"))
        assertNull(RetryShape.titleOnly(JSONObject("""{"title":"A"}""")))
        assertNull(RetryShape.titleOnly(JSONObject("""{"ids":{"imdb":"tt1"}}""")))
    }

    @Test
    fun asAnimeMovie_becomesAOneEpisodeTitle() {
        val movie = JSONObject("""{"ids":{"imdb":"tt1","tmdb":"2"},"watched_at":"2025-03-01T10:00:00Z","title":"Some Film","year":2023}""")
        val out = RetryShape.asAnimeMovie(movie)
        assertFalse(out.has("watched_at"))
        val e = out.getJSONArray("episodes").getJSONObject(0)
        assertEquals(1, e.getInt("number"))
        assertEquals("2025-03-01T10:00:00Z", e.getString("watched_at"))
        assertEquals("tt1", out.getJSONObject("ids").getString("imdb"))
        assertEquals("Some Film", out.getString("title"))
    }

    @Test
    fun apply_knowsWhichStepsFitMoviesAndShows() {
        val show = sampleItem()
        val movie = JSONObject("""{"ids":{"imdb":"tt1","tmdb":"2"},"watched_at":"2025-03-01T10:00:00Z","title":"Some Film","year":2023}""")
        assertNull(RetryShape.apply("anime-movie", show, emptyMap(), false))
        assertNotNull(RetryShape.apply("as-anime", show, emptyMap(), false))
        assertNull(RetryShape.apply("as-anime", movie, emptyMap(), true))
        assertNull(RetryShape.apply("only-tvdb", movie, emptyMap(), true))
        assertNotNull(RetryShape.apply("only-tmdb", movie, emptyMap(), true))
        assertNotNull(RetryShape.apply("title-year", movie, emptyMap(), true))
        assertNull(RetryShape.apply("nonsense", show, emptyMap(), false))
    }

    @Test
    fun bucketFor_putsAnimeFormsInTheAnimeList() {
        assertEquals("anime", RetryShape.bucketFor("as-anime", false))
        assertEquals("anime", RetryShape.bucketFor("anime-movie", true))
        assertEquals("movies", RetryShape.bucketFor("only-imdb", true))
        assertEquals("shows", RetryShape.bucketFor("only-imdb", false))
    }

    @Test
    fun everyStepHasALabelAndTheOrderIsStable() {
        for (s in RetryShape.STEPS) assertTrue(RetryShape.label(s).isNotEmpty())
        assertEquals("episode-ids", RetryShape.STEPS.first())
        assertEquals("anime-movie", RetryShape.STEPS.last())
        assertEquals(RetryShape.STEPS.size, RetryShape.STEPS.toSet().size)
    }

    @Test
    fun buildBatch_sendsARememberedModeFromTheStart() {
        val entries = plays(
            onePieceJson(1, "2025-01-01T10:00:00.000Z", 0, 1, 111),
            onePieceJson(2, "2025-01-02T10:00:00.000Z", 1, 1, 222)
        )
        val withIds = buildBatch(entries, true, emptySet(), mapOf("show:5" to "episode-ids"))
        val sent = withIds.payload.getJSONArray("shows").getJSONObject(0)
        val e0 = sent.getJSONArray("seasons").getJSONObject(0).getJSONArray("episodes").getJSONObject(0)
        assertEquals(111L, e0.getJSONObject("ids").getLong("tvdb"))

        val noSpecials = buildBatch(entries, true, emptySet(), mapOf("show:5" to "no-specials"))
        assertEquals(1, noSpecials.payload.getJSONArray("shows").getJSONObject(0).getJSONArray("seasons").length())
        assertEquals(2, withIds.showItems.getValue("show:5").getJSONArray("seasons").length())
    }

    @Test
    fun flipSteps_applyTheFormOnTopOfTheOtherNumbering() {
        val item = sampleItem() // has the TVDB flag
        val noSpecials = RetryShape.apply("no-specials" + RetryShape.FLIP, item, emptyMap(), false)!!
        assertFalse(noSpecials.has(RetryShape.FLAG))
        assertEquals(1, noSpecials.getJSONArray("seasons").length()) // specials dropped too
        val byTitle = RetryShape.apply("title-year" + RetryShape.FLIP, item, emptyMap(), false)!!
        assertFalse(byTitle.has("ids"))
        assertFalse(byTitle.has(RetryShape.FLAG))
        assertTrue(item.has(RetryShape.FLAG)) // original untouched
        assertNull(RetryShape.apply("no-specials" + RetryShape.FLIP, item, emptyMap(), true)) // movies have no numbering
        assertEquals("anime", RetryShape.bucketFor("as-anime" + RetryShape.FLIP, false))
        assertEquals("shows", RetryShape.bucketFor("title-year" + RetryShape.FLIP, false))
        assertTrue(RetryShape.label("title-year" + RetryShape.FLIP).endsWith("and the other season numbering"))
    }

    @Test
    fun everyFlipStepHasItsPlainStepToo() {
        for (s in RetryShape.STEPS) {
            if (s.endsWith(RetryShape.FLIP)) assertTrue(s, RetryShape.STEPS.contains(s.removeSuffix(RetryShape.FLIP)))
        }
        assertEquals(RetryShape.STEPS.size, RetryShape.STEPS.toSet().size)
    }

    @Test
    fun buildBatch_remembersWhichHistoryIdsBelongToEachEpisode() {
        val b = buildBatch(
            plays(
                onePieceJson(1, "2025-01-01T10:00:00.000Z", 1, 1, null),
                onePieceJson(2, "2025-02-01T10:00:00.000Z", 1, 1, null), // watched twice
                onePieceJson(3, "2025-01-01T11:00:00.000Z", 1, 2, null)
            ),
            true
        )
        val h = b.episodeHist.getValue("show:5")
        assertEquals(listOf(1L, 2L), h.getValue("1:1"))
        assertEquals(listOf(3L), h.getValue("1:2"))
    }

    @Test
    fun probeOf_keepsOneRegularEpisodeAndTheItemsIds() {
        val probe = RetryShape.probeOf(sampleItem())!!
        assertEquals("81797", probe.getJSONObject("ids").getString("tvdb"))
        assertTrue(probe.optBoolean(RetryShape.FLAG, false))
        val seasons = probe.getJSONArray("seasons")
        assertEquals(1, seasons.length())
        assertEquals(1, seasons.getJSONObject(0).getInt("number")) // season 0 (specials) is not chosen
        assertEquals(1, seasons.getJSONObject(0).getJSONArray("episodes").length())
        assertNull(RetryShape.probeOf(org.json.JSONObject("""{"ids":{"tmdb":"1"}}""")))
    }
}
