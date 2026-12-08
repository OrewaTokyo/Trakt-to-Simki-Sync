package com.orewa.traktsimklsync.core.retry

/** When a title Simkl could not match may be tried again, and how many times it failed so far. */
class UnmatchedMeta(val retryAfter: Long, val tries: Int)

/**
 * Titles Simkl cannot match are not re-sent every sync (that burns the daily request quota). After each
 * failure the wait grows: 3 days, then 7, then 14. New plays of such a title are held back during the wait.
 */
object Cooldown {
    const val DAY = 86400L

    fun days(tries: Int): Int = when {
        tries <= 1 -> 3
        tries == 2 -> 7
        else -> 14
    }

    /** The record after one more failure at time [now]. */
    fun failed(now: Long, prev: UnmatchedMeta?): UnmatchedMeta {
        val tries = (prev?.tries ?: 0) + 1
        return UnmatchedMeta(now + days(tries) * DAY, tries)
    }

    /** True when the wait is over and the title should be tried again. */
    fun due(meta: UnmatchedMeta?, now: Long): Boolean = meta != null && now >= meta.retryAfter
}
