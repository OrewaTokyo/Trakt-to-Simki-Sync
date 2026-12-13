package com.orewa.traktsimklsync.data.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class RunLogTest {
    companion object {
        private val dir = Files.createTempDirectory("runlog-test").toFile().also { RunLog.init(it) }

        fun rec(at: Long, ok: Boolean = true, movies: Int = 1, message: String = "done"): RunRecord =
            RunRecord(at, "sync", "Manual", ok, false, message, movies, 2, 10, 3, 1, 0, 4, 5, 6, "incremental")
    }

    @Test
    fun recordsRoundTripThroughJson() {
        val r = rec(123456L, message = "a \"quoted\" message, with comma")
        val back = RunLog.fromJson(RunLog.toJson(r))!!
        assertEquals(123456L, back.at)
        assertEquals("a \"quoted\" message, with comma", back.message)
        assertEquals(1, back.movies)
        assertEquals(2, back.episodes)
        assertEquals(4, back.traktReads)
        assertEquals(5, back.simklWrites)
        assertEquals("incremental", back.mode)
    }

    @Test
    fun brokenLinesAreIgnored() {
        assertNull(RunLog.fromJson("not json"))
        assertNull(RunLog.fromJson("{\"hello\":1}"))
    }

    @Test
    fun loadReturnsNewestFirstAndClearEmptiesIt() {
        RunLog.clear()
        RunLog.append(rec(1000L))
        RunLog.append(rec(3000L))
        RunLog.append(rec(2000L))
        val list = RunLog.load()
        assertEquals(listOf(2000L, 3000L, 1000L), list.map { it.at })
        RunLog.clear()
        assertTrue(RunLog.load().isEmpty())
    }

    @Test
    fun theHistoryIsTrimmedToTheLatest300() {
        RunLog.clear()
        for (i in 1..365) RunLog.append(rec(i.toLong()))
        val list = RunLog.load()
        assertEquals(300, list.size)
        assertEquals(365L, list.first().at)
        assertEquals(66L, list.last().at)
        RunLog.clear()
    }

    @Test
    fun versionChangesWhenTheLogChanges() {
        val v = RunLog.version
        RunLog.append(rec(1L))
        assertTrue(RunLog.version != v)
        RunLog.clear()
    }

    @Test
    fun csvHasAHeaderEscapesQuotesAndListsOldestFirst() {
        val csv = RunLog.toCsv(listOf(rec(2000L, message = "say \"hi\""), rec(1000L, ok = false)))
        val lines = csv.trim().lines()
        assertTrue(lines[0].startsWith("finished,kind,source,result"))
        assertEquals(3, lines.size)
        assertTrue(lines[1].contains(",failed,")) // the older run comes first
        assertTrue(lines[2].contains("\"say \"\"hi\"\"\""))
        assertFalse(lines[2].contains(",failed,"))
    }

    @Test
    fun nothingNewIsASuccessfulSyncThatAddedNothing() {
        assertTrue(RunRecord(1L, "sync", "Auto-sync", true, false, "", 0, 0, 0, 0, 0, 0, 1, 0, 1, "").nothingNew)
        assertFalse(rec(1L).nothingNew)
    }

    @Test
    fun perAccountResultsRoundTrip() {
        val accounts = listOf(
            AccountRun("a1", "Simkl 1", true, 3, 40, 12, "ok"),
            AccountRun("a2", "Simkl 2", false, 0, 0, 5, "login \"expired\"")
        )
        val r = RunRecord(5L, "sync", "Manual", false, false, "x", 3, 40, 10, 3, 1, 0, 4, 17, 6, "incremental", accounts)
        val back = RunLog.fromJson(RunLog.toJson(r))!!
        assertEquals(2, back.accounts.size)
        assertEquals("a1", back.accounts[0].id)
        assertEquals(40, back.accounts[0].episodes)
        assertEquals(12, back.accounts[0].simkl)
        assertFalse(back.accounts[1].ok)
        assertEquals("login \"expired\"", back.accounts[1].message)
        assertTrue(RunLog.fromJson(RunLog.toJson(rec(6L)))!!.accounts.isEmpty())
    }
}
