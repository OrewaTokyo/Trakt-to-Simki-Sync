package com.orewa.traktsimklsync.ui.tabs

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.orewa.traktsimklsync.background.job.AutoSync
import com.orewa.traktsimklsync.core.retry.Cooldown
import com.orewa.traktsimklsync.core.util.nowSec
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.RunLog
import com.orewa.traktsimklsync.data.store.RunRecord
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.data.store.Usage
import com.orewa.traktsimklsync.net.simkl.Simkl
import com.orewa.traktsimklsync.ui.Actions
import com.orewa.traktsimklsync.ui.kit.BarChartView
import com.orewa.traktsimklsync.ui.kit.Kind
import com.orewa.traktsimklsync.ui.kit.UiKit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The dashboard: today's API usage against the daily allowance, requests per day, totals for the chosen period,
 * library health, and the history of every run. Redraws only when something changed.
 */
class DashboardTab(private val kit: UiKit, private val act: Actions) {
    val view: ScrollView

    private val simklBig = TextView(kit.ctx)
    private val simklSub = TextView(kit.ctx)
    private val simklBar: ProgressBar
    private val traktBig = TextView(kit.ctx)
    private val traktSub = TextView(kit.ctx)
    private val chart: BarChartView
    private val chartTitle: TextView
    private val totalsBox: LinearLayout
    private val healthBox: LinearLayout
    private val historyBox: LinearLayout
    private val historyTitle: TextView

    private var rangeDays = 7
    private var lastRunVersion = -1
    private var lastUsageVersion = -1
    private var lastRange = -1
    private var lastDay = ""
    private val timeFmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())

    init {
        val pal = kit.pal
        val (sv, body) = kit.page()
        view = sv
        body.addView(kit.pageTitle("Dashboard"))
        body.addView(kit.text("API usage, run history and library health.", 13f, pal.muted, false))

        val seg = kit.segmented(listOf("7 days", "30 days"), 0) {
            rangeDays = if (it == 0) 7 else 30
            render(true)
        }
        body.addView(seg.view, kit.lp(14, 0))

        // ---- today ----
        body.addView(kit.sectionLabel("API usage today"))
        val today = kit.card()
        today.addView(kit.text("SIMKL REQUESTS", 11f, pal.muted, true))
        simklBig.textSize = 26f
        simklBig.setTextColor(pal.fg)
        simklBig.typeface = android.graphics.Typeface.DEFAULT_BOLD
        today.addView(simklBig)
        simklBar = ProgressBar(kit.ctx, null, android.R.attr.progressBarStyleHorizontal)
        simklBar.max = 100
        today.addView(simklBar, kit.lp(8, 6))
        simklSub.textSize = 12f
        simklSub.setTextColor(pal.muted)
        today.addView(simklSub)
        kit.addDivider(today, 16, 16)
        today.addView(kit.text("TRAKT READS", 11f, pal.muted, true))
        traktBig.textSize = 26f
        traktBig.setTextColor(pal.fg)
        traktBig.typeface = android.graphics.Typeface.DEFAULT_BOLD
        today.addView(traktBig)
        traktSub.textSize = 12f
        traktSub.setTextColor(pal.muted)
        today.addView(traktSub)
        body.addView(today, kit.lp(0, 0))

        // ---- chart ----
        chartTitle = kit.sectionLabel("")
        body.addView(chartTitle)
        val chartCard = kit.card()
        val legend = kit.horizontal()
        legend.addView(kit.text("\u25CF Trakt reads", 12f, pal.accent, true))
        legend.addView(kit.text("\u25CF Simkl requests", 12f, pal.warn, true), kit.wrap(16))
        chartCard.addView(legend)
        chart = BarChartView(kit.ctx, pal, pal.accent, pal.warn)
        chartCard.addView(chart, kit.lp(10, 0))
        body.addView(chartCard, kit.lp(0, 0))

        // ---- totals ----
        body.addView(kit.sectionLabel("Totals"))
        totalsBox = kit.vertical()
        body.addView(totalsBox, kit.lp(0, 0))

        // ---- health ----
        body.addView(kit.sectionLabel("Library health"))
        healthBox = kit.card()
        body.addView(healthBox, kit.lp(0, 0))

        // ---- history ----
        historyTitle = kit.sectionLabel("Run history")
        body.addView(historyTitle)
        historyBox = kit.card()
        body.addView(historyBox, kit.lp(0, 10))
        body.addView(
            kit.rowOf(
                kit.btn("Export CSV", Kind.TONAL) { act.exportHistory() },
                kit.btn("Clear history", Kind.DANGER) { act.clearHistory() }
            ),
            kit.lp(0, 0)
        )
    }

    private fun tint(bar: ProgressBar, color: Int) {
        bar.progressTintList = ColorStateList.valueOf(color)
        bar.progressBackgroundTintList = ColorStateList.valueOf(kit.pal.panel2)
    }

    private fun tile(value: String, label: String): LinearLayout {
        val t = TextView(kit.ctx)
        t.text = value
        return kit.stat(t, label)
    }

    private fun tileRow(vararg tiles: LinearLayout): LinearLayout {
        val r = kit.horizontal()
        var first = true
        for (t in tiles) {
            r.addView(t, kit.weight(if (first) 0 else 8))
            first = false
        }
        return r
    }

    /** [force] redraws even when nothing changed (tab opened, period switched). */
    fun render(force: Boolean = false) {
        val day = Usage.today()
        if (!force && RunLog.version == lastRunVersion && Usage.version == lastUsageVersion &&
            rangeDays == lastRange && day == lastDay
        ) return
        lastRunVersion = RunLog.version
        lastUsageVersion = Usage.version
        lastRange = rangeDays
        lastDay = day
        val pal = kit.pal

        val snap = Usage.snapshot(rangeDays)
        val todayUse = snap[snap.size - 1]

        // ---- API usage today ----
        // Every connected Simkl account has its own daily allowance: the bar compares all Simkl requests with their sum.
        val accounts = SimklAccounts.all()
        val counted = accounts.filter { it.connected }.ifEmpty { accounts }
        val quota = if (counted.isEmpty()) Simkl.dailyQuota("") else counted.sumOf { Simkl.dailyQuota(it.plan) }
        val used = todayUse.simkl
        val frac = if (quota > 0) used * 100 / quota else 0
        simklBig.text = "$used / $quota"
        simklBar.progress = minOf(100, frac)
        tint(simklBar, if (frac >= 90) pal.err else if (frac >= 70) pal.warn else pal.ok)
        val planText = if (counted.size > 1) {
            counted.size.toString() + " accounts'"
        } else {
            (if (counted.isEmpty() || counted[0].plan.isEmpty()) "free" else counted[0].plan) + " plan's"
        }
        var leftSum = 0
        var leftKnown = 0
        for (a in counted) {
            if (a.requestsLeftDay == day && a.requestsLeft >= 0) {
                leftSum += a.requestsLeft
                leftKnown++
            }
        }
        val reported = if (leftKnown > 0) " Simkl itself reports $leftSum left" + (if (counted.size > 1) " (all accounts)." else ".") else ""
        simklSub.text = "$frac% of the $planText daily allowance used. Resets at midnight US Eastern.$reported" +
            (if (todayUse.failed > 0) " ${todayUse.failed} request(s) failed today." else "")
        traktBig.text = todayUse.trakt.toString() + " reads"
        traktSub.text = "Trakt allows about 1000 reads per 5 minutes; a full history read is roughly 15. " +
            "All of them are read-only."

        // ---- chart ----
        chartTitle.text = "REQUESTS PER DAY (LAST $rangeDays DAYS)"
        chart.setData(snap)

        // ---- totals for the period ----
        val runs = RunLog.load()
        val since = System.currentTimeMillis() - rangeDays * 86400000L
        val inRange = runs.filter { it.at >= since }
        var syncs = 0
        var failed = 0
        var movies = 0
        var episodes = 0
        for (r in inRange) {
            if (r.kind == "sync" || r.kind == "repair") {
                syncs++
                if (!r.ok && !r.stopped) failed++
                movies += r.movies
                episodes += r.episodes
            }
        }
        var traktTotal = 0
        var simklTotal = 0
        for (d in snap) {
            traktTotal += d.trakt
            simklTotal += d.simkl
        }
        val okRate = if (syncs == 0) "-" else ((syncs - failed) * 100 / syncs).toString() + "%"
        totalsBox.removeAllViews()
        totalsBox.addView(tileRow(tile(movies.toString(), "Movies added"), tile(episodes.toString(), "Episodes added"), tile(syncs.toString(), "Syncs")))
        totalsBox.addView(tileRow(tile(okRate, "Succeeded"), tile(traktTotal.toString(), "Trakt reads"), tile(simklTotal.toString(), "Simkl requests")), kit.lp(8, 0))

        // ---- library health ----
        healthBox.removeAllViews()
        val gapTotal = SimklAccounts.gapTotal()
        val unmatchedTitles = SimklAccounts.unmatchedTitlesTotal()
        if (accounts.size > 1) {
            // One block per account: the same plays are remembered once for each account.
            for (a in accounts) {
                healthRow(a.describe(), a.syncedCount.toString() + " plays", pal.fg)
                healthRow("   last sync", if (a.lastSync.isEmpty()) "never" else a.lastSync, if (a.lastMessage.startsWith("Failed")) pal.err else pal.muted)
            }
        } else {
            healthRow("Plays remembered", SimklAccounts.syncedTotal().toString(), pal.fg)
        }
        healthRow("Unmatched titles", unmatchedTitles.toString(), if (unmatchedTitles > 0L) pal.warn else pal.ok)
        healthRow("Gaps found by Verify", gapTotal.toString(), if (gapTotal > 0L) pal.warn else pal.ok)
        val last = Store.lastSync
        healthRow("Last sync", if (last.isEmpty()) "never" else last, pal.fg)
        healthRow("Auto-sync", if (Store.autoSync) (if (Store.autoWifiOnly) "on, Wi-Fi only" else "on") else "off", if (Store.autoSync) pal.ok else pal.muted)
        val deep = Store.deepCheckDays
        // The next deep check is the earliest one due among the accounts that already did a full read.
        var lastFull = 0L
        for (a in accounts) {
            if (a.lastFullRead != 0L && (lastFull == 0L || a.lastFullRead < lastFull)) lastFull = a.lastFullRead
        }
        val deepText = if (lastFull == 0L) {
            "not yet"
        } else if (deep == 0) {
            "only on request"
        } else {
            val left = ((lastFull + deep * Cooldown.DAY - nowSec()) / Cooldown.DAY).toInt()
            if (left <= 0) "due at the next sync" else "in $left day(s)"
        }
        healthRow("Next deep check", deepText, pal.fg)

        // ---- history ----
        historyTitle.text = "RUN HISTORY (" + runs.size + ")"
        historyBox.removeAllViews()
        if (runs.isEmpty()) {
            historyBox.addView(kit.text("No runs yet. Every sync, preview, verify and repair is listed here.", 13f, pal.muted, false))
        } else {
            val shown = runs.take(30)
            for (i in shown.indices) {
                if (i > 0) kit.addDivider(historyBox, 10, 10)
                historyBox.addView(historyRow(shown[i]))
            }
            if (runs.size > shown.size) {
                historyBox.addView(kit.text("Showing the latest ${shown.size}. Export CSV has all ${runs.size}.", 12f, pal.muted, false), kit.lp(12, 0))
            }
        }
    }

    private fun healthRow(name: String, value: String, color: Int) {
        val row = kit.horizontal()
        row.setPadding(0, kit.dp(5), 0, kit.dp(5))
        row.addView(kit.text(name, 14f, kit.pal.muted, false), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(kit.text(value, 14f, color, true))
        healthBox.addView(row)
    }

    private fun kindName(r: RunRecord): String = when (r.kind) {
        "verify" -> "Verify"
        "repair" -> "Repair"
        "preview" -> "Preview"
        "letterboxd" -> "Letterboxd file"
        "cloudbackup" -> "Cloud backup"
        else -> if (r.source == "Auto-sync") "Auto-sync" else "Sync"
    }

    private fun resultText(r: RunRecord): String {
        if (!r.ok && r.stopped) return "Stopped"
        if (!r.ok) return "Failed"
        return when (r.kind) {
            "verify", "preview", "letterboxd", "cloudbackup" -> r.message
            else -> if (r.movies + r.episodes == 0) "Nothing new" else "+" + r.movies + " movies, +" + r.episodes + " eps"
        }
    }

    private fun historyRow(r: RunRecord): View {
        val pal = kit.pal
        val color = if (r.ok) pal.ok else if (r.stopped) pal.warn else pal.err
        val row = kit.horizontal()
        row.gravity = Gravity.CENTER_VERTICAL
        row.setOnClickListener { showRun(r) }
        val dot = kit.text("\u25CF", 14f, color, true)
        dot.setPadding(0, 0, kit.dp(10), 0)
        row.addView(dot)
        val left = kit.vertical()
        left.addView(kit.text(kindName(r), 14f, pal.fg, true))
        left.addView(
            kit.text(
                timeFmt.format(Date(r.at)) + "  \u00B7  T " + r.traktReads + " \u00B7 S " + r.simklWrites + "  \u00B7  " + r.seconds + " s",
                12f, pal.muted, false
            )
        )
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val right = kit.text(resultText(r), 13f, if (r.ok) pal.fg else color, true)
        right.gravity = Gravity.END
        right.maxWidth = kit.dp(150)
        row.addView(right)
        return row
    }

    private fun showRun(r: RunRecord) {
        val sb = StringBuilder()
        sb.append(kindName(r)).append(" - ").append(timeFmt.format(Date(r.at))).append("\n")
        sb.append(if (r.ok) "Finished" else if (r.stopped) "Stopped" else "Failed").append(" in ").append(r.seconds).append(" s\n\n")
        sb.append(r.message).append("\n\n")
        if (r.kind == "sync" || r.kind == "repair") {
            sb.append("Added: ").append(r.movies).append(" movies, ").append(r.episodes).append(" episodes\n")
            sb.append("Plays read from Trakt: ").append(r.read).append("\n")
            sb.append("Plays sent to Simkl: ").append(r.toSend).append("\n")
            sb.append("Titles Simkl could not match: ").append(r.unmatched).append("\n")
            if (r.rescued > 0) sb.append("Matched after a retry form: ").append(r.rescued).append("\n")
        }
        if (r.kind == "cloudbackup") sb.append("Files saved to Google Drive: ").append(r.read).append("\n")
        sb.append("Trakt reads: ").append(r.traktReads).append("\n")
        if (r.kind != "cloudbackup") sb.append("Simkl requests: ").append(r.simklWrites).append("\n")
        if (r.mode.isNotEmpty()) sb.append("Mode: ").append(r.mode).append("\n")
        AlertDialog.Builder(kit.ctx)
            .setTitle("Run details")
            .setMessage(sb.toString().trim())
            .setPositiveButton("Close", null)
            .show()
    }
}
