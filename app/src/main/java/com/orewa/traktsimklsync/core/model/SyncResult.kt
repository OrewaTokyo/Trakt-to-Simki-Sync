package com.orewa.traktsimklsync.core.model

/** What one Simkl account got in a run (shown in the log, the notification message and the Discord report). */
class AccountResult(
    val label: String,
    val ok: Boolean,
    /** One line: what was added, or why this account failed. */
    val message: String,
    val movies: Int = 0,
    val episodes: Int = 0,
    val simklLeft: Int? = null,
    val nothingNew: Boolean = false,
    val skipped: Boolean = false,
    /** The account's id and how many Simkl requests it got in this run (for the dashboard of that account). */
    val id: String = "",
    val simkl: Int = 0
)

/** What a finished run reports to the service / job / screen / Discord. Totals add up every Simkl account. */
class SyncResult(
    val ok: Boolean,
    val message: String,
    val movies: Int,
    val episodes: Int,
    val read: Int = 0,
    val toSend: Int = 0,
    val unmatched: List<Pair<String, Int>> = emptyList(),
    val simklLeft: Int? = null,
    val nothingNew: Boolean = false,
    /** A temporary problem (no internet): the daily job may try again soon. */
    val transient: Boolean = false,
    /** Titles sent to Simkl in this run, with how many movies/episodes each. */
    val sent: List<Pair<String, Int>> = emptyList(),
    /** Shows that only matched after a retry form. */
    val rescued: List<String> = emptyList(),
    /** Full text of a Verify result. */
    val detail: String = "",
    /** The run was stopped on purpose (Stop button, or Android ending the job). */
    val stopped: Boolean = false,
    /** One entry per Simkl account that took part. Empty for runs that do not go to Simkl accounts. */
    val accounts: List<AccountResult> = emptyList()
)
