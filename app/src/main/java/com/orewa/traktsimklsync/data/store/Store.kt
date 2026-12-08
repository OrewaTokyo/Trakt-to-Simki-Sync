package com.orewa.traktsimklsync.data.store

import android.content.Context
import android.content.SharedPreferences
import com.orewa.traktsimklsync.data.security.Crypto
import com.orewa.traktsimklsync.net.http.SyncError
import java.util.concurrent.ConcurrentHashMap

/**
 * App-private settings: API keys, login tokens, options and counters. Secrets (tokens, Trakt client secret,
 * webhook) are encrypted with the Android Keystore (see Crypto). Files with the sync memory are in StateFiles.
 */
object Store {
    val tokenLock = Any()
    private lateinit var p: SharedPreferences

    /** key -> (stored text, decrypted text). Decrypting goes through the Keystore, so it is done once per value. */
    private val plainCache = ConcurrentHashMap<String, Pair<String, String>>()

    private val SECURE_KEYS = listOf(
        "trakt_client_secret", "trakt_access", "trakt_refresh", "simkl_access", "simkl_refresh", "discord_webhook"
    )

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        p = app.getSharedPreferences("sync", Context.MODE_PRIVATE)
        StateFiles.init(app)
        migrateToEncrypted()
    }

    /** Older versions saved secrets as plain text. Encrypt them once. */
    private fun migrateToEncrypted() {
        val ed = p.edit()
        var changed = false
        for (k in SECURE_KEYS) {
            val raw = p.getString(k, "") ?: ""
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

    private fun gs(k: String): String = p.getString(k, "") ?: ""
    private fun ps(k: String, v: String) {
        p.edit().putString(k, v).apply()
    }

    private fun gsSecure(k: String): String {
        val raw = p.getString(k, "") ?: ""
        if (raw.isEmpty()) return ""
        val hit = plainCache[k]
        if (hit != null && hit.first == raw) return hit.second
        // A value that cannot be decrypted is remembered as empty too, so the Keystore is not asked again and again.
        val plain = Crypto.decrypt(raw) ?: ""
        plainCache[k] = Pair(raw, plain)
        return plain
    }

    private fun encryptOrFail(v: String): String =
        Crypto.encrypt(v) ?: throw SyncError(
            "This phone's secure storage is not working, so logins cannot be saved safely. " +
                "Restart the phone and try again."
        )

    private fun psSecure(k: String, v: String) {
        p.edit().putString(k, if (v.isEmpty()) "" else encryptOrFail(v)).apply()
    }

    private fun gl(k: String): Long = p.getLong(k, 0L)
    private fun pl(k: String, v: Long) {
        p.edit().putLong(k, v).apply()
    }

    private fun gb(k: String, d: Boolean): Boolean = p.getBoolean(k, d)
    private fun pb(k: String, v: Boolean) {
        p.edit().putBoolean(k, v).apply()
    }

    // ---- keys ----
    var traktClientId: String
        get() = gs("trakt_client_id")
        set(v) = ps("trakt_client_id", v)
    var traktClientSecret: String
        get() = gsSecure("trakt_client_secret")
        set(v) = psSecure("trakt_client_secret", v)

    /** Only used when refreshing the Trakt login, and only if the user set one. */
    var traktRedirect: String
        get() = gs("trakt_redirect")
        set(v) = ps("trakt_redirect", v)
    var simklClientId: String
        get() = gs("simkl_client_id")
        set(v) = ps("simkl_client_id", v)

    // ---- logins ----
    val traktAccess: String get() = gsSecure("trakt_access")
    val traktRefresh: String get() = gsSecure("trakt_refresh")

    /** 0 = unknown: the login is used until the service answers 401. */
    var traktExpires: Long
        get() = gl("trakt_expires")
        set(v) = pl("trakt_expires", v)

    val simklAccess: String get() = gsSecure("simkl_access")
    val simklRefresh: String get() = gsSecure("simkl_refresh")
    var simklExpires: Long
        get() = gl("simkl_expires")
        set(v) = pl("simkl_expires", v)

    /** A login is saved (cheap: no decryption). */
    val traktConnected: Boolean get() = gs("trakt_access").isNotEmpty()
    val simklConnected: Boolean get() = gs("simkl_access").isNotEmpty()

    /** A login is saved but cannot be decrypted (the phone's Keystore key changed): reconnect. */
    val traktUnreadable: Boolean get() = traktConnected && traktAccess.isEmpty()
    val simklUnreadable: Boolean get() = simklConnected && simklAccess.isEmpty()

    /**
     * Saved in ONE synchronous write. Trakt refresh tokens are single-use, so losing the new one
     * (for example if Android kills the app right after a refresh) would force a reconnect.
     */
    fun setTraktTokens(access: String, refresh: String, expires: Long) {
        val a = encryptOrFail(access)
        val r = if (refresh.isEmpty()) gs("trakt_refresh") else encryptOrFail(refresh)
        p.edit().putString("trakt_access", a).putString("trakt_refresh", r).putLong("trakt_expires", expires).commit()
    }

    fun setSimklTokens(access: String, refresh: String, expires: Long) {
        val a = encryptOrFail(access)
        val r = if (refresh.isEmpty()) gs("simkl_refresh") else encryptOrFail(refresh)
        p.edit().putString("simkl_access", a).putString("simkl_refresh", r).putLong("simkl_expires", expires).commit()
    }

    fun clearTrakt() {
        p.edit().remove("trakt_access").remove("trakt_refresh").remove("trakt_expires").commit()
    }

    fun clearSimkl() {
        p.edit().remove("simkl_access").remove("simkl_refresh").remove("simkl_expires").commit()
    }

    // ---- options ----
    /** Trakt numbers anime episodes the TVDB way; tell Simkl so. */
    var useTvdbAnime: Boolean
        get() = gb("tvdb_anime", true)
        set(v) = pb("tvdb_anime", v)

    /** Discord webhook URL for sync reports. It acts like a password for the channel, so it is encrypted. */
    var discordWebhook: String
        get() = gsSecure("discord_webhook")
        set(v) = psSecure("discord_webhook", v)

    /** Send a Discord report even when nothing new was found (off by default: it would post every day). */
    var discordOnIdle: Boolean
        get() = gb("discord_idle", false)
        set(v) = pb("discord_idle", v)

    /** Retry unmatched titles in other forms Simkl accepts. */
    var rescueAnime: Boolean
        get() = gb("rescue_anime", true)
        set(v) = pb("rescue_anime", v)

    /** Daily background sync (only runs after the first full sync). */
    var autoSync: Boolean
        get() = gb("auto_sync", false)
        set(v) = pb("auto_sync", v)

    /** Auto-sync only on unmetered networks (Wi-Fi). */
    var autoWifiOnly: Boolean
        get() = gb("auto_wifi_only", true)
        set(v) = pb("auto_wifi_only", v)

    /** How often the full Trakt history is re-read to catch back-dated plays: 7, 30, or 0 = only on request. */
    var deepCheckDays: Int
        get() = p.getInt("deep_check_days", 7)
        set(v) {
            p.edit().putInt("deep_check_days", v).apply()
        }

    // ---- counters and markers ----
    /** When the full Trakt list was last read (epoch seconds). */
    var lastFullRead: Long
        get() = gl("last_full_read")
        set(v) = pl("last_full_read", v)

    var lastSync: String
        get() = gs("last_sync")
        set(v) = ps("last_sync", v)
    var lastMovies: Long
        get() = gl("last_movies")
        set(v) = pl("last_movies", v)
    var lastEpisodes: Long
        get() = gl("last_episodes")
        set(v) = pl("last_episodes", v)

    /** Simkl's own "requests left today" figure from its last answer, and the day it was read (US Eastern). */
    var simklLeft: Int
        get() = p.getInt("simkl_left", -1)
        set(v) {
            p.edit().putInt("simkl_left", v).putString("simkl_left_day", Usage.today()).apply()
        }
    val simklLeftDay: String get() = gs("simkl_left_day")

    /** The one-line result of the last real sync, shown on the Sync tab. */
    var lastMessage: String
        get() = gs("last_message")
        set(v) = ps("last_message", v)
    var syncedCount: Long
        get() = gl("synced_count")
        set(v) = pl("synced_count", v)

    /** Which accounts the saved sync memory belongs to; a different account resets the memory. */
    var traktAccountId: String
        get() = gs("trakt_account")
        set(v) = ps("trakt_account", v)
    var simklAccountId: String
        get() = gs("simkl_account")
        set(v) = ps("simkl_account", v)
    var simklPlan: String
        get() = gs("simkl_plan")
        set(v) = ps("simkl_plan", v)

    /** Trakt's "last watched" marker from the last COMPLETE sync; lets us skip re-reading history. */
    var traktHistoryStamp: String
        get() = gs("trakt_history_stamp")
        set(v) = ps("trakt_history_stamp", v)

    /**
     * The newest Trakt play (UTC) already handled by a COMPLETE sync. Later syncs ask Trakt only for plays
     * since this date instead of reading the whole history again. "" = never synced.
     */
    var traktCursor: String
        get() = gs("trakt_cursor")
        set(v) = ps("trakt_cursor", v)
    var unmatchedCount: Long
        get() = gl("unmatched_count")
        set(v) = pl("unmatched_count", v)
    var unmatchedTitleCount: Long
        get() = gl("unmatched_title_count")
        set(v) = pl("unmatched_title_count", v)
    var gapCount: Long
        get() = gl("gap_count")
        set(v) = pl("gap_count", v)

    /** True once a Verify result has been saved. */
    var hasVerify: Boolean
        get() = gb("has_verify", false)
        set(v) = pb("has_verify", v)

    /** Forget only the cache marker: the next sync re-reads the full Trakt list (already-sent plays are skipped). */
    fun resetCursor() {
        traktHistoryStamp = ""
        traktCursor = ""
    }
}
