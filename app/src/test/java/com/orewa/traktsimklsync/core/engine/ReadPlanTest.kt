package com.orewa.traktsimklsync.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One Trakt read for several Simkl accounts: who needs nothing, and how far back the read has to go. */
class ReadPlanTest {
    private val day = 86400L
    private val now = 100 * day

    private fun marks(cursor: String, stamp: String, fullAgeDays: Long = 1) =
        AccountMarks(cursor, stamp, now - fullAgeDays * day)

    @Test
    fun accountsWithAnUnchangedMarkerNeedNothing() {
        val p = ReadPlanner.plan(
            listOf(marks("2025-03-01T00:00:00Z", "S1"), marks("2025-03-01T00:00:00Z", "S1")),
            "S1", now, 7, false
        )
        assertEquals(listOf(true, true), p.nothingNew)
        assertFalse(p.anyWork)
    }

    @Test
    fun onlyTheAccountThatIsBehindNeedsWork() {
        val p = ReadPlanner.plan(
            listOf(marks("2025-03-05T00:00:00Z", "S2"), marks("2025-03-01T00:00:00Z", "S1")),
            "S2", now, 7, false
        )
        assertEquals(listOf(true, false), p.nothingNew)
        assertFalse(p.needFull)
        // one day before the cursor of the account that needs work
        assertEquals("2025-02-28T00:00:00Z", p.since)
    }

    @Test
    fun readsFromTheOldestCursorSoTheAccountFurthestBehindMissesNothing() {
        val p = ReadPlanner.plan(
            listOf(marks("2025-03-05T00:00:00Z", "A"), marks("2025-03-01T00:00:00Z", "B")),
            "NEW", now, 7, false
        )
        assertEquals(listOf(false, false), p.nothingNew)
        assertEquals("2025-02-28T00:00:00Z", p.since)
    }

    @Test
    fun aNewAccountForcesOneFullReadForEveryone() {
        val p = ReadPlanner.plan(
            listOf(marks("2025-03-05T00:00:00Z", "A"), marks("", "")),
            "NEW", now, 7, false
        )
        assertTrue(p.needFull)
        assertNull(p.since)
    }

    @Test
    fun aDueDeepCheckOfOneAccountReadsEverything() {
        val p = ReadPlanner.plan(
            listOf(marks("2025-03-05T00:00:00Z", "A", fullAgeDays = 2), marks("2025-03-05T00:00:00Z", "B", fullAgeDays = 9)),
            "NEW", now, 7, false
        )
        assertTrue(p.needFull)
    }

    @Test
    fun aDueDeepCheckRunsEvenWhenNothingNewWasWatched() {
        val p = ReadPlanner.plan(listOf(marks("2025-03-05T00:00:00Z", "S", fullAgeDays = 9)), "S", now, 7, false)
        assertEquals(listOf(false), p.nothingNew)
        assertTrue(p.needFull)
    }

    @Test
    fun deepCheckOffMeansOnlyOnRequest() {
        val p = ReadPlanner.plan(listOf(marks("2025-03-05T00:00:00Z", "A", fullAgeDays = 400)), "NEW", now, 0, false)
        assertFalse(p.needFull)
    }

    @Test
    fun aRepairAlwaysReadsEverythingAndSkipsTheQuickCheck() {
        val p = ReadPlanner.plan(listOf(marks("2025-03-05T00:00:00Z", "S")), "S", now, 7, true)
        assertEquals(listOf(false), p.nothingNew)
        assertTrue(p.needFull)
    }

    @Test
    fun withoutATraktMarkerNobodyIsSkipped() {
        val p = ReadPlanner.plan(listOf(marks("2025-03-05T00:00:00Z", "S")), "", now, 7, false)
        assertEquals(listOf(false), p.nothingNew)
    }
}
