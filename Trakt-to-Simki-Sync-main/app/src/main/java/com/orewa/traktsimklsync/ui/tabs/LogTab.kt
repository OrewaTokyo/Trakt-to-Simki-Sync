package com.orewa.traktsimklsync.ui.tabs

import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.orewa.traktsimklsync.core.engine.SyncEngine
import com.orewa.traktsimklsync.data.store.StateFiles
import com.orewa.traktsimklsync.ui.Actions
import com.orewa.traktsimklsync.ui.kit.Kind
import com.orewa.traktsimklsync.ui.kit.Segmented
import com.orewa.traktsimklsync.ui.kit.UiKit

/**
 * The activity log. Shown in a list (only the visible rows are drawn), so a long, busy log does not slow
 * the screen down the way one huge text view would.
 */
class LogTab(private val kit: UiKit, private val act: Actions) {
    val view: LinearLayout

    private val list = ListView(kit.ctx)
    private val adapter = LineAdapter()
    private val empty: TextView
    private val filter: Segmented
    private var lastVersion = -1
    private var dirty = true
    private var problemsOnly = false
    private var saved: List<String>? = null

    private fun isProblem(l: String): Boolean {
        val s = l.lowercase()
        return s.contains("error") || s.contains("could not") || s.contains("failed") || s.contains("stopp") ||
            s.contains("not matched") || s.contains("blocked") || s.contains("held back")
    }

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
        var items: List<String> = emptyList()
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val t = (convertView as? TextView) ?: TextView(kit.ctx).also {
                it.textSize = 12f
                it.typeface = Typeface.MONOSPACE
                it.setPadding(0, kit.dp(2), 0, kit.dp(2))
            }
            val line = items[position]
            t.text = line
            t.setTextColor(colorOf(line))
            return t
        }
    }

    init {
        val pal = kit.pal
        view = kit.vertical()
        view.setPadding(kit.dp(18), kit.dp(22), kit.dp(18), kit.dp(14))

        val header = kit.horizontal()
        header.gravity = android.view.Gravity.CENTER_VERTICAL
        header.addView(kit.pageTitle("Log"), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(kit.btn("Copy", Kind.TONAL) { act.copyLog() })
        header.addView(kit.btn("Share", Kind.TONAL) { act.shareLog() }, kit.wrap(8))
        view.addView(header)

        filter = kit.segmented(listOf("All", "Problems only"), 0) {
            problemsOnly = it == 1
            dirty = true
            render()
        }
        view.addView(filter.view, kit.lp(12, 0))

        val box = android.widget.FrameLayout(kit.ctx)
        box.background = kit.rounded(pal.logBg, 18)
        box.setPadding(kit.dp(14), kit.dp(12), kit.dp(14), kit.dp(12))
        list.divider = null
        list.dividerHeight = 0
        list.isVerticalScrollBarEnabled = true
        list.transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL
        list.adapter = adapter
        box.addView(list, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
        empty = kit.text("Nothing yet. Run a preview or a sync and the details appear here.", 13f, pal.logFg, false)
        box.addView(empty)
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        lp.topMargin = kit.dp(12)
        view.addView(box, lp)
    }

    /** Redraws only when the log changed (or the filter did). */
    fun render() {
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
        val shown = if (problemsOnly) lines.filter { isProblem(it) } else lines
        adapter.items = shown
        adapter.notifyDataSetChanged()
        empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        empty.text = if (lines.isEmpty()) "Nothing yet. Run a preview or a sync and the details appear here." else "No problems in this log."
    }

    /** Jump to the newest line (when the tab is opened). */
    fun scrollToEnd() {
        list.post { list.setSelection(adapter.count - 1) }
    }
}
