package com.orewa.traktsimklsync.data.store

import android.content.Context
import android.content.SharedPreferences
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
import com.orewa.traktsimklsync.data.security.Crypto
import com.orewa.traktsimklsync.net.http.SyncError
import java.util.concurrent.ConcurrentHashMap

/**
 * App-private settings that are shared by every account: the Trakt keys and login, sync options and the
 * last-run summary. Secrets (tokens, Trakt client secret, webhook) are encrypted with the Android Keystore
 * (see Crypto). Everything that belongs to one Simkl account (its API key, login, sync memory) lives in
 * SimklAccount / AccountFiles.
 */
object Store {
    val tokenLock = Any()
    private lateinit var p: SharedPreferences

    /** key -> (stored text, decrypted text). Decrypting goes through the Keystore, so it is done once per value. */
    private val plainCache = ConcurrentHashMap<String, Pair<String, String>>()

    private val SECURE_KEYS = listOf(
        "trakt_client_secret", "trakt_access", "trakt_refresh", "discord_webhook",
        "anilist_token"
    )

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        p = app.getSharedPreferences("sync", Context.MODE_PRIVATE)
        StateFiles.init(app)
        migrateToEncrypted()
        // Simkl accounts keep their own settings; an older single-account install is moved into account 1 here.
        SimklAccounts.init(app)
        com.orewa.traktsimklsync.data.export.LetterboxdExport.init(app)
        com.orewa.traktsimklsync.data.export.CloudBackupExport.init(app)
        TitleRules.init(app)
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
    // ---- logins ----
    val traktAccess: String get() = gsSecure("trakt_access")
    val traktRefresh: String get() = gsSecure("trakt_refresh")

    /** 0 = unknown: the login is used until the service answers 401. */
    var traktExpires: Long
        get() = gl("trakt_expires")
        set(v) = pl("trakt_expires", v)

    /** A login is saved (cheap: no decryption). */
    val traktConnected: Boolean get() = gs("trakt_access").isNotEmpty()

    /** A login is saved but cannot be decrypted (the phone's Keystore key changed): reconnect. */
    val traktUnreadable: Boolean get() = traktConnected && traktAccess.isEmpty()

    /**
     * Saved in ONE synchronous write. Trakt refresh tokens are single-use, so losing the new one
     * (for example if Android kills the app right after a refresh) would force a reconnect.
     */
    fun setTraktTokens(access: String, refresh: String, expires: Long) {
        val a = encryptOrFail(access)
        val r = if (refresh.isEmpty()) gs("trakt_refresh") else encryptOrFail(refresh)
        p.edit().putString("trakt_access", a).putString("trakt_refresh", r).putLong("trakt_expires", expires).commit()
    }

    fun clearTrakt() {
        p.edit().remove("trakt_access").remove("trakt_refresh").remove("trakt_expires")
            .remove("trakt_token_redirect").commit()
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

    /** Send to every Simkl account at the same time (each has its own Simkl limits). */
    var parallelAccounts: Boolean
        get() = gb("parallel_accounts", true)
        set(v) = pb("parallel_accounts", v)

    /**
     * Which kind of run was started and has not finished ("sync" / "repair"), or "". Written straight to disk, so when
     * Android or the user kills the app mid-run it is still there next time and the next run says so.
     */
    var interruptedRun: String
        get() = gs("interrupted_run")
        set(v) {
            p.edit().putString("interrupted_run", v).commit()
        }

    /** Also send ratings / the watchlist to Simkl after every successful sync. */
    var syncRatingsWithSync: Boolean
        get() = gb("sync_ratings", false)
        set(v) = pb("sync_ratings", v)
    /** Set when the login came from browser sign-in: the redirect address it must be renewed with. */
    var traktTokenRedirect: String
        get() = gs("trakt_token_redirect")
        set(v) = ps("trakt_token_redirect", v)

    var pkceVerifier: String
        get() = gs("pkce_verifier")
        set(v) = ps("pkce_verifier", v)

    var pkceState: String
        get() = gs("pkce_state")
        set(v) = ps("pkce_state", v)

    var episodeAlerts: Boolean
        get() = gb("episode_alerts", false)
        set(v) = pb("episode_alerts", v)

    var lastEpisodeAlert: String
        get() = gs("last_episode_alert")
        set(v) = ps("last_episode_alert", v)

    var syncDroppedWithSync: Boolean
        get() = gb("sync_dropped", false)
        set(v) = pb("sync_dropped", v)

    /** Folder (a document tree uri) for automatic backups; "" = none chosen. */
    var backupFolder: String
        get() = gs("backup_folder")
        set(v) = ps("backup_folder", v)

    /** 0 = off, 1 = daily, 7 = weekly. */
    var backupEveryDays: Int
        get() = p.getInt("backup_days", 0)
        set(v) {
            p.edit().putInt("backup_days", v).apply()
        }

    var lastAutoBackup: Long
        get() = gl("last_auto_backup")
        set(v) = pl("last_auto_backup", v)

    var loginWarnings: Boolean
        get() = gb("login_warnings", true)
        set(v) = pb("login_warnings", v)

    var updateCheck: Boolean
        get() = gb("update_check", true)
        set(v) = pb("update_check", v)

    var notifiedBuild: Long
        get() = gl("notified_build")
        set(v) = pl("notified_build", v)

    var amoled: Boolean
        get() = gb("amoled", false)
        set(v) = pb("amoled", v)

    var appLock: Boolean
        get() = gb("app_lock", false)
        set(v) = pb("app_lock", v)

    var syncWatchlistWithSync: Boolean
        get() = gb("sync_watchlist", false)
        set(v) = pb("sync_watchlist", v)

    /** Retry unmatched titles in other forms Simkl accepts. */
    var rescueAnime: Boolean
        get() = gb("rescue_anime", true)
        set(v) = pb("rescue_anime", v)

    /** Daily background sync (only runs after the first full sync). */
    var autoSync: Boolean
        get() = gb("auto_sync", false)
        set(v) = pb("auto_sync", v)

    /** The last answer of Trakt's /users/me/stats (JSON text) and when it was read (seconds); shown on the dashboard. */
    var traktStats: String
        get() = gs("trakt_stats")
        set(v) = ps("trakt_stats", v)
    var traktStatsAt: Long
        get() = p.getLong("trakt_stats_at", 0L)
        set(v) {
            p.edit().putLong("trakt_stats_at", v).apply()
        }

    /** Hours between auto-syncs: 6, 12 or 24. */
    var autoIntervalHours: Int
        get() = p.getInt("auto_interval_h", 24).let { if (it == 6 || it == 12) it else 24 }
        set(v) {
            p.edit().putInt("auto_interval_h", v).apply()
        }

    /** Auto-sync only while the phone is charging. */
    var autoCharging: Boolean
        get() = gb("auto_charging", false)
        set(v) = pb("auto_charging", v)

    /** No notification after an auto-sync that found nothing new (problems are always shown). */
    var autoQuietNoChange: Boolean
        get() = gb("auto_quiet", false)
        set(v) = pb("auto_quiet", v)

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

    // ---- last run summary (all accounts together) ----
    /** When the last real sync finished, and what it added in total (every Simkl account added up). */
    var lastSync: String
        get() = gs("last_sync")
        set(v) = ps("last_sync", v)
    var lastMovies: Long
        get() = gl("last_movies")
        set(v) = pl("last_movies", v)
    var lastEpisodes: Long
        get() = gl("last_episodes")
        set(v) = pl("last_episodes", v)

    /** The one-line result of the last real sync, shown on the Sync tab. */
    var lastMessage: String
        get() = gs("last_message")
        set(v) = ps("last_message", v)

    /** Which Trakt account the saved sync memory belongs to; a different account resets the memory. */
    var traktAccountId: String
        get() = gs("trakt_account")
        set(v) = ps("trakt_account", v)

    // ---- anime backup (AniList, MyAnimeList, Trakt -> one .zip file) ----
    var anilistUser: String
        get() = gs("anilist_user")
        set(v) = ps("anilist_user", v)

    /** Optional: only needed to include private AniList entries. Encrypted. */
    var anilistToken: String
        get() = gsSecure("anilist_token")
        set(v) = psSecure("anilist_token", v)
    var malUser: String
        get() = gs("mal_user")
        set(v) = ps("mal_user", v)
    var malClientId: String
        get() = gs("mal_client_id")
        set(v) = ps("mal_client_id", v)
    /** Include the Trakt data in the anime backup (when Trakt is connected). */
    var backupTrakt: Boolean
        get() = gb("backup_trakt", true)
        set(v) = pb("backup_trakt", v)

    /** When the last fully successful anime backup was made ("2026-12-10 14:30"), and the one-line result of the last run. */
    var lastBackup: String
        get() = gs("last_backup")
        set(v) = ps("last_backup", v)
    var lastBackupMessage: String
        get() = gs("last_backup_message")
        set(v) = ps("last_backup_message", v)
}
