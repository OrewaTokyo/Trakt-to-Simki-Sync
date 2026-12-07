package com.orewa.traktsimklsync.data.backup

import com.orewa.traktsimklsync.net.http.SyncError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackupTest {
    @Test
    fun backupFilesAreChecked() {
        try {
            Backup.parse("this is not json")
            fail("expected an error")
        } catch (e: SyncError) {
            assertTrue(e.message!!.contains("not a backup"))
        }
        try {
            Backup.parse("""{"format":"something-else","version":1}""")
            fail("expected an error")
        } catch (e: SyncError) {
            assertTrue(e.message!!.contains("not a backup"))
        }
        val s = Backup.parse(
            """{"format":"trakt-simkl-sync-backup","version":1,"exportedAt":"2026-12-01T00:00:00Z",
                "synced":[1,2,3],"unmatched":[9],"traktAccount":"me","simklAccount":"42"}"""
        )
        assertEquals(3, s.plays)
        assertEquals(1, s.unmatched)
        assertEquals("me", s.traktAccount)
    }
}
