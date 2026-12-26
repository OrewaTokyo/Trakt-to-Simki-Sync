package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.letterboxd.LetterboxdCsv
import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.data.export.LetterboxdExport
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.http.Guard
import com.orewa.traktsimklsync.net.http.SyncError
import com.orewa.traktsimklsync.net.trakt.Trakt
import java.util.TimeZone

/**
 * Makes a file for Letterboxd's importer from your Trakt history. Read-only on Trakt (it reads the history, nothing is
 * changed there), and it does not touch Simkl or the sync memory.
 */
internal object LetterboxdRun {
    private fun log(m: String) = SyncEngine.log(m)

    fun run(): SyncResult {
        if (Store.traktClientId.isEmpty()) {
            throw SyncError("Fill in and save the Trakt Client ID first (Settings, Trakt API keys).")
        }
        // A failed run must not leave the previous file looking like a fresh one.
        LetterboxdExport.clear()
        Guard.traktReads.set(0)
        SyncEngine.progressDone = 0
        SyncEngine.progressTotal = 0
        log("Trakt is read-only here: this app can only read your watch history.")
        log("Reading your full Trakt history to make the Letterboxd file...")
        val read = Trakt.history(null, { m -> log(m) })
        SyncEngine.checkStop()
        val zone = TimeZone.getDefault()
        val f = LetterboxdCsv.build(read.plays, zone)
        log("Read ${read.plays.size} plays from Trakt.")
        if (f.entries == 0) {
            val m = "No films to export: your Trakt history has no movie plays Letterboxd could match."
            log(m)
            return SyncResult(false, m, 0, 0, read = read.plays.size)
        }

        val sb = StringBuilder()
        sb.append(f.films).append(" films, ").append(f.entries).append(" diary entries")
        if (f.rewatches > 0) sb.append(" (").append(f.rewatches).append(" marked as rewatches)")
        sb.append(", from ").append(f.firstDate).append(" to ").append(f.lastDate).append(".\n")
        sb.append("Dates are in this phone's time zone (").append(zone.id).append("). ")
        sb.append("Letterboxd keeps only the day, not the time of day.\n")
        if (f.parts.size > 1) {
            sb.append("The history is big, so it is split into ").append(f.parts.size)
            sb.append(" files (Letterboxd allows 1 MB per file). Upload them one after another.\n")
        }
        if (f.skippedEpisodes > 0) {
            sb.append(f.skippedEpisodes).append(" episode plays were left out: Letterboxd only has films.\n")
        }
        if (f.matchedByTitle > 0) {
            sb.append(f.matchedByTitle).append(" entries have no TMDB/IMDb id, so Letterboxd matches them by title and year: check them in its preview.\n")
        }
        if (f.skippedUnmatchable > 0) {
            sb.append(f.skippedUnmatchable).append(" plays were left out (no id, or no title and year to match with).\n")
        }
        val summary = sb.toString().trim()
        if (!LetterboxdExport.save(f, summary)) {
            throw SyncError("The file could not be saved on this phone (is the storage full?).")
        }
        for (line in summary.split("\n")) log(line)
        log(
            "Requests this run: Trakt ${Guard.traktReads.get()} read(s). 0 changes made to your Trakt account."
        )
        return SyncResult(
            true, "Letterboxd file ready: ${f.films} films, ${f.entries} diary entries", f.films, 0,
            read = read.plays.size, detail = summary
        )
    }

}
