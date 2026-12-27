package com.orewa.traktsimklsync.ui

import com.orewa.traktsimklsync.core.engine.ReviewEpisode
import com.orewa.traktsimklsync.net.auth.Auth
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.CheckBox
import android.widget.LinearLayout
import com.orewa.traktsimklsync.background.job.Maintenance
import com.orewa.traktsimklsync.core.engine.Filter
import com.orewa.traktsimklsync.core.engine.Ledger
import com.orewa.traktsimklsync.core.engine.RemovalPlan
import com.orewa.traktsimklsync.core.engine.RemoveRun
import com.orewa.traktsimklsync.core.engine.Reports
import com.orewa.traktsimklsync.core.engine.ReviewRow
import com.orewa.traktsimklsync.core.engine.SyncEngine
import com.orewa.traktsimklsync.core.model.Play
import com.orewa.traktsimklsync.core.retry.Salvage
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.data.store.TitleRules
import com.orewa.traktsimklsync.net.GitHub
import com.orewa.traktsimklsync.net.trakt.Trakt
import com.orewa.traktsimklsync.ui.kit.UiKit
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The dialogs behind review, undo, removals, search, stats, calendar, filters and the update check. */
class Features(private val act: MainActivity, private val kit: UiKit) {

    fun open(id: String) {
        when {
            id == "review" -> review()
            id == "fixGaps" -> fixGaps()
            id == "oneTap" -> oneTap()
            id == "undo" -> undo()
            id == "removals" -> removals()
            id == "release" -> release()
            id == "dropped" -> dropped()
            id == "search" -> search()
            id == "stats" -> stats()
            id == "upcoming" -> upcoming()
            id == "backupNow" -> inBackground("Backup") { Maintenance.autoBackup(act.applicationContext, true) }
            id == "update" -> update()
            id.startsWith("filters:") -> filters(id.substringAfter(':'))
        }
    }

    private fun show(title: String, text: String) {
        AlertDialog.Builder(act).setTitle(title).setMessage(text).setPositiveButton("Close", null).show()
    }

    private fun inBackground(title: String, task: () -> String) {
        kit.toast("Working...")
        Thread {
            val text = try {
                task()
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            act.runOnUiThread { if (!act.isFinishing && !act.isDestroyed) show(title, text) }
        }.start()
    }

    /** A list with everything ticked; [done] gets the ticked positions. */
    private fun checklist(
        title: String, rows: List<String>, ok: String, start: BooleanArray? = null, done: (BooleanArray) -> Unit
    ) {
        val ticked = start ?: BooleanArray(rows.size) { true }
        AlertDialog.Builder(act).setTitle(title)
            .setMultiChoiceItems(rows.toTypedArray<CharSequence>(), ticked) { _, i, on -> ticked[i] = on }
            .setPositiveButton(ok) { _, _ -> done(ticked) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun count(n: Int, movie: Boolean) = if (movie) "movie" else if (n == 1) "1 episode" else "$n episodes"

    private fun review() {
        if (act.busy()) return
        act.saveKeysFromForm()
        kit.toast("Reading Trakt. The list opens when it is ready.")
        SyncEngine.start(true, "Preview") { r ->
            act.runOnUiThread {
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                if (!r.ok) show("Review", r.message) else pickTitles(SyncEngine.review)
            }
        }
    }

    /** Tap a movie to toggle it, or a show to choose its episodes. [off] holds the unticked play ids. */
    private fun pickTitles(rows: List<ReviewRow>, off: HashSet<Long> = HashSet(), at: Int = 0) {
        if (rows.isEmpty()) {
            show("Review", "Nothing new to send.")
            return
        }
        fun isOff(e: ReviewEpisode) = e.ids.all { it in off }
        val labels = rows.map { row ->
            val on = row.episodes.count { !isOff(it) }
            val mark = if (on == 0) "☐" else if (on == row.episodes.size) "☑" else "◪"
            val extra = if (row.isMovie) "movie" else "$on of ${row.episodes.size} episodes"
            "$mark  ${row.label} - $extra"
        }
        val dialog = AlertDialog.Builder(act).setTitle("Tap a title to change it")
            .setItems(labels.toTypedArray<CharSequence>()) { _, i ->
                val row = rows[i]
                if (row.episodes.size == 1) {
                    val ids = row.episodes[0].ids
                    if (isOff(row.episodes[0])) off.removeAll(ids.toSet()) else off.addAll(ids)
                    pickTitles(rows, off, i)
                } else {
                    val start = BooleanArray(row.episodes.size) { !isOff(row.episodes[it]) }
                    checklist(row.label, row.episodes.map { it.name }, "Done", start) { t ->
                        row.episodes.forEachIndexed { k, e -> if (t[k]) off.removeAll(e.ids.toSet()) else off.addAll(e.ids) }
                        pickTitles(rows, off, i)
                    }
                }
            }
            .setPositiveButton("Continue") { _, _ -> sendReviewed(rows, off) }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.show()
        dialog.listView?.setSelection(at)
    }

    private fun sendReviewed(rows: List<ReviewRow>, off: Set<Long>) {
        if (act.busy()) return
        if (off.isEmpty()) {
            act.startSync(false)
            return
        }
        val note = if (Store.autoSync) " Auto-sync is on, so 'Not now' only lasts until its next run." else ""
        AlertDialog.Builder(act).setTitle("Some items are unticked")
            .setMessage(
                "Skip them this time, or never send them? 'Never' puts whole titles on the ignored list; single " +
                    "episodes are held back until 'Send undone again'.$note"
            )
            .setPositiveButton("Not now") { _, _ ->
                if (!act.busy()) {
                    SyncEngine.skipIds = off.toSet()
                    act.startSync(false)
                }
            }
            .setNegativeButton("Never") { _, _ ->
                if (!act.busy()) {
                    val held = ArrayList<Long>()
                    for (row in rows) {
                        val gone = row.episodes.flatMap { it.ids }.filter { it in off }
                        if (gone.size == row.episodes.sumOf { it.ids.size }) TitleRules.ignore(row.key, row.label)
                        else held.addAll(gone)
                    }
                    if (held.isNotEmpty()) RemoveRun.holdBack(held)
                    act.startSync(false)
                }
            }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun fixGaps() {
        if (act.busy()) return
        val names = LinkedHashMap<String, String>()
        for (a in SimklAccounts.all()) {
            val known = a.files.loadGapNames()
            for (key in a.files.loadGapKeys()) names[key] = known[key] ?: key
        }
        if (names.isEmpty()) {
            show("Fix gaps", "Run Verify first.")
            return
        }
        val keys = names.keys.toList()
        checklist("Re-send which titles?", keys.map { names.getValue(it) }, "Fix") { t ->
            val chosen = keys.filterIndexed { i, _ -> t[i] }
            if (chosen.isNotEmpty() && !act.busy()) {
                SyncEngine.repairOnly = if (chosen.size == keys.size) emptySet() else chosen.toSet()
                act.runRepair()
            }
        }
    }

    private fun oneTap() {
        if (act.busy()) return
        act.saveKeysFromForm()
        if (Store.traktClientId.isEmpty()) {
            show("One-tap sign-in", "Save your Trakt Client ID first.")
            return
        }
        AlertDialog.Builder(act).setTitle("One-tap sign-in")
            .setMessage(
                "Once only: add ${Auth.REDIRECT} to the Redirect URIs of your app at developer.trakt.tv/apps. " +
                    "Trakt warns about this kind of address; it is fine for your own app. If it fails, use Connect."
            )
            .setPositiveButton("Sign in") { _, _ ->
                try {
                    act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Auth.browserSignInUrl())))
                } catch (e: Exception) {
                    kit.toast("No browser found.")
                }
            }
            .setNeutralButton("Copy address") { _, _ -> act.onCopyCode(Auth.REDIRECT) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun undo() {
        if (act.busy()) return
        val plans = SimklAccounts.usable().mapNotNull { a ->
            val plays = Ledger.lastRun(a.files.loadLedger().values)
            if (plays.isEmpty()) null else RemovalPlan(a.id, a.label, plays)
        }
        if (plans.isEmpty()) show("Undo last sync", "There is no sync to undo. Only syncs made with this version or later are recorded.")
        else chooseRemoval(plans, true)
    }

    private fun removals() {
        if (act.busy()) return
        kit.toast("Comparing your full Trakt history...")
        SyncEngine.startScan { r ->
            act.runOnUiThread {
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                val plans = SyncEngine.pendingRemovals
                if (!r.ok || plans.isEmpty()) show("Deleted on Trakt", r.message) else chooseRemoval(plans, false)
            }
        }
    }

    private fun chooseRemoval(plans: List<RemovalPlan>, undo: Boolean) {
        class Row(val plan: RemovalPlan, val plays: List<Play>)

        val rows = plans.flatMap { p -> p.plays.groupBy { it.key }.values.map { Row(p, it) } }
        val labels = rows.map {
            val who = if (plans.size > 1) "[${it.plan.label}] " else ""
            "$who${it.plays[0].label} - ${count(it.plays.size, it.plays[0].isMovie)}"
        }
        checklist(if (undo) "Undo last sync" else "Deleted on Trakt: remove from Simkl?", labels, "Continue") { t ->
            val chosen = rows.filterIndexed { i, _ -> t[i] }
            if (chosen.isEmpty()) return@checklist
            val out = chosen.groupBy { it.plan }.map { (p, l) -> RemovalPlan(p.accountId, p.label, l.flatMap { it.plays }) }
            var m = "Movies are removed from your Simkl library completely, including their rating. " +
                "Episodes are only un-marked; the show stays."
            if (undo) m += " If something was already on Simkl before that sync, this removes it too."
            AlertDialog.Builder(act).setTitle("Remove ${out.sumOf { it.plays.size }} item(s) from Simkl?").setMessage(m)
                .setPositiveButton("Remove") { _, _ -> if (!act.busy()) SyncEngine.startRemove(out, undo) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun release() {
        if (act.busy()) return
        val n = RemoveRun.releaseUndone()
        kit.toast(if (n == 0) "There are no undone items." else "$n item(s) will be sent again at the next sync.")
    }

    private fun dropped() {
        if (act.busy()) return
        AlertDialog.Builder(act).setTitle("Send dropped shows?")
            .setMessage("Shows you dropped on Trakt are moved to Dropped on Simkl, on every connected account.")
            .setPositiveButton("Send") { _, _ ->
                if (!act.busy() && SyncEngine.startLibrary("dropped")) act.selectTab(TAB_LOG)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun search() {
        val box = kit.edit("Part of a title", false, android.view.View.generateViewId())
        AlertDialog.Builder(act).setTitle("Was this synced?").setView(box)
            .setPositiveButton("Search") { _, _ ->
                val q = box.text.toString().trim()
                if (q.isNotEmpty()) inBackground("Results for \"$q\"") { find(q) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun find(q: String): String {
        val sb = StringBuilder()
        val accounts = SimklAccounts.all()
        for (a in accounts) {
            val lines = ArrayList<String>()
            val hits = a.files.loadLedger().values.map { it.play }.filter { it.title?.contains(q, true) == true }
            for (plays in hits.groupBy { it.key }.values) {
                val first = plays[0]
                lines.add(
                    if (first.isMovie) {
                        "✓ ${first.label} - sent, watched ${plays.minOf { it.watchedAt }.take(10)}"
                    } else {
                        "✓ ${first.label} - " + Salvage.rangesText(plays.map { "${it.season}:${it.number}" }.toSet())
                    }
                )
            }
            for ((title, n) in a.files.loadUnmatchedTitles()) {
                if (title.contains(q, true)) lines.add("✗ $title - Simkl could not match $n play(s)")
            }
            if (lines.isEmpty()) continue
            if (accounts.size > 1) sb.append(a.label).append('\n')
            sb.append(lines.joinToString("\n")).append("\n\n")
        }
        for ((_, label) in TitleRules.ignoredList()) {
            if (label.contains(q, true)) sb.append("– $label is on your ignored list\n")
        }
        if (sb.isEmpty()) {
            sb.append("No record of it being sent. The record grows with each sync; 'Deleted on Trakt' in Tools fills it from your whole history.")
        }
        return sb.toString().trim()
    }

    private fun stats() {
        val now = Calendar.getInstance().get(Calendar.YEAR)
        val years = (now downTo now - 9).toList()
        AlertDialog.Builder(act).setTitle("Watch stats for")
            .setItems(years.map { it.toString() }.toTypedArray<CharSequence>()) { _, i ->
                val y = years[i]
                inBackground("$y on Trakt") {
                    // A day either side, because the year is counted in this phone's time zone.
                    val read = Trakt.history("${y - 1}-12-31T00:00:00Z", {}, true, "${y + 1}-01-02T00:00:00Z")
                    Reports.year(read.plays, y, TimeZone.getDefault())
                }
            }
            .show()
    }

    private fun upcoming() {
        inBackground("Next 14 days") {
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            Reports.calendar(Trakt.calendar(today, 14), TimeZone.getDefault())
        }
    }

    private fun filters(accountId: String) {
        if (act.busy()) return
        val acc = SimklAccounts.get(accountId) ?: return
        val f = acc.filter
        val col = kit.vertical()
        val pad = kit.dp(20)
        col.setPadding(pad, kit.dp(8), pad, 0)
        fun box(label: String, on: Boolean): CheckBox {
            val c = CheckBox(act)
            c.text = label
            c.isChecked = on
            col.addView(c, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            return c
        }
        val movies = box("Movies", f.movies)
        val shows = box("Shows", f.shows)
        val anime = box("Anime (series and films)", f.anime)
        val from = kit.edit("Watched from (yyyy-mm-dd), blank = any", false, android.view.View.generateViewId())
        val to = kit.edit("Watched until (yyyy-mm-dd), blank = any", false, android.view.View.generateViewId())
        from.setText(f.from)
        to.setText(f.to)
        col.addView(from, kit.lp(8, 0))
        col.addView(to, kit.lp(8, 0))
        AlertDialog.Builder(act).setTitle("Filters for ${acc.label}").setView(col)
            .setPositiveButton("Save") { _, _ ->
                val a = from.text.toString().trim()
                val b = to.text.toString().trim()
                val date = Regex("^(\\d{4}-\\d{2}-\\d{2})?$")
                if (!date.matches(a) || !date.matches(b)) {
                    kit.toast("Not saved: write dates as yyyy-mm-dd.")
                } else if (!act.busy()) {
                    acc.filter = Filter(movies.isChecked, shows.isChecked, anime.isChecked, a, b)
                    // Read everything again, so plays the old filter left out are picked up.
                    acc.resetCursor()
                    kit.toast("Saved. Tap Sync once to apply; auto-sync waits for that.")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun update() {
        kit.toast("Checking GitHub...")
        Thread {
            val r = try {
                GitHub.latest()
            } catch (e: Exception) {
                null
            }
            act.runOnUiThread {
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                val mine = Maintenance.currentBuild(act)
                if (r == null) {
                    show("Update", "Could not reach GitHub.")
                } else if (r.build <= mine) {
                    show("Update", "You have the newest build ($mine).")
                } else {
                    AlertDialog.Builder(act).setTitle("Build ${r.build} is available")
                        .setMessage("You have build $mine. Save a backup first: if Android refuses to install over this one, you have to uninstall, which erases the app's data.")
                        .setPositiveButton("Open GitHub") { _, _ ->
                            try {
                                act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.url)))
                            } catch (e: Exception) {
                                kit.toast("No browser found.")
                            }
                        }
                        .setNegativeButton("Later", null)
                        .show()
                }
            }
        }.start()
    }
}
