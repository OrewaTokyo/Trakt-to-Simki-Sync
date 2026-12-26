package com.orewa.traktsimklsync.ui.tabs

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.ui.Actions
import com.orewa.traktsimklsync.ui.TAB_SETTINGS
import com.orewa.traktsimklsync.ui.ViewState
import com.orewa.traktsimklsync.ui.kit.Kind
import com.orewa.traktsimklsync.ui.kit.UiKit

/** The main screen: connection status, the big Sync / Stop buttons, last result and counters. */
class SyncTab(private val kit: UiKit, private val act: Actions) {
    val view: ScrollView

    private val chipTrakt = kit.chip()
    private val chipSimkl = kit.chip()
    private val chipPlan = kit.chip()
    private val heroTitle: TextView
    private val heroSub: TextView
    private val heroStatus: TextView
    private val percent: TextView
    private val bar: ProgressBar
    private val idleRow: LinearLayout
    private val previewBtn: Button
    private val syncBtn: Button
    private val stopBtn: Button
    private val connectBtn: Button
    private val lastCard: LinearLayout
    private val lastTime: TextView
    private val lastMsg: TextView
    private val accountsCard: LinearLayout
    private val accountsBody: LinearLayout
    private var accountsText = "-"
    private val statRememberedBox: LinearLayout
    private val statRemembered = TextView(kit.ctx)
    private val statUnmatched = TextView(kit.ctx)
    private val statAdded = TextView(kit.ctx)

    init {
        val (sv, body) = kit.page()
        view = sv
        val pal = kit.pal
        body.addView(kit.pageTitle("Trakt to Simkl"))
        body.addView(kit.text("Watch history sync. Read-only on Trakt.", 13f, pal.muted, false))

        val chips = kit.horizontal()
        chips.addView(chipTrakt)
        chips.addView(chipSimkl, kit.wrap(8))
        chips.addView(chipPlan, kit.wrap(8))
        body.addView(chips, kit.lp(14, 0))

        val hero = kit.vertical()
        hero.background = kit.rounded(pal.heroBg, 24)
        hero.setPadding(kit.dp(20), kit.dp(20), kit.dp(20), kit.dp(20))
        heroTitle = kit.text("", 24f, pal.fg, true)
        heroSub = kit.text("", 14f, pal.muted, false)
        heroSub.setPadding(0, kit.dp(4), 0, 0)
        heroStatus = kit.text("", 12f, pal.muted, false)
        heroStatus.typeface = Typeface.MONOSPACE
        heroStatus.setPadding(0, kit.dp(10), 0, 0)
        percent = kit.text("", 12f, pal.accent, true)
        hero.addView(heroTitle)
        hero.addView(heroSub)
        bar = ProgressBar(kit.ctx, null, android.R.attr.progressBarStyleHorizontal)
        bar.isIndeterminate = false
        bar.max = 100
        bar.progressTintList = ColorStateList.valueOf(pal.accent)
        hero.addView(bar, kit.lp(14, 0))
        hero.addView(percent)
        hero.addView(heroStatus)

        previewBtn = kit.btn("Preview", Kind.TONAL) { act.startPreview() }
        syncBtn = kit.btn("Sync now", Kind.PRIMARY) { act.confirmSync() }
        idleRow = kit.rowOf(previewBtn, syncBtn)
        hero.addView(idleRow, kit.lp(18, 0))
        stopBtn = kit.btn("Stop", Kind.DANGER) { act.stopSync() }
        hero.addView(stopBtn, kit.lp(18, 0))
        connectBtn = kit.btn("Open Settings", Kind.PRIMARY) { act.selectTab(TAB_SETTINGS) }
        hero.addView(connectBtn, kit.lp(18, 0))
        body.addView(hero, kit.lp(16, 14))

        lastCard = kit.card()
        lastCard.addView(kit.text("LAST SYNC", 11f, pal.muted, true))
        lastTime = kit.text("", 15f, pal.fg, true)
        lastTime.setPadding(0, kit.dp(6), 0, 0)
        lastMsg = kit.text("", 13f, pal.muted, false)
        lastMsg.setPadding(0, kit.dp(2), 0, 0)
        lastCard.addView(lastTime)
        lastCard.addView(lastMsg)
        body.addView(lastCard, kit.lp(0, 14))

        // One line per Simkl account (shown only when there are two or more).
        accountsCard = kit.card()
        accountsCard.addView(kit.text("SIMKL ACCOUNTS", 11f, pal.muted, true))
        accountsBody = kit.vertical()
        accountsCard.addView(accountsBody, kit.lp(6, 0))
        body.addView(accountsCard, kit.lp(0, 14))

        statRememberedBox = kit.stat(statRemembered, "Plays remembered")
        body.addView(
            kit.rowOf(
                statRememberedBox,
                kit.stat(statUnmatched, "Unmatched titles"),
                kit.stat(statAdded, "Added last sync")
            ),
            kit.lp(0, 0)
        )

        body.addView(
            kit.text(
                "A real sync keeps running if you leave the app (a notification shows progress, with a Stop button). " +
                    "If it is interrupted, the next sync carries on where it stopped.",
                12f, pal.muted, false
            ),
            kit.lp(18, 0)
        )
    }

    fun render(s: ViewState) {
        val pal = kit.pal
        val accounts = SimklAccounts.all()
        val many = accounts.size > 1
        kit.setChip(chipTrakt, if (s.traktBroken) "\u25CF Trakt - reconnect" else "\u25CF Trakt", if (s.traktBroken) pal.err else if (s.traktOn) pal.ok else pal.muted)
        val simklLabel = if (s.simklBroken) {
            "\u25CF Simkl - reconnect"
        } else if (many) {
            "\u25CF Simkl " + s.simklConnected + "/" + s.simklTotal
        } else {
            "\u25CF Simkl"
        }
        kit.setChip(chipSimkl, simklLabel, if (s.simklBroken) pal.err else if (s.simklOn) pal.ok else pal.muted)
        val plan = if (accounts.size == 1) accounts[0].plan else ""
        if (s.simklOn && plan.isNotEmpty()) {
            kit.setChip(chipPlan, plan.uppercase(), pal.accent)
            chipPlan.visibility = View.VISIBLE
        } else {
            chipPlan.visibility = View.GONE
        }
        renderAccounts(many)

        val ready = s.ready
        val lastSync = Store.lastSync
        heroTitle.text = if (s.running && s.kind == "cloudbackup") {
            "Making your anime backup..."
        } else if (!ready) {
            if (s.traktBroken || s.simklBroken) "Reconnect needed" else "Connect your accounts"
        } else if (s.running && s.kind == "verify") {
            "Verifying..."
        } else if (s.running && s.kind == "repair") {
            "Repairing..."
        } else if (s.running && s.kind == "letterboxd") {
            "Making Letterboxd file..."
        } else if (s.running && s.kind == "preview") {
            "Previewing..."
        } else if (s.running && s.kind == "scan") {
            "Comparing histories..."
        } else if (s.running && s.kind == "remove") {
            "Removing from Simkl..."
        } else if (s.running) {
            "Syncing..."
        } else if (s.starting) {
            "Starting..."
        } else if (lastSync.isEmpty()) {
            "Ready for your first sync"
        } else {
            "Ready to sync"
        }
        heroSub.text = if (s.running && s.kind == "cloudbackup") {
            if (s.total > 0) "List " + s.done + " of " + s.total else "Working..."
        } else if (!ready) {
            "Open Settings to connect Trakt and Simkl."
        } else if (s.running) {
            if (s.total > 0) "Batch " + s.done + " of " + s.total else "Working..."
        } else if (lastSync.isEmpty()) {
            if (many) "Tap Sync now to copy your Trakt history to all your Simkl accounts." else "Tap Sync now to copy your Trakt history to Simkl."
        } else if (Store.interruptedRun.isNotEmpty()) {
            "The last sync was interrupted. Tap Sync now to continue; nothing is lost."
        } else {
            "Nothing is running."
        }
        heroStatus.text = if (s.lastLine.length > 110) s.lastLine.substring(0, 107) + "..." else s.lastLine
        heroStatus.visibility = if (s.lastLine.isEmpty() || !s.running) View.GONE else View.VISIBLE

        if (s.running && s.total > 0) {
            bar.visibility = View.VISIBLE
            bar.max = s.total
            bar.progress = s.done
            percent.visibility = View.VISIBLE
            percent.text = (s.done * 100 / s.total).toString() + "%"
        } else {
            bar.visibility = View.GONE
            percent.visibility = View.GONE
        }

        idleRow.visibility = if (ready && !s.running) View.VISIBLE else View.GONE
        stopBtn.visibility = if (s.running) View.VISIBLE else View.GONE
        connectBtn.visibility = if (ready) View.GONE else View.VISIBLE
        kit.enable(syncBtn, !s.starting)
        kit.enable(previewBtn, !s.starting)

        if (lastSync.isEmpty() || s.running) {
            lastCard.visibility = View.GONE
        } else {
            lastCard.visibility = View.VISIBLE
            lastTime.text = lastSync + "  -  " + Store.lastMovies + " movies, " + Store.lastEpisodes + " episodes"
            val m = Store.lastMessage
            lastMsg.text = m
            lastMsg.visibility = if (m.isEmpty()) View.GONE else View.VISIBLE
            lastMsg.setTextColor(if (m.startsWith("Failed")) pal.err else pal.muted)
        }

        statRemembered.text = SimklAccounts.syncedTotal().toString()
        (statRememberedBox.getChildAt(1) as TextView).text = if (many) "Plays remembered (all accounts)" else "Plays remembered"
        statUnmatched.text = SimklAccounts.unmatchedTitlesTotal().toString()
        statAdded.text = (Store.lastMovies + Store.lastEpisodes).toString()
    }

    /** The per-account list: connection dot, name and plan, and what the account got last time. */
    private fun renderAccounts(many: Boolean) {
        accountsCard.visibility = if (many) View.VISIBLE else View.GONE
        if (!many) return
        val pal = kit.pal
        val accounts = SimklAccounts.all()
        val sb = StringBuilder()
        for (a in accounts) {
            sb.append(a.id).append('|').append(a.label).append('|').append(a.plan).append('|').append(a.connected)
                .append('|').append(a.unreadable).append('|').append(a.lastSync).append('|').append(a.lastMovies)
                .append('|').append(a.lastEpisodes).append('|').append(a.lastMessage).append('\n')
        }
        val text = sb.toString()
        if (text == accountsText) return
        accountsText = text
        accountsBody.removeAllViews()
        var first = true
        for (a in accounts) {
            if (!first) kit.addDivider(accountsBody, 10, 10)
            first = false
            val color = if (a.unreadable) pal.err else if (a.connected) pal.ok else pal.muted
            val row = kit.horizontal()
            row.addView(kit.text("\u25CF", 14f, color, true), kit.wrap(0))
            val col = kit.vertical()
            col.addView(kit.text(a.describe(), 15f, pal.fg, true))
            val sub = if (a.unreadable) {
                "Reconnect needed"
            } else if (!a.connected) {
                "Not connected"
            } else if (a.lastSync.isEmpty()) {
                "Not synced yet"
            } else {
                a.lastSync + "  -  " + a.lastMovies + " movies, " + a.lastEpisodes + " episodes"
            }
            val subView = kit.text(sub, 13f, if (a.lastMessage.startsWith("Failed")) pal.err else pal.muted, false)
            col.addView(subView)
            if (a.lastMessage.startsWith("Failed")) col.addView(kit.text(a.lastMessage, 12f, pal.err, false))
            val p = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            p.leftMargin = kit.dp(10)
            row.addView(col, p)
            accountsBody.addView(row)
        }
    }
}
