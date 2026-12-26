package com.orewa.traktsimklsync.net.http

import org.json.JSONObject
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
 * The anime backup adds a few more, each limited to what the backup needs:
 *  - api.trakt.tv: more GET reads of your own lists (ratings, watchlist, collection, favorites, custom lists).
 *  - graphql.anilist.co: POST of the one fixed list query. api.myanimelist.net: GET of a user's list.
 * Note: Trakt cannot limit a login token to read-only, so this protection lives in this code.
 */
object Guard {
    val traktReads = AtomicInteger(0)

    /** Extra Trakt reads used only by the anime backup, the ratings / watchlist sync and the dashboard numbers (plain GETs of your own lists). */
    private val TRAKT_BACKUP_READS = setOf(
        "/users/me/ratings", "/users/me/watchlist", "/users/me/collection/movies",
        "/users/me/collection/shows", "/users/me/favorites", "/users/me/lists", "/users/me/stats", "/users/hidden/dropped"
    )
    private val TRAKT_LIST_ITEMS = Regex("^/users/me/lists/[0-9]+/items\$")

    /**
     * AniList is a GraphQL API: reads and writes are both POSTs to the same address, so the address alone cannot tell
     * them apart. The body of a request to it must be a plain "query" document, never a "mutation".
     */
    private val TRAKT_CALENDAR = Regex("^/calendars/my/shows/\\d{4}-\\d{2}-\\d{2}/\\d{1,2}\$")

    fun checkBody(url: String, body: Any?) {
        if (!url.startsWith("https://graphql.anilist.co")) return
        val doc = try {
            JSONObject(body?.toString() ?: "").optString("query", "")
        } catch (e: Exception) {
            ""
        }
        val t = doc.trimStart()
        if (!t.startsWith("query") || t.contains("mutation", ignoreCase = true)) {
            throw SyncError("Blocked: this app only sends read queries to AniList.")
        }
    }

    fun check(method: String, url: String) {
        val u = URL(url)
        val m = method.uppercase()
        val host = u.host.lowercase()
        val path = u.path
        if (u.protocol != "https") throw SyncError("Blocked: only https requests are allowed.")
        if (host == "api.trakt.tv") {
            val readOnly = path == "/sync/history" || path == "/sync/last_activities" || path == "/users/settings" ||
                path == "/users/me/watched/movies" || path == "/users/me/watched/shows" ||
                path in TRAKT_BACKUP_READS || TRAKT_LIST_ITEMS.matches(path) ||
                TRAKT_CALENDAR.matches(path)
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
        if (host == "api.github.com") {
            if (m == "GET" && path == "/repos/OrewaTokyo/Trakt-to-Simki-Sync/releases/latest") return
            throw SyncError("Blocked: this app only reads its own release list from GitHub, not $m $path.")
        }
        // ---- anime backup ----
        if (host == "graphql.anilist.co") {
            if (m == "POST" && (path == "" || path == "/")) return
            throw SyncError("Blocked: this app only sends its list query to AniList, not $m $path.")
        }
        if (host == "api.myanimelist.net") {
            if (m == "GET" && path.startsWith("/v2/users/")) return
            throw SyncError("Blocked: this app only reads user lists from MyAnimeList, not $m $path.")
        }
        throw SyncError(
            "Blocked: the app only talks to Trakt (read-only), Simkl, your Discord webhook and, for the anime backup, " +
                "AniList and MyAnimeList (reads only), not $host."
        )
    }
}
