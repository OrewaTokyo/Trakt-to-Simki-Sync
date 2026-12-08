package com.orewa.traktsimklsync.core.batch

import com.orewa.traktsimklsync.core.TestPlays.episodeJson
import com.orewa.traktsimklsync.core.TestPlays.movieJson
import com.orewa.traktsimklsync.core.TestPlays.plays
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotFoundTest {
    private fun batch() = buildBatch(plays(episodeJson(1, "2025-01-01T10:00:00.000Z", 1, 1), movieJson(2, "2025-01-02T10:00:00.000Z", 5)), true)

    @Test
    fun tracesNotFoundBackToTheShow() {
        val resp = JSONObject("""{"added":{"movies":0,"episodes":0},"not_found":{"shows":[{"title":"Big Show","ids":{"imdb":"tt7777"}}]}}""")
        val f = failedKeys(resp, batch().index)
        assertTrue(f.keys.contains("show:77"))
        assertEquals(0, f.unmatched)
    }

    @Test
    fun readsAnyBucketNameIncludingAnime() {
        val resp = JSONObject("""{"added":{},"not_found":{"anime":[{"ids":{"tvdb":"4242"}}]}}""")
        val f = failedKeys(resp, batch().index)
        assertTrue(f.keys.contains("show:77"))
    }

    @Test
    fun countsItemsItCannotTraceAndSaysWhichKind() {
        val resp = JSONObject("""{"not_found":{"movies":[{"title":"Ghost","ids":{"imdb":"tt0"}}]}}""")
        val f = failedKeys(resp, batch().index)
        assertTrue(f.keys.isEmpty())
        assertEquals(1, f.unmatched)
        assertTrue(f.untracedKinds.contains("movie"))
        assertEquals(1, f.untracedKinds.size)
    }

    @Test
    fun fallsBackToTheTitleWhenIdsDoNotMatch() {
        val b = batch()
        val resp = JSONObject("""{"not_found":{"shows":[{"title":"Big Show","ids":{"imdb":"tt-other"}}]}}""")
        val f = failedKeys(resp, b.index, b.titleIndex)
        assertTrue(f.keys.contains("show:77"))
        assertEquals(0, f.unmatched)
    }

    @Test
    fun anIdFiledUnderTheOtherKindStillMatches() {
        // Simkl may list a show we sent as a movie-style entry; imdb ids are unambiguous so it is traced
        val resp = JSONObject("""{"not_found":{"movies":[{"ids":{"imdb":"tt7777"}}]}}""")
        val f = failedKeys(resp, batch().index)
        assertTrue(f.keys.contains("show:77"))
    }

    @Test
    fun tmdbIdsAreNeverMatchedAcrossKinds() {
        // movie 5 has tmdb 95; a not-found SHOW with tmdb 95 must not be blamed on the movie
        val resp = JSONObject("""{"not_found":{"shows":[{"ids":{"tmdb":"95"}}]}}""")
        val f = failedKeys(resp, batch().index)
        assertTrue(f.keys.isEmpty())
        assertEquals(1, f.unmatched)
    }

    @Test
    fun nothingMissingMeansNothingFailed() {
        val f = failedKeys(JSONObject("""{"added":{"movies":1}}"""), emptyMap())
        assertTrue(f.keys.isEmpty())
        assertEquals(0, f.unmatched)
    }
}
