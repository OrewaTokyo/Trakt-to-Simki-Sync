package com.orewa.traktsimklsync.report.discord

import com.orewa.traktsimklsync.core.model.SyncResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordTest {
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
    fun aStoppedRunIsReportedAsStoppedNotFailed() {
        val stopped = Discord.reportEmbed("Manual", SyncResult(false, "Stopped. Progress is saved.", 0, 0, stopped = true), 5L, 1, 1)
        assertTrue(stopped.getString("title").contains("stopped"))
        val failed = Discord.reportEmbed("Manual", SyncResult(false, "Stopped by a typo in the message", 0, 0), 5L, 1, 1)
        assertTrue(failed.getString("title").contains("failed"))
        assertEquals(1, failed.getJSONArray("fields").length().coerceAtMost(1))
    }
}
