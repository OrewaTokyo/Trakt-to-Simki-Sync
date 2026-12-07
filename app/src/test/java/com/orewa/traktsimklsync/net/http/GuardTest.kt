package com.orewa.traktsimklsync.net.http

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The read-only promise for Trakt, tested against the real Guard code. */
class GuardTest {
    private fun allowed(method: String, url: String): Boolean = try {
        Guard.check(method, url)
        true
    } catch (e: SyncError) {
        false
    }

    @Test
    fun traktReadsAreAllowed() {
        assertTrue(allowed("GET", "https://api.trakt.tv/sync/history?page=1&limit=1000"))
        assertTrue(allowed("GET", "https://api.trakt.tv/sync/last_activities"))
        assertTrue(allowed("GET", "https://api.trakt.tv/users/settings"))
        assertTrue(allowed("GET", "https://api.trakt.tv/users/me/watched/movies"))
        assertTrue(allowed("GET", "https://api.trakt.tv/users/me/watched/shows"))
    }

    @Test
    fun traktWritesAreBlocked() {
        assertFalse(allowed("POST", "https://api.trakt.tv/sync/history"))
        assertFalse(allowed("POST", "https://api.trakt.tv/sync/history/remove"))
        assertFalse(allowed("DELETE", "https://api.trakt.tv/sync/history"))
        assertFalse(allowed("POST", "https://api.trakt.tv/sync/watchlist"))
        assertFalse(allowed("POST", "https://api.trakt.tv/sync/ratings"))
        assertFalse(allowed("POST", "https://api.trakt.tv/scrobble/start"))
        assertFalse(allowed("POST", "https://api.trakt.tv/checkin"))
        assertFalse(allowed("PUT", "https://api.trakt.tv/users/me/lists/x"))
        assertFalse(allowed("GET", "https://api.trakt.tv/users/me/watchlist"))
    }

    @Test
    fun traktSignInIsAllowedButNothingElseOnTheAuthHost() {
        assertTrue(allowed("POST", "https://auth.trakt.tv/oauth/device/code"))
        assertTrue(allowed("POST", "https://auth.trakt.tv/oauth/device/token"))
        assertTrue(allowed("POST", "https://auth.trakt.tv/oauth/token"))
        assertFalse(allowed("POST", "https://auth.trakt.tv/oauth/revoke"))
        assertFalse(allowed("GET", "https://auth.trakt.tv/oauth/token"))
    }

    @Test
    fun unsafeOrUnknownAddressesAreBlocked() {
        assertFalse(allowed("GET", "http://api.trakt.tv/sync/history"))
        assertFalse(allowed("GET", "https://api.trakt.tv.evil.example/sync/history"))
        assertFalse(allowed("GET", "https://trakt.tv/sync/history"))
        assertFalse(allowed("POST", "https://example.com/hook"))
    }

    @Test
    fun simklAndTheDiscordWebhookAreAllowed() {
        assertTrue(allowed("POST", "https://api.simkl.com/sync/history?client_id=x"))
        assertTrue(allowed("POST", "https://discord.com/api/webhooks/123456789/abc-DEF_1"))
        assertFalse(allowed("GET", "https://discord.com/api/webhooks/123456789/abc-DEF_1"))
        assertFalse(allowed("POST", "https://discord.com/api/v10/channels/1/messages"))
    }
}
