package com.orewa.traktsimklsync

import com.orewa.traktsimklsync.rescue.RetryShape
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.TreeMap

/** Trakt plays sent to Simkl per request. */
const val CHUNK = 300

/** String value of a JSON field, or null when missing / null / empty. */
fun jstr(o: JSONObject?, k: String): String? {
    if (o == null || o.isNull(k)) return null
    val v = o.opt(k)?.toString() ?: return null
    return if (v.isEmpty()) null else v
}

private val TS_RE = Regex("""^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(\.\d+)?Z$""")

/** Trakt watched_at (UTC, may carry milliseconds) -> Simkl's documented YYYY-MM-DDTHH:MM:SSZ. */
fun normTs(s: String?): String? {
    if (s == null) return null
    val m = TS_RE.find(s.trim()) ?: return null
    return m.groupValues[1] + "Z"
}

fun simklIds(ids: JSONObject?): LinkedHashMap<String, String> {
    val out = LinkedHashMap<String, String>()
    for (k in listOf("imdb", "tmdb", "tvdb")) {
        val v = jstr(ids, k)
        if (v != null && v != "0") out[k] = v
    }
    val slug = jstr(ids, "slug")
    if (slug != null) out["traktslug"] = slug
    return out
}

class MovieRec(val title: String?, val year: Int, val ids: Map<String, String>, var watchedAt: String) {
    val hist = ArrayList<Long>()
}

class ShowRec(val title: String?, val year: Int, val ids: Map<String, String>) {
    val eps = HashMap<Pair<Int, Int>, String>()
    /** "season:number" -> Trakt's TVDB episode id (used by the episode-id retry). */
    val epIds = HashMap<String, String>()
    val hist = ArrayList<Long>()
}

class Batch(
    val payload: JSONObject,
    /** "movie|imdb|tt123" -> item key, to trace Simkl's not_found entries back to our items */
    val index: Map<String, String>,
    /** item key -> Trakt history ids that item covers */
    val histByKey: Map<String, List<Long>>,
    val skipped: Int,
    val movies: Int,
    val episodes: Int,
    val samples: List<String>,
    /** item key -> "Title (year)", for the unmatched list */
    val titles: Map<String, String>,
    /** show item key -> the JSON item sent (used to retry with the other season numbering) */
    val showItems: Map<String, JSONObject>,
    /** item key -> number of movies/episodes in that item */
    val counts: Map<String, Int>,
    /** movie item key -> the JSON item sent (used by the anime-movie retry) */
    val movieItems: Map<String, JSONObject> = emptyMap(),
    /** show item key -> "season:number" -> TVDB episode id */
    val episodeIds: Map<String, Map<String, String>> = emptyMap()
)

/** Ids map -> JSON object, with a loop (avoids passing Kotlin maps to the Java JSONObject constructor). */
fun idsJson(ids: Map<String, String>): JSONObject {
    val o = JSONObject()
    for ((k, v) in ids) {
        o.put(k, v)
    }
    return o
}

fun labelOf(title: String?, year: Int): String {
    val t = if (title.isNullOrEmpty()) "Unknown title" else title
    return if (year > 0) "$t ($year)" else t
}

fun buildBatch(
    entries: List<JSONObject>,
    tvdbAnime: Boolean,
    overrides: Set<String> = emptySet(),
    /** show key -> retry mode that worked before ("episode-ids" / "no-specials"): sent that way from the start */
    modes: Map<String, String> = emptyMap()
): Batch {
    val movies = LinkedHashMap<String, MovieRec>()
    val shows = LinkedHashMap<String, ShowRec>()
    var skipped = 0

    for (e in entries) {
        val ts = normTs(jstr(e, "watched_at"))
        val type = jstr(e, "type")
        val id = e.optLong("id", -1L)
        if (ts == null || id < 0L || (type != "movie" && type != "episode")) {
            skipped++
            continue
        }
        if (type == "movie") {
            val m = e.optJSONObject("movie")
            val ids = m?.optJSONObject("ids")
            val tid = jstr(ids, "trakt") ?: jstr(ids, "imdb")
            if (m == null || tid == null) {
                skipped++
                continue
            }
            var rec = movies["movie:$tid"]
            if (rec == null) {
                rec = MovieRec(jstr(m, "title"), m.optInt("year", 0), simklIds(ids), ts)
                movies["movie:$tid"] = rec
            }
            rec.hist.add(id)
            if (ts < rec.watchedAt) rec.watchedAt = ts // plays of the same movie: keep the first
        } else {
            val s = e.optJSONObject("show")
            val ep = e.optJSONObject("episode")
            val ids = s?.optJSONObject("ids")
            val tid = jstr(ids, "trakt") ?: jstr(ids, "imdb")
            if (s == null || ep == null || tid == null || ep.isNull("season") || ep.isNull("number")) {
                skipped++
                continue
            }
            var rec = shows["show:$tid"]
            if (rec == null) {
                rec = ShowRec(jstr(s, "title"), s.optInt("year", 0), simklIds(ids))
                shows["show:$tid"] = rec
            }
            rec.hist.add(id)
            val k = Pair(ep.optInt("season", 0), ep.optInt("number", 0))
            val old = rec.eps[k]
            if (old == null || ts < old) rec.eps[k] = ts
            val epTvdb = jstr(ep.optJSONObject("ids"), "tvdb")
            if (epTvdb != null && epTvdb != "0") rec.epIds["${k.first}:${k.second}"] = epTvdb
        }
    }

    val index = HashMap<String, String>()
    val histByKey = HashMap<String, List<Long>>()
    val samples = ArrayList<String>()
    val titles = HashMap<String, String>()
    val showItems = HashMap<String, JSONObject>()
    val movieItems = HashMap<String, JSONObject>()
    val episodeIds = HashMap<String, Map<String, String>>()
    val counts = HashMap<String, Int>()
    var episodeTotal = 0

    val movieArr = JSONArray()
    for ((key, r) in movies) {
        val o = JSONObject()
        o.put("ids", idsJson(r.ids))
        o.put("watched_at", r.watchedAt)
        if (r.title != null) o.put("title", r.title)
        if (r.year > 0) o.put("year", r.year)
        movieArr.put(o)
        movieItems[key] = o
        histByKey[key] = r.hist
        counts[key] = 1
        titles[key] = labelOf(r.title, r.year)
        for ((k, v) in r.ids) index["movie|$k|$v"] = key
        if (samples.size < 3) samples.add("${r.watchedAt}  ${r.title} (${r.year})")
    }

    val showArr = JSONArray()
    for ((key, r) in shows) {
        val bySeason = TreeMap<Int, TreeMap<Int, String>>()
        for ((k, ts) in r.eps) {
            var inner = bySeason[k.first]
            if (inner == null) {
                inner = TreeMap<Int, String>()
                bySeason[k.first] = inner
            }
            inner[k.second] = ts
        }
        var showEps = 0
        val seasonArr = JSONArray()
        for ((sn, epMap) in bySeason) {
            val so = JSONObject()
            so.put("number", sn)
            val epArr = JSONArray()
            for ((en, ts) in epMap) {
                val eo = JSONObject()
                eo.put("number", en)
                eo.put("watched_at", ts)
                epArr.put(eo)
                episodeTotal++
                showEps++
            }
            so.put("episodes", epArr)
            seasonArr.put(so)
        }
        val o = JSONObject()
        o.put("ids", idsJson(r.ids))
        o.put("seasons", seasonArr)
        if (r.title != null) o.put("title", r.title)
        if (r.year > 0) o.put("year", r.year)
        // A show that only matched after switching the numbering is sent the other way from now on.
        if (tvdbAnime != overrides.contains(key)) o.put("use_tvdb_anime_seasons", true)
        // A show that only matched with a retry variant is sent that way from the start.
        val mode = modes[key]
        var toSend = o
        if (mode == "episode-ids") {
            toSend = RetryShape.withEpisodeIds(o, r.epIds) ?: o
        } else if (mode == "no-specials") {
            toSend = RetryShape.withoutSpecials(o) ?: o
        }
        showArr.put(toSend)
        showItems[key] = o
        episodeIds[key] = r.epIds
        counts[key] = showEps
        histByKey[key] = r.hist
        titles[key] = labelOf(r.title, r.year)
        for ((k, v) in r.ids) index["show|$k|$v"] = key
        if (samples.size < 6 && bySeason.isNotEmpty()) {
            val firstSeason = bySeason.firstKey()
            val firstEp = bySeason.getValue(firstSeason).firstKey()
            val when0 = bySeason.getValue(firstSeason).getValue(firstEp)
            samples.add("$when0  ${r.title} S%02dE%02d".format(firstSeason, firstEp))
        }
    }

    val payload = JSONObject()
    if (movieArr.length() > 0) payload.put("movies", movieArr)
    if (showArr.length() > 0) payload.put("shows", showArr)
    return Batch(
        payload, index, histByKey, skipped, movies.size, episodeTotal, samples, titles, showItems, counts,
        movieItems, episodeIds
    )
}

class Failed(val keys: Set<String>, val notes: List<String>, val unmatched: Int)

/** Which of our items did Simkl put in not_found? */
fun failedKeys(resp: JSONObject?, index: Map<String, String>): Failed {
    val keys = HashSet<String>()
    val notes = ArrayList<String>()
    var unmatched = 0
    val nf = resp?.optJSONObject("not_found") ?: return Failed(keys, notes, 0)
    val buckets = listOf("movies" to "movie", "shows" to "show", "episodes" to "show")
    for ((bucket, kind) in buckets) {
        val arr = nf.optJSONArray(bucket) ?: continue
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val showObj = item.optJSONObject("show")
            val ids = item.optJSONObject("ids") ?: showObj?.optJSONObject("ids")
            var hit: String? = null
            if (ids != null) {
                val names = ids.keys()
                while (names.hasNext() && hit == null) {
                    val name = names.next()
                    val v = jstr(ids, name)
                    if (v != null) hit = index["$kind|$name|$v"]
                }
            }
            notes.add(jstr(item, "title") ?: jstr(showObj, "title") ?: (ids?.toString() ?: "unknown item"))
            if (hit != null) keys.add(hit) else unmatched++
        }
    }
    return Failed(keys, notes, unmatched)
}

/** Moves a UTC timestamp (YYYY-MM-DDTHH:MM:SSZ) by whole days. Returns it unchanged if it can't be parsed. */
fun shiftDays(ts: String, days: Int): String {
    return try {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        val d = f.parse(ts)
        if (d == null) ts else f.format(Date(d.time + days * 86400000L))
    } catch (e: Exception) {
        ts
    }
}

/** What a finished run reports to the service / job / screen / Discord. */
class SyncResult(
    val ok: Boolean,
    val message: String,
    val movies: Int,
    val episodes: Int,
    val read: Int = 0,
    val toSend: Int = 0,
    val unmatched: List<Pair<String, Int>> = emptyList(),
    val simklLeft: Int? = null,
    val nothingNew: Boolean = false,
    /** A temporary problem (no internet): the daily job may try again soon. */
    val transient: Boolean = false,
    /** Titles sent to Simkl in this run, with how many movies/episodes each. */
    val sent: List<Pair<String, Int>> = emptyList(),
    /** Shows that only matched after switching the season numbering. */
    val rescued: List<String> = emptyList(),
    /** Full text of a Verify result. */
    val detail: String = ""
)

/** A part of a show that Simkl could not match, queued to be retried with the other season numbering. */
private class RetryItem(
    val key: String,
    val hist: List<Long>,
    val item: JSONObject,
    val title: String,
    val eps: Int,
    val isMovie: Boolean,
    val epIds: Map<String, String>
)

/** One item re-shaped for a retry step, and the request list it goes in ("movies", "shows" or "anime"). */
private class Attempt(val ri: RetryItem, val item: JSONObject, val bucket: String)

private class SendResult(val failed: Set<String>, val attempted: Set<String>, val stopped: Boolean)

private class RetryOutcome(val fixed: List<Pair<RetryItem, String>>, val failed: List<RetryItem>, val stopped: Boolean)

private class RetryTally {
    var movies = 0
    var episodes = 0
    var left: Int? = null
}

private class VerifyItem(val label: String, val isMovie: Boolean, val traktEps: Int, val json: JSONObject, val key: String)

object SyncEngine {
    private val lock = Any()
    private val lines = ArrayList<String>()
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    private var cancelRequested: Boolean = false

    /** "sync", "preview" or "verify" while something is running. */
    @Volatile
    var runKind: String = ""
        private set

    @Volatile
    var progressDone: Int = 0

    @Volatile
    var progressTotal: Int = 0

    fun addListener(l: () -> Unit) {
        if (!listeners.contains(l)) listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun notifyChange() {
        for (l in listeners) l()
    }

    fun log(msg: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(lock) {
            lines.add("$t  $msg")
            while (lines.size > 400) lines.removeAt(0)
        }
        Diag.line("log", msg)
        notifyChange()
    }

    fun text(): String = synchronized(lock) { lines.joinToString("\n") }

    fun lastLine(): String = synchronized(lock) { if (lines.isEmpty()) "" else lines[lines.size - 1] }

    /** Asks the running job to stop at the next safe point. Progress made so far is already saved. */
    fun cancel() {
        if (running && !cancelRequested) {
            cancelRequested = true
            log("Stopping... (finishing the current step)")
        }
    }

    /** Called between steps; throws when a stop was requested. */
    fun checkStop() {
        if (cancelRequested) throw StopRequested()
    }

    /** Sends the Discord report (if a webhook is set). Never throws; a failed report only adds a log line. */
    private fun reportToDiscord(source: String, r: SyncResult, startedMs: Long) {
        try {
            if (!Discord.configured()) return
            if (r.nothingNew && !Store.discordOnIdle) return
            val secs = (System.currentTimeMillis() - startedMs) / 1000L
            val embed = Discord.reportEmbed(source, r, secs, Guard.traktReads.get(), Simkl.posts.get())
            val err = Discord.post(embed)
            if (err == null) log("Discord report sent.") else log("Discord report failed: $err")
        } catch (e: Exception) {
            log("Discord report failed: " + (e.message ?: e.toString()))
        }
    }

    private fun reportVerify(r: SyncResult) {
        try {
            if (!Discord.configured() || r.detail.isEmpty()) return
            val good = r.ok && r.movies + r.episodes == 0
            val err = Discord.post(Discord.textEmbed("Verify: Trakt vs Simkl", r.detail, good))
            if (err == null) log("Discord report sent.") else log("Discord report failed: $err")
        } catch (e: Exception) {
            log("Discord report failed: " + (e.message ?: e.toString()))
        }
    }

    /**
     * False if something is already running. [source] ("Manual" / "Auto-sync") is shown in the Discord report.
     * [onDone] is called on the worker thread when it ends.
     */
    fun start(dryRun: Boolean, source: String = "Manual", onDone: ((SyncResult) -> Unit)? = null): Boolean =
        launch(if (dryRun) "preview" else "sync", source, onDone)

    /** Compares Trakt and Simkl. Changes nothing. */
    fun startVerify(onDone: ((SyncResult) -> Unit)? = null): Boolean = launch("verify", "Verify", onDone)

    /** Re-sends the titles Verify found gaps in (reads the full Trakt history once). */
    fun startRepair(onDone: ((SyncResult) -> Unit)? = null): Boolean = launch("repair", "Repair", onDone)

    private fun launch(kind: String, source: String, onDone: ((SyncResult) -> Unit)?): Boolean {
        synchronized(lock) {
            if (running) return false
            running = true
            cancelRequested = false
            runKind = kind
            lines.clear()
        }
        Thread {
            val startedMs = System.currentTimeMillis()
            var result = SyncResult(false, "Failed", 0, 0)
            try {
                Diag.beginRun(kind, source)
                try {
                    result = when (kind) {
                        "verify" -> doVerify()
                        "preview" -> doSync(true, null)
                        "repair" -> doSync(false, Store.loadGapKeys())
                        else -> doSync(false, null)
                    }
                } catch (e: StopRequested) {
                    log("Stopped. Progress is saved; tap Sync to continue where it left off.")
                    result = SyncResult(false, "Stopped. Progress is saved.", 0, 0)
                } catch (e: SyncError) {
                    val m = e.message ?: "Unknown error"
                    log("ERROR: $m")
                    result = SyncResult(false, m, 0, 0, transient = m.startsWith("Network problem"))
                } catch (e: Exception) {
                    log("ERROR: $e")
                    Diag.error("run", e)
                    result = SyncResult(false, e.toString(), 0, 0)
                }
                if (kind == "sync" || kind == "repair") reportToDiscord(source, result, startedMs)
                if (kind == "verify") reportVerify(result)
                Diag.endRun(source, result, Guard.traktReads.get(), Simkl.posts.get())
                if (kind != "preview") Store.saveLastLog(text())
            } finally {
                running = false
                cancelRequested = false
                notifyChange()
            }
            if (onDone != null) onDone(result)
        }.start()
        return true
    }

    private fun pick(entries: List<JSONObject>, synced: Set<Long>, unmatched: Set<Long>): List<JSONObject> {
        return entries
            .filter {
                val id = it.optLong("id", -1L)
                !synced.contains(id) && !unmatched.contains(id)
            }
            .sortedBy { normTs(jstr(it, "watched_at")) ?: "" }
    }

    /** Same key format buildBatch uses: "movie:<trakt id>" or "show:<trakt id>". "" if the play has no id. */
    private fun repairKey(e: JSONObject): String {
        val type = jstr(e, "type")
        val obj = if (type == "movie") e.optJSONObject("movie") else e.optJSONObject("show")
        val ids = obj?.optJSONObject("ids")
        val tid = jstr(ids, "trakt") ?: jstr(ids, "imdb") ?: return ""
        return (if (type == "movie") "movie:" else "show:") + tid
    }

    private fun logRequests() {
        log(
            "Requests this run: Trakt ${Guard.traktReads.get()} read(s), Simkl ${Simkl.posts.get()} write(s). " +
                "0 changes made to your Trakt account."
        )
    }

    private fun top(m: Map<String, Int>): List<Pair<String, Int>> =
        m.entries.sortedByDescending { it.value }.map { Pair(it.key, it.value) }

    private fun doSync(dryRun: Boolean, repair: Set<String>?): SyncResult {
        val isRepair = repair != null
        if (Store.traktClientId.isEmpty() || Store.simklClientId.isEmpty()) {
            throw SyncError("Fill in and save the Trakt and Simkl Client IDs first (Settings, at the bottom).")
        }
        Guard.traktReads.set(0)
        Simkl.posts.set(0)
        progressDone = 0
        progressTotal = 0
        log("Trakt is read-only here: this app can only read your watch history.")

        // Learn which accounts these are (once), so switching accounts later resets the sync memory.
        if (!dryRun) {
            if (Store.traktAccountId.isEmpty()) {
                try {
                    AccountCheck.trakt()
                } catch (e: Exception) {
                    // not essential
                }
            }
            if (Store.simklAccountId.isEmpty()) {
                try {
                    AccountCheck.simkl()
                } catch (e: Exception) {
                    // not essential
                }
            }
        }
        if (Store.simklPlan.isNotEmpty()) {
            log("Simkl plan: ${Store.simklPlan} (${Simkl.dailyQuota(Store.simklPlan)} requests a day).")
        }

        val synced = Store.loadSynced()
        val unmatched = Store.loadUnmatched()
        val titles = Store.loadUnmatchedTitles()
        val overrides = Store.loadOverrides()
        val modes = Store.loadRetryModes()
        val rescueOn = Store.rescueAnime

        // Step 1: one small read that tells us whether anything changed since the last complete sync.
        checkStop()
        val savedStamp = Store.traktHistoryStamp
        val cursor = Store.traktCursor
        var t0 = System.currentTimeMillis()
        var stamp = ""
        if (!isRepair) {
            stamp = Trakt.historyStamp()
            Diag.stampMs = System.currentTimeMillis() - t0
            if (stamp.isEmpty()) {
                log("Trakt gave no 'last watched' marker, so the quick check is off (the date cache still works).")
            }
            if (cursor.isNotEmpty() && stamp.isNotEmpty() && stamp == savedStamp) {
                Diag.mode = "nothing-new"
                log("Nothing new on Trakt since your last sync (checked with 1 request).")
                if (!dryRun) {
                    Store.lastSync = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                    Store.lastMovies = 0L
                    Store.lastEpisodes = 0L
                }
                logRequests()
                return SyncResult(true, "Nothing new on Trakt since the last sync.", 0, 0, nothingNew = true)
            }
        }

        // Step 2: first sync reads everything once; later syncs read only plays since the cache marker.
        // A full read about once a week also catches plays added on Trakt with an old date.
        val deepCheckDue = nowSec() - Store.lastFullRead > 7L * 86400L
        val incremental = !isRepair && cursor.isNotEmpty() && !deepCheckDue
        var fullRead = !incremental && !isRepair
        t0 = System.currentTimeMillis()
        var entries: List<JSONObject>
        var fresh: List<JSONObject>
        if (repair != null) {
            Diag.mode = "repair"
            log("Repair: reading your full Trakt history once, then re-sending the ${repair.size} title(s) Verify found gaps in.")
            entries = Trakt.history(null) { m -> log(m) }
            fresh = entries
                .filter { repair.contains(repairKey(it)) }
                .sortedBy { normTs(jstr(it, "watched_at")) ?: "" }
        } else {
            if (incremental) {
                Diag.mode = "incremental"
                val since = shiftDays(cursor, -1)
                log("Reading only plays since $since. Your full history is already remembered.")
                entries = Trakt.history(since) { m -> log(m) }
            } else if (cursor.isEmpty()) {
                Diag.mode = "first"
                log("First sync: reading your full Trakt history. It is remembered, so later syncs only read what is new.")
                entries = Trakt.history(null) { m -> log(m) }
            } else {
                Diag.mode = "weekly"
                log("Weekly deep check: reading your full Trakt history once to catch back-dated plays.")
                entries = Trakt.history(null) { m -> log(m) }
            }
            fresh = pick(entries, synced, unmatched)
            if (incremental && fresh.isEmpty() && stamp.isNotEmpty() && stamp != savedStamp) {
                Diag.mode = "fallback-full"
                log("Trakt reports a change but no newer plays. Checking the full list once (back-dated plays)...")
                entries = Trakt.history(null) { m -> log(m) }
                fresh = pick(entries, synced, unmatched)
                fullRead = true
            }
        }
        Diag.readMs = System.currentTimeMillis() - t0
        Diag.playsRead = entries.size
        Diag.playsSent = fresh.size
        val newest = entries.maxOfOrNull { normTs(jstr(it, "watched_at")) ?: "" } ?: ""
        val heldBack = entries.count {
            val id = it.optLong("id", -1L)
            unmatched.contains(id) && !synced.contains(id)
        }
        log(
            "Read ${entries.size} plays from Trakt; ${fresh.size} to send." +
                (if (heldBack > 0) " $heldBack skipped (Simkl could not match them earlier)." else "")
        )
        if (fresh.isEmpty()) log("Nothing to send - Simkl is already up to date.")

        // Step 3: send to Simkl in batches, at most 1 write per second (Simkl's rule).
        val tvdb = Store.useTvdbAnime
        val total = (fresh.size + CHUNK - 1) / CHUNK
        progressTotal = total
        var movies = 0
        var episodes = 0
        var skipped = 0
        var untraced = 0
        var stoppedEarly = false
        var lastLeft: Int? = null
        val runNames = HashMap<String, Int>()
        val sent = LinkedHashMap<String, Int>()
        val preview = LinkedHashMap<String, Int>()
        val retryItems = ArrayList<RetryItem>()
        var rawLogged = false
        var start = 0
        var n = 0
        while (start < fresh.size) {
            checkStop()
            val chunk = fresh.subList(start, minOf(start + CHUNK, fresh.size))
            start += CHUNK
            n++
            val b = buildBatch(chunk, tvdb, overrides, modes)
            skipped += b.skipped
            if (dryRun) {
                for ((key, c) in b.counts) {
                    val label = b.titles[key] ?: "Unknown title"
                    preview[label] = (preview[label] ?: 0) + c
                }
                movies += b.movies
                episodes += b.episodes
                progressDone = n
                continue
            }
            if (b.movies + b.episodes == 0) {
                progressDone = n
                continue
            }
            val sendStart = System.currentTimeMillis()
            val r = Simkl.postHistory(b.payload)
            Diag.sendMs = Diag.sendMs + (System.currentTimeMillis() - sendStart)
            val o = r.obj()
            if ((r.status != 200 && r.status != 201) || o == null) {
                throw SyncError("Simkl returned ${r.status}: ${r.body.take(200)}")
            }
            val added = o.optJSONObject("added")
            val addedMovies = added?.optInt("movies", 0) ?: 0
            val addedEpisodes = added?.optInt("episodes", 0) ?: 0
            movies += addedMovies
            episodes += addedEpisodes
            val f = failedKeys(o, b.index)
            untraced += f.unmatched
            if (!rawLogged && (f.keys.isNotEmpty() || f.unmatched > 0)) {
                // What Simkl really answered, so a stubborn title can be diagnosed from the log.
                log("Simkl not_found sample: " + (o.optJSONObject("not_found")?.toString()?.take(500) ?: "?"))
                rawLogged = true
            }
            for ((key, hist) in b.histByKey) {
                val title = b.titles[key] ?: "Unknown title"
                if (f.keys.contains(key)) {
                    val item = b.showItems[key] ?: b.movieItems[key]
                    if (rescueOn && item != null) {
                        // Decide after the retry steps below.
                        retryItems.add(
                            RetryItem(
                                key, hist, item, title, b.counts[key] ?: 0,
                                b.movieItems.containsKey(key), b.episodeIds[key] ?: emptyMap()
                            )
                        )
                    } else {
                        unmatched.addAll(hist)
                        titles[title] = (titles[title] ?: 0) + hist.size
                        runNames[title] = (runNames[title] ?: 0) + hist.size
                    }
                } else {
                    synced.addAll(hist)
                    unmatched.removeAll(hist)
                    if (isRepair) titles.remove(title)
                    sent[title] = (sent[title] ?: 0) + (b.counts[key] ?: 1)
                }
            }
            Store.saveSynced(synced)
            Store.saveUnmatched(unmatched)
            Store.saveUnmatchedTitles(titles)
            progressDone = n
            val left = r.header("x-ratelimit-remaining")?.toIntOrNull()
            if (left != null) lastLeft = left
            log(
                "Batch $n/$total: Simkl added $addedMovies movies, $addedEpisodes episodes" +
                    (if (left != null) " ($left Simkl requests left today)" else "")
            )
            if (left != null && left <= 2 && n < total) {
                log("Stopping early: Simkl's daily request limit is almost used up. Progress is saved. Tap Sync again after midnight US Eastern.")
                stoppedEarly = true
                break
            }
        }

        // Step 4: titles Simkl could not match get more tries, each one a form the Simkl docs describe.
        val rescuedNames = ArrayList<String>()
        if (!dryRun && !stoppedEarly && retryItems.isNotEmpty()) {
            log("Retrying ${retryItems.size} unmatched title(s) in other forms Simkl accepts...")
            val tally = RetryTally()
            val outcome = retryLadder(retryItems, overrides, modes, tally)
            movies += tally.movies
            episodes += tally.episodes
            val leftNow = tally.left
            if (leftNow != null) lastLeft = leftNow
            for ((ri, _) in outcome.fixed) {
                synced.addAll(ri.hist)
                unmatched.removeAll(ri.hist)
                if (isRepair) titles.remove(ri.title)
                rescuedNames.add(ri.title)
                sent[ri.title] = (sent[ri.title] ?: 0) + ri.eps
            }
            if (outcome.stopped) {
                // Titles not tried yet are left alone: the next sync sends them again.
                stoppedEarly = true
                log("Stopping early: Simkl's daily request limit is almost used up. Progress is saved.")
            } else {
                for (ri in outcome.failed) {
                    unmatched.addAll(ri.hist)
                    titles[ri.title] = (titles[ri.title] ?: 0) + ri.hist.size
                    runNames[ri.title] = (runNames[ri.title] ?: 0) + ri.hist.size
                }
            }
            Store.saveSynced(synced)
            Store.saveUnmatched(unmatched)
            Store.saveUnmatchedTitles(titles)
            Store.saveOverrides(overrides)
            Store.saveRetryModes(modes)
            val fixed = rescuedNames.distinct()
            Diag.rescued = fixed.size
            if (fixed.isNotEmpty()) {
                log("Fixed ${fixed.size} title(s) with a retry: " + fixed.take(10).joinToString(", "))
                log("Please spot-check one of them on Simkl. Turn this off in Settings if episodes look wrong.")
            }
        }

        if (skipped > 0) log("$skipped play(s) had no usable date or ids and were skipped.")
        if (runNames.isNotEmpty()) {
            val topNames = top(runNames).take(10)
            log(
                "Simkl could not match ${runNames.size} title(s): " + topNames.joinToString(", ") { it.first } +
                    (if (runNames.size > topNames.size) ", ..." else "")
            )
            log("They are not re-sent on every sync. See Settings > Unmatched titles.")
        }
        if (untraced > 0) log("($untraced unmatched item(s) could not be traced back to a play and were treated as done.)")

        var message = "Nothing to send"
        if (dryRun) {
            val list = top(preview)
            log("Preview: $movies movies and $episodes episodes in ${list.size} titles would be sent. Nothing is changed or saved.")
            for (e in list.take(40)) log("    ${e.first} - ${e.second}")
            if (list.size > 40) log("    ... and ${list.size - 40} more titles")
            if (fresh.isNotEmpty()) {
                val first = normTs(jstr(fresh[0], "watched_at")) ?: "?"
                val last = normTs(jstr(fresh[fresh.size - 1], "watched_at")) ?: "?"
                log("    Watch dates: $first to $last")
            }
            message = "Preview: $movies movies, $episodes episodes"
        } else {
            if (!stoppedEarly && !isRepair) {
                // Sync cache: remember how far we have read so the next sync only asks for newer plays.
                if (fullRead) Store.lastFullRead = nowSec()
                if (stamp.isNotEmpty()) Store.traktHistoryStamp = stamp
                if (newest.isNotEmpty()) {
                    val old = Store.traktCursor
                    Store.traktCursor = if (old.isNotEmpty() && old > newest) old else newest
                }
            }
            if (isRepair) {
                if (!stoppedEarly) Store.saveGapKeys(emptySet())
                log("Repair done. Run Verify again to check the result.")
            } else {
                Store.lastSync = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                Store.lastMovies = movies.toLong()
                Store.lastEpisodes = episodes.toLong()
            }
            log("Done. Simkl added $movies movies and $episodes episodes.")
            if (movies + episodes == 0 && fresh.isNotEmpty()) {
                log("Note: Simkl ignores plays already marked watched, so their existing dates are kept.")
            }
            message = if (stoppedEarly) {
                "Stopped early at Simkl's daily limit: $movies movies, $episodes episodes sent"
            } else if (isRepair) {
                "Repair: $movies movies and $episodes episodes added"
            } else {
                "$movies movies and $episodes episodes added"
            }
        }
        logRequests()
        return SyncResult(
            true, message, movies, episodes,
            read = entries.size, toSend = fresh.size, unmatched = top(runNames),
            simklLeft = lastLeft, nothingNew = fresh.isEmpty(), sent = top(sent), rescued = rescuedNames.distinct()
        )
    }

    // ---------------- Retry steps for unmatched titles ----------------

    /** The retry steps, in order. Each is a form of the same request that the Simkl docs describe. */
    private val RETRY_STEPS = listOf("episode-ids", "other-numbering", "no-specials", "anime-movie")

    private fun stepLabel(step: String): String = when (step) {
        "episode-ids" -> "with Trakt's TVDB episode ids"
        "other-numbering" -> "with the other season numbering"
        "no-specials" -> "without specials (season 0)"
        else -> "as an anime title"
    }

    private fun shapeFor(step: String, ri: RetryItem): JSONObject? {
        if (ri.isMovie) {
            return if (step == "anime-movie") RetryShape.asAnimeMovie(ri.item) else null
        }
        return when (step) {
            "episode-ids" -> RetryShape.withEpisodeIds(ri.item, ri.epIds)
            "other-numbering" -> RetryShape.flipped(ri.item)
            "no-specials" -> RetryShape.withoutSpecials(ri.item)
            else -> null
        }
    }

    /**
     * Re-sends titles Simkl put in not_found, one step at a time; only titles that still fail go on to the
     * next step. A step that worked is remembered ([overrides] / [modes]) so later syncs send that form first.
     */
    private fun retryLadder(
        items: List<RetryItem>,
        overrides: MutableSet<String>,
        modes: MutableMap<String, String>,
        tally: RetryTally
    ): RetryOutcome {
        val fixed = ArrayList<Pair<RetryItem, String>>()
        var pending: List<RetryItem> = items
        var stopped = false
        for (step in RETRY_STEPS) {
            if (pending.isEmpty() || stopped) break
            val attempts = ArrayList<Attempt>()
            for (ri in pending) {
                val shaped = shapeFor(step, ri) ?: continue
                attempts.add(Attempt(ri, shaped, if (step == "anime-movie") "anime" else "shows"))
            }
            if (attempts.isEmpty()) continue
            log("Retry ${stepLabel(step)}: ${attempts.size} title(s)...")
            val res = sendAttempts(attempts, tally)
            val next = ArrayList<RetryItem>()
            var ok = 0
            for (ri in pending) {
                if (!res.attempted.contains(ri.key) || res.failed.contains(ri.key)) {
                    next.add(ri)
                    continue
                }
                ok++
                fixed.add(Pair(ri, step))
                if (step == "other-numbering") {
                    if (overrides.contains(ri.key)) overrides.remove(ri.key) else overrides.add(ri.key)
                } else if (step == "episode-ids" || step == "no-specials") {
                    modes[ri.key] = step
                }
            }
            log("  $ok of ${attempts.size} matched")
            pending = next
            if (res.stopped) stopped = true
        }
        return RetryOutcome(fixed, pending, stopped)
    }

    /** Sends attempts in groups of at most 600 episodes. Never throws on a bad answer: the group just counts as not matched. */
    private fun sendAttempts(attempts: List<Attempt>, tally: RetryTally): SendResult {
        val failed = HashSet<String>()
        val attempted = HashSet<String>()
        var stopped = false
        var rawLogged = false
        var i = 0
        while (i < attempts.size) {
            checkStop()
            val group = ArrayList<Attempt>()
            var eps = 0
            while (i < attempts.size && (group.isEmpty() || eps + attempts[i].ri.eps <= 600)) {
                group.add(attempts[i])
                eps += attempts[i].ri.eps
                i++
            }
            val buckets = HashMap<String, JSONArray>()
            val idx = HashMap<String, String>()
            for (a in group) {
                var arr = buckets[a.bucket]
                if (arr == null) {
                    arr = JSONArray()
                    buckets[a.bucket] = arr
                }
                arr.put(a.item)
                val kind = if (a.bucket == "movies") "movie" else "show"
                val ids = a.item.optJSONObject("ids")
                if (ids != null) {
                    val ks = ids.keys()
                    while (ks.hasNext()) {
                        val k = ks.next()
                        val v = jstr(ids, k)
                        if (v != null) idx["$kind|$k|$v"] = a.ri.key
                    }
                }
            }
            val payload = JSONObject()
            for ((name, arr) in buckets) payload.put(name, arr)
            val sendStart = System.currentTimeMillis()
            val r = Simkl.postHistory(payload)
            Diag.sendMs = Diag.sendMs + (System.currentTimeMillis() - sendStart)
            val o = r.obj()
            for (a in group) attempted.add(a.ri.key)
            if ((r.status != 200 && r.status != 201) || o == null) {
                log("Simkl answered ${r.status} for ${group.size} title(s) in this step; counted as not matched. " + r.body.take(160))
                for (a in group) failed.add(a.ri.key)
                continue
            }
            val added = o.optJSONObject("added")
            tally.movies += added?.optInt("movies", 0) ?: 0
            tally.episodes += added?.optInt("episodes", 0) ?: 0
            val f = failedKeys(o, idx)
            failed.addAll(f.keys)
            if (f.unmatched > 0) log("  (${f.unmatched} not-found item(s) could not be traced to a title)")
            if (!rawLogged && f.keys.isNotEmpty()) {
                log("  Simkl not_found sample: " + (o.optJSONObject("not_found")?.toString()?.take(300) ?: "?"))
                rawLogged = true
            }
            val left = r.header("x-ratelimit-remaining")?.toIntOrNull()
            if (left != null) tally.left = left
            if (left != null && left <= 2 && i < attempts.size) {
                stopped = true
                break
            }
        }
        return SendResult(failed, attempted, stopped)
    }

    // ---------------- Verify ----------------

    /** Ids for a lookup. The array has no type, so the ambiguous TMDB id is only a last resort (with a type). */
    private fun verifyItem(ids: JSONObject?, title: String?, year: Int, isMovie: Boolean): JSONObject {
        val out = JSONObject()
        val idObj = JSONObject()
        val imdb = jstr(ids, "imdb")
        val tvdb = jstr(ids, "tvdb")
        val tmdb = jstr(ids, "tmdb")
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

    private fun doVerify(): SyncResult {
        if (Store.traktClientId.isEmpty() || Store.simklClientId.isEmpty()) {
            throw SyncError("Fill in and save the Trakt and Simkl Client IDs first (Settings, at the bottom).")
        }
        Guard.traktReads.set(0)
        Simkl.posts.set(0)
        progressDone = 0
        progressTotal = 0
        Diag.mode = "verify"
        log("Verify: comparing what Trakt says you watched with what Simkl has. Nothing is changed.")

        checkStop()
        val tMovies = Trakt.watchedMovies()
        checkStop()
        val tShows = Trakt.watchedShows()
        log("Trakt: ${tMovies.length()} watched movies, ${tShows.length()} watched shows.")

        val all = ArrayList<VerifyItem>()
        var movieCount = 0
        for (i in 0 until tMovies.length()) {
            val m = tMovies.optJSONObject(i)?.optJSONObject("movie") ?: continue
            val title = jstr(m, "title")
            val year = m.optInt("year", 0)
            val mIds = m.optJSONObject("ids")
            val mTid = jstr(mIds, "trakt") ?: jstr(mIds, "imdb") ?: ""
            all.add(VerifyItem(labelOf(title, year), true, 1, verifyItem(mIds, title, year, true), "movie:$mTid"))
            movieCount++
        }
        var showCount = 0
        for (i in 0 until tShows.length()) {
            val entry = tShows.optJSONObject(i) ?: continue
            val s = entry.optJSONObject("show") ?: continue
            var eps = 0
            val seasons = entry.optJSONArray("seasons")
            if (seasons != null) {
                for (j in 0 until seasons.length()) {
                    val se = seasons.optJSONObject(j) ?: continue
                    if (se.optInt("number", 0) > 0) eps += se.optJSONArray("episodes")?.length() ?: 0
                }
            }
            if (eps == 0) continue // only specials watched: nothing to compare
            val title = jstr(s, "title")
            val year = s.optInt("year", 0)
            val sIds = s.optJSONObject("ids")
            val sTid = jstr(sIds, "trakt") ?: jstr(sIds, "imdb") ?: ""
            all.add(VerifyItem(labelOf(title, year), false, eps, verifyItem(sIds, title, year, false), "show:$sTid"))
            showCount++
        }

        val total = (all.size + 99) / 100
        progressTotal = total
        log("Checking ${all.size} titles on Simkl in $total request(s)...")
        var moviesOnSimkl = 0
        var showsOk = 0
        var showsPartial = 0
        var showsMissing = 0
        var epsTrakt = 0
        var epsCovered = 0
        var unchecked = 0
        var lastLeft: Int? = null
        var stopped = false
        val gaps = ArrayList<Pair<String, Int>>()
        val missingMovies = ArrayList<String>()
        val gapKeys = HashSet<String>()
        var i = 0
        var n = 0
        while (i < all.size) {
            checkStop()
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
                progressDone = n
                continue
            }
            for (k in chunk.indices) {
                val v = chunk[k]
                val e = res.optJSONObject(k)
                val result = e?.opt("result")
                val found = result == true
                val notMatched = result == "not_found"
                if (v.isMovie) {
                    if (found) {
                        moviesOnSimkl++
                    } else {
                        missingMovies.add(v.label + (if (notMatched) " (not matched)" else ""))
                        if (!v.key.endsWith(":")) gapKeys.add(v.key)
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
                        if (!v.key.endsWith(":")) gapKeys.add(v.key)
                    }
                }
            }
            progressDone = n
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
        sb.append("\nDifferences can come from unmatched titles (Settings > Unmatched titles), specials, or anime numbering.")
        if (gapKeys.isNotEmpty()) {
            sb.append("\n\nTools > Fix gaps re-sends these ").append(gapKeys.size).append(" titles.")
        }
        val text = sb.toString().trim()
        Store.saveVerify(text)
        Store.saveGapKeys(gapKeys)
        for (line in text.split("\n")) log(line)
        logRequests()
        val message = "Verify: $missingEps episodes and ${missingMovies.size} movies missing on Simkl"
        return SyncResult(
            !stopped, message, missingMovies.size, missingEps,
            simklLeft = lastLeft, detail = text
        )
    }
}
