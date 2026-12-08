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
 * Simkl, and your own Discord webhook (POST /api/webhooks/... only), are the only other places it may talk to.
 * Note: Trakt cannot limit a login token to read-only, so this protection lives in this code.
 */
object Guard {
    val traktReads = AtomicInteger(0)

    fun check(method: String, url: String) {
        val u = URL(url)
        val m = method.uppercase()
        val host = u.host.lowercase()
        val path = u.path
        if (u.protocol != "https") throw SyncError("Blocked: only https requests are allowed.")
        if (host == "api.trakt.tv") {
            val readOnly = path == "/sync/history" || path == "/sync/last_activities" || path == "/users/settings" ||
                path == "/users/me/watched/movies" || path == "/users/me/watched/shows"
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
        throw SyncError("Blocked: the app only talks to Trakt (read-only), Simkl and your Discord webhook, not $host.")
    }
}
