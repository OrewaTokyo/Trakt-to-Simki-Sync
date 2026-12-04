package com.orewa.traktsimklsync

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/**
 * App-private storage: API keys, login tokens, and which Trakt plays were already sent.
 * Secrets (tokens, Trakt client secret) are encrypted with the Android Keystore (see Crypto).
 */
object Store {
    val tokenLock = Any()
    private lateinit var p: SharedPreferences
    private lateinit var idsFile: File

    private val SECURE_KEYS = listOf(
        "trakt_client_secret", "trakt_access", "trakt_refresh", "simkl_access", "simkl_refresh", "discord_webhook"
    )

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        p = app.getSharedPreferences("sync", Context.MODE_PRIVATE)
        idsFile = File(app.filesDir, "synced_ids.txt")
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
                if (enc != raw) {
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
        return Crypto.decrypt(raw) ?: ""
    }

    private fun psSecure(k: String, v: String) {
        p.edit().putString(k, if (v.isEmpty()) "" else Crypto.encrypt(v)).apply()
    }

    private fun gl(k: String): Long = p.getLong(k, 0L)
    private fun pl(k: String, v: Long) {
        p.edit().putLong(k, v).apply()
    }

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

    val traktAccess: String get() = gsSecure("trakt_access")
    val traktRefresh: String get() = gsSecure("trakt_refresh")
    var traktExpires: Long
        get() = gl("trakt_expires")
        set(v) = pl("trakt_expires", v)

    val simklAccess: String get() = gsSecure("simkl_access")
    val simklRefresh: String get() = gsSecure("simkl_refresh")
    var simklExpires: Long
        get() = gl("simkl_expires")
        set(v) = pl("simkl_expires", v)

    /**
     * Saved in ONE synchronous write. Trakt refresh tokens are single-use, so losing the new one
     * (for example if Android kills the app right after a refresh) would force a reconnect.
     */
    fun setTraktTokens(access: String, refresh: String, expires: Long) {
        p.edit()
            .putString("trakt_access", Crypto.encrypt(access))
            .putString("trakt_refresh", Crypto.encrypt(refresh))
            .putLong("trakt_expires", expires)
            .commit()
    }

    fun setSimklTokens(access: String, refresh: String, expires: Long) {
        p.edit()
            .putString("simkl_access", Crypto.encrypt(access))
            .putString("simkl_refresh", Crypto.encrypt(refresh))
            .putLong("simkl_expires", expires)
            .commit()
    }

    /** Trakt numbers anime episodes the TVDB way; tell Simkl so. */
    var useTvdbAnime: Boolean
        get() = p.getBoolean("tvdb_anime", true)
        set(v) {
            p.edit().putBoolean("tvdb_anime", v).apply()
        }

    /** Discord webhook URL for sync reports. It acts like a password for the channel, so it is encrypted. */
    var discordWebhook: String
        get() = gsSecure("discord_webhook")
        set(v) = psSecure("discord_webhook", v)

    /** Send a Discord report even when nothing new was found. */
    var discordOnIdle: Boolean
        get() = p.getBoolean("discord_idle", true)
        set(v) {
            p.edit().putBoolean("discord_idle", v).apply()
        }

    /** Retry unmatched anime once with the other season numbering (TVDB flag flipped). */
    var rescueAnime: Boolean
        get() = p.getBoolean("rescue_anime", true)
        set(v) {
            p.edit().putBoolean("rescue_anime", v).apply()
        }

    /** Daily background sync (only runs after the first full sync). */
    var autoSync: Boolean
        get() = p.getBoolean("auto_sync", false)
        set(v) {
            p.edit().putBoolean("auto_sync", v).apply()
        }

    /** Auto-sync only on unmetered networks (Wi-Fi). */
    var autoWifiOnly: Boolean
        get() = p.getBoolean("auto_wifi_only", true)
        set(v) {
            p.edit().putBoolean("auto_wifi_only", v).apply()
        }

    /** When the full Trakt list was last read (epoch seconds). Used for the weekly deep check. */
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
     * Sync cache: the newest Trakt play (UTC) already handled by a COMPLETE sync. Later syncs ask Trakt
     * only for plays since this date instead of reading the whole history again. "" = never synced.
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

    fun clearTrakt() {
        p.edit().remove("trakt_access").remove("trakt_refresh").remove("trakt_expires").commit()
    }

    fun clearSimkl() {
        p.edit().remove("simkl_access").remove("simkl_refresh").remove("simkl_expires").commit()
    }

    private fun unmatchedFile(): File = File(idsFile.parentFile, "unmatched_ids.txt")
    private fun titlesFile(): File = File(idsFile.parentFile, "unmatched_titles.txt")

    private fun loadIds(f: File): HashSet<Long> {
        val s = HashSet<Long>()
        if (f.exists()) {
            f.forEachLine { line ->
                val v = line.trim().toLongOrNull()
                if (v != null) {
                    s.add(v)
                }
            }
        }
        return s
    }

    private fun saveIds(f: File, s: Set<Long>) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.bufferedWriter().use { w ->
            for (v in s) {
                w.write(v.toString())
                w.newLine()
            }
        }
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    private fun gapsFile(): File = File(idsFile.parentFile, "verify_gaps.txt")
    private fun overridesFile(): File = File(idsFile.parentFile, "numbering_overrides.txt")
    private fun modesFile(): File = File(idsFile.parentFile, "retry_modes.txt")
    private fun verifyFile(): File = File(idsFile.parentFile, "last_verify.txt")

    /** Shows that only matched on Simkl after switching the season numbering; sent that way from now on. */
    fun loadOverrides(): HashSet<String> {
        val s = HashSet<String>()
        val f = overridesFile()
        if (f.exists()) {
            f.forEachLine { line ->
                val v = line.trim()
                if (v.isNotEmpty()) {
                    s.add(v)
                }
            }
        }
        return s
    }

    fun saveOverrides(s: Set<String>) {
        try {
            overridesFile().writeText(s.joinToString("\n"))
        } catch (e: Exception) {
            // not essential
        }
    }

    /**
     * Shows that only matched on Simkl with a retry form ("episode-ids" or "no-specials"), as
     * "show:<trakt id>" -> form. Later syncs send them that way from the start.
     */
    fun loadRetryModes(): HashMap<String, String> {
        val m = HashMap<String, String>()
        val f = modesFile()
        if (f.exists()) {
            f.forEachLine { line ->
                val i = line.indexOf('\t')
                if (i > 0) {
                    val k = line.substring(0, i).trim()
                    val v = line.substring(i + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        m[k] = v
                    }
                }
            }
        }
        return m
    }

    fun saveRetryModes(m: Map<String, String>) {
        try {
            modesFile().writeText(m.entries.joinToString("\n") { it.key + "\t" + it.value })
        } catch (e: Exception) {
            // not essential
        }
    }

    /** Titles Verify found gaps in ("movie:<trakt id>" / "show:<trakt id>"), for the one-tap repair. */
    fun loadGapKeys(): HashSet<String> {
        val s = HashSet<String>()
        val f = gapsFile()
        if (f.exists()) {
            f.forEachLine { line ->
                val v = line.trim()
                if (v.isNotEmpty()) {
                    s.add(v)
                }
            }
        }
        return s
    }

    fun saveGapKeys(s: Set<String>) {
        try {
            gapsFile().writeText(s.joinToString("\n"))
        } catch (e: Exception) {
            // not essential
        }
        gapCount = s.size.toLong()
    }

    var gapCount: Long
        get() = gl("gap_count")
        set(v) = pl("gap_count", v)

    /** True once a Verify result has been saved. */
    var hasVerify: Boolean
        get() = p.getBoolean("has_verify", false)
        set(v) {
            p.edit().putBoolean("has_verify", v).apply()
        }

    fun saveVerify(text: String) {
        try {
            verifyFile().writeText(text)
            hasVerify = true
        } catch (e: Exception) {
            // not essential
        }
    }

    fun loadVerify(): String {
        return try {
            val f = verifyFile()
            if (f.exists()) f.readText() else ""
        } catch (e: Exception) {
            ""
        }
    }

    private fun logFile(): File = File(idsFile.parentFile, "last_log.txt")

    /** Keeps the log of the last real sync, so it is still there after Android closes the app. */
    fun saveLastLog(text: String) {
        try {
            logFile().writeText(text)
        } catch (e: Exception) {
            // not essential
        }
    }

    fun loadLastLog(): String {
        return try {
            val f = logFile()
            if (f.exists()) f.readText() else ""
        } catch (e: Exception) {
            ""
        }
    }

    fun loadSynced(): HashSet<Long> = loadIds(idsFile)

    fun saveSynced(s: Set<Long>) {
        saveIds(idsFile, s)
        syncedCount = s.size.toLong()
    }

    /** Plays Simkl could not match. They are not re-sent every sync (that only wastes requests). */
    fun loadUnmatched(): HashSet<Long> = loadIds(unmatchedFile())

    fun saveUnmatched(s: Set<Long>) {
        saveIds(unmatchedFile(), s)
        unmatchedCount = s.size.toLong()
    }

    /** Titles Simkl could not match, with how many plays each has (shown in Settings). */
    fun loadUnmatchedTitles(): LinkedHashMap<String, Int> {
        val m = LinkedHashMap<String, Int>()
        val f = titlesFile()
        if (f.exists()) {
            f.forEachLine { line ->
                val i = line.indexOf('\t')
                if (i > 0) {
                    val c = line.substring(0, i).toIntOrNull()
                    val t = line.substring(i + 1)
                    if (c != null && t.isNotEmpty()) {
                        m[t] = c
                    }
                }
            }
        }
        return m
    }

    fun saveUnmatchedTitles(m: Map<String, Int>) {
        val f = titlesFile()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.bufferedWriter().use { w ->
            for ((t, c) in m) {
                w.write(c.toString() + "\t" + t)
                w.newLine()
            }
        }
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
        unmatchedTitleCount = m.size.toLong()
    }

    fun clearUnmatched() {
        unmatchedFile().delete()
        titlesFile().delete()
        unmatchedCount = 0L
        unmatchedTitleCount = 0L
        traktHistoryStamp = ""
        traktCursor = ""
    }

    /** Forget only the cache marker: the next sync re-reads the full Trakt list (already-sent plays are skipped). */
    fun resetCursor() {
        traktHistoryStamp = ""
        traktCursor = ""
    }

    fun forgetSynced() {
        idsFile.delete()
        unmatchedFile().delete()
        titlesFile().delete()
        overridesFile().delete()
        modesFile().delete()
        gapsFile().delete()
        gapCount = 0L
        syncedCount = 0L
        unmatchedCount = 0L
        unmatchedTitleCount = 0L
        traktHistoryStamp = ""
        traktCursor = ""
        lastSync = ""
        lastMovies = 0L
        lastEpisodes = 0L
    }
}
