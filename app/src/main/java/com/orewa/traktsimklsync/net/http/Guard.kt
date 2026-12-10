package com.orewa.traktsimklsync.net.http

import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/**
 * Read-only safeguard for Trakt. Every request in the app goes through Net, which runs this
 * check first, so nothing can write to or change a Trakt account:
 *  - api.trakt.tv: ONLY these reads: GET /sync/history, /sync/last_activities, /users/settings,
 *    /users/me/watched/movies and /users/me/watched/shows.
 *  - auth.trakt.tv: ONLY the sign-in calls (device code, device token, token refresh).
 *  - any other Trakt address, any non-https address, and any unknown host is blocked.
 * Simkl, and your own Discord webhook (POST /api/webhooks/... only), are the other places it may talk to.
 * Cloud backup adds a few more, each limited to what the backup needs:
 *  - api.trakt.tv: more GET reads of your own lists (ratings, watchlist, collection, favorites, custom lists).
 *  - graphql.anilist.co: POST of the one fixed list query. api.myanimelist.net: GET of a user's list.
 *  - oauth2.googleapis.com: Google sign-in only. www.googleapis.com: Drive folder lookup/creation and file upload
 *    only (no delete, no update, no download).
 * Note: Trakt cannot limit a login token to read-only, so this protection lives in this code.
 */
object Guard {
    val traktReads = AtomicInteger(0)

    /** Extra Trakt reads used only by Cloud backup (plain GETs of your own lists). */
    private val TRAKT_BACKUP_READS = setOf(
        "/users/me/ratings", "/users/me/watchlist", "/users/me/collection/movies",
        "/users/me/collection/shows", "/users/me/favorites", "/users/me/lists"
    )
    private val TRAKT_LIST_ITEMS = Regex("^/users/me/lists/[0-9]+/items\$")

    fun check(method: String, url: String) {
        val u = URL(url)
        val m = method.uppercase()
        val host = u.host.lowercase()
        val path = u.path
        if (u.protocol != "https") throw SyncError("Blocked: only https requests are allowed.")
        if (host == "api.trakt.tv") {
            val readOnly = path == "/sync/history" || path == "/sync/last_activities" || path == "/users/settings" ||
                path == "/users/me/watched/movies" || path == "/users/me/watched/shows" ||
                path in TRAKT_BACKUP_READS || TRAKT_LIST_ITEMS.matches(path)
            if (m == "GET" && readOnly) {
                traktReads.incrementAndGet()
                return
            }
            throw SyncError("Blocked: this app is read-only on Trakt (tried $m $path).")
        }
        if (host == "auth.trakt.tv") {
            val signIn = path == "/oauth/device/code" || path == "/oauth/device/token" || path == "/oauth/token"
            if (m == "POST" && signIn) return
            throw SyncError("Blocked: this app only uses Trakt sign-in, not $m $path.")
        }
        if (host == "discord.com" || host == "discordapp.com") {
            if (m == "POST" && path.startsWith("/api/webhooks/")) return
            throw SyncError("Blocked: this app only posts reports to your Discord webhook.")
        }
        if (host.contains("trakt")) throw SyncError("Blocked: unexpected Trakt address $host.")
        if (host == "api.simkl.com") return
        // ---- Cloud backup ----
        if (host == "graphql.anilist.co") {
            if (m == "POST" && (path == "" || path == "/")) return
            throw SyncError("Blocked: this app only sends its list query to AniList, not $m $path.")
        }
        if (host == "api.myanimelist.net") {
            if (m == "GET" && path.startsWith("/v2/users/")) return
            throw SyncError("Blocked: this app only reads user lists from MyAnimeList, not $m $path.")
        }
        if (host == "oauth2.googleapis.com") {
            if (m == "POST" && (path == "/device/code" || path == "/token")) return
            throw SyncError("Blocked: this app only uses Google sign-in, not $m $path.")
        }
        if (host == "www.googleapis.com") {
            val drive = (m == "GET" && path == "/drive/v3/files") ||
                (m == "POST" && (path == "/drive/v3/files" || path == "/upload/drive/v3/files"))
            if (drive) return
            throw SyncError("Blocked: this app only looks up folders and uploads backup files on Google Drive, not $m $path.")
        }
        throw SyncError(
            "Blocked: the app only talks to Trakt (read-only), Simkl, your Discord webhook and, for Cloud backup, " +
                "AniList, MyAnimeList and your Google Drive, not $host."
        )
    }
}
