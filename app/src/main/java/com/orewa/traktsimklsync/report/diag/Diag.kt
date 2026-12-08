package com.orewa.traktsimklsync.report.diag

import android.app.ActivityManager
import android.app.job.JobScheduler
import android.app.usage.UsageStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import com.orewa.traktsimklsync.background.job.AutoSync
import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.StateFiles
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.report.discord.Discord
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Diagnostics for finding problems and improvements after a few days of use:
 *  - diagnostics.log : timestamped events (sync log lines, every HTTP call with its timing, errors,
 *    crashes, why Android closed the app, background job starts/stops). Rotates at 1.5 MB.
 *  - perf.csv        : one row per run (duration, requests, timings, memory, network, battery state).
 * Never written: tokens, keys, the Discord webhook, request bodies or query strings.
 */
object Diag {
    private const val MAX_LOG = 1_500_000L
    private const val MAX_PERF = 400_000L
    private val lock = Any()
    private var dir: File? = null
    private var appCtx: Context? = null
    private var started = false

    // ---- per-run stats (reset by beginRun, filled by Net / SyncEngine) ----
    @Volatile var runKind: String = ""
    @Volatile var runStartMs: Long = 0L
    @Volatile var mode: String = ""
    @Volatile var stampMs: Long = 0L
    @Volatile var readMs: Long = 0L
    @Volatile var sendMs: Long = 0L
    @Volatile var playsRead: Int = 0
    @Volatile var playsSent: Int = 0
    @Volatile var rescued: Int = 0
    private var httpCount = 0
    private var httpFail = 0
    private var retries = 0
    private var bytes = 0L
    private var httpMs = 0L
    private var maxMs = 0L
    private val statuses = HashMap<Int, Int>()

    private fun stamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())

    /** Safe to call many times: installs the crash logger and records the app start once per process. */
    fun init(ctx: Context) {
        val app = ctx.applicationContext
        synchronized(lock) {
            appCtx = app
            dir = app.filesDir
            if (started) return
            started = true
        }
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                line("CRASH", "thread=" + t.name + " " + stackOf(e))
                Thread.sleep(50)
                flushNow()
            } catch (x: Exception) {
                // nothing more we can do
            }
            if (prev != null) prev.uncaughtException(t, e)
        }
        Thread({
            line("app-start", "version=" + versionText() + " " + environment())
            logExitReasons(app)
        }, "diag-init").start()
    }

    private fun stackOf(e: Throwable): String {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        return sw.toString().take(4000)
    }

    private val queue = LinkedBlockingQueue<String>()
    private var writer: Thread? = null
    private val fileLock = Any()

    /** Queues one log line; a background thread writes them in batches (no file open/close per line). */
    fun line(kind: String, msg: String) {
        if (dir == null) return
        queue.offer(stamp() + " [" + kind + "] " + msg.replace("\n", " | ") + "\n")
        ensureWriter()
    }

    private fun ensureWriter() {
        synchronized(lock) {
            if (writer != null) return
            val t = Thread({ writerLoop() }, "diag-writer")
            t.isDaemon = true
            writer = t
            t.start()
        }
    }

    private fun writerLoop() {
        val buf = ArrayList<String>()
        while (true) {
            try {
                buf.add(queue.take())
                queue.drainTo(buf, 500)
                writeBatch(buf)
            } catch (e: InterruptedException) {
                return
            } catch (e: Exception) {
                // diagnostics must never break the app
            }
            buf.clear()
        }
    }

    private fun writeBatch(batch: List<String>) {
        val d = dir ?: return
        synchronized(fileLock) {
            val f = File(d, "diagnostics.log")
            if (f.length() > MAX_LOG) {
                val old = File(d, "diagnostics.1.log")
                old.delete()
                f.renameTo(old)
            }
            val sb = StringBuilder()
            for (l in batch) sb.append(l)
            f.appendText(sb.toString())
        }
    }

    /** Writes whatever is still queued (before reading the log, or when the app is crashing). */
    fun flushNow() {
        val rest = ArrayList<String>()
        queue.drainTo(rest)
        if (rest.isEmpty()) return
        try {
            writeBatch(rest)
        } catch (e: Exception) {
            // ignore
        }
    }

    fun error(where: String, e: Throwable) {
        line("error", where + ": " + stackOf(e))
    }

    /** One line per HTTP attempt. Only host + path are written (no query, no headers, no bodies). */
    fun http(method: String, url: String, status: Int, ms: Long, size: Int, attempt: Int, err: String) {
        com.orewa.traktsimklsync.data.store.Usage.hit(url, status)
        var target = "?"
        try {
            val u = URL(url)
            val host = u.host.lowercase()
            target = if (host.contains("discord")) "discord-webhook" else host + u.path
        } catch (e: Exception) {
            // keep "?"
        }
        synchronized(lock) {
            httpCount++
            if (status !in 200..299) httpFail++
            if (attempt > 0) retries++
            bytes += size.toLong()
            httpMs += ms
            if (ms > maxMs) maxMs = ms
            statuses[status] = (statuses[status] ?: 0) + 1
        }
        val tail = if (err.isEmpty()) "" else " err=$err"
        line("http", "$method $target -> $status ${ms}ms ${size}B try=${attempt + 1}$tail")
    }

    fun beginRun(kind: String, source: String) {
        synchronized(lock) {
            httpCount = 0
            httpFail = 0
            retries = 0
            bytes = 0L
            httpMs = 0L
            maxMs = 0L
            statuses.clear()
        }
        runKind = kind
        runStartMs = System.currentTimeMillis()
        mode = ""
        stampMs = 0L
        readMs = 0L
        sendMs = 0L
        playsRead = 0
        playsSent = 0
        rescued = 0
        line("run-start", "kind=$kind source=$source " + environment())
    }

    fun endRun(source: String, r: SyncResult, traktReads: Int, simklWrites: Int) {
        val total = System.currentTimeMillis() - runStartMs
        var n = 0
        var fail = 0
        var re = 0
        var kb = 0L
        var avg = 0L
        var max = 0L
        var st = ""
        synchronized(lock) {
            n = httpCount
            fail = httpFail
            re = retries
            kb = bytes / 1024L
            avg = if (httpCount == 0) 0L else httpMs / httpCount
            max = maxMs
            st = statuses.entries.sortedBy { it.key }.joinToString(",") { "${it.key}x${it.value}" }
        }
        line(
            "run-end",
            "kind=$runKind source=$source ok=${r.ok} mode=$mode total=${total}ms stamp=${stampMs}ms read=${readMs}ms " +
                "send=${sendMs}ms http=$n fail=$fail retries=$re avg=${avg}ms max=${max}ms ${kb}KB statuses=[$st] " +
                "playsRead=$playsRead playsSent=$playsSent movies=${r.movies} episodes=${r.episodes} " +
                "unmatched=${r.unmatched.size} rescued=$rescued heap=${heapMb()}MB msg=" + r.message
        )
        appendPerf(
            listOf(
                stamp(), source, runKind, r.ok.toString(), mode, (total / 1000L).toString(), traktReads.toString(),
                simklWrites.toString(), playsRead.toString(), playsSent.toString(), r.movies.toString(),
                r.episodes.toString(), r.unmatched.size.toString(), rescued.toString(), n.toString(), fail.toString(),
                re.toString(), avg.toString(), max.toString(), kb.toString(), stampMs.toString(), readMs.toString(),
                sendMs.toString(), heapMb().toString(), netType(), standbyBucket(), batteryOptState(),
                r.message.replace(",", ";").replace("\n", " ").take(120)
            )
        )
    }

    private val PERF_HEADER = "time,source,kind,ok,mode,total_s,trakt_reads,simkl_writes,plays_read,plays_sent,movies_added," +
        "episodes_added,unmatched_titles,rescued,http,http_fail,retries,avg_http_ms,max_http_ms,kb,stamp_ms,read_ms," +
        "send_ms,heap_mb,network,standby,battery_opt,message"

    private fun appendPerf(cols: List<String>) {
        val d = dir ?: return
        try {
            synchronized(lock) {
                val f = File(d, "perf.csv")
                if (f.exists() && f.length() > MAX_PERF) {
                    val keep = f.readLines().takeLast(600)
                    f.writeText(PERF_HEADER + "\n" + keep.filter { it != PERF_HEADER }.joinToString("\n") + "\n")
                }
                if (!f.exists()) f.writeText(PERF_HEADER + "\n")
                f.appendText(cols.joinToString(",") + "\n")
            }
        } catch (e: Exception) {
            // ignore
        }
    }

    // ---------------- environment ----------------
    private fun heapMb(): Long {
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / 1048576L
    }

    private fun versionText(): String {
        val c = appCtx ?: return "?"
        return try {
            val info = c.packageManager.getPackageInfo(c.packageName, 0)
            info.versionName + " (build " + info.versionCode + ")"
        } catch (e: Exception) {
            "?"
        }
    }

    fun netType(): String {
        val c = appCtx ?: return "?"
        return try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            if (caps == null) {
                "none"
            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                "wifi"
            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                "cellular"
            } else {
                "other"
            }
        } catch (e: Exception) {
            "?"
        }
    }

    fun standbyBucket(): String {
        val c = appCtx ?: return "?"
        if (Build.VERSION.SDK_INT < 28) return "n/a"
        return try {
            val um = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            when (um.appStandbyBucket) {
                10 -> "active"
                20 -> "working_set"
                30 -> "frequent"
                40 -> "rare"
                45 -> "restricted"
                else -> "other"
            }
        } catch (e: Exception) {
            "?"
        }
    }

    fun batteryOptState(): String {
        val c = appCtx ?: return "?"
        return try {
            val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isIgnoringBatteryOptimizations(c.packageName)) "unrestricted" else "optimized"
        } catch (e: Exception) {
            "?"
        }
    }

    fun environment(): String {
        val c = appCtx ?: return ""
        var powerSave = "?"
        try {
            val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
            powerSave = pm.isPowerSaveMode.toString()
        } catch (e: Exception) {
            // ignore
        }
        return "sdk=" + Build.VERSION.SDK_INT + " device=" + Build.MANUFACTURER + " " + Build.MODEL +
            " net=" + netType() + " standby=" + standbyBucket() + " battery=" + batteryOptState() +
            " powersave=" + powerSave + " heap=" + heapMb() + "MB"
    }

    private fun exitName(code: Int): String {
        return when (code) {
            1 -> "EXIT_SELF"
            2 -> "SIGNALED"
            3 -> "LOW_MEMORY"
            4 -> "CRASH"
            5 -> "CRASH_NATIVE"
            6 -> "ANR"
            7 -> "INITIALIZATION_FAILURE"
            8 -> "PERMISSION_CHANGE"
            9 -> "EXCESSIVE_RESOURCE_USAGE"
            10 -> "USER_REQUESTED"
            11 -> "USER_STOPPED"
            12 -> "DEPENDENCY_DIED"
            13 -> "OTHER"
            14 -> "FREEZER"
            15 -> "PACKAGE_STATE_CHANGE"
            16 -> "PACKAGE_UPDATED"
            else -> "UNKNOWN"
        }
    }

    /** Android 11+: why the system closed this app last time (low memory, battery limits, swipe-away...). */
    private fun logExitReasons(ctx: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val prefs = ctx.getSharedPreferences("diag", Context.MODE_PRIVATE)
            val last = prefs.getLong("last_exit_ts", 0L)
            var newest = last
            for (e in am.getHistoricalProcessExitReasons(ctx.packageName, 0, 8)) {
                if (e.timestamp > last) {
                    line(
                        "exit",
                        "reason=" + exitName(e.reason) + " importance=" + e.importance + " pssKb=" + e.pss +
                            " at=" + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(e.timestamp)) +
                            " desc=" + e.description
                    )
                    if (e.timestamp > newest) newest = e.timestamp
                }
            }
            prefs.edit().putLong("last_exit_ts", newest).apply()
        } catch (e: Exception) {
            // ignore
        }
    }

    /** Crashes and forced closes found in the saved logs (newest last, at most 5). */
    fun recentProblems(): List<String> {
        val d = dir ?: return emptyList()
        flushNow()
        val out = ArrayList<String>()
        try {
            for (name in listOf("diagnostics.1.log", "diagnostics.log")) {
                val f = File(d, name)
                if (!f.exists()) continue
                for (l in f.readLines().takeLast(4000)) {
                    val bad = l.contains("[CRASH]") ||
                        (l.contains("[exit] ") &&
                            (l.contains("reason=LOW_MEMORY") || l.contains("reason=ANR") ||
                                l.contains("reason=CRASH") || l.contains("reason=EXCESSIVE_RESOURCE_USAGE")))
                    if (bad) out.add(if (l.length > 150) l.substring(0, 147) + "..." else l)
                }
            }
        } catch (e: Exception) {
            // ignore
        }
        return out.takeLast(5)
    }

    // ---------------- export ----------------
    fun reportText(): String {
        flushNow()
        val c = appCtx
        val sb = StringBuilder()
        sb.append("Trakt to Simkl - diagnostics summary\n")
        sb.append("generated: ").append(stamp()).append("\n")
        sb.append("app: ").append(versionText()).append("\n")
        sb.append("device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
            .append(", Android ").append(Build.VERSION.RELEASE).append(" (sdk ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("environment: ").append(environment()).append("\n")
        sb.append("options: anime_tvdb=").append(Store.useTvdbAnime)
            .append(" rescue_anime=").append(Store.rescueAnime)
            .append(" auto_sync=").append(Store.autoSync)
            .append(" wifi_only=").append(Store.autoWifiOnly)
            .append(" deep_check_days=").append(Store.deepCheckDays)
            .append(" discord=").append(Discord.configured())
            .append(" discord_on_idle=").append(Store.discordOnIdle).append("\n")
        var jobScheduled = "?"
        if (c != null) {
            try {
                val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
                jobScheduled = (js.getPendingJob(AutoSync.JOB_ID) != null).toString()
            } catch (e: Exception) {
                // ignore
            }
        }
        sb.append("auto-sync job scheduled: ").append(jobScheduled).append("\n")
        sb.append("connected: trakt=").append(Store.traktConnected)
            .append(" simkl_accounts=").append(SimklAccounts.all().size)
            .append(" simkl_connected=").append(SimklAccounts.connected().size).append("\n")
        for (acc in SimklAccounts.all()) {
            // Labels, ids and keys are not written here: only counts and markers.
            sb.append("simkl[").append(acc.id).append("]: connected=").append(acc.connected)
                .append(" plan=").append(acc.plan)
                .append(" remembered=").append(acc.syncedCount)
                .append(" unmatched_plays=").append(acc.unmatchedCount)
                .append(" unmatched_titles=").append(acc.unmatchedTitleCount)
                .append(" numbering_overrides=").append(acc.files.loadOverrides().size)
                .append(" cursor=").append(acc.traktCursor)
                .append(" stamp=").append(acc.traktHistoryStamp)
                .append(" last_full_read=").append(acc.lastFullRead)
                .append(" last_sync=").append(acc.lastSync).append("\n")
        }
        sb.append("last run: ").append(Store.lastSync).append("\n")
        val d = dir
        if (d != null) {
            for (name in listOf("diagnostics.log", "diagnostics.1.log", "perf.csv")) {
                val f = File(d, name)
                if (f.exists()) sb.append("file ").append(name).append(": ").append(f.length() / 1024L).append(" KB\n")
            }
            val perf = File(d, "perf.csv")
            if (perf.exists()) {
                sb.append("\nlast runs (perf.csv):\n")
                for (l in perf.readLines().takeLast(8)) sb.append(l).append("\n")
            }
        }
        return sb.toString()
    }

    private fun addEntry(zos: ZipOutputStream, name: String, data: ByteArray) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(data)
        zos.closeEntry()
    }

    /** One .zip with everything needed to analyse a few days of use. */
    fun buildZip(): ByteArray {
        flushNow()
        val bos = ByteArrayOutputStream()
        val zos = ZipOutputStream(bos)
        addEntry(zos, "report.txt", reportText().toByteArray(Charsets.UTF_8))
        val d = dir
        if (d != null) {
            for (name in listOf("diagnostics.log", "diagnostics.1.log", "perf.csv")) {
                val f = File(d, name)
                if (f.exists()) addEntry(zos, name, f.readBytes())
            }
        }
        // The unmatched titles and the Verify result of every Simkl account (named by account id, not by label).
        for (acc in SimklAccounts.all()) {
            for (name in listOf("unmatched_titles.txt", "last_verify.txt")) {
                val f = File(acc.files.dir, name)
                if (f.exists()) addEntry(zos, acc.id + "-" + name, f.readBytes())
            }
        }
        val last = StateFiles.loadLastLog()
        if (last.isNotEmpty()) addEntry(zos, "last_sync_log.txt", last.toByteArray(Charsets.UTF_8))
        zos.close()
        return bos.toByteArray()
    }
}
