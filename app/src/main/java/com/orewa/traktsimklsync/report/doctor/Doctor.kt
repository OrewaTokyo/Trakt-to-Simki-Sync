package com.orewa.traktsimklsync.report.doctor

import android.Manifest
import android.app.job.JobScheduler
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import com.orewa.traktsimklsync.background.job.AutoSync
import com.orewa.traktsimklsync.core.util.nowSec
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.http.SyncError
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.net.trakt.Trakt
import com.orewa.traktsimklsync.report.diag.Diag
import com.orewa.traktsimklsync.report.discord.Discord

/** One line in the Doctor's report. [fix] is a one-tap repair, if there is one. */
class Check(
    val title: String,
    val level: Int,
    val detail: String,
    val fixLabel: String = "",
    val fix: (() -> Unit)? = null
) {
    companion object {
        const val OK = 0
        const val WARN = 1
        const val BAD = 2
        const val INFO = 3
    }
}

/** What the fix buttons do. Supplied by the screen. */
class DoctorActions(
    val openKeys: () -> Unit,
    val reconnect: (String) -> Unit,
    val askNotifications: () -> Unit,
    val openBatterySettings: () -> Unit,
    val rescheduleJob: () -> Unit,
    val sendDiscordTest: () -> Unit,
    val saveDiagnostics: () -> Unit
)

/** Checks everything the app depends on and says what to do about each problem. Run it off the main thread. */
object Doctor {
    fun run(ctx: Context, a: DoctorActions): List<Check> {
        val out = ArrayList<Check>()
        val net = Diag.netType()
        val online = net != "none" && net != "?"

        // 1. internet
        if (online) {
            out.add(Check("Internet", Check.OK, "Connected via $net."))
        } else {
            out.add(Check("Internet", Check.BAD, "No connection. Syncing needs the internet."))
        }

        // 2. API keys
        val missing = ArrayList<String>()
        if (Store.traktClientId.isEmpty()) missing.add("Trakt Client ID")
        if (Store.simklClientId.isEmpty()) missing.add("Simkl Client ID")
        if (missing.isEmpty()) {
            out.add(Check("API keys", Check.OK, "Both Client IDs are saved."))
        } else {
            out.add(Check("API keys", Check.BAD, "Missing: " + missing.joinToString(", ") + ".", "Open keys", a.openKeys))
        }

        // 3. Trakt login (one small read-only request)
        if (Store.traktUnreadable) {
            out.add(Check("Trakt login", Check.BAD, "The saved login can't be read on this phone any more.", "Reconnect Trakt") { a.reconnect("trakt") })
        } else if (!Store.traktConnected) {
            out.add(Check("Trakt login", Check.BAD, "Not connected.", "Connect Trakt") { a.reconnect("trakt") })
        } else if (!online || Store.traktClientId.isEmpty()) {
            out.add(Check("Trakt login", Check.INFO, "Connected (not tested: no internet or no Client ID)."))
        } else {
            try {
                Trakt.historyStamp()
                out.add(Check("Trakt login", Check.OK, "Works. Trakt answered a read-only request."))
            } catch (e: SyncError) {
                out.add(Check("Trakt login", Check.BAD, e.message ?: "Trakt did not answer.", "Reconnect Trakt") { a.reconnect("trakt") })
            }
        }

        // 4. Simkl login (one request; also shows the plan)
        if (Store.simklUnreadable) {
            out.add(Check("Simkl login", Check.BAD, "The saved login can't be read on this phone any more.", "Reconnect Simkl") { a.reconnect("simkl") })
        } else if (!Store.simklConnected) {
            out.add(Check("Simkl login", Check.BAD, "Not connected.", "Connect Simkl") { a.reconnect("simkl") })
        } else if (!online || Store.simklClientId.isEmpty()) {
            out.add(Check("Simkl login", Check.INFO, "Connected (not tested: no internet or no Client ID)."))
        } else {
            try {
                val info = Simkl.accountInfo()
                if (info == null) {
                    out.add(Check("Simkl login", Check.WARN, "Simkl answered, but not as expected. Try again later."))
                } else {
                    Store.simklPlan = info.second
                    val plan = if (info.second.isEmpty()) "unknown" else info.second
                    out.add(Check("Simkl login", Check.OK, "Works. Plan: $plan (${Simkl.dailyQuota(info.second)} requests a day)."))
                }
            } catch (e: SyncError) {
                out.add(Check("Simkl login", Check.BAD, e.message ?: "Simkl did not answer.", "Reconnect Simkl") { a.reconnect("simkl") })
            }
        }

        // 5. notifications
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                out.add(Check("Notifications", Check.OK, "Allowed."))
            } else {
                out.add(
                    Check(
                        "Notifications", Check.WARN,
                        "Not allowed. Syncs still run, but you will not see progress or results.", "Allow", a.askNotifications
                    )
                )
            }
        } else {
            out.add(Check("Notifications", Check.OK, "Nothing to allow on this Android version."))
        }

        // 6. battery limits (matters for the daily auto-sync)
        val bucket = Diag.standbyBucket()
        var unrestricted = false
        try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            unrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName)
        } catch (e: Exception) {
            // leave false
        }
        val harsh = bucket == "rare" || bucket == "restricted"
        if (unrestricted && !harsh) {
            out.add(Check("Battery", Check.OK, "Not restricted. Standby group: $bucket."))
        } else if (Store.autoSync) {
            out.add(
                Check(
                    "Battery", Check.WARN,
                    "Android may delay or skip the daily sync. Battery optimisation: " +
                        (if (unrestricted) "off" else "on") + ". Standby group: $bucket.",
                    "Open battery settings", a.openBatterySettings
                )
            )
        } else {
            out.add(Check("Battery", Check.INFO, "Battery optimisation is on (fine for manual syncs). Standby group: $bucket."))
        }

        // 7. auto-sync job
        if (Store.autoSync) {
            var scheduled = false
            try {
                val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
                scheduled = js.getPendingJob(AutoSync.JOB_ID) != null
            } catch (e: Exception) {
                // leave false
            }
            if (!scheduled) {
                out.add(Check("Auto-sync", Check.BAD, "It is on, but no job is scheduled.", "Schedule it", a.rescheduleJob))
            } else if (Store.traktCursor.isEmpty()) {
                out.add(Check("Auto-sync", Check.WARN, "Scheduled, but it only starts after your first full sync."))
            } else {
                val net2 = if (Store.autoWifiOnly) "on Wi-Fi only" else "on any network"
                out.add(Check("Auto-sync", Check.OK, "Scheduled about daily, $net2."))
            }
        } else {
            out.add(Check("Auto-sync", Check.INFO, "Off. Turn it on in Settings if you want daily syncs."))
        }

        // 8. sync memory
        val ageDays = if (Store.lastFullRead == 0L) -1L else (nowSec() - Store.lastFullRead) / 86400L
        val fullText = if (ageDays < 0L) "no full read recorded yet" else "last full read $ageDays day(s) ago"
        out.add(Check("Sync memory", Check.INFO, "${Store.syncedCount} plays remembered; $fullText."))

        // 9. open issues the app already knows about
        if (Store.gapCount > 0L) {
            out.add(Check("Gaps", Check.WARN, "Verify found gaps in ${Store.gapCount} title(s). Use Tools > Fix gaps."))
        }
        if (Store.unmatchedTitleCount > 0L) {
            out.add(Check("Unmatched titles", Check.INFO, "${Store.unmatchedTitleCount} title(s) Simkl could not match (see Tools)."))
        }

        // 10. Discord
        if (Discord.configured()) {
            val when0 = if (Store.discordOnIdle) "after every sync" else "after every sync that found something (or failed)"
            out.add(Check("Discord report", Check.INFO, "Set up. A report is posted $when0.", "Send test", a.sendDiscordTest))
        } else {
            out.add(Check("Discord report", Check.INFO, "Off."))
        }

        // 11. crashes and forced closes
        val problems = Diag.recentProblems()
        if (problems.isEmpty()) {
            out.add(Check("Crashes", Check.OK, "No crashes or forced closes recorded."))
        } else {
            out.add(
                Check(
                    "Crashes", Check.WARN,
                    problems.size.toString() + " recent problem(s) recorded. Latest: " + problems[problems.size - 1],
                    "Save diagnostics", a.saveDiagnostics
                )
            )
        }

        Diag.line("doctor", out.joinToString(" | ") { it.title + "=" + it.level })
        return out
    }
}
