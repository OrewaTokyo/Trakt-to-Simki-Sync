package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.core.model.WatchedTitle
import com.orewa.traktsimklsync.data.store.StateFiles
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.http.Guard
import com.orewa.traktsimklsync.net.http.SyncError
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.net.trakt.Trakt
import com.orewa.traktsimklsync.report.diag.Diag
import org.json.JSONArray
import org.json.JSONObject

/** Compares what Trakt says you watched with what Simkl has. Changes nothing. */
internal object VerifyRun {
    private class VerifyItem(val label: String, val isMovie: Boolean, val traktEps: Int, val json: JSONObject, val key: String)

    private fun log(m: String) = SyncEngine.log(m)

    /** Ids for a lookup. The array has no type, so the ambiguous TMDB id is only a last resort (with a type). */
    fun verifyItem(ids: Map<String, String>, title: String?, year: Int, isMovie: Boolean): JSONObject {
        val out = JSONObject()
        val idObj = JSONObject()
        val imdb = ids["imdb"]
        val tvdb = ids["tvdb"]
        val tmdb = ids["tmdb"]
        if (imdb != null) idObj.put("imdb", imdb)
        if (!isMovie && tvdb != null && tvdb != "0") idObj.put("tvdb", tvdb)
        if (idObj.length() == 0 && tmdb != null && tmdb != "0") {
            idObj.put("tmdb", tmdb)
            out.put("type", if (isMovie) "movie" else "show")
        }
        if (idObj.length() > 0) {
            out.put("ids", idObj)
        } else if (!title.isNullOrEmpty()) {
            out.put("title", title)
            if (year > 0) out.put("year", year)
        }
        return out
    }

    private fun toItem(w: WatchedTitle): VerifyItem =
        VerifyItem(w.label, w.isMovie, w.episodes, verifyItem(w.ids, w.title, w.year, w.isMovie), w.key)

    fun run(): SyncResult {
        if (Store.traktClientId.isEmpty() || Store.simklClientId.isEmpty()) {
            throw SyncError("Fill in and save the Trakt and Simkl Client IDs first (Settings, at the bottom).")
        }
        Guard.traktReads.set(0)
        Simkl.posts.set(0)
        SyncEngine.progressDone = 0
        SyncEngine.progressTotal = 0
        Diag.mode = "verify"
        log("Verify: comparing what Trakt says you watched with what Simkl has. Nothing is changed.")

        Cancel.check()
        val tMovies = Trakt.watchedMovies()
        Cancel.check()
        val tShows = Trakt.watchedShows()
        log("Trakt: ${tMovies.size} watched movies, ${tShows.size} watched shows.")

        val all = ArrayList<VerifyItem>()
        var movieCount = 0
        for (m in tMovies) {
            all.add(toItem(m))
            movieCount++
        }
        var showCount = 0
        for (s in tShows) {
            if (s.episodes == 0) continue // only specials watched: nothing to compare
            all.add(toItem(s))
            showCount++
        }

        val tried = StateFiles.loadGapTried()
        val total = (all.size + 99) / 100
        SyncEngine.progressTotal = total
        log("Checking ${all.size} titles on Simkl in $total request(s)...")
        var moviesOnSimkl = 0
        var showsOk = 0
        var showsPartial = 0
        var showsMissing = 0
        var epsTrakt = 0
        var epsCovered = 0
        var unchecked = 0
        var stillDiffer = 0
        var lastLeft: Int? = null
        var stopped = false
        val gaps = ArrayList<Pair<String, Int>>()
        val missingMovies = ArrayList<String>()
        val gapKeys = HashSet<String>()
        var i = 0
        var n = 0
        while (i < all.size) {
            SyncEngine.checkStop()
            val chunk = all.subList(i, minOf(i + 100, all.size))
            i += 100
            n++
            val arr = JSONArray()
            for (v in chunk) arr.put(v.json)
            val sendStart = System.currentTimeMillis()
            val r = Simkl.lookupWatched(arr)
            Diag.sendMs = Diag.sendMs + (System.currentTimeMillis() - sendStart)
            val res = r.arr()
            if (r.status != 200 || res == null || res.length() != chunk.size) {
                log("Batch $n/$total: unexpected answer from Simkl (${r.status}); ${chunk.size} titles not checked.")
                unchecked += chunk.size
                SyncEngine.progressDone = n
                continue
            }
            for (k in chunk.indices) {
                val v = chunk[k]
                val e = res.optJSONObject(k)
                val result = e?.opt("result")
                val found = result == true
                val notMatched = result == "not_found"
                val canFix = !v.key.endsWith(":")
                if (v.isMovie) {
                    if (found) {
                        moviesOnSimkl++
                    } else {
                        missingMovies.add(v.label + (if (notMatched) " (not matched)" else ""))
                        if (canFix) {
                            if (tried.contains(v.key)) stillDiffer++ else gapKeys.add(v.key)
                        }
                    }
                } else {
                    epsTrakt += v.traktEps
                    val have = if (found) (e?.optInt("episodes_watched", 0) ?: 0) else 0
                    val covered = minOf(have, v.traktEps)
                    epsCovered += covered
                    val gap = v.traktEps - covered
                    if (gap <= 0) {
                        showsOk++
                    } else {
                        if (covered == 0) showsMissing++ else showsPartial++
                        gaps.add(Pair(v.label + (if (notMatched) " (not matched)" else ""), gap))
                        if (canFix) {
                            if (tried.contains(v.key)) stillDiffer++ else gapKeys.add(v.key)
                        }
                    }
                }
            }
            SyncEngine.progressDone = n
            val left = r.header("x-ratelimit-remaining")?.toIntOrNull()
            if (left != null) lastLeft = left
            log("Batch $n/$total checked" + (if (left != null) " ($left Simkl requests left today)" else ""))
            if (left != null && left <= 2 && i < all.size) {
                log("Stopping early: Simkl's daily request limit is almost used up.")
                stopped = true
                break
            }
        }

        val missingEps = epsTrakt - epsCovered
        val sb = StringBuilder()
        sb.append("Movies: ").append(moviesOnSimkl).append(" of ").append(movieCount).append(" are on Simkl")
        sb.append(" (").append(missingMovies.size).append(" missing)\n")
        sb.append("Shows: ").append(showsOk).append(" complete, ").append(showsPartial).append(" partly watched, ")
        sb.append(showsMissing).append(" missing (of ").append(showCount).append(")\n")
        sb.append("Episodes: ").append(epsCovered).append(" of ").append(epsTrakt).append(" on Simkl")
        sb.append(" (").append(missingEps).append(" missing)\n")
        if (gaps.isNotEmpty()) {
            sb.append("\nBiggest gaps:\n")
            for (g in gaps.sortedByDescending { it.second }.take(15)) {
                sb.append("\u2022 ").append(g.first).append(" - ").append(g.second).append(" episodes\n")
            }
            if (gaps.size > 15) sb.append("and ").append(gaps.size - 15).append(" more shows\n")
        }
        if (missingMovies.isNotEmpty()) {
            sb.append("\nMovies missing on Simkl:\n")
            for (m in missingMovies.take(10)) sb.append("\u2022 ").append(m).append("\n")
            if (missingMovies.size > 10) sb.append("and ").append(missingMovies.size - 10).append(" more\n")
        }
        if (unchecked > 0) sb.append("\n").append(unchecked).append(" titles could not be checked.\n")
        if (stopped) sb.append("\nStopped early at Simkl's daily limit, so this is only part of your library.\n")
        sb.append("\nDifferences can come from unmatched titles (Tools > Unmatched titles), specials, or anime numbering.")
        if (stillDiffer > 0) {
            sb.append("\n").append(stillDiffer).append(" title(s) still differ after Fix gaps already re-sent them. ")
            sb.append("That is usually different episode numbering on Simkl, not missing plays, so they are not offered again.")
        }
        if (gapKeys.isNotEmpty()) {
            sb.append("\n\nTools > Fix gaps re-sends these ").append(gapKeys.size).append(" titles.")
        }
        val text = sb.toString().trim()
        StateFiles.saveVerify(text)
        StateFiles.saveGapKeys(gapKeys)
        for (line in text.split("\n")) log(line)
        log(
            "Requests this run: Trakt ${Guard.traktReads.get()} read(s), Simkl ${Simkl.posts.get()} write(s). " +
                "0 changes made to your Trakt account."
        )
        val message = "Verify: $missingEps episodes and ${missingMovies.size} movies missing on Simkl"
        return SyncResult(
            !stopped, message, missingMovies.size, missingEps,
            simklLeft = lastLeft, detail = text
        )
    }
}
