package com.orewa.traktsimklsync.data.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UsageTest {
    // Usage is a singleton that remembers its folder, so every test works in one shared temp folder and its own days.
    companion object {
        private val dir: File = Files.createTempDirectory("usage-test").toFile().also { Usage.init(it) }
        private const val DAY = 86400000L
    }

    @Test
    fun dayKeyUsesUsEasternTime() {
        // 2026-12-07 03:00 UTC is still Dec 6 in New York (UTC-5)
        val ms = java.time.Instant.parse("2026-12-07T03:00:00Z").toEpochMilli()
        assertEquals("2026-12-06", Usage.dayKey(ms))
        assertEquals("2026-12-07", Usage.dayKey(ms + 6 * 3600000L))
    }

    @Test
    fun countsRequestsPerServiceAndFailures() {
        val t = java.time.Instant.parse("2031-03-10T15:00:00Z").toEpochMilli()
        Usage.hit("https://api.trakt.tv/sync/history?page=1", 200, t)
        Usage.hit("https://api.trakt.tv/sync/history?page=2", 200, t)
        Usage.hit("https://auth.trakt.tv/oauth/token", 400, t)
        Usage.hit("https://api.simkl.com/sync/history?client_id=x", 200, t)
        Usage.hit("https://api.simkl.com/sync/history?client_id=x", 429, t)
        Usage.hit("https://discord.com/api/webhooks/1/x", 204, t)
        Usage.hit("https://example.com/other", 200, t) // not counted
        val d = Usage.snapshot(1, t)[0]
        assertEquals("2031-03-10", d.date)
        assertEquals(3, d.trakt)
        assertEquals(2, d.simkl)
        assertEquals(1, d.discord)
        assertEquals(2, d.failed)
    }

    @Test
    fun aNetworkErrorCountsAsFailed() {
        val t = java.time.Instant.parse("2031-04-10T15:00:00Z").toEpochMilli()
        Usage.hit("https://api.simkl.com/sync/history", -1, t)
        val d = Usage.snapshot(1, t)[0]
        assertEquals(1, d.simkl)
        assertEquals(1, d.failed)
    }

    @Test
    fun snapshotFillsEmptyDaysOldestFirst() {
        val t = java.time.Instant.parse("2031-05-10T15:00:00Z").toEpochMilli()
        Usage.hit("https://api.trakt.tv/sync/history", 200, t - 2 * DAY)
        val s = Usage.snapshot(4, t)
        assertEquals(4, s.size)
        assertEquals("2031-05-07", s[0].date)
        assertEquals("2031-05-10", s[3].date)
        assertEquals(1, s[1].trakt) // two days before "today" is index 1 of 4
        assertEquals(0, s[3].trakt)
    }

    @Test
    fun countersSurviveAFlushAndAreWrittenAsLines() {
        val t = java.time.Instant.parse("2031-06-10T15:00:00Z").toEpochMilli()
        Usage.hit("https://api.simkl.com/sync/history", 200, t)
        Usage.flush()
        val text = File(dir, "usage_daily.txt").readText()
        assertTrue(text.lines().any { it.startsWith("2031-06-10\t0\t1\t0\t0") })
    }

    @Test
    fun simklRequestsInsideForAccountAreAlsoCountedPerAccount() {
        val day = Usage.dayKey(System.currentTimeMillis() + 40 * DAY + 1000L)
        val at = System.currentTimeMillis() + 40 * DAY + 1000L
        Usage.forAccount("acc-a") {
            Usage.hit("https://api.simkl.com/sync/history", 200, at)
            Usage.hit("https://api.simkl.com/sync/history", 500, at)
        }
        Usage.forAccount("acc-b") { Usage.hit("https://api.simkl.com/sync/history", 200, at) }
        Usage.hit("https://api.simkl.com/oauth/pin", 200, at) // outside forAccount: only the total
        Usage.hit("https://api.trakt.tv/sync/history", 200, at) // Trakt is never per account
        val a = Usage.snapshotAccount("acc-a", 1, at)[0]
        val b = Usage.snapshotAccount("acc-b", 1, at)[0]
        assertEquals(day, a.date)
        assertEquals(2, a.simkl)
        assertEquals(1, a.failed)
        assertEquals(0, a.trakt)
        assertEquals(1, b.simkl)
        assertEquals(0, Usage.snapshotAccount("nobody", 1, at)[0].simkl)
        assertTrue(Usage.snapshot(1, at)[0].simkl >= 4)
    }
}
