package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.batch.Batch
import com.orewa.traktsimklsync.core.batch.buildBatch
import com.orewa.traktsimklsync.core.model.Play
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Which plays one Simkl account wants. Dates are yyyy-MM-dd (UTC), both ends included, "" = open. */
class Filter(
    val movies: Boolean = true,
    val shows: Boolean = true,
    val anime: Boolean = true,
    val from: String = "",
    val to: String = ""
) {
    /** Telling anime apart needs Trakt's genres, so they are only asked for when a type is switched off. */
    val needsGenres: Boolean get() = !(movies && shows && anime)

    fun accepts(p: Play): Boolean {
        val type = if (p.anime) anime else if (p.isMovie) movies else shows
        val day = p.watchedAt.take(10)
        return type && (from.isEmpty() || day >= from) && (to.isEmpty() || day <= to)
    }
}

/** The movie keys and per-show episode counts (specials left out) that [filter] lets through. */
fun allowed(plays: List<Play>, filter: Filter): Pair<Set<String>, Map<String, Int>> {
    val ok = plays.filter { filter.accepts(it) }
    val movies = ok.filter { it.isMovie }.map { it.key }.toSet()
    val shows = ok.filter { !it.isMovie && it.season > 0 }.groupBy { it.key }
        .mapValues { e -> e.value.map { Ledger.itemKey(it) }.distinct().size }
    return Pair(movies, shows)
}

/** One play that is known to be on Simkl. [run] is when this app sent it (0 = learned from a later full read). */
class LedgerEntry(val play: Play, val run: Long)

object Ledger {
    /** The movie or the single episode, whichever play it was. */
    fun itemKey(p: Play): String = if (p.isMovie) p.key else "${p.key}:${p.season}:${p.number}"

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    fun encode(e: LedgerEntry): String {
        val p = e.play
        val ids = p.ids.entries.joinToString(";") { it.key + "=" + clean(it.value).replace(";", "") }
        return listOf(
            p.id, e.run, p.watchedAt, if (p.isMovie) 1 else 0, p.key, p.season, p.number, p.epTvdb ?: "",
            p.year, ids, if (p.anime) 1 else 0, clean(p.title ?: "")
        ).joinToString("\t")
    }

    fun decode(line: String): LedgerEntry? {
        val f = line.split('\t')
        if (f.size < 12) return null
        val ids = LinkedHashMap<String, String>()
        for (pair in f[9].split(';')) {
            val i = pair.indexOf('=')
            if (i > 0) ids[pair.substring(0, i)] = pair.substring(i + 1)
        }
        val play = Play(
            f[0].toLongOrNull() ?: return null, f[2], f[3] == "1", f[11].ifEmpty { null }, f[8].toIntOrNull() ?: 0, ids,
            f[4], f[5].toIntOrNull() ?: 0, f[6].toIntOrNull() ?: 0, f[7].ifEmpty { null }, f[10] == "1"
        )
        return LedgerEntry(play, f[1].toLongOrNull() ?: 0L)
    }

    /** Items sent earlier that no play in the full Trakt history covers any more. */
    fun missing(ledger: Collection<LedgerEntry>, current: List<Play>): List<Play> {
        val ids = HashSet<Long>()
        val items = HashSet<String>()
        for (p in current) {
            ids.add(p.id)
            items.add(itemKey(p))
        }
        return ledger.map { it.play }.filter { it.id !in ids && itemKey(it) !in items }.distinctBy { itemKey(it) }
    }

    /** What the newest sync added: items that no earlier entry already had. */
    fun lastRun(ledger: Collection<LedgerEntry>): List<Play> {
        val run = ledger.maxOfOrNull { it.run } ?: return emptyList()
        if (run <= 0L) return emptyList()
        val before = ledger.filter { it.run != run }.map { itemKey(it.play) }.toHashSet()
        return ledger.filter { it.run == run && itemKey(it.play) !in before }.map { it.play }.distinctBy { itemKey(it) }
    }
}

/**
 * The /sync/history/remove body. Simkl deletes a WHOLE show (and its rating) when a show has no seasons, so a show
 * without explicit episodes is never let through.
 */
fun removalBody(
    plays: List<Play>,
    tvdbAnime: Boolean,
    overrides: Set<String>,
    manual: Map<String, Int>
): Pair<Batch, JSONObject> {
    val b = buildBatch(plays, tvdbAnime, overrides, emptyMap(), manual)
    val body = JSONObject()
    for (bucket in listOf("movies", "shows")) {
        val src = b.payload.optJSONArray(bucket) ?: continue
        val out = JSONArray()
        for (i in 0 until src.length()) {
            val o = JSONObject(src.getJSONObject(i).toString())
            o.remove("watched_at")
            if ((o.optJSONObject("ids")?.length() ?: 0) == 0) continue
            if (bucket == "shows") {
                val seasons = o.optJSONArray("seasons") ?: continue
                var ok = seasons.length() > 0
                for (s in 0 until seasons.length()) {
                    val eps = seasons.getJSONObject(s).optJSONArray("episodes")
                    if (eps == null || eps.length() == 0) {
                        ok = false
                        break
                    }
                    for (e in 0 until eps.length()) eps.getJSONObject(e).remove("watched_at")
                }
                if (!ok) continue
            }
            out.put(o)
        }
        if (out.length() > 0) body.put(bucket, out)
    }
    return Pair(b, body)
}

/** Text for the yearly stats, the calendar and the update check. Pure, so it can be tested. */
object Reports {
    private fun utc(iso: String): Date? = try {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        f.parse(iso.take(19))
    } catch (e: Exception) {
        null
    }

    fun buildNumber(tag: String): Int = Regex("^build-(\\d+)$").find(tag.trim())?.groupValues?.get(1)?.toIntOrNull() ?: 0

    fun year(plays: List<Play>, year: Int, zone: TimeZone): String {
        val cal = Calendar.getInstance(zone, Locale.US)
        val months = IntArray(12)
        val shows = HashMap<String, Int>()
        val days = HashMap<String, Int>()
        var movies = 0
        var episodes = 0
        var minutes = 0L
        for (p in plays) {
            cal.time = utc(p.watchedAt) ?: continue
            if (cal.get(Calendar.YEAR) != year) continue
            months[cal.get(Calendar.MONTH)]++
            val day = "%02d-%02d".format(Locale.US, cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
            days[day] = (days[day] ?: 0) + 1
            minutes += p.runtime
            if (p.isMovie) {
                movies++
            } else {
                episodes++
                val name = p.title ?: "Unknown"
                shows[name] = (shows[name] ?: 0) + 1
            }
        }
        if (movies + episodes == 0) return "Nothing watched in $year."
        val sb = StringBuilder()
        sb.append("$movies movie plays, $episodes episode plays, ${shows.size} shows\n")
        if (minutes > 0) sb.append("About ${minutes / 60} hours\n")
        val busiest = days.maxByOrNull { it.value }
        if (busiest != null) sb.append("Busiest day: ${busiest.key} (${busiest.value} plays)\n")
        sb.append('\n')
        val peak = months.max().coerceAtLeast(1)
        val names = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        for (i in 0..11) {
            val bar = "▇".repeat(if (months[i] == 0) 0 else (months[i] * 12 / peak).coerceAtLeast(1))
            sb.append("${names[i]}  $bar ${months[i]}\n")
        }
        if (shows.isNotEmpty()) {
            sb.append("\nMost watched shows\n")
            for (e in shows.entries.sortedByDescending { it.value }.take(5)) sb.append("${e.key} - ${e.value}\n")
        }
        return sb.toString().trim()
    }

    /** "Show S01E02 at 20:00" for everything airing on [day] (yyyy-MM-dd) in [zone]. */
    fun airingOn(arr: JSONArray, zone: TimeZone, day: String): List<String> {
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val timeFmt = SimpleDateFormat("HH:mm", Locale.US)
        dayFmt.timeZone = zone
        timeFmt.timeZone = zone
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val at = utc(o.optString("first_aired")) ?: continue
            if (dayFmt.format(at) != day) continue
            val ep = o.optJSONObject("episode") ?: continue
            val show = o.optJSONObject("show")?.optString("title") ?: continue
            out.add("%s S%02dE%02d at %s".format(Locale.US, show, ep.optInt("season"), ep.optInt("number"), timeFmt.format(at)))
        }
        return out
    }

    fun calendar(arr: JSONArray, zone: TimeZone): String {
        val dayFmt = SimpleDateFormat("EEEE d MMM", Locale.US)
        val timeFmt = SimpleDateFormat("HH:mm", Locale.US)
        dayFmt.timeZone = zone
        timeFmt.timeZone = zone
        val rows = ArrayList<Pair<Date, String>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val at = utc(o.optString("first_aired")) ?: continue
            val ep = o.optJSONObject("episode") ?: continue
            val show = o.optJSONObject("show")?.optString("title") ?: continue
            val code = "S%02dE%02d".format(Locale.US, ep.optInt("season"), ep.optInt("number"))
            rows.add(Pair(at, "$show $code"))
        }
        if (rows.isEmpty()) return "Nothing from your shows airs in the next 14 days."
        val sb = StringBuilder()
        var last = ""
        for ((at, text) in rows.sortedBy { it.first }) {
            val day = dayFmt.format(at)
            if (day != last) {
                if (last.isNotEmpty()) sb.append('\n')
                sb.append(day).append('\n')
                last = day
            }
            sb.append("  ").append(timeFmt.format(at)).append("  ").append(text).append('\n')
        }
        return sb.toString().trim()
    }
}
