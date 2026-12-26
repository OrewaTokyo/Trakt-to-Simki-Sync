package com.orewa.traktsimklsync.data.accounts

import com.orewa.traktsimklsync.core.engine.Filter
import android.content.SharedPreferences
import com.orewa.traktsimklsync.data.security.Crypto
import com.orewa.traktsimklsync.net.http.SyncError
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * One Simkl account the app syncs to. Every account has its OWN Simkl API key (Client ID), login, plan,
 * sync memory files and "how far Trakt was read" markers, so two accounts never disturb each other.
 * Tokens are encrypted with the Android Keystore (see Crypto).
 */
class SimklAccount internal constructor(val id: String, private val p: SharedPreferences, dir: File) {
    /** The sync memory files of this account (plays sent, unmatched titles, Verify result...). */
    val files = AccountFiles(this, dir)

    /** key -> (stored text, decrypted text): the Keystore is asked once per value. */
    private val plainCache = ConcurrentHashMap<String, Pair<String, String>>()

    private fun gs(k: String): String = p.getString(k, "") ?: ""
    private fun ps(k: String, v: String) {
        p.edit().putString(k, v).apply()
    }

    private fun gl(k: String): Long = p.getLong(k, 0L)
    private fun pl(k: String, v: Long) {
        p.edit().putLong(k, v).apply()
    }

    private fun gsSecure(k: String): String {
        val raw = p.getString(k, "") ?: ""
        if (raw.isEmpty()) return ""
        val hit = plainCache[k]
        if (hit != null && hit.first == raw) return hit.second
        val plain = Crypto.decrypt(raw) ?: ""
        plainCache[k] = Pair(raw, plain)
        return plain
    }

    private fun encryptOrFail(v: String): String =
        Crypto.encrypt(v) ?: throw SyncError(
            "This phone's secure storage is not working, so logins cannot be saved safely. " +
                "Restart the phone and try again."
        )

    /** Older versions saved the login as plain text (and the account copy may carry that over). Encrypt it once. */
    internal fun migrateSecrets() {
        val ed = p.edit()
        var changed = false
        for (k in listOf("access", "refresh")) {
            val raw = gs(k)
            if (raw.isNotEmpty() && !Crypto.isEncrypted(raw)) {
                val enc = Crypto.encrypt(raw)
                if (enc != null) {
                    ed.putString(k, enc)
                    changed = true
                }
            }
        }
        if (changed) ed.commit()
    }

    // ---- identity ----
    /** The name shown on screen. Never empty. */
    var label: String
        get() = gs("label").ifEmpty { "Simkl account" }
        set(v) = ps("label", v.trim())

    /** This account's own Simkl API key. */
    var clientId: String
        get() = gs("client_id")
        set(v) = ps("client_id", v)

    // ---- login ----
    val access: String get() = gsSecure("access")
    val refresh: String get() = gsSecure("refresh")

    /** 0 = unknown: the login is used until Simkl answers 401. */
    var expires: Long
        get() = gl("expires")
        set(v) = pl("expires", v)

    /** A login is saved (cheap: no decryption). */
    val connected: Boolean get() = gs("access").isNotEmpty()

    /** A login is saved but cannot be decrypted (the phone's Keystore key changed): reconnect. */
    val unreadable: Boolean get() = connected && access.isEmpty()

    /** Saved in ONE synchronous write, so a refreshed login is never half-saved. */
    fun setTokens(access: String, refresh: String, expires: Long) {
        val a = encryptOrFail(access)
        val r = if (refresh.isEmpty()) gs("refresh") else encryptOrFail(refresh)
        p.edit().putString("access", a).putString("refresh", r).putLong("expires", expires).commit()
    }

    fun clearTokens() {
        p.edit().remove("access").remove("refresh").remove("expires").commit()
    }

    // ---- what Simkl said about this account ----
    /** The Simkl user id (used to notice a different user signing in, or the same user added twice). */
    var simklUserId: String
        get() = gs("simkl_user")
        set(v) = ps("simkl_user", v)
    var plan: String
        get() = gs("plan")
        set(v) = ps("plan", v)

    /** Simkl's own "requests left today" figure from its last answer, and the day it was read (US Eastern). */
    var requestsLeft: Int
        get() = p.getInt("left", -1)
        set(v) {
            p.edit().putInt("left", v).putString("left_day", com.orewa.traktsimklsync.data.store.Usage.today()).apply()
        }
    val requestsLeftDay: String get() = gs("left_day")

    /** The daily allowance Simkl reports for this user (X-RateLimit-Limit), or 0 until it has been seen. */
    var requestsLimit: Int
        get() = p.getInt("daily_limit", 0)
        set(v) {
            if (v > 0) p.edit().putInt("daily_limit", v).apply()
        }

    /** The daily allowance: what Simkl reported, else what the plan normally gets. */
    val dailyAllowance: Int
        get() = if (requestsLimit > 0) requestsLimit else com.orewa.traktsimklsync.net.simkl.Simkl.dailyQuota(plan)

    // ---- how far Trakt was read for THIS account ----
    /** Trakt's "last watched" marker from this account's last COMPLETE sync; lets us skip re-reading history. */
    var traktHistoryStamp: String
        get() = gs("stamp")
        set(v) = ps("stamp", v)

    /** The newest Trakt play (UTC) already handled for this account. "" = never fully synced. */
    var traktCursor: String
        get() = gs("cursor")
        set(v) = ps("cursor", v)

    /** When the full Trakt list was last read for this account (epoch seconds). */
    var lastFullRead: Long
        get() = gl("last_full_read")
        set(v) = pl("last_full_read", v)

    /** Forget only the cache marker: the next sync re-reads the full Trakt list (already-sent plays are skipped). */
    var filter: Filter
        get() = Filter(
            p.getBoolean("f_movies", true), p.getBoolean("f_shows", true), p.getBoolean("f_anime", true),
            gs("f_from"), gs("f_to")
        )
        set(v) {
            p.edit().putBoolean("f_movies", v.movies).putBoolean("f_shows", v.shows).putBoolean("f_anime", v.anime)
                .putString("f_from", v.from).putString("f_to", v.to).apply()
        }

    fun resetCursor() {
        traktHistoryStamp = ""
        traktCursor = ""
    }

    // ---- last result and counters ----
    var lastSync: String
        get() = gs("last_sync")
        set(v) = ps("last_sync", v)
    var lastMovies: Long
        get() = gl("last_movies")
        set(v) = pl("last_movies", v)
    var lastEpisodes: Long
        get() = gl("last_episodes")
        set(v) = pl("last_episodes", v)
    var lastMessage: String
        get() = gs("last_message")
        set(v) = ps("last_message", v)
    var syncedCount: Long
        get() = gl("synced_count")
        set(v) = pl("synced_count", v)
    var unmatchedCount: Long
        get() = gl("unmatched_count")
        set(v) = pl("unmatched_count", v)
    var unmatchedTitleCount: Long
        get() = gl("unmatched_title_count")
        set(v) = pl("unmatched_title_count", v)
    var gapCount: Long
        get() = gl("gap_count")
        set(v) = pl("gap_count", v)

    /** True once a Verify result has been saved for this account. */
    var hasVerify: Boolean
        get() = p.getBoolean("has_verify", false)
        set(v) {
            p.edit().putBoolean("has_verify", v).apply()
        }

    /** Short text for lists: the name and, when known, the plan. */
    fun describe(): String = if (plan.isEmpty()) label else "$label (${plan.uppercase()})"

    internal fun wipePrefs() {
        p.edit().clear().commit()
    }
}
