package com.orewa.traktsimklsync.core.engine

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure part of the ratings / watchlist sync: turning a Trakt list answer into items for Simkl. */
class LibraryRunTest {
    private val ratings = JSONArray(
        """[
          {"rated_at":"2025-03-01T10:00:00.000Z","rating":9,"type":"movie","movie":{"title":"Heat","year":1995,"ids":{"trakt":10,"slug":"heat-1995","imdb":"tt0113277","tmdb":949}}},
          {"rated_at":"2025-03-02T10:00:00.000Z","rating":7,"type":"show","show":{"title":"One Piece","year":1999,"ids":{"trakt":5,"slug":"one-piece","tvdb":81797,"tmdb":37854,"imdb":null}}},
          {"rated_at":"2025-03-03T10:00:00.000Z","rating":8,"type":"episode","episode":{"season":1,"number":1,"ids":{"trakt":1}},"show":{"title":"X","year":2000,"ids":{"trakt":6}}},
          {"rated_at":"2025-03-04T10:00:00.000Z","rating":0,"type":"movie","movie":{"title":"Bad","year":2000,"ids":{"trakt":11,"imdb":"tt1"}}},
          {"rated_at":"2025-03-05T10:00:00.000Z","rating":6,"type":"movie","movie":{"title":"NoIds","year":2000,"ids":{"trakt":12}}}
        ]"""
    )

    @Test
    fun idsOf_usesSimklNamesAndSkipsEmptyOnes() {
        val ids = LibraryRun.idsOf(JSONObject("""{"trakt":5,"slug":"one-piece","tvdb":81797,"tmdb":0,"imdb":null}"""))
        assertEquals("81797", ids.getString("tvdb"))
        assertEquals("one-piece", ids.getString("traktslug"))
        assertFalse(ids.has("tmdb"))
        assertFalse(ids.has("imdb"))
        assertFalse(ids.has("trakt"))
    }

    @Test
    fun entriesOf_keepsMoviesAndShowsWithAValidRatingAndIds() {
        val list = LibraryRun.entriesOf(ratings, true, emptyMap(), emptySet())
        assertEquals(listOf("movie:10", "show:5"), list.map { it.key })
        assertTrue(list[0].movie)
        assertEquals(9, list[0].rating)
        assertEquals("2025-03-01T10:00:00Z", list[0].ratedAt)
        assertEquals("tt0113277", list[0].ids.getString("imdb"))
    }

    @Test
    fun entriesOf_appliesHandMatchesAndTheIgnoreList() {
        val list = LibraryRun.entriesOf(ratings, true, mapOf("show:5" to 49108), setOf("movie:10"))
        assertEquals(listOf("show:5"), list.map { it.key })
        val ids = list[0].ids
        assertEquals(49108, ids.getInt("simkl"))
        assertEquals(1, ids.length())
    }

    @Test
    fun watchlistEntriesNeedNoRating() {
        val watchlist = JSONArray(
            """[{"rank":1,"listed_at":"2025-04-01T00:00:00.000Z","type":"movie","movie":{"title":"Heat","year":1995,"ids":{"trakt":10,"imdb":"tt0113277"}}},
                {"rank":2,"listed_at":"2025-04-02T00:00:00.000Z","type":"season","season":{"number":1},"show":{"title":"X","year":2000,"ids":{"trakt":6}}}]"""
        )
        val list = LibraryRun.entriesOf(watchlist, false, emptyMap(), emptySet())
        assertEquals(1, list.size)
        assertEquals(0, list[0].rating)
        assertEquals("2025-04-01T00:00:00Z", list[0].ratedAt)
    }
}
