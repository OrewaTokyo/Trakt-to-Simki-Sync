package com.orewa.traktsimklsync.core.batch

import com.orewa.traktsimklsync.core.TestPlays.episodeJson
import com.orewa.traktsimklsync.core.TestPlays.movieJson
import com.orewa.traktsimklsync.core.TestPlays.plays
import com.orewa.traktsimklsync.core.model.Play
import com.orewa.traktsimklsync.core.model.simklIds
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchBuilderTest {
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
    fun play_isNullWithoutADateIdOrType() {
        val bad = JSONObject("""{"id":9,"watched_at":null,"type":"movie","movie":{"title":"X","year":2000,"ids":{"trakt":1}}}""")
        assertNull(Play.fromJson(bad))
        assertNull(Play.fromJson(JSONObject("""{"id":1,"watched_at":"2024-01-01T10:00:00.000Z","type":"person"}""")))
        assertNull(Play.fromJson(JSONObject("""{"watched_at":"2024-01-01T10:00:00.000Z","type":"movie","movie":{"ids":{"trakt":1}}}""")))
        assertNotNull(Play.fromJson(movieJson(1, "2024-01-01T10:00:00.000Z", 5)))
    }

    @Test
    fun play_keepsTheKeyAndNormalisedDate() {
        val p = Play.fromJson(episodeJson(4, "2025-01-01T10:00:00.000Z", 2, 3))!!
        assertEquals("show:77", p.key)
        assertEquals("2025-01-01T10:00:00Z", p.watchedAt)
        assertEquals(2, p.season)
        assertEquals(3, p.number)
        assertEquals("Big Show (2015)", p.label)
    }

    @Test
    fun buildBatch_keepsTheEarliestPlayOfAMovie() {
        val b = buildBatch(plays(movieJson(2, "2025-03-01T10:00:00.000Z", 5), movieJson(1, "2024-01-01T10:00:00.000Z", 5)), true)
        val movies = b.payload.getJSONArray("movies")
        assertEquals(1, movies.length())
        assertEquals("2024-01-01T10:00:00Z", movies.getJSONObject(0).getString("watched_at"))
        assertEquals(2, b.histByKey["movie:5"]?.size)
        assertEquals(1, b.counts["movie:5"])
    }

    @Test
    fun buildBatch_groupsEpisodesBySeason() {
        val b = buildBatch(
            plays(
                episodeJson(1, "2025-01-01T10:00:00.000Z", 1, 1),
                episodeJson(2, "2025-01-02T10:00:00.000Z", 1, 2),
                episodeJson(3, "2025-02-01T10:00:00.000Z", 2, 1)
            ),
            true
        )
        val shows = b.payload.getJSONArray("shows")
        assertEquals(1, shows.length())
        assertEquals(2, shows.getJSONObject(0).getJSONArray("seasons").length())
        assertEquals(3, b.episodes)
        assertEquals(3, b.counts["show:77"])
        assertEquals(0, b.movies)
    }

    @Test
    fun buildBatch_animeFlagAndOverrides() {
        val p = plays(episodeJson(1, "2025-01-01T10:00:00.000Z", 1, 1))
        assertTrue(buildBatch(p, true).payload.getJSONArray("shows").getJSONObject(0).optBoolean("use_tvdb_anime_seasons", false))
        assertFalse(buildBatch(p, false).payload.getJSONArray("shows").getJSONObject(0).has("use_tvdb_anime_seasons"))
        // a show remembered as "needs the other numbering" is sent the other way
        val flipped = buildBatch(p, true, setOf("show:77")).payload.getJSONArray("shows").getJSONObject(0)
        assertFalse(flipped.has("use_tvdb_anime_seasons"))
    }

    @Test
    fun buildBatch_rememberedAnimeModeGoesInTheAnimeList() {
        val p = plays(episodeJson(1, "2025-01-01T10:00:00.000Z", 1, 1))
        val b = buildBatch(p, true, emptySet(), mapOf("show:77" to "as-anime"))
        assertFalse(b.payload.has("shows"))
        assertEquals(1, b.payload.getJSONArray("anime").length())
        // the base item kept for retries is still the plain one
        assertNotNull(b.showItems["show:77"])
    }

    @Test
    fun buildBatch_rememberedSingleIdAndTitleModes() {
        val p = plays(episodeJson(1, "2025-01-01T10:00:00.000Z", 1, 1))
        val imdb = buildBatch(p, true, emptySet(), mapOf("show:77" to "only-imdb")).payload.getJSONArray("shows").getJSONObject(0)
        assertEquals(1, imdb.getJSONObject("ids").length())
        assertEquals("tt7777", imdb.getJSONObject("ids").getString("imdb"))
        val title = buildBatch(p, true, emptySet(), mapOf("show:77" to "title-year")).payload.getJSONArray("shows").getJSONObject(0)
        assertFalse(title.has("ids"))
        assertEquals("Big Show", title.getString("title"))
    }

    @Test
    fun buildBatch_aModeThatDoesNotApplyIsIgnored() {
        // "no-specials" on a show without specials changes nothing: the plain item is sent
        val p = plays(episodeJson(1, "2025-01-01T10:00:00.000Z", 1, 1))
        val b = buildBatch(p, true, emptySet(), mapOf("show:77" to "no-specials"))
        assertEquals(1, b.payload.getJSONArray("shows").length())
    }

    @Test
    fun buildBatch_indexesIdsAndUniqueTitles() {
        val b = buildBatch(plays(episodeJson(1, "2025-01-01T10:00:00.000Z", 1, 1), movieJson(2, "2025-01-02T10:00:00.000Z", 5)), true)
        assertEquals("show:77", b.index["show|imdb|tt7777"])
        assertEquals("movie:5", b.index["movie|imdb|tt5"])
        assertEquals("show:77", b.titleIndex["show|big show"])
    }
}
