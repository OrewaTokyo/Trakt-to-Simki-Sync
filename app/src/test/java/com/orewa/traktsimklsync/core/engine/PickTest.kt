package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.TestPlays.episodeJson
import com.orewa.traktsimklsync.core.TestPlays.movieJson
import com.orewa.traktsimklsync.core.TestPlays.plays
import com.orewa.traktsimklsync.core.retry.UnmatchedMeta
import com.orewa.traktsimklsync.data.store.IdSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Which plays get sent, and which are held back while a title that Simkl could not match is waiting. */
class PickTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun sets(): Pair<IdSet, IdSet> = Pair(IdSet(tmp.newFile()), IdSet(tmp.newFile()))

    @Test
    fun skipsPlaysAlreadySentAndSortsOldestFirst() {
        val (synced, unmatched) = sets()
        synced.addAll(listOf(2L))
        val p = plays(
            movieJson(3, "2025-03-01T10:00:00.000Z", 5),
            movieJson(2, "2025-02-01T10:00:00.000Z", 6),
            movieJson(1, "2025-01-01T10:00:00.000Z", 7)
        )
        val r = SyncRun.pick(p, synced, unmatched, emptyMap(), 100L, false)
        assertEquals(listOf(1L, 3L), r.fresh.map { it.id })
        assertEquals(0, r.held)
    }

    @Test
    fun newPlaysOfAFailingTitleAreHeldBackWhileItWaits() {
        val (synced, unmatched) = sets()
        unmatched.addAll(listOf(10L))
        val meta = mapOf("show:77" to UnmatchedMeta(10_000L, 1))
        val p = plays(
            episodeJson(10, "2025-01-01T10:00:00.000Z", 1, 1),
            episodeJson(11, "2025-01-08T10:00:00.000Z", 1, 2),
            movieJson(12, "2025-01-09T10:00:00.000Z", 5)
        )
        val r = SyncRun.pick(p, synced, unmatched, meta, 100L, false)
        assertEquals(listOf(12L), r.fresh.map { it.id })
        assertEquals(2, r.held)
        assertEquals(listOf(11L), r.newlyHeld.map { it.id }) // 10 was already known as unmatched
    }

    @Test
    fun aTitleIsRetriedOnlyOnAFullReadAfterTheWait() {
        val (synced, unmatched) = sets()
        unmatched.addAll(listOf(10L))
        val meta = mapOf("show:77" to UnmatchedMeta(1_000L, 1))
        val p = plays(episodeJson(10, "2025-01-01T10:00:00.000Z", 1, 1), episodeJson(11, "2025-01-08T10:00:00.000Z", 1, 2))
        // wait over, but only a partial (incremental) read: still held
        val partial = SyncRun.pick(p, synced, unmatched, meta, 2_000L, false)
        assertTrue(partial.fresh.isEmpty())
        // wait over and a full read: all plays of the title are tried again, old ones included
        val full = SyncRun.pick(p, synced, unmatched, meta, 2_000L, true)
        assertEquals(listOf(10L, 11L), full.fresh.map { it.id })
        // full read but the wait is not over yet
        val early = SyncRun.pick(p, synced, unmatched, meta, 500L, true)
        assertTrue(early.fresh.isEmpty())
    }

    @Test
    fun oldUnmatchedPlaysWithoutARecordStayHeldUntilRetryIsTapped() {
        val (synced, unmatched) = sets()
        unmatched.addAll(listOf(10L))
        val p = plays(episodeJson(10, "2025-01-01T10:00:00.000Z", 1, 1))
        val r = SyncRun.pick(p, synced, unmatched, emptyMap(), 9_999_999L, true)
        assertTrue(r.fresh.isEmpty())
        assertEquals(1, r.held)
    }
}
