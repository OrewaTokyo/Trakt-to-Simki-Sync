package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.model.Play
import com.orewa.traktsimklsync.data.store.TitleRules
import com.orewa.traktsimklsync.core.model.AccountResult
import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.core.model.WatchedTitle
import com.orewa.traktsimklsync.data.accounts.SimklAccount
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.http.Cancel
import com.orewa.traktsimklsync.net.http.Guard
import com.orewa.traktsimklsync.net.http.StopRequested
import com.orewa.traktsimklsync.net.http.SyncError
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.net.trakt.Trakt
import com.orewa.traktsimklsync.report.diag.Diag
import org.json.JSONArray
import org.json.JSONObject

/** Compares what Trakt says you watched with what each Simkl account has. Changes nothing. */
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

    private fun toItem(w: WatchedTitle): VerifyItem {
        val manual = TitleRules.matchIds()[w.key]
        val json = if (manual != null) {
            JSONObject().put("ids", JSONObject().put("simkl", manual)).put("type", if (w.isMovie) "movie" else "show")
        } else {
            verifyItem(w.ids, w.title, w.year, w.isMovie)
        }
        return VerifyItem(w.label, w.isMovie, w.episodes, json, w.key)
    }

    /** What checking one account found. */
    private class AccVerify(
        val text: String,
        val missingEps: Int,
        val missingMovies: Int,
        val stopped: Boolean,
        val lastLeft: Int?
    )

    fun run(): SyncResult {
        if (Store.traktClientId.isEmpty()) {
            throw SyncError("Fill in and save the Trakt Client ID first (Settings, API keys).")
        }
        val accounts = SimklAccounts.all()
        if (accounts.isEmpty()) {
            throw SyncError("Add at least one Simkl account first (Settings > Simkl accounts).")
        }
        val usable = ArrayList<SimklAccount>()
        val results = ArrayList<AccountResult>()
        for (a in accounts) {
            if (a.clientId.isEmpty()) {
                log("${a.label}: no Client ID saved, skipped.")
            } else if (!a.connected) {
                log("${a.label}: not connected, skipped.")
            } else if (a.unreadable) {
                val m = "The saved login of '${a.label}' can't be read on this phone any more. Open Settings and tap Reconnect on it."
                log("ERROR: $m")
                results.add(AccountResult(a.label, false, m))
            } else {
                usable.add(a)
            }
        }
        if (usable.isEmpty()) {
            if (results.isNotEmpty()) throw SyncError(results[0].message)
            throw SyncError("No Simkl account is ready. Connect one in Settings > Simkl accounts.")
        }
        Guard.traktReads.set(0)
        Simkl.resetPosts()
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
        val ignored = TitleRules.ignoredKeys()
        for (m in tMovies) {
            if (m.key in ignored) continue
            all.add(toItem(m))
            movieCount++
        }
        var showCount = 0
        for (s in tShows) {
            if (s.episodes == 0 || s.key in ignored) continue // only specials watched: nothing to compare
            all.add(toItem(s))
            showCount++
        }

        // Filtered accounts are compared only against what their filter lets through. That needs the history.
        fun filtered(f: Filter) = f.needsGenres || f.from.isNotEmpty() || f.to.isNotEmpty()
        var history: List<Play> = emptyList()
        if (usable.any { filtered(it.filter) }) {
            log("Reading your Trakt history, so each account's filters can be applied...")
            history = Trakt.history(null, { m -> log(m) }, usable.any { it.filter.needsGenres }).plays
        }
        val lists = usable.map { acc ->
            if (!filtered(acc.filter)) {
                all
            } else {
                val (movies, shows) = allowed(history, acc.filter)
                all.mapNotNull { v ->
                    if (v.isMovie) {
                        v.takeIf { it.key in movies }
                    } else {
                        val n = minOf(shows[v.key] ?: 0, v.traktEps)
                        if (n == 0) null else VerifyItem(v.label, false, n, v.json, v.key)
                    }
                }
            }
        }
        SyncEngine.progressTotal = lists.sumOf { (it.size + 99) / 100 }
        val multi = usable.size > 1
        val sections = ArrayList<String>()
        var missingEps = 0
        var missingMovies = 0
        var anyStopped = false
        var minLeft: Int? = null
        var base = 0
        for ((index, acc) in usable.withIndex()) {
            SyncEngine.checkStop()
            val mine = lists[index]
            val perAccount = (mine.size + 99) / 100
            try {
                val v = verifyAccount(acc, mine, mine.count { it.isMovie }, mine.count { !it.isMovie }, base, perAccount, multi)
                missingEps += v.missingEps
                missingMovies += v.missingMovies
                if (v.stopped) anyStopped = true
                val left = v.lastLeft
                if (left != null && (minLeft == null || left < minLeft)) minLeft = left
                sections.add(if (multi) "== ${acc.label} ==\n" + v.text else v.text)
                results.add(
                    AccountResult(
                        acc.label, !v.stopped,
                        "${v.missingEps} episodes and ${v.missingMovies} movies missing on Simkl",
                        v.missingMovies, v.missingEps, simklLeft = left
                    )
                )
            } catch (e: StopRequested) {
                throw e
            } catch (e: SyncError) {
                val m = e.message ?: "Unknown error"
                log(if (multi) "[${acc.label}] ERROR: $m" else "ERROR: $m")
                results.add(AccountResult(acc.label, false, m))
                sections.add("== ${acc.label} ==\nFailed: $m")
            }
            base += perAccount
            SyncEngine.progressDone = base
        }
        log(
            "Requests this run: Trakt ${Guard.traktReads.get()} read(s), Simkl ${Simkl.posts.get()} write(s). " +
                "0 changes made to your Trakt account."
        )
        val text = sections.joinToString("\n\n")
        val failed = results.any { !it.ok }
        val message = if (results.size == 1) {
            if (results[0].ok) "Verify: $missingEps episodes and $missingMovies movies missing on Simkl" else results[0].message
        } else {
            "Verify: " + results.joinToString("; ") { it.label + ": " + (if (it.ok) it.message else "failed - " + it.message) }
        }
        return SyncResult(
            !failed && !anyStopped, message, missingMovies, missingEps,
            simklLeft = minLeft, detail = text, accounts = results
        )
    }

    /** Checks all titles on ONE account and saves that account's Verify result and gap list. */
    private fun verifyAccount(
        acc: SimklAccount,
        all: List<VerifyItem>,
        movieCount: Int,
        showCount: Int,
        progressBase: Int,
        total: Int,
        multi: Boolean
    ): AccVerify {
        fun alog(m: String) = log(if (multi) "[${acc.label}] $m" else m)
        val tried = acc.files.loadGapTried()
        alog("Checking ${all.size} titles on Simkl in $total request(s)...")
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
        val gapNames = LinkedHashMap<String, String>()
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
            val r = Simkl.lookupWatched(acc, arr)
            Diag.sendMs = Diag.sendMs + (System.currentTimeMillis() - sendStart)
            val res = r.arr()
            if (r.status != 200 || res == null || res.length() != chunk.size) {
                alog("Batch $n/$total: unexpected answer from Simkl (${r.status}); ${chunk.size} titles not checked.")
                unchecked += chunk.size
                SyncEngine.progressDone = progressBase + n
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
                            if (tried.contains(v.key)) {
                                stillDiffer++
                            } else {
                                gapKeys.add(v.key)
                                gapNames[v.key] = v.label
                            }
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
                            if (tried.contains(v.key)) {
                                stillDiffer++
                            } else {
                                gapKeys.add(v.key)
                                gapNames[v.key] = "${v.label} - $gap episodes"
                            }
                        }
                    }
                }
            }
            SyncEngine.progressDone = progressBase + n
            val left = r.header("x-ratelimit-remaining")?.toIntOrNull()
            if (left != null) lastLeft = left
            alog("Batch $n/$total checked" + (if (left != null) " ($left Simkl requests left today)" else ""))
            if (left != null && left <= 2 && i < all.size) {
                alog("Stopping early: Simkl's daily request limit is almost used up.")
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
        acc.files.saveVerify(text)
        acc.files.saveGapKeys(gapKeys)
        acc.files.saveGapNames(gapNames)
        for (line in text.split("\n")) alog(line)
        return AccVerify(text, missingEps, missingMovies.size, stopped, lastLeft)
    }
}
