package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.model.Play
import com.orewa.traktsimklsync.net.auth.Pkce
import com.orewa.traktsimklsync.net.trakt.Trakt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

class UpdateFeaturesTest {
    private fun play(id: Long, key: String, movie: Boolean, season: Int, number: Int, day: String) =
        Play(id, "${day}T10:00:00Z", movie, "T", 2020, emptyMap(), key, season, number, null)

    @Test
    fun verifyOnlyExpectsWhatTheFilterLetsThrough() {
        val plays = listOf(
            play(1, "movie:1", true, 0, 0, "2026-01-01"),
            play(2, "show:2", false, 1, 1, "2025-01-01"),
            play(3, "show:2", false, 1, 2, "2026-01-02"),
            play(4, "show:2", false, 1, 2, "2026-01-03"), // a rewatch counts once
            play(5, "show:2", false, 0, 1, "2026-01-03") // specials are not compared
        )
        val (movies, shows) = allowed(plays, Filter(movies = false, from = "2026-01-01"))
        assertEquals(emptySet<String>(), movies)
        assertEquals(mapOf("show:2" to 1), shows)
    }

    @Test
    fun pkceMatchesTheExampleInTheStandard() {
        // RFC 7636, appendix B
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        )
        assertEquals(43, Pkce.random().length)
    }

    @Test
    fun todaysEpisodesAreListed() {
        val item = """{"first_aired":"2026-12-26T20:00:00.000Z","episode":{"season":1,"number":3},"show":{"title":"S"}}"""
        val arr = JSONArray().put(JSONObject(item))
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals(listOf("S S01E03 at 20:00"), Reports.airingOn(arr, utc, "2026-12-26"))
        assertEquals(emptyList<String>(), Reports.airingOn(arr, utc, "2026-12-27"))
    }

    @Test
    fun traktAccountProblemsHaveWords() {
        for (code in listOf(403, 420, 423, 426)) assertNotNull(Trakt.problem(code))
        assertNull(Trakt.problem(500))
    }
}
