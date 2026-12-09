package com.orewa.traktsimklsync.core.letterboxd

import com.orewa.traktsimklsync.core.model.Play
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** The finished import file(s) for Letterboxd and what is in them. */
class LetterboxdFile(
    /** Each part is a complete CSV (with its header) under Letterboxd's 1 MB limit per file. */
    val parts: List<String>,
    /** Different films, diary entries (one per film and day) and how many of those are flagged as rewatches. */
    val films: Int,
    val entries: Int,
    val rewatches: Int,
    /** Entries that Letterboxd has to match by title and year because Trakt gave no TMDB / IMDb id. */
    val matchedByTitle: Int,
    /** Movie plays left out: no id and no title and year to match with. */
    val skippedUnmatchable: Int,
    /** Episode plays left out: Letterboxd only has films. */
    val skippedEpisodes: Int,
    val firstDate: String,
    val lastDate: String
)

/**
 * Turns Trakt movie plays into Letterboxd's import format (https://letterboxd.com/about/importing-data/).
 *
 * What Letterboxd accepts, and so what this does:
 *  - WatchedDate is a calendar date, YYYY-MM-DD. It has NO time of day, so only the day can be imported.
 *    Trakt stores the time in UTC; the day is worked out in [zone] (your phone's time zone), so a film
 *    watched at 11 pm local time lands on the day you actually watched it.
 *  - Only films exist on Letterboxd: episodes are left out.
 *  - Films are matched by tmdbID / imdbID (exact); Title and Year are only a fallback and for the preview.
 *  - The same film on the same day is one diary entry; a later day of the same film is flagged Rewatch.
 *  - UTF-8, comma separated, every film title in quotes; a quote inside a title is escaped with a backslash.
 *  - 1 MB limit per file, so a big history is split into several complete files.
 */
object LetterboxdCsv {
    const val HEADER = "tmdbID,imdbID,Title,Year,WatchedDate,Rewatch"

    /** Letterboxd's limit is 1 MB per file; stay well below it. */
    const val MAX_PART_BYTES = 900_000

    /** The local calendar day of a normalised UTC time ("YYYY-MM-DDTHH:MM:SSZ"), or null when it can't be read. */
    fun localDate(utc: String, zone: TimeZone): String? {
        return try {
            val inFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            inFmt.timeZone = TimeZone.getTimeZone("UTC")
            inFmt.isLenient = false
            val d = inFmt.parse(utc) ?: return null
            val out = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            out.timeZone = zone
            out.format(d)
        } catch (e: Exception) {
            null
        }
    }

    /** One title in quotes; a quote (or backslash) inside is escaped with a backslash, as Letterboxd asks. */
    fun quote(s: String): String {
        val clean = s.replace("\r", " ").replace("\n", " ")
        return "\"" + clean.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    private class Row(val date: String, val title: String, val line: String)

    fun build(plays: List<Play>, zone: TimeZone): LetterboxdFile {
        var skippedEpisodes = 0
        var skippedUnmatchable = 0
        var matchedByTitle = 0
        // film key -> its play days (unique, oldest first), and how to write the film's columns
        val days = LinkedHashMap<String, java.util.TreeSet<String>>()
        val info = HashMap<String, Play>()
        for (p in plays) {
            if (!p.isMovie) {
                skippedEpisodes++
                continue
            }
            val tmdb = p.ids["tmdb"]
            val imdb = p.ids["imdb"]
            val title = p.title ?: ""
            if (tmdb == null && imdb == null && (title.isBlank() || p.year <= 0)) {
                skippedUnmatchable++
                continue
            }
            val day = localDate(p.watchedAt, zone)
            if (day == null) {
                skippedUnmatchable++
                continue
            }
            days.getOrPut(p.key) { java.util.TreeSet() }.add(day)
            if (!info.containsKey(p.key)) info[p.key] = p
        }

        val rows = ArrayList<Row>()
        var rewatches = 0
        for ((key, set) in days) {
            val p = info[key] ?: continue
            val tmdb = p.ids["tmdb"] ?: ""
            val imdb = p.ids["imdb"] ?: ""
            val hasId = tmdb.isNotEmpty() || imdb.isNotEmpty()
            val title = p.title ?: ""
            var first = true
            for (day in set) {
                val rewatch = !first
                first = false
                if (rewatch) rewatches++
                if (!hasId) matchedByTitle++
                val line = tmdb + "," + imdb + "," + (if (title.isEmpty()) "" else quote(title)) + "," +
                    (if (p.year > 0) p.year.toString() else "") + "," + day + "," + (if (rewatch) "true" else "false")
                rows.add(Row(day, title, line))
            }
        }
        rows.sortWith(compareBy<Row> { it.date }.thenBy { it.title })

        val parts = ArrayList<String>()
        var sb = StringBuilder(HEADER).append('\n')
        var size = HEADER.length + 1
        var inPart = 0
        for (r in rows) {
            val line = r.line
            val bytes = line.toByteArray(Charsets.UTF_8).size + 1
            if (inPart > 0 && size + bytes > MAX_PART_BYTES) {
                parts.add(sb.toString())
                sb = StringBuilder(HEADER).append('\n')
                size = HEADER.length + 1
                inPart = 0
            }
            sb.append(line).append('\n')
            size += bytes
            inPart++
        }
        if (inPart > 0) parts.add(sb.toString())
        return LetterboxdFile(
            parts = parts,
            films = days.size,
            entries = rows.size,
            rewatches = rewatches,
            matchedByTitle = matchedByTitle,
            skippedUnmatchable = skippedUnmatchable,
            skippedEpisodes = skippedEpisodes,
            firstDate = if (rows.isEmpty()) "" else rows[0].date,
            lastDate = if (rows.isEmpty()) "" else rows[rows.size - 1].date
        )
    }
}
