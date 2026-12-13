package com.orewa.traktsimklsync.ui.tabs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogLinesTest {
    private val lines = listOf(
        "17:42:00  Syncing 2 Simkl accounts: Simkl 1, Simkl 2.",
        "17:42:01  Read 120 plays from Trakt.",
        "17:42:05  [Simkl 1] Batch 1/1: Simkl added 0 movies, 12 episodes",
        "17:42:06  [Simkl 2] Simkl could not match 39 title(s): One Piece (1999)",
        "17:42:07  [Simkl 2] Batch 1/1: Simkl added 0 movies, 3 episodes",
        "17:42:08  [Simkl 1] Done. Simkl added 0 movies and 12 episodes."
    )

    @Test
    fun tagOf_readsTheAccountNameOrNullForGeneralLines() {
        assertEquals("Simkl 1", LogLines.tagOf(lines[2]))
        assertEquals("Simkl 2", LogLines.tagOf(lines[3]))
        assertNull(LogLines.tagOf(lines[0]))
        assertNull(LogLines.tagOf("not a log line [Simkl 1] at all"))
        assertNull(LogLines.tagOf("17:42:00 [one space] x"))
    }

    @Test
    fun tagsIn_listsEachAccountOnceInOrderOfAppearance() {
        assertEquals(listOf("Simkl 1", "Simkl 2"), LogLines.tagsIn(lines))
        assertTrue(LogLines.tagsIn(listOf(lines[0], lines[1])).isEmpty())
    }

    @Test
    fun filter_byAccountProblemsAndSearch() {
        assertEquals(6, LogLines.filter(lines, null, false, "").size)
        assertEquals(listOf(lines[2], lines[5]), LogLines.filter(lines, "Simkl 1", false, ""))
        assertEquals(listOf(lines[3]), LogLines.filter(lines, null, true, ""))
        assertEquals(listOf(lines[3]), LogLines.filter(lines, "Simkl 2", true, ""))
        assertTrue(LogLines.filter(lines, "Simkl 1", true, "").isEmpty())
        assertEquals(listOf(lines[3]), LogLines.filter(lines, null, false, "  one piece "))
        assertEquals(listOf(lines[2], lines[4]), LogLines.filter(lines, null, false, "batch"))
    }

    @Test
    fun sections_putGeneralFirstThenEachAccountInTheGivenOrder() {
        val secs = LogLines.sections(lines, listOf("Simkl 1", "Simkl 2"))
        assertEquals(3, secs.size)
        assertNull(secs[0].tag)
        assertEquals(2, secs[0].lines.size)
        assertEquals("Simkl 1", secs[1].tag)
        assertEquals(listOf(lines[2], lines[5]), secs[1].lines)
        assertEquals("Simkl 2", secs[2].tag)
        assertEquals(2, secs[2].lines.size)
    }

    @Test
    fun sections_skipEmptyOnesAndKeepUnknownAccounts() {
        val secs = LogLines.sections(listOf(lines[3]), listOf("Simkl 1", "Simkl 2"))
        assertEquals(1, secs.size)
        assertEquals("Simkl 2", secs[0].tag)
        val old = LogLines.sections(listOf("10:00:00  [Old name] hi"), emptyList())
        assertEquals("Old name", old[0].tag)
        assertFalse(LogLines.sections(emptyList(), listOf("a")).isNotEmpty())
    }
}
