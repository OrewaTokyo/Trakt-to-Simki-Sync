package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.model.Play
import com.orewa.traktsimklsync.net.http.Guard
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class LibraryFeaturesTest {
    private val ids = mapOf("imdb" to "tt1", "tmdb" to "2")
    private fun movie(id: Long, key: String = "movie:1", at: String = "2026-03-01T10:00:00Z", anime: Boolean = false) =
        Play(id, at, true, "A\tFilm", 2020, ids, key, 0, 0, null, anime, 100)

    private fun ep(id: Long, number: Int, at: String = "2026-03-02T10:00:00Z") =
        Play(id, at, false, "Show", 2021, ids, "show:9", 1, number, "55", false, 40)

    @Test
    fun filterUsesTypeAndDates() {
        val f = Filter(movies = false, anime = true, from = "2026-03-01", to = "2026-03-01")
        assertFalse(f.accepts(movie(1)))
        assertTrue(f.accepts(movie(2, anime = true)))
        assertFalse(f.accepts(ep(3, 1)))
        assertTrue(f.needsGenres)
        assertFalse(Filter(from = "2020-01-01").needsGenres)
    }

    @Test
    fun ledgerLinesRoundTrip() {
        val p = Ledger.decode(Ledger.encode(LedgerEntry(ep(7, 3), 99L)))!!
        assertEquals(99L, p.run)
        assertEquals("show:9:1:3", Ledger.itemKey(p.play))
        assertEquals(ids, p.play.ids)
        assertEquals("55", p.play.epTvdb)
        assertEquals("A Film", Ledger.decode(Ledger.encode(LedgerEntry(movie(1), 0L)))!!.play.title)
    }

    @Test
    fun aDeletedRewatchIsNotARemoval() {
        val ledger = listOf(LedgerEntry(ep(1, 1), 0L), LedgerEntry(ep(2, 2), 0L))
        // play 1 is gone but the same episode is still in the history under another id
        val missing = Ledger.missing(ledger, listOf(ep(50, 1)))
        assertEquals(listOf(2L), missing.map { it.id })
    }

    @Test
    fun undoOnlyTakesWhatTheLastSyncAdded() {
        val ledger = listOf(LedgerEntry(ep(1, 1), 10L), LedgerEntry(ep(2, 1), 20L), LedgerEntry(ep(3, 2), 20L))
        assertEquals(listOf(3L), Ledger.lastRun(ledger).map { it.id })
        assertTrue(Ledger.lastRun(listOf(LedgerEntry(ep(1, 1), 0L))).isEmpty())
    }

    @Test
    fun removalNeverSendsAShowWithoutEpisodesOrADate() {
        val (_, body) = removalBody(listOf(ep(1, 1), movie(2)), false, emptySet(), emptyMap())
        val show = body.getJSONArray("shows").getJSONObject(0)
        assertTrue(show.getJSONArray("seasons").getJSONObject(0).getJSONArray("episodes").length() == 1)
        assertFalse(body.toString().contains("watched_at"))
        assertEquals(1, body.getJSONArray("movies").length())
        val noIds = Play(3, "2026-01-01T00:00:00Z", false, "X", 0, emptyMap(), "show:3", 1, 1, null)
        assertEquals(0, removalBody(listOf(noIds), false, emptySet(), emptyMap()).second.length())
    }

    @Test
    fun releaseTagsAreNumbers() {
        assertEquals(34, Reports.buildNumber("build-34"))
        assertEquals(0, Reports.buildNumber("v1.2"))
    }

    @Test
    fun statsAndCalendarReadAsText() {
        val utc = TimeZone.getTimeZone("UTC")
        val s = Reports.year(listOf(movie(1), ep(2, 1), movie(3, at = "2025-01-01T00:00:00Z")), 2026, utc)
        assertTrue(s, s.startsWith("1 movie plays, 1 episode plays, 1 shows"))
        assertTrue(s, s.contains("About 2 hours"))
        val item = JSONObject("""{"first_aired":"2026-12-28T20:00:00.000Z","episode":{"season":2,"number":5},"show":{"title":"Show"}}""")
        val c = Reports.calendar(JSONArray().put(item), utc)
        assertTrue(c, c.contains("20:00  Show S02E05"))
    }

    @Test
    fun theReadOnlyGuardAllowsOnlyTheNewReads() {
        Guard.check("GET", "https://api.trakt.tv/users/hidden/dropped?type=show")
        Guard.check("GET", "https://api.trakt.tv/calendars/my/shows/2026-12-26/14")
        Guard.check("GET", "https://api.github.com/repos/OrewaTokyo/Trakt-to-Simki-Sync/releases/latest")
        assertThrows(SyncError::class.java) { Guard.check("POST", "https://api.trakt.tv/users/hidden/dropped") }
        assertThrows(SyncError::class.java) { Guard.check("GET", "https://api.github.com/user") }
    }

    @Test
    fun droppedShowsAreReadFromHiddenItems() {
        val arr = JSONArray("""[{"hidden_at":"2026-01-02T03:04:05.000Z","type":"show","show":{"title":"S","year":2000,"ids":{"trakt":5,"imdb":"tt5"}}}]""")
        val e = LibraryRun.entriesOf(arr, false, emptyMap(), emptySet(), true)
        assertEquals(listOf("show:5"), e.map { it.key })
    }
}
