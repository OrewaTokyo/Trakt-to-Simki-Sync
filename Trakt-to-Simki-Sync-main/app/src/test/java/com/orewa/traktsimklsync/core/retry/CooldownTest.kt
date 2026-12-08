package com.orewa.traktsimklsync.core.retry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CooldownTest {
    @Test
    fun waitGrowsWithEveryFailure() {
        assertEquals(3, Cooldown.days(1))
        assertEquals(7, Cooldown.days(2))
        assertEquals(14, Cooldown.days(3))
        assertEquals(14, Cooldown.days(9))
    }

    @Test
    fun failedCountsTriesAndSetsTheNextTime() {
        val first = Cooldown.failed(1000L, null)
        assertEquals(1, first.tries)
        assertEquals(1000L + 3 * 86400L, first.retryAfter)
        val second = Cooldown.failed(5000L, first)
        assertEquals(2, second.tries)
        assertEquals(5000L + 7 * 86400L, second.retryAfter)
    }

    @Test
    fun dueOnlyAfterTheWait() {
        val m = Cooldown.failed(1000L, null)
        assertFalse(Cooldown.due(m, 1000L + 86400L))
        assertTrue(Cooldown.due(m, 1000L + 3 * 86400L))
        assertFalse(Cooldown.due(null, 99999999L))
        assertNull(null as UnmatchedMeta?)
    }
}
