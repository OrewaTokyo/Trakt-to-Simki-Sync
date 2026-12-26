package com.orewa.traktsimklsync.ui.tabs

import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.orewa.traktsimklsync.core.engine.SyncEngine
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.store.AccountRun
import com.orewa.traktsimklsync.data.store.RunLog
import com.orewa.traktsimklsync.data.store.RunRecord
import com.orewa.traktsimklsync.data.store.StateFiles
import com.orewa.traktsimklsync.ui.Actions
import com.orewa.traktsimklsync.ui.kit.Kind
import com.orewa.traktsimklsync.ui.kit.UiKit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The activity log. A summary card of the run on top, filter chips (All / each Simkl account / Problems), a search box,
 * and the lines in a list (only the visible rows are drawn, so a long, busy log does not slow the screen down). With
 * more than one Simkl account the lines can be grouped in one section per account; every line keeps its account name.
 */
class LogTab(private val kit: UiKit, private val act: Actions) {
    val view: LinearLayout

    private class Row(val text: String, val header: Boolean, val color: Int)

    private val list = ListView(kit.ctx)
    private val adapter = LineAdapter()
    private val empty: TextView
    private var lastVersion = -1
    private var dirty = true
    private var saved: List<String>? = null

    // filter state: "all", "problems" or "acc:<account name>"; the grouped view is on by default
    private var selected = "all"
    private var grouped = true
    private var query = ""

    // summary card
    private val summaryCard: LinearLayout
    private val sumTitle: TextView
    private val sumLine: TextView
    private val sumAccounts: LinearLayout
    private var sumKey = ""
    private var lastRecord: RunRecord? = null
    private var lastRecordVersion = -1
    private val timeFmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())

    // chips
    private val chipRow: LinearLayout
    private val chipViews = ArrayList<Pair<String, TextView>>()
    private var chipKey = "?"

    private fun colorOf(l: String): Int {
        val s = l.lowercase()
        return if (s.contains("error") || s.contains("failed") || s.contains("blocked")) {
            kit.pal.err
        } else if (s.contains("could not") || s.contains("stopp") || s.contains("held back") || s.contains("not matched")) {
            kit.pal.warn
        } else if (s.contains("done.") || s.contains("matched") || s.contains("fixed") || s.contains("nothing new")) {
            kit.pal.ok
        } else {
            kit.pal.logFg
        }
    }

    private inner class LineAdapter : BaseAdapter() {
        var items: List<Row> = emptyList()
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getViewTypeCount(): Int = 2
        override fun getItemViewType(position: Int): Int = if (items[position].header) 1 else 0
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = items[position]
            val t = (convertView as? TextView) ?: TextView(kit.ctx).also {
                if (row.header) {
                    it.textSize = 13f
                    it.typeface = Typeface.DEFAULT_BOLD
                    it.setPadding(0, kit.dp(12), 0, kit.dp(4))
                } else {
                    it.textSize = 12f
                    it.typeface = Typeface.MONOSPACE
                    it.setPadding(0, kit.dp(2), 0, kit.dp(2))
                }
            }
            t.text = row.text
            t.setTextColor(row.color)
            return t
        }
    }

    private fun styleChip(t: TextView, on: Boolean) {
        t.setTextColor(if (on) kit.pal.accentFg else kit.pal.fg)
        t.background = kit.rounded(if (on) kit.pal.accent else kit.pal.panel2, 20)
    }

    private fun restyleChips() {
        for ((id, t) in chipViews) {
            val on = if (id == "sections") grouped else id == selected
            styleChip(t, on)
        }
    }

    private fun addChip(id: String, label: String) {
        val t = kit.chip()
        t.text = label
        t.setOnClickListener {
            if (id == "sections") grouped = !grouped else selected = id
            restyleChips()
            dirty = true
            render()
        }
        chipViews.add(Pair(id, t))
        chipRow.addView(t, kit.wrap(if (chipViews.size == 1) 0 else 8))
    }

    private fun rebuildChips(accountNames: List<String>) {
        chipRow.removeAllViews()
        chipViews.clear()
        addChip("all", "All")
        for (n in accountNames) addChip("acc:$n", if (n.length > 14) n.substring(0, 13) + "..." else n)
        addChip("problems", "Problems")
        if (accountNames.size >= 2) addChip("sections", "Sections")
        if (selected.startsWith("acc:") && !accountNames.contains(selected.substring(4))) selected = "all"
        restyleChips()
    }

    private fun kindLabel(r: RunRecord): String = when (r.kind) {
        "verify" -> "Verify"
        "repair" -> "Repair"
        "preview" -> "Preview"
        "letterboxd" -> "Letterboxd file"
        "cloudbackup" -> "Anime backup"
        "ratings" -> "Ratings sync"
        "watchlist" -> "Watchlist sync"
        "dropped" -> "Dropped shows"
        "scan" -> "Removal check"
        "remove" -> "Removed from Simkl"
        else -> if (r.source == "Auto-sync") "Auto-sync" else "Sync"
    }

    private fun kindLabelOf(kind: String): String = when (kind) {
        "verify" -> "Verify"
        "repair" -> "Repair"
        "preview" -> "Preview"
        "letterboxd" -> "Letterboxd file"
        "cloudbackup" -> "Anime backup"
        "ratings" -> "Ratings sync"
        "watchlist" -> "Watchlist sync"
        "dropped" -> "Dropped shows"
        "scan" -> "Removal check"
        "remove" -> "Removed from Simkl"
        else -> "Sync"
    }

    private fun accLine(a: AccountRun): String {
        val what = if (!a.ok) "failed" else if (a.movies + a.episodes == 0) "nothing new" else "+" + a.movies + " movies, +" + a.episodes + " eps"
        return "\u25CF " + a.label + "   " + what + "   (" + a.simkl + " Simkl requests)"
    }

    /** The card on top: the running job, or the result of the last run with one line per Simkl account. */
    private fun updateSummary() {
        val running = SyncEngine.running
        val key = running.toString() + "|" + SyncEngine.runKind + "|" + SyncEngine.progressDone + "|" + SyncEngine.progressTotal + "|" + RunLog.version
        if (key == sumKey) return
        sumKey = key
        val pal = kit.pal
        sumAccounts.removeAllViews()
        if (running) {
            summaryCard.visibility = View.VISIBLE
            sumTitle.text = "Running: " + kindLabelOf(SyncEngine.runKind)
            sumTitle.setTextColor(pal.accent)
            val total = SyncEngine.progressTotal
            sumLine.text = if (total > 0) "Step " + SyncEngine.progressDone + " of " + total else "Working..."
            return
        }
        if (RunLog.version != lastRecordVersion) {
            lastRecordVersion = RunLog.version
            lastRecord = RunLog.load().firstOrNull()
        }
        val r = lastRecord
        if (r == null) {
            summaryCard.visibility = View.GONE
            return
        }
        summaryCard.visibility = View.VISIBLE
        val color = if (r.ok) pal.ok else if (r.stopped) pal.warn else pal.err
        val mark = if (r.ok) "\u25CF " else if (r.stopped) "\u25A0 " else "\u25CF "
        sumTitle.text = mark + kindLabel(r) + "  \u00B7  " + timeFmt.format(Date(r.at))
        sumTitle.setTextColor(color)
        val result = if (!r.ok && r.stopped) {
            "Stopped. Progress is saved."
        } else if (!r.ok) {
            "Failed: " + r.message
        } else if (r.kind == "sync" || r.kind == "repair") {
            if (r.movies + r.episodes == 0) "Nothing new" else "Added " + r.movies + " movies, " + r.episodes + " episodes"
        } else {
            r.message
        }
        val shortResult = if (result.length > 120) result.substring(0, 117) + "..." else result
        sumLine.text = shortResult + "\n" + r.seconds + " s  \u00B7  Trakt " + r.traktReads + " reads  \u00B7  Simkl " + r.simklWrites + " requests"
        for (a in r.accounts) {
            val t = kit.text(accLine(a), 12f, if (a.ok) pal.fg else pal.err, false)
            t.setPadding(0, kit.dp(3), 0, 0)
            sumAccounts.addView(t)
        }
    }

    init {
        val pal = kit.pal
        view = kit.vertical()
        view.setPadding(kit.dp(18), kit.dp(22), kit.dp(18), kit.dp(14))

        val header = kit.horizontal()
        header.gravity = Gravity.CENTER_VERTICAL
        header.addView(kit.pageTitle("Log"), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(kit.btn("Copy", Kind.TONAL) { act.copyLog() })
        header.addView(kit.btn("Share", Kind.TONAL) { act.shareLog() }, kit.wrap(8))
        view.addView(header)

        summaryCard = kit.card()
        sumTitle = kit.text("", 14f, pal.fg, true)
        sumLine = kit.text("", 12f, pal.muted, false)
        sumAccounts = kit.vertical()
        summaryCard.addView(sumTitle)
        summaryCard.addView(sumLine)
        summaryCard.addView(sumAccounts)
        summaryCard.visibility = View.GONE
        view.addView(summaryCard, kit.lp(10, 0))

        chipRow = kit.horizontal()
        val scroller = HorizontalScrollView(kit.ctx)
        scroller.isHorizontalScrollBarEnabled = false
        scroller.addView(chipRow)
        view.addView(scroller, kit.lp(10, 0))

        val search: EditText = kit.edit("Search the log", false, 7101)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString() ?: ""
                dirty = true
                render()
            }
        })
        view.addView(search, kit.lp(8, 0))

        val box = FrameLayout(kit.ctx)
        box.background = kit.rounded(pal.logBg, 18)
        box.setPadding(kit.dp(14), kit.dp(12), kit.dp(14), kit.dp(12))
        list.divider = null
        list.dividerHeight = 0
        list.isVerticalScrollBarEnabled = true
        list.transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL
        list.adapter = adapter
        box.addView(list, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        empty = kit.text("Nothing yet. Run a preview or a sync and the details appear here.", 13f, pal.logFg, false)
        box.addView(empty)
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        lp.topMargin = kit.dp(10)
        view.addView(box, lp)
    }

    /** Redraws only when the log changed (or a filter did). */
    fun render() {
        updateSummary()
        val v = SyncEngine.logVersion
        if (v == lastVersion && !dirty) return
        lastVersion = v
        dirty = false
        var lines = SyncEngine.lines()
        if (lines.isEmpty()) {
            if (saved == null) saved = StateFiles.loadLastLog().split("\n").filter { it.isNotBlank() }
            lines = saved ?: emptyList()
        } else {
            saved = null
        }

        // Account names: the connected accounts, plus any name that appears in the lines.
        val names = LinkedHashSet<String>()
        val tagged = LogLines.tagsIn(lines)
        if (SimklAccounts.all().size > 1 || tagged.isNotEmpty()) {
            for (a in SimklAccounts.all()) names.add(a.label)
            names.addAll(tagged)
        }
        val nameList = names.toList()
        val key = nameList.joinToString("|")
        if (key != chipKey) {
            chipKey = key
            rebuildChips(nameList)
        }

        val tag: String? = if (selected.startsWith("acc:")) selected.substring(4) else null
        val shown = LogLines.filter(lines, tag, selected == "problems", query)
        val rows = ArrayList<Row>()
        if (grouped && tag == null && nameList.size >= 2) {
            for (sec in LogLines.sections(shown, nameList)) {
                var problems = 0
                for (l in sec.lines) if (LogLines.isProblem(l)) problems++
                val title = (sec.tag ?: "General") + "  \u00B7  " + sec.lines.size + " line(s)" + (if (problems > 0) "  \u00B7  " + problems + " problem(s)" else "")
                rows.add(Row("\u25BE " + title, true, if (problems > 0) kit.pal.warn else kit.pal.accent))
                for (l in sec.lines) rows.add(Row(l, false, colorOf(l)))
            }
        } else {
            for (l in shown) rows.add(Row(l, false, colorOf(l)))
        }
        adapter.items = rows
        adapter.notifyDataSetChanged()
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        empty.text = if (lines.isEmpty()) {
            "Nothing yet. Run a preview or a sync and the details appear here."
        } else if (selected == "problems" && query.isBlank()) {
            "No problems in this log."
        } else {
            "No lines match."
        }
    }

    /** Jump to the newest line (when the tab is opened). */
    fun scrollToEnd() {
        list.post { list.setSelection(adapter.count - 1) }
    }
}
