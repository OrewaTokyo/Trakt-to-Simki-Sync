package com.orewa.traktsimklsync.core.model

/** What a finished run reports to the service / job / screen / Discord. */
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
    val stopped: Boolean = false
)
