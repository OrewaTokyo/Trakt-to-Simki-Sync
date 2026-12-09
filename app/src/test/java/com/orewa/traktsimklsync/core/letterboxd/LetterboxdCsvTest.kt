package com.orewa.traktsimklsync.core.letterboxd

import com.orewa.traktsimklsync.core.model.Play
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.util.TimeZone
import org.junit.Test

/** The Letterboxd import file: right day in the right time zone, rewatch flags, escaping and splitting. */
class LetterboxdCsvTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val newYork = TimeZone.getTimeZone("America/New_York")
    private val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
    private var nextId = 1L

    private fun movie(
        at: String, title: String? = "Heat", year: Int = 1995, tmdb: String? = "949", imdb: String? = "tt0113277",
        trakt: String = "100"
    ): Play {
        val ids = LinkedHashMap<String, String>()
        if (tmdb != null) ids["tmdb"] = tmdb
        if (imdb != null) ids["imdb"] = imdb
        return Play(nextId++, at, true, title, year, ids, "movie:$trakt", 0, 0, null)
    }

    private fun episode(at: String) = Play(nextId++, at, false, "Show", 2020, mapOf("tmdb" to "1"), "show:5", 1, 1, null)

    private fun lines(f: LetterboxdFile): List<String> = f.parts[0].trim().split("\n")

    @Test
    fun theDayIsWorkedOutInTheGivenTimeZoneNotInUtc() {
        // 02:00 UTC on 9 Dec is still the evening of 8 Dec in New York, but already 9 Dec morning in Tokyo
        assertEquals("2026-12-09", LetterboxdCsv.localDate("2026-12-09T02:00:00Z", utc))
        assertEquals("2026-12-08", LetterboxdCsv.localDate("2026-12-09T02:00:00Z", newYork))
        assertEquals("2026-12-09", LetterboxdCsv.localDate("2026-12-09T02:00:00Z", tokyo))
        assertEquals("2026-12-09", LetterboxdCsv.localDate("2026-12-08T20:00:00Z", tokyo))
    }

    @Test
    fun anUnreadableTimeGivesNoDate() {
        assertNull(LetterboxdCsv.localDate("not a time", utc))
    }

    @Test
    fun theFileHasTheHeaderAndOneRowPerFilm() {
        val f = LetterboxdCsv.build(listOf(movie("2025-03-01T20:15:00Z")), utc)
        assertEquals(LetterboxdCsv.HEADER, lines(f)[0])
        assertEquals("949,tt0113277,\"Heat\",1995,2025-03-01,false", lines(f)[1])
        assertEquals(1, f.films)
        assertEquals(1, f.entries)
    }

    @Test
    fun theSameFilmOnTheSameDayIsOneEntry() {
        val f = LetterboxdCsv.build(
            listOf(movie("2025-03-01T10:00:00Z"), movie("2025-03-01T21:00:00Z")), utc
        )
        assertEquals(1, f.entries)
        assertEquals(0, f.rewatches)
    }

    @Test
    fun aLaterDayOfTheSameFilmIsARewatchAndTheFirstIsNot() {
        val f = LetterboxdCsv.build(
            listOf(movie("2025-05-01T10:00:00Z"), movie("2025-03-01T10:00:00Z"), movie("2025-04-01T10:00:00Z")), utc
        )
        assertEquals(3, f.entries)
        assertEquals(2, f.rewatches)
        val l = lines(f)
        assertTrue(l[1].endsWith("2025-03-01,false"))
        assertTrue(l[2].endsWith("2025-04-01,true"))
        assertTrue(l[3].endsWith("2025-05-01,true"))
    }

    @Test
    fun episodesAreLeftOutBecauseLetterboxdOnlyHasFilms() {
        val f = LetterboxdCsv.build(listOf(episode("2025-03-01T10:00:00Z"), movie("2025-03-02T10:00:00Z")), utc)
        assertEquals(1, f.entries)
        assertEquals(1, f.skippedEpisodes)
    }

    @Test
    fun aQuoteInATitleIsEscapedWithABackslashAndACommaStaysInsideQuotes() {
        assertEquals("\"Say \\\"hi\\\", please\"", LetterboxdCsv.quote("Say \"hi\", please"))
        assertEquals("\"Paris, Texas\"", LetterboxdCsv.quote("Paris, Texas"))
        assertEquals("\"A B\"", LetterboxdCsv.quote("A\nB"))
    }

    @Test
    fun aFilmWithoutIdsIsMatchedByTitleAndYear() {
        val f = LetterboxdCsv.build(listOf(movie("2025-03-01T10:00:00Z", tmdb = null, imdb = null)), utc)
        assertEquals(1, f.matchedByTitle)
        assertEquals(",,\"Heat\",1995,2025-03-01,false", lines(f)[1])
    }

    @Test
    fun aFilmWithNothingToMatchWithIsLeftOut() {
        val f = LetterboxdCsv.build(listOf(movie("2025-03-01T10:00:00Z", title = null, tmdb = null, imdb = null)), utc)
        assertEquals(0, f.entries)
        assertEquals(1, f.skippedUnmatchable)
        assertEquals(0, f.parts.size)
    }

    @Test
    fun aBigHistoryIsSplitIntoCompleteFilesUnderTheLimit() {
        val plays = ArrayList<Play>()
        for (i in 0 until 30000) {
            plays.add(movie("2025-03-01T10:00:00Z", title = "Film number $i", tmdb = "$i", imdb = "tt$i", trakt = "$i"))
        }
        val f = LetterboxdCsv.build(plays, utc)
        assertTrue(f.parts.size > 1)
        var rows = 0
        for (p in f.parts) {
            assertTrue(p.toByteArray(Charsets.UTF_8).size <= 1_000_000)
            assertTrue(p.startsWith(LetterboxdCsv.HEADER + "\n"))
            rows += p.trim().split("\n").size - 1
        }
        assertEquals(30000, rows)
    }

    @Test
    fun rowsAreInDateOrder() {
        val f = LetterboxdCsv.build(
            listOf(
                movie("2025-06-01T10:00:00Z", title = "B", trakt = "2", tmdb = "2"),
                movie("2025-01-01T10:00:00Z", title = "A", trakt = "1", tmdb = "1")
            ),
            utc
        )
        assertEquals("2025-01-01", f.firstDate)
        assertEquals("2025-06-01", f.lastDate)
        assertTrue(lines(f)[1].contains("\"A\""))
    }
}
