package com.orewa.traktsimklsync

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-logic tests: date handling, batching, matching. They run on the build server, not on the phone. */
class SyncLogicTest {
    private fun movie(id: Long, watched: String, trakt: Int): JSONObject = JSONObject(
        """{"id":$id,"watched_at":"$watched","type":"movie",
            "movie":{"title":"Movie $trakt","year":2020,"ids":{"trakt":$trakt,"imdb":"tt$trakt","tmdb":9$trakt}}}"""
    )

    private fun episode(id: Long, watched: String, season: Int, number: Int): JSONObject = JSONObject(
        """{"id":$id,"watched_at":"$watched","type":"episode",
            "episode":{"season":$season,"number":$number},
            "show":{"title":"Big Show","year":2015,"ids":{"trakt":77,"imdb":"tt7777","tvdb":4242,"slug":"big-show"}}}"""
    )

    @Test
    fun normTs_dropsMillisecondsAndKeepsUtc() {
        assertEquals("2024-05-15T20:00:07Z", normTs("2024-05-15T20:00:07.000Z"))
        assertEquals("2024-05-15T20:00:07Z", normTs("2024-05-15T20:00:07Z"))
    }

    @Test
    fun normTs_rejectsGarbage() {
        assertNull(normTs("yesterday"))
        assertNull(normTs(""))
        assertNull(normTs(null))
    }

    @Test
    fun shiftDays_movesByWholeDays() {
        assertEquals("2024-05-14T20:00:07Z", shiftDays("2024-05-15T20:00:07Z", -1))
        assertEquals("2024-06-01T00:00:00Z", shiftDays("2024-05-31T00:00:00Z", 1))
        assertEquals("not a date", shiftDays("not a date", -1))
    }

    @Test
    fun labelOf_addsYearWhenKnown() {
        assertEquals("Dune (2021)", labelOf("Dune", 2021))
        assertEquals("Dune", labelOf("Dune", 0))
        assertEquals("Unknown title (2021)", labelOf(null, 2021))
    }

    @Test
    fun simklIds_skipsZeroAndAddsSlug() {
        val ids = JSONObject("""{"imdb":"tt1","tmdb":0,"tvdb":55,"slug":"a-b"}""")
        val m = simklIds(ids)
        assertEquals("tt1", m["imdb"])
        assertEquals("55", m["tvdb"])
        assertEquals("a-b", m["traktslug"])
        assertFalse(m.containsKey("tmdb"))
    }

    @Test
    fun buildBatch_keepsTheEarliestPlayOfAMovie() {
        val entries = listOf(
            movie(2, "2025-03-01T10:00:00.000Z", 5),
            movie(1, "2024-01-01T10:00:00.000Z", 5)
        )
        val b = buildBatch(entries, true)
        val movies = b.payload.getJSONArray("movies")
        assertEquals(1, movies.length())
        assertEquals("2024-01-01T10:00:00Z", movies.getJSONObject(0).getString("watched_at"))
        assertEquals(2, b.histByKey["movie:5"]?.size)
        assertEquals(1, b.counts["movie:5"])
    }

    @Test
    fun buildBatch_groupsEpisodesBySeason() {
        val entries = listOf(
            episode(1, "2025-01-01T10:00:00.000Z", 1, 1),
            episode(2, "2025-01-02T10:00:00.000Z", 1, 2),
            episode(3, "2025-02-01T10:00:00.000Z", 2, 1)
        )
        val b = buildBatch(entries, true)
        val shows = b.payload.getJSONArray("shows")
        assertEquals(1, shows.length())
        assertEquals(2, shows.getJSONObject(0).getJSONArray("seasons").length())
        assertEquals(3, b.episodes)
        assertEquals(3, b.counts["show:77"])
        assertEquals(0, b.movies)
    }

    @Test
    fun buildBatch_animeFlagAndOverrides() {
        val entries = listOf(episode(1, "2025-01-01T10:00:00.000Z", 1, 1))
        val on = buildBatch(entries, true).payload.getJSONArray("shows").getJSONObject(0)
        assertTrue(on.optBoolean("use_tvdb_anime_seasons", false))
        val off = buildBatch(entries, false).payload.getJSONArray("shows").getJSONObject(0)
        assertFalse(off.has("use_tvdb_anime_seasons"))
        // a show remembered as "needs the other numbering" is sent the other way
        val flipped = buildBatch(entries, true, setOf("show:77")).payload.getJSONArray("shows").getJSONObject(0)
        assertFalse(flipped.has("use_tvdb_anime_seasons"))
    }

    @Test
    fun buildBatch_skipsPlaysWithoutADate() {
        val bad = JSONObject(
            """{"id":9,"watched_at":null,"type":"movie","movie":{"title":"X","year":2000,"ids":{"trakt":1}}}"""
        )
        val b = buildBatch(listOf(bad, movie(1, "2024-01-01T10:00:00.000Z", 5)), true)
        assertEquals(1, b.skipped)
        assertEquals(1, b.movies)
    }

    @Test
    fun failedKeys_tracesNotFoundBackToTheShow() {
        val b = buildBatch(listOf(episode(1, "2025-01-01T10:00:00.000Z", 1, 1)), true)
        val resp = JSONObject("""{"added":{"movies":0,"episodes":0},"not_found":{"shows":[{"title":"Big Show","ids":{"imdb":"tt7777"}}]}}""")
        val f = failedKeys(resp, b.index)
        assertTrue(f.keys.contains("show:77"))
        assertEquals(0, f.unmatched)
    }

    @Test
    fun failedKeys_countsItemsItCannotTrace() {
        val b = buildBatch(listOf(episode(1, "2025-01-01T10:00:00.000Z", 1, 1)), true)
        val resp = JSONObject("""{"not_found":{"movies":[{"title":"Ghost","ids":{"imdb":"tt0"}}]}}""")
        val f = failedKeys(resp, b.index)
        assertTrue(f.keys.isEmpty())
        assertEquals(1, f.unmatched)
    }

    @Test
    fun failedKeys_nothingMissingMeansNothingFailed() {
        val f = failedKeys(JSONObject("""{"added":{"movies":1}}"""), emptyMap())
        assertNotNull(f)
        assertTrue(f.keys.isEmpty())
    }
}
