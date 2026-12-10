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
        assertFalse(allowed("POST", "https://api.trakt.tv/users/me/watchlist"))
        assertFalse(allowed("DELETE", "https://api.trakt.tv/users/me/watchlist"))
        assertFalse(allowed("POST", "https://api.trakt.tv/users/me/ratings"))
        assertFalse(allowed("POST", "https://api.trakt.tv/users/me/lists"))
        assertFalse(allowed("POST", "https://api.trakt.tv/users/me/lists/12/items"))
        assertFalse(allowed("DELETE", "https://api.trakt.tv/users/me/lists/12/items"))
    }

    @Test
    fun traktBackupReadsAreAllowedButOnlyAsGets() {
        for (p in listOf(
            "/users/me/ratings", "/users/me/watchlist", "/users/me/collection/movies",
            "/users/me/collection/shows", "/users/me/favorites", "/users/me/lists", "/users/me/lists/12345/items"
        )) {
            assertTrue(p, allowed("GET", "https://api.trakt.tv$p?page=1&limit=100"))
            assertFalse(p, allowed("POST", "https://api.trakt.tv$p"))
            assertFalse(p, allowed("DELETE", "https://api.trakt.tv$p"))
        }
        // other Trakt reads stay blocked
        assertFalse(allowed("GET", "https://api.trakt.tv/users/me/lists/abc/items"))
        assertFalse(allowed("GET", "https://api.trakt.tv/users/me/lists/12/items/movies/extra"))
        assertFalse(allowed("GET", "https://api.trakt.tv/users/me/comments"))
        assertFalse(allowed("GET", "https://api.trakt.tv/users/me/watchlist/movies"))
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

    @Test
    fun cloudBackupSitesAreLimitedToWhatTheBackupNeeds() {
        // AniList: only the list query (a POST to the root)
        assertTrue(allowed("POST", "https://graphql.anilist.co"))
        assertTrue(allowed("POST", "https://graphql.anilist.co/"))
        assertFalse(allowed("GET", "https://graphql.anilist.co"))
        assertFalse(allowed("POST", "https://graphql.anilist.co/other"))
        assertFalse(allowed("POST", "http://graphql.anilist.co"))
        // MyAnimeList: reading a user's list
        assertTrue(allowed("GET", "https://api.myanimelist.net/v2/users/someone/animelist?fields=list_status&limit=1000"))
        assertFalse(allowed("GET", "https://api.myanimelist.net/v2/anime/1"))
        assertFalse(allowed("POST", "https://api.myanimelist.net/v2/users/someone/animelist"))
        assertFalse(allowed("PATCH", "https://api.myanimelist.net/v2/anime/1/my_list_status"))
        assertFalse(allowed("GET", "https://api.myanimelist.net.evil.example/v2/users/x/animelist"))
    }

    @Test
    fun googleIsLimitedToSignInAndDriveFolderAndUpload() {
        assertTrue(allowed("POST", "https://oauth2.googleapis.com/device/code"))
        assertTrue(allowed("POST", "https://oauth2.googleapis.com/token"))
        assertFalse(allowed("GET", "https://oauth2.googleapis.com/token"))
        assertFalse(allowed("POST", "https://oauth2.googleapis.com/revoke"))
        assertTrue(allowed("GET", "https://www.googleapis.com/drive/v3/files?q=name%3D%27x%27&fields=files(id)"))
        assertTrue(allowed("POST", "https://www.googleapis.com/drive/v3/files?fields=id"))
        assertTrue(allowed("POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id"))
        // nothing is ever deleted, changed or downloaded
        assertFalse(allowed("DELETE", "https://www.googleapis.com/drive/v3/files/abc"))
        assertFalse(allowed("PATCH", "https://www.googleapis.com/drive/v3/files/abc"))
        assertFalse(allowed("GET", "https://www.googleapis.com/drive/v3/files/abc?alt=media"))
        assertFalse(allowed("POST", "https://www.googleapis.com/drive/v3/files/abc/trash"))
        assertFalse(allowed("GET", "https://www.googleapis.com/oauth2/v1/userinfo"))
        assertFalse(allowed("POST", "http://oauth2.googleapis.com/token"))
    }
}
