package com.orewa.traktsimklsync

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
    val samples: List<String>
)

fun buildBatch(entries: List<JSONObject>, tvdbAnime: Boolean): Batch {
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
        }
    }

    val index = HashMap<String, String>()
    val histByKey = HashMap<String, List<Long>>()
    val samples = ArrayList<String>()
    var episodeTotal = 0

    val movieArr = JSONArray()
    for ((key, r) in movies) {
        val o = JSONObject()
        o.put("ids", JSONObject(r.ids))
        o.put("watched_at", r.watchedAt)
        if (r.title != null) o.put("title", r.title)
        if (r.year > 0) o.put("year", r.year)
        movieArr.put(o)
        histByKey[key] = r.hist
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
            }
            so.put("episodes", epArr)
            seasonArr.put(so)
        }
        val o = JSONObject()
        o.put("ids", JSONObject(r.ids))
        o.put("seasons", seasonArr)
        if (r.title != null) o.put("title", r.title)
        if (r.year > 0) o.put("year", r.year)
        if (tvdbAnime) o.put("use_tvdb_anime_seasons", true)
        showArr.put(o)
        histByKey[key] = r.hist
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
    return Batch(payload, index, histByKey, skipped, movies.size, episodeTotal, samples)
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

object SyncEngine {
    private val lock = Any()
    private val lines = ArrayList<String>()

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var progressDone: Int = 0

    @Volatile
    var progressTotal: Int = 0

    @Volatile
    var onChange: (() -> Unit)? = null

    fun log(msg: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(lock) {
            lines.add("$t  $msg")
            while (lines.size > 400) lines.removeAt(0)
        }
        onChange?.invoke()
    }

    fun text(): String = synchronized(lock) { lines.joinToString("\n") }

    /** False if a sync is already running. */
    fun start(dryRun: Boolean): Boolean {
        synchronized(lock) {
            if (running) return false
            running = true
            lines.clear()
        }
        Thread {
            try {
                doSync(dryRun)
            } catch (e: SyncError) {
                log("ERROR: " + (e.message ?: "unknown"))
            } catch (e: Exception) {
                log("ERROR: $e")
            } finally {
                running = false
                onChange?.invoke()
            }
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

    private fun logRequests() {
        log(
            "Requests this sync: Trakt ${Guard.traktReads.get()} read(s), Simkl ${Simkl.posts.get()} write(s). " +
                "0 changes made to your Trakt account."
        )
    }

    private fun doSync(dryRun: Boolean) {
        if (Store.traktClientId.isEmpty() || Store.simklClientId.isEmpty()) {
            throw SyncError("Fill in and save the Trakt and Simkl Client IDs first (Settings, at the bottom).")
        }
        Guard.traktReads.set(0)
        Simkl.posts.set(0)
        progressDone = 0
        progressTotal = 0
        val synced = Store.loadSynced()
        val unmatched = Store.loadUnmatched()
        log("Trakt is read-only here: this app can only read your watch history.")

        // Step 1: one small read that tells us whether anything changed since the last complete sync.
        val savedStamp = Store.traktHistoryStamp
        val cursor = Store.traktCursor
        val stamp = Trakt.historyStamp()
        if (cursor.isNotEmpty() && stamp.isNotEmpty() && stamp == savedStamp) {
            log("Nothing new on Trakt since your last sync (checked with 1 request).")
            if (!dryRun) {
                Store.lastSync = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                Store.lastMovies = 0L
                Store.lastEpisodes = 0L
            }
            logRequests()
            return
        }

        // Step 2: first sync reads everything once; later syncs read only plays since the cache marker.
        var incremental = cursor.isNotEmpty()
        var entries: List<JSONObject>
        if (incremental) {
            val since = shiftDays(cursor, -1)
            log("Reading only plays since $since. Your full history is already remembered.")
            entries = Trakt.history(since) { m -> log(m) }
        } else {
            log("First sync: reading your full Trakt history. It is remembered, so later syncs only read what is new.")
            entries = Trakt.history(null) { m -> log(m) }
        }
        var fresh = pick(entries, synced, unmatched)
        if (incremental && fresh.isEmpty() && stamp.isNotEmpty() && stamp != savedStamp) {
            log("Trakt reports a change but no newer plays. Checking the full list once (back-dated plays)...")
            entries = Trakt.history(null) { m -> log(m) }
            fresh = pick(entries, synced, unmatched)
            incremental = false
        }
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
        var stopped = false
        val unmatchedNames = HashMap<String, Int>()
        var start = 0
        var n = 0
        while (start < fresh.size) {
            val chunk = fresh.subList(start, minOf(start + CHUNK, fresh.size))
            start += CHUNK
            n++
            val b = buildBatch(chunk, tvdb)
            skipped += b.skipped
            if (dryRun) {
                log("[preview] batch $n/$total: ${b.movies} movies, ${b.episodes} episodes")
                if (n == 1) {
                    for (s in b.samples) log("    $s")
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
            val r = Simkl.postHistory(b.payload)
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
            for (name in f.notes) {
                unmatchedNames[name] = (unmatchedNames[name] ?: 0) + 1
            }
            untraced += f.unmatched
            for ((key, hist) in b.histByKey) {
                if (f.keys.contains(key)) unmatched.addAll(hist) else synced.addAll(hist)
            }
            Store.saveSynced(synced)
            Store.saveUnmatched(unmatched)
            progressDone = n
            val left = r.header("x-ratelimit-remaining")?.toIntOrNull()
            log(
                "Batch $n/$total: Simkl added $addedMovies movies, $addedEpisodes episodes" +
                    (if (left != null) " ($left Simkl requests left today)" else "")
            )
            if (left != null && left <= 2 && n < total) {
                log("Stopping early: Simkl's daily request limit is almost used up. Progress is saved. Tap Sync again after midnight US Eastern.")
                stopped = true
                break
            }
        }

        if (skipped > 0) log("$skipped play(s) had no usable date or ids and were skipped.")
        if (unmatchedNames.isNotEmpty()) {
            val top = unmatchedNames.entries.sortedByDescending { it.value }.take(12)
            log(
                "Simkl could not match ${unmatchedNames.size} title(s): " + top.joinToString(", ") { it.key } +
                    (if (unmatchedNames.size > top.size) ", ..." else "")
            )
            log("They are not re-sent on every sync. Settings > Retry unmatched tries them again.")
        }
        if (untraced > 0) log("($untraced unmatched item(s) could not be traced back to a play and were treated as done.)")

        if (dryRun) {
            log("Preview done: would send about $movies movies and $episodes episodes. Nothing was changed or saved.")
        } else {
            if (!stopped) {
                // Sync cache: remember how far we have read so the next sync only asks for newer plays.
                if (stamp.isNotEmpty()) Store.traktHistoryStamp = stamp
                if (newest.isNotEmpty()) {
                    val old = Store.traktCursor
                    Store.traktCursor = if (old.isNotEmpty() && old > newest) old else newest
                }
            }
            Store.lastSync = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
            Store.lastMovies = movies.toLong()
            Store.lastEpisodes = episodes.toLong()
            log("Done. Simkl added $movies movies and $episodes episodes.")
            if (movies + episodes == 0 && fresh.isNotEmpty()) {
                log("Note: Simkl ignores plays already marked watched, so their existing dates are kept.")
            }
        }
        logRequests()
    }
}
