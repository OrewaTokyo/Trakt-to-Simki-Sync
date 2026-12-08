package com.orewa.traktsimklsync.data.store

import java.io.File
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Counts every request the app makes, per day, and keeps the last 90 days (usage_daily.txt, one line per day:
 * date, Trakt, Simkl, Discord, failed). Days are US Eastern, because that is when Simkl's daily allowance resets.
 * Every HTTP attempt counts, retries included, since the services count them too.
 */
object Usage {
    const val KEEP_DAYS = 90
    private const val TRAKT = 0
    private const val SIMKL = 1
    private const val DISCORD = 2
    private const val FAILED = 3
    private val EASTERN: TimeZone = TimeZone.getTimeZone("America/New_York")

    class DayUsage(val date: String, val trakt: Int, val simkl: Int, val discord: Int, val failed: Int)

    private val lock = Any()
    private var file: File? = null
    private val days = HashMap<String, IntArray>()
    private var pending = 0

    /** Goes up with every counted request; screens redraw only when it changed. */
    @Volatile
    var version: Int = 0
        private set

    fun init(dir: File) {
        synchronized(lock) {
            if (file != null) return
            val f = File(dir, "usage_daily.txt")
            file = f
            // Requests counted before the file was known are kept and added to what was saved.
            for (line in FileIo.readLines(f)) {
                val p = line.split('\t')
                if (p.size < 5) continue
                val a = days.getOrPut(p[0]) { IntArray(4) }
                for (i in 0 until 4) a[i] += p[i + 1].toIntOrNull() ?: 0
            }
            version++
        }
    }

    fun dayKey(ms: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        f.timeZone = EASTERN
        return f.format(Date(ms))
    }

    fun today(): String = dayKey(System.currentTimeMillis())

    private fun serviceOf(url: String): Int {
        val host = try {
            URL(url).host.lowercase()
        } catch (e: Exception) {
            return -1
        }
        return if (host.contains("trakt")) TRAKT else if (host.contains("simkl")) SIMKL else if (host.contains("discord")) DISCORD else -1
    }

    /** Counts one HTTP attempt. [status] -1 means no answer at all (network error). */
    fun hit(url: String, status: Int, nowMs: Long = System.currentTimeMillis()) {
        val svc = serviceOf(url)
        if (svc < 0) return
        synchronized(lock) {
            val a = days.getOrPut(dayKey(nowMs)) { IntArray(4) }
            a[svc]++
            if (status < 0 || status >= 400) a[FAILED]++
            version++
            pending++
            if (pending >= 20) flushLocked()
        }
    }

    /** Writes the counters to disk (also called at the end of every run). */
    fun flush() {
        synchronized(lock) { flushLocked() }
    }

    private fun flushLocked() {
        pending = 0
        val f = file ?: return
        val keep = days.keys.sortedDescending().take(KEEP_DAYS).sorted()
        val sb = StringBuilder()
        for (k in keep) {
            val a = days.getValue(k)
            sb.append(k).append('\t').append(a[0]).append('\t').append(a[1]).append('\t').append(a[2]).append('\t').append(a[3]).append('\n')
        }
        FileIo.tryWrite(f, sb.toString())
    }

    /** The last [n] days, oldest first, ending today; days without requests are zero. */
    fun snapshot(n: Int, nowMs: Long = System.currentTimeMillis()): List<DayUsage> {
        val out = ArrayList<DayUsage>()
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        fmt.timeZone = EASTERN
        synchronized(lock) {
            for (i in n - 1 downTo 0) {
                val c = Calendar.getInstance(EASTERN)
                c.timeInMillis = nowMs
                c.add(Calendar.DAY_OF_YEAR, -i)
                val key = fmt.format(c.time)
                val a = days[key]
                out.add(DayUsage(key, a?.get(TRAKT) ?: 0, a?.get(SIMKL) ?: 0, a?.get(DISCORD) ?: 0, a?.get(FAILED) ?: 0))
            }
        }
        return out
    }

    fun clear() {
        synchronized(lock) {
            days.clear()
            pending = 0
            version++
            val f = file
            if (f != null) f.delete()
        }
    }
}
