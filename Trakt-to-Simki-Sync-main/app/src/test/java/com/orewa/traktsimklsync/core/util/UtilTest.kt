package com.orewa.traktsimklsync.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UtilTest {
    @Test
    fun normTs_dropsMillisecondsAndKeepsUtc() {
        assertEquals("2024-05-15T20:00:07Z", normTs("2024-05-15T20:00:07.000Z"))
        assertEquals("2024-05-15T20:00:07Z", normTs("2024-05-15T20:00:07Z"))
    }

    @Test
    fun normTs_rejectsGarbage() {
        assertNull(normTs("yesterday"))
        assertNull(normTs(""))
        assertNull(normTs(null))
    }

    @Test
    fun shiftDays_movesByWholeDays() {
        assertEquals("2024-05-14T20:00:07Z", shiftDays("2024-05-15T20:00:07Z", -1))
        assertEquals("2024-06-01T00:00:00Z", shiftDays("2024-05-31T00:00:00Z", 1))
        assertEquals("not a date", shiftDays("not a date", -1))
    }

    @Test
    fun labelOf_addsYearWhenKnown() {
        assertEquals("Dune (2021)", labelOf("Dune", 2021))
        assertEquals("Dune", labelOf("Dune", 0))
        assertEquals("Unknown title (2021)", labelOf(null, 2021))
    }
}
