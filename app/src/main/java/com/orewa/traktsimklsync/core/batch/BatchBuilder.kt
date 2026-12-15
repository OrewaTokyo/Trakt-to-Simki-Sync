package com.orewa.traktsimklsync.core.batch

import com.orewa.traktsimklsync.core.model.Play
import com.orewa.traktsimklsync.core.retry.RetryShape
import org.json.JSONArray
import org.json.JSONObject
import java.util.TreeMap

/** Trakt plays sent to Simkl per request. */
const val CHUNK = 300

class Batch(
    /** The request body: arrays named "movies", "shows" and (for retry forms) "anime". */
    val payload: JSONObject,
    /** "movie|imdb|tt123" -> item key, to trace Simkl's not_found entries back to our items. */
    val index: Map<String, String>,
    /** "show|one piece" -> item key (only titles that are unique in the batch). */
    val titleIndex: Map<String, String>,
    /** item key -> Trakt history ids that item covers. */
    val histByKey: Map<String, List<Long>>,
    val movies: Int,
    val episodes: Int,
    val samples: List<String>,
    /** item key -> "Title (year)", for the unmatched list. */
    val titles: Map<String, String>,
    /** show item key -> the base JSON item (before any remembered retry form). */
    val showItems: Map<String, JSONObject>,
    /** item key -> number of movies/episodes in that item. */
    val counts: Map<String, Int>,
    /** movie item key -> the base JSON item. */
    val movieItems: Map<String, JSONObject>,
    /** show item key -> "season:number" -> TVDB episode id. */
    val episodeIds: Map<String, Map<String, String>>,
    /** show item key -> "season:number" -> Trakt history ids of the plays of that episode. */
    val episodeHist: Map<String, Map<String, List<Long>>> = emptyMap()
)

private class MovieRec(val play: Play, var watchedAt: String) {
    val hist = ArrayList<Long>()
}

private class ShowRec(val first: Play) {
    val eps = HashMap<Pair<Int, Int>, String>()
    val epIds = HashMap<String, String>()
    val epHist = HashMap<String, ArrayList<Long>>()
    val hist = ArrayList<Long>()
}

/** Ids map -> JSON object, with a loop (avoids passing Kotlin maps to the Java JSONObject constructor). */
fun idsJson(ids: Map<String, String>): JSONObject {
    val o = JSONObject()
    for ((k, v) in ids) {
        o.put(k, v)
    }
    return o
}

/** The ids of an item: the Simkl id picked by hand, or the ids Trakt gave. */
private fun idsOrManual(key: String, ids: Map<String, String>, manual: Map<String, Int>): JSONObject {
    val id = manual[key]
    if (id != null) {
        val o = JSONObject()
        o.put("simkl", id)
        return o
    }
    return idsJson(ids)
}

fun buildBatch(
    plays: List<Play>,
    tvdbAnime: Boolean,
    overrides: Set<String> = emptySet(),
    /** item key -> retry form that worked before: the item is sent that way from the start. */
    modes: Map<String, String> = emptyMap(),
    /** item key -> Simkl id picked by hand: the item is sent with that id only. */
    manual: Map<String, Int> = emptyMap()
): Batch {
    val movies = LinkedHashMap<String, MovieRec>()
    val shows = LinkedHashMap<String, ShowRec>()

    for (p in plays) {
        if (p.isMovie) {
            var rec = movies[p.key]
            if (rec == null) {
                rec = MovieRec(p, p.watchedAt)
                movies[p.key] = rec
            }
            rec.hist.add(p.id)
            if (p.watchedAt < rec.watchedAt) rec.watchedAt = p.watchedAt // plays of the same movie: keep the first
        } else {
            var rec = shows[p.key]
            if (rec == null) {
                rec = ShowRec(p)
                shows[p.key] = rec
            }
            rec.hist.add(p.id)
            val epKey = "${p.season}:${p.number}"
            var eh = rec.epHist[epKey]
            if (eh == null) {
                eh = ArrayList<Long>()
                rec.epHist[epKey] = eh
            }
            eh.add(p.id)
            val k = Pair(p.season, p.number)
            val old = rec.eps[k]
            if (old == null || p.watchedAt < old) rec.eps[k] = p.watchedAt
            val tv = p.epTvdb
            if (tv != null) rec.epIds["${p.season}:${p.number}"] = tv
        }
    }

    val index = HashMap<String, String>()
    val titleSeen = HashMap<String, String>()
    val titleAmbiguous = HashSet<String>()
    val histByKey = HashMap<String, List<Long>>()
    val samples = ArrayList<String>()
    val titles = HashMap<String, String>()
    val showItems = HashMap<String, JSONObject>()
    val movieItems = HashMap<String, JSONObject>()
    val episodeIds = HashMap<String, Map<String, String>>()
    val episodeHist = HashMap<String, Map<String, List<Long>>>()
    val counts = HashMap<String, Int>()
    var episodeTotal = 0
    val buckets = LinkedHashMap<String, JSONArray>()

    fun put(bucket: String, o: JSONObject) {
        var arr = buckets[bucket]
        if (arr == null) {
            arr = JSONArray()
            buckets[bucket] = arr
        }
        arr.put(o)
    }

    fun noteTitle(kind: String, title: String?, key: String) {
        if (title.isNullOrEmpty()) return
        val t = "$kind|" + title.lowercase()
        val old = titleSeen[t]
        if (old == null) titleSeen[t] = key else if (old != key) titleAmbiguous.add(t)
    }

    for ((key, r) in movies) {
        val p = r.play
        val o = JSONObject()
        o.put("ids", idsOrManual(key, p.ids, manual))
        o.put("watched_at", r.watchedAt)
        if (p.title != null) o.put("title", p.title)
        if (p.year > 0) o.put("year", p.year)
        val mode = modes[key]
        var toSend = o
        var bucket = "movies"
        if (mode != null) {
            val shaped = RetryShape.apply(mode, o, emptyMap(), true)
            if (shaped != null) {
                toSend = shaped
                bucket = RetryShape.bucketFor(mode, true)
            }
        }
        put(bucket, toSend)
        movieItems[key] = o
        histByKey[key] = r.hist
        counts[key] = 1
        titles[key] = p.label
        for ((k, v) in p.ids) index["movie|$k|$v"] = key
        noteTitle("movie", p.title, key)
        if (samples.size < 3) samples.add("${r.watchedAt}  ${p.title} (${p.year})")
    }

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
        val p = r.first
        val o = JSONObject()
        o.put("ids", idsOrManual(key, p.ids, manual))
        o.put("seasons", seasonArr)
        if (p.title != null) o.put("title", p.title)
        if (p.year > 0) o.put("year", p.year)
        // A show that only matched after switching the numbering is sent the other way from now on.
        if (tvdbAnime != overrides.contains(key)) o.put(RetryShape.FLAG, true)
        val mode = modes[key]
        var toSend = o
        var bucket = "shows"
        if (mode != null) {
            val shaped = RetryShape.apply(mode, o, r.epIds, false)
            if (shaped != null) {
                toSend = shaped
                bucket = RetryShape.bucketFor(mode, false)
            }
        }
        put(bucket, toSend)
        showItems[key] = o
        episodeIds[key] = r.epIds
        episodeHist[key] = r.epHist
        counts[key] = showEps
        histByKey[key] = r.hist
        titles[key] = p.label
        for ((k, v) in p.ids) index["show|$k|$v"] = key
        noteTitle("show", p.title, key)
        if (samples.size < 6 && bySeason.isNotEmpty()) {
            val firstSeason = bySeason.firstKey()
            val firstEp = bySeason.getValue(firstSeason).firstKey()
            val when0 = bySeason.getValue(firstSeason).getValue(firstEp)
            samples.add("$when0  ${p.title} S%02dE%02d".format(firstSeason, firstEp))
        }
    }

    val payload = JSONObject()
    for ((name, arr) in buckets) payload.put(name, arr)
    val titleIndex = HashMap<String, String>()
    for ((t, k) in titleSeen) if (!titleAmbiguous.contains(t)) titleIndex[t] = k
    return Batch(
        payload, index, titleIndex, histByKey, movies.size, episodeTotal, samples, titles, showItems, counts,
        movieItems, episodeIds, episodeHist
    )
}
