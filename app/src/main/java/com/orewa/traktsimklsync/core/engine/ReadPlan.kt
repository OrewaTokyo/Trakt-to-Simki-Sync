package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.util.shiftDays

/** What one Simkl account remembers about how far Trakt was read for it. */
class AccountMarks(
    /** The newest Trakt play already handled ("" = this account never finished a first sync). */
    val cursor: String,
    /** Trakt's "last watched" marker from this account's last complete sync. */
    val savedStamp: String,
    /** When the full Trakt history was last read for this account (epoch seconds, 0 = never). */
    val lastFullRead: Long
)

/**
 * What to read from Trakt, decided once for ALL accounts so Trakt is only read one time per run.
 *
 * [nothingNew] has one entry per account (same order): true when Trakt's marker did not change since that
 * account's last complete sync, so it needs nothing. [needFull] is true when any account that does need something
 * must read the whole history (first sync, due deep check, or a repair); otherwise [since] is the date to read
 * from: one day before the OLDEST cursor, so the account that is furthest behind still gets everything it misses.
 */
class ReadPlan(val nothingNew: List<Boolean>, val needFull: Boolean, val since: String?) {
    val anyWork: Boolean get() = nothingNew.any { !it }
}

object ReadPlanner {
    private fun deepDue(m: AccountMarks, now: Long, days: Int): Boolean =
        days > 0 && now - m.lastFullRead > days * 86400L

    fun plan(marks: List<AccountMarks>, stamp: String, now: Long, deepCheckDays: Int, isRepair: Boolean): ReadPlan {
        val nothing = ArrayList<Boolean>()
        for (m in marks) {
            val unchanged = m.cursor.isNotEmpty() && stamp.isNotEmpty() && stamp == m.savedStamp
            // A due deep check must still run when nothing new was watched (back-dated plays, waiting retries).
            nothing.add(!isRepair && unchanged && !deepDue(m, now, deepCheckDays))
        }
        var needFull = isRepair
        var oldest: String? = null
        for (i in marks.indices) {
            if (nothing[i]) continue
            val m = marks[i]
            if (m.cursor.isEmpty() || deepDue(m, now, deepCheckDays)) needFull = true
            val o = oldest
            if (m.cursor.isNotEmpty() && (o == null || m.cursor < o)) oldest = m.cursor
        }
        val o = oldest
        val since = if (needFull || o == null) null else shiftDays(o, -1)
        return ReadPlan(nothing, needFull, since)
    }
}
