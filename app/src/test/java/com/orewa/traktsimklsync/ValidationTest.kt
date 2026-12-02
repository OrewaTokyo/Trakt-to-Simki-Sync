package com.orewa.traktsimklsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ValidationTest {
    @Test
    fun discordWebhookUrls() {
        assertTrue(Discord.isValid("https://discord.com/api/webhooks/123456789012345678/AbC-dEf_123"))
        assertTrue(Discord.isValid("https://discordapp.com/api/webhooks/1/x"))
        assertFalse(Discord.isValid("http://discord.com/api/webhooks/1/x"))
        assertFalse(Discord.isValid("https://discord.com/api/webhooks/abc/x"))
        assertFalse(Discord.isValid("https://evil.example/api/webhooks/1/x"))
        assertFalse(Discord.isValid("https://discord.com.evil.example/api/webhooks/1/x"))
        assertFalse(Discord.isValid("https://discord.com/api/webhooks/1/x?wait=true"))
        assertFalse(Discord.isValid(""))
    }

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
