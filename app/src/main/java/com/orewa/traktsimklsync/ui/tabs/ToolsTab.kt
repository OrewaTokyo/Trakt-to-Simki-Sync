package com.orewa.traktsimklsync.ui.tabs

import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.orewa.traktsimklsync.core.cloudbackup.BackupPlan
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.export.CloudBackupExport
import com.orewa.traktsimklsync.data.export.LetterboxdExport
import com.orewa.traktsimklsync.data.store.TitleRules
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.report.doctor.Check
import com.orewa.traktsimklsync.ui.Actions
import com.orewa.traktsimklsync.ui.kit.Kind
import com.orewa.traktsimklsync.ui.kit.UiKit

/** Health checks, Verify / Fix gaps, unmatched titles, sync memory, backup and diagnostics. */
class ToolsTab(private val kit: UiKit, private val act: Actions) {
    val view: ScrollView

    private val doctorBtn: Button
    private val doctorBox: LinearLayout
    private val verifyBtn: Button
    private val lastVerifyBtn: Button
    private val fixGapsBtn: Button
    private val unmatchedBtn: Button
    private val retryBtn: Button
    private val recheckBtn: Button
    private val resetBtn: Button
    private val backupBtn: Button
    private val restoreBtn: Button
    private val letterboxdBtn: Button
    private val letterboxdSaveBtn: Button
    private val letterboxdInfo: TextView
    private var letterboxdInfoText = "-"
    private val cloudBtn: Button
    private val ratingsBtn: Button
    private val watchlistBtn: Button
    private val cloudSaveBtn: Button
    private val cloudInfo: TextView
    private var cloudInfoText = "-"

    init {
        val (sv, body) = kit.page()
        view = sv
        body.addView(kit.pageTitle("Tools"))

        body.addView(kit.sectionLabel("Health"))
        val doctor = kit.card()
        doctor.addView(kit.cardTitle("Doctor"))
        doctor.addView(
            kit.cardText("Checks your logins, keys, permissions, battery limits and the daily job, and offers a one-tap fix for each problem. Uses 2 small requests.")
        )
        doctorBtn = kit.btn("Run checks", Kind.PRIMARY) { act.runDoctor() }
        doctor.addView(doctorBtn)
        doctorBox = kit.vertical()
        doctor.addView(doctorBox, kit.lp(8, 0))
        body.addView(doctor, kit.lp(0, 12))

        fun group(title: String, hint: String, vararg buttons: Pair<String, String>) {
            val card = kit.card()
            card.addView(kit.cardTitle(title))
            card.addView(kit.cardText(hint))
            for (pair in buttons.toList().chunked(2)) {
                val views = pair.map { (label, id) -> kit.btn(label, Kind.TONAL) { act.feature(id) } }
                card.addView(kit.rowOf(*views.toTypedArray()), kit.lp(8, 0))
            }
            body.addView(card, kit.lp(0, 12))
        }
        body.addView(kit.sectionLabel("Sync tools"))
        group(
            "Control what is on Simkl",
            "Choose titles before sending, take back the last sync, or remove what you deleted on Trakt.",
            "Review and send" to "review", "Undo last sync" to "undo",
            "Deleted on Trakt" to "removals", "Send undone again" to "release",
            "Send dropped shows" to "dropped"
        )
        group(
            "Your watching",
            "Look up a title, see a year in numbers, or what airs next. Trakt is only read.",
            "Was it synced?" to "search", "Year stats" to "stats", "Upcoming episodes" to "upcoming"
        )

        body.addView(kit.sectionLabel("Check"))
        val verify = kit.card()
        verify.addView(kit.cardTitle("Verify"))
        verify.addView(kit.cardText("Compares what Trakt says you watched with what Simkl has, and lists the gaps. About a few dozen Simkl requests for each account. Changes nothing."))
        verifyBtn = kit.btn("Run verify", Kind.PRIMARY) { act.onVerify() }
        lastVerifyBtn = kit.btn("Last result", Kind.TONAL) { act.showVerify() }
        verify.addView(kit.rowOf(verifyBtn, lastVerifyBtn))
        fixGapsBtn = kit.btn("Fix gaps", Kind.TONAL) { act.onFixGaps() }
        verify.addView(fixGapsBtn, kit.lp(8, 0))
        body.addView(verify, kit.lp(0, 12))

        body.addView(kit.sectionLabel("Titles"))
        val unmatched = kit.card()
        unmatched.addView(kit.cardTitle("Unmatched titles"))
        unmatched.addView(
            kit.cardText("Titles Simkl could not match. Each one waits a few days (3, then 7, then 14) before the next try, so it does not use up your daily requests.")
        )
        unmatchedBtn = kit.btn("View list", Kind.TONAL) { act.showUnmatched() }
        retryBtn = kit.btn("Retry them now", Kind.TONAL) { act.onRetryUnmatched() }
        unmatched.addView(kit.rowOf(unmatchedBtn, retryBtn))
        body.addView(unmatched, kit.lp(0, 12))

        body.addView(kit.sectionLabel("Export"))
        val lb = kit.card()
        lb.addView(kit.cardTitle("Letterboxd import file"))
        lb.addView(
            kit.cardText(
                "Makes a CSV from your Trakt history that you upload at letterboxd.com/import: every film you watched, with the day you watched it " +
                    "(in this phone's time zone) and a rewatch flag. Letterboxd only keeps the date, not the time of day, and only has films, so " +
                    "episodes are left out. Reads Trakt only; nothing is changed on Trakt, Simkl or Letterboxd."
            )
        )
        letterboxdInfo = kit.text("", 13f, kit.pal.muted, false)
        letterboxdInfo.setPadding(0, 0, 0, kit.dp(8))
        lb.addView(letterboxdInfo)
        letterboxdBtn = kit.btn("Create file", Kind.PRIMARY) { act.createLetterboxd() }
        letterboxdSaveBtn = kit.btn("Save file", Kind.TONAL) { act.saveLetterboxd() }
        lb.addView(kit.rowOf(letterboxdBtn, letterboxdSaveBtn))
        body.addView(lb, kit.lp(0, 12))

        body.addView(kit.sectionLabel("Ratings and watchlist"))
        val lib = kit.card()
        lib.addView(kit.cardTitle("Send ratings and watchlist to Simkl"))
        lib.addView(
            kit.cardText(
                "Sends your Trakt ratings (1-10) and your watchlist (as Plan to watch) to every Simkl account. Only what is new or changed is sent, " +
                    "and Trakt is only read. You can also do it after every sync (Settings > Sync options)."
            )
        )
        ratingsBtn = kit.btn("Send ratings", Kind.TONAL) { act.onSyncLibrary("ratings") }
        watchlistBtn = kit.btn("Send watchlist", Kind.TONAL) { act.onSyncLibrary("watchlist") }
        lib.addView(kit.rowOf(ratingsBtn, watchlistBtn))
        body.addView(lib, kit.lp(0, 12))

        body.addView(kit.sectionLabel("Anime backup"))
        val cb = kit.card()
        cb.addView(kit.cardTitle("Back up AniList, MyAnimeList and Trakt"))
        cb.addView(
            kit.cardText(
                "Makes one .zip file with your lists as JSON files (AniList, MyAnimeList, Trakt). When it is ready, tap Save and pick where it goes: " +
                    "choose Google Drive in the file picker to keep it there, no Google keys needed. Every service is only read; nothing is changed on it. " +
                    "Choose what to include under Settings > Anime backup."
            )
        )
        cloudInfo = kit.text("", 13f, kit.pal.muted, false)
        cloudInfo.setPadding(0, 0, 0, kit.dp(8))
        cb.addView(cloudInfo)
        cloudBtn = kit.btn("Back up now", Kind.PRIMARY) { act.onCloudBackup() }
        cloudSaveBtn = kit.btn("Save backup", Kind.TONAL) { act.saveCloudBackup() }
        cb.addView(kit.rowOf(cloudBtn, cloudSaveBtn))
        body.addView(cb, kit.lp(0, 12))

        body.addView(kit.sectionLabel("Memory"))
        val memory = kit.card()
        memory.addView(kit.cardTitle("Sync memory"))
        memory.addView(kit.cardText("The app remembers what it sent to each Simkl account and how far it read, so later syncs only read what is new. These buttons apply to every Simkl account."))
        recheckBtn = kit.btn("Re-read full history", Kind.TONAL) { act.onRecheck() }
        resetBtn = kit.btn("Forget all", Kind.DANGER) { act.onReset() }
        memory.addView(kit.rowOf(recheckBtn, resetBtn))
        kit.addDivider(memory, 16, 16)
        memory.addView(kit.cardTitle("Backup"))
        memory.addView(kit.cardText("Save the memory to a file before reinstalling. It holds no logins or secrets, but it does include your Client IDs."))
        backupBtn = kit.btn("Save backup", Kind.TONAL) { act.pickBackup() }
        restoreBtn = kit.btn("Restore backup", Kind.TONAL) { act.pickRestore() }
        memory.addView(kit.rowOf(backupBtn, restoreBtn))
        memory.addView(
            kit.rowOf(
                kit.btn("Save settings", Kind.TONAL) { act.pickSettingsExport() },
                kit.btn("Load settings", Kind.TONAL) { act.pickSettingsImport() }
            ),
            kit.lp(8, 0)
        )
        body.addView(memory, kit.lp(0, 12))

        body.addView(kit.sectionLabel("Support"))
        val diag = kit.card()
        diag.addView(kit.cardTitle("Diagnostics"))
        diag.addView(
            kit.cardText(
                "An event log with every request's timing, a performance table, crashes, and why Android closed the app. " +
                    "After a few days, save the file and send it for analysis. No logins, keys or webhook are in it; titles Simkl could not match are."
            )
        )
        diag.addView(
            kit.rowOf(
                kit.btn("Save file", Kind.PRIMARY) { act.pickDiag() },
                kit.btn("Share summary", Kind.TONAL) { act.shareDiagSummary() }
            )
        )
        body.addView(diag, kit.lp(0, 0))
    }

    fun render(running: Boolean, ready: Boolean, traktOn: Boolean) {
        kit.enable(doctorBtn, !running)
        val gaps = SimklAccounts.gapTotal()
        fixGapsBtn.text = if (gaps > 0L) "Fix gaps (" + gaps + ")" else "Fix gaps"
        kit.enable(fixGapsBtn, !running && ready && gaps > 0L)
        kit.enable(verifyBtn, !running && ready)
        kit.enable(lastVerifyBtn, SimklAccounts.anyVerify())
        kit.enable(ratingsBtn, !running && ready)
        kit.enable(watchlistBtn, !running && ready)
        kit.enable(unmatchedBtn, SimklAccounts.unmatchedTitlesTotal() > 0L || TitleRules.matchList().isNotEmpty() || TitleRules.ignoredList().isNotEmpty())
        kit.enable(retryBtn, !running && SimklAccounts.unmatchedPlaysTotal() > 0L)
        kit.enable(recheckBtn, !running)
        kit.enable(resetBtn, !running)
        kit.enable(backupBtn, !running)
        kit.enable(restoreBtn, !running)
        kit.enable(letterboxdBtn, !running && traktOn)
        kit.enable(letterboxdSaveBtn, !running && LetterboxdExport.exists())
        val why = BackupPlan.problem()
        kit.enable(cloudBtn, !running)
        kit.enable(cloudSaveBtn, !running && CloudBackupExport.exists())
        val cloud = if (why != null) {
            why
        } else {
            val ready = if (CloudBackupExport.exists()) {
                "Ready to save: " + CloudBackupExport.summary().split("\n")[0] + "\n"
            } else {
                ""
            }
            val last = if (Store.lastBackupMessage.isEmpty()) "No backup made yet." else Store.lastBackupMessage
            "Will back up: " + BackupPlan.services().joinToString(", ") + ".\n" + ready + "Last run: " + last
        }
        if (cloud != cloudInfoText) {
            cloudInfoText = cloud
            cloudInfo.text = cloud
        }
        val info = if (LetterboxdExport.exists()) "Ready to save: " + LetterboxdExport.summary().split("\n")[0] else "No file made yet."
        if (info != letterboxdInfoText) {
            letterboxdInfoText = info
            letterboxdInfo.text = info
        }
    }

    fun setDoctorEnabled(on: Boolean) = kit.enable(doctorBtn, on)

    fun showChecking() {
        doctorBox.removeAllViews()
        doctorBox.addView(kit.text("Checking...", 13f, kit.pal.muted, false), kit.lp(8, 0))
        kit.enable(doctorBtn, false)
    }

    fun showChecks(list: List<Check>) {
        val pal = kit.pal
        doctorBox.removeAllViews()
        var first = true
        for (c in list) {
            val color = if (c.level == Check.OK) {
                pal.ok
            } else if (c.level == Check.WARN) {
                pal.warn
            } else if (c.level == Check.BAD) {
                pal.err
            } else {
                pal.muted
            }
            val row = kit.horizontal()
            val dot = kit.text("\u25CF", 14f, color, true)
            dot.setPadding(0, kit.dp(2), kit.dp(10), 0)
            row.addView(dot)
            val col = kit.vertical()
            col.addView(kit.text(c.title, 14f, pal.fg, true))
            col.addView(kit.text(c.detail, 13f, pal.muted, false))
            val fix = c.fix
            if (fix != null) {
                val label = if (c.fixLabel.isEmpty()) "Fix" else c.fixLabel
                val b = kit.btn(label, Kind.TONAL) { fix() }
                val bp = kit.wrap()
                bp.topMargin = kit.dp(6)
                col.addView(b, bp)
            }
            row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            doctorBox.addView(row, kit.lp(if (first) 8 else 14, 0))
            first = false
        }
    }
}
