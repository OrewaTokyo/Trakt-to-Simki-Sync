package com.orewa.traktsimklsync.data.store

import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What one Simkl account got in one run (the dashboard of that account is built from these). */
class AccountRun(
    val id: String,
    val label: String,
    val ok: Boolean,
    val movies: Int,
    val episodes: Int,
    /** Simkl requests this account got in the run. */
    val simkl: Int,
    val message: String
)

/** One finished run, as shown in the dashboard's history. */
class RunRecord(
    /** When it finished (epoch milliseconds). */
    val at: Long,
    /** "sync", "preview", "verify", "repair", "letterboxd" or "cloudbackup". */
    val kind: String,
    /** "Manual", "Auto-sync", "Preview", "Verify" or "Repair". */
    val source: String,
    val ok: Boolean,
    val stopped: Boolean,
    val message: String,
    val movies: Int,
    val episodes: Int,
    val read: Int,
    val toSend: Int,
    val unmatched: Int,
    val rescued: Int,
    val traktReads: Int,
    val simklWrites: Int,
    val seconds: Int,
    val mode: String,
    /** One entry per Simkl account that took part (sync and repair runs). */
    val accounts: List<AccountRun> = emptyList()
) {
    val nothingNew: Boolean get() = ok && kind == "sync" && movies + episodes == 0
}

/**
 * The run history: one JSON object per line in run_history.jsonl, newest last. Keeps the latest 300 runs.
 */
object RunLog {
    private const val KEEP = 300
    private const val TRIM_AT = 360

    private val lock = Any()
    private var file: File? = null
    private var count = 0

    @Volatile
    var version: Int = 0
        private set

    fun init(dir: File) {
        synchronized(lock) {
            if (file != null) return
            val f = File(dir, "run_history.jsonl")
            file = f
            count = FileIo.readLines(f).size
        }
    }

    fun toJson(r: RunRecord): String {
        val o = JSONObject()
        o.put("at", r.at)
        o.put("kind", r.kind)
        o.put("source", r.source)
        o.put("ok", r.ok)
        o.put("stopped", r.stopped)
        o.put("message", r.message)
        o.put("movies", r.movies)
        o.put("episodes", r.episodes)
        o.put("read", r.read)
        o.put("toSend", r.toSend)
        o.put("unmatched", r.unmatched)
        o.put("rescued", r.rescued)
        o.put("trakt", r.traktReads)
        o.put("simkl", r.simklWrites)
        o.put("seconds", r.seconds)
        o.put("mode", r.mode)
        if (r.accounts.isNotEmpty()) {
            val arr = org.json.JSONArray()
            for (a in r.accounts) {
                val x = JSONObject()
                x.put("id", a.id)
                x.put("label", a.label)
                x.put("ok", a.ok)
                x.put("movies", a.movies)
                x.put("episodes", a.episodes)
                x.put("simkl", a.simkl)
                x.put("message", a.message)
                arr.put(x)
            }
            o.put("accounts", arr)
        }
        return o.toString()
    }

    /** Null for a line that is not a run record. */
    fun fromJson(line: String): RunRecord? {
        return try {
            val o = JSONObject(line)
            if (!o.has("at") || !o.has("kind")) {
                null
            } else {
                RunRecord(
                    o.optLong("at"), o.optString("kind"), o.optString("source"), o.optBoolean("ok"), o.optBoolean("stopped"),
                    o.optString("message"), o.optInt("movies"), o.optInt("episodes"), o.optInt("read"), o.optInt("toSend"),
                    o.optInt("unmatched"), o.optInt("rescued"), o.optInt("trakt"), o.optInt("simkl"), o.optInt("seconds"),
                    o.optString("mode"), accountsOf(o)
                )
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun accountsOf(o: JSONObject): List<AccountRun> {
        val arr = o.optJSONArray("accounts") ?: return emptyList()
        val out = ArrayList<AccountRun>()
        for (i in 0 until arr.length()) {
            val x = arr.optJSONObject(i) ?: continue
            out.add(
                AccountRun(
                    x.optString("id"), x.optString("label"), x.optBoolean("ok"), x.optInt("movies"), x.optInt("episodes"),
                    x.optInt("simkl"), x.optString("message")
                )
            )
        }
        return out
    }

    fun append(r: RunRecord) {
        synchronized(lock) {
            val f = file ?: return
            try {
                FileIo.appendLines(f, listOf(toJson(r)))
                count++
                if (count > TRIM_AT) {
                    val lines = FileIo.readLines(f).filter { it.isNotBlank() }
                    val tail = lines.takeLast(KEEP)
                    FileIo.writeAtomic(f, tail.joinToString("\n") + "\n")
                    count = tail.size
                }
            } catch (e: Exception) {
                // history is a convenience; never break a run because of it
            }
            version++
        }
    }

    /** Newest first. */
    fun load(): List<RunRecord> {
        val f: File
        synchronized(lock) { f = file ?: return emptyList() }
        val out = ArrayList<RunRecord>()
        for (line in FileIo.readLines(f)) {
            val r = fromJson(line)
            if (r != null) out.add(r)
        }
        out.reverse()
        // the file is trimmed in batches, so it can briefly hold a few more than KEEP
        return if (out.size > KEEP) ArrayList(out.subList(0, KEEP)) else out
    }

    fun clear() {
        synchronized(lock) {
            val f = file
            if (f != null) f.delete()
            count = 0
            version++
        }
    }

    private fun csvCell(s: String): String = "\"" + s.replace("\"", "\"\"") + "\""

    /** The history as a spreadsheet file (oldest first). */
    fun toCsv(list: List<RunRecord>): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.append("finished,kind,source,result,movies,episodes,plays_read,to_send,unmatched_titles,retry_fixed,trakt_reads,simkl_requests,seconds,mode,message\n")
        for (r in list.reversed()) {
            val result = if (r.ok) "ok" else if (r.stopped) "stopped" else "failed"
            sb.append(fmt.format(Date(r.at))).append(',').append(r.kind).append(',').append(csvCell(r.source)).append(',')
                .append(result).append(',').append(r.movies).append(',').append(r.episodes).append(',').append(r.read).append(',')
                .append(r.toSend).append(',').append(r.unmatched).append(',').append(r.rescued).append(',').append(r.traktReads).append(',')
                .append(r.simklWrites).append(',').append(r.seconds).append(',').append(csvCell(r.mode)).append(',')
                .append(csvCell(r.message)).append('\n')
        }
        return sb.toString()
    }
}
