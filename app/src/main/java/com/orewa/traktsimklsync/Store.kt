package com.orewa.traktsimklsync

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/** App-private storage: API keys, login tokens, and which Trakt plays were already sent. */
object Store {
    val tokenLock = Any()
    private lateinit var p: SharedPreferences
    private lateinit var idsFile: File

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        p = app.getSharedPreferences("sync", Context.MODE_PRIVATE)
        idsFile = File(app.filesDir, "synced_ids.txt")
    }

    private fun gs(k: String): String = p.getString(k, "") ?: ""
    private fun ps(k: String, v: String) {
        p.edit().putString(k, v).apply()
    }

    private fun gl(k: String): Long = p.getLong(k, 0L)
    private fun pl(k: String, v: Long) {
        p.edit().putLong(k, v).apply()
    }

    var traktClientId: String
        get() = gs("trakt_client_id")
        set(v) = ps("trakt_client_id", v)
    var traktClientSecret: String
        get() = gs("trakt_client_secret")
        set(v) = ps("trakt_client_secret", v)
    /** Only used when refreshing the Trakt login, and only if the user set one. */
    var traktRedirect: String
        get() = gs("trakt_redirect")
        set(v) = ps("trakt_redirect", v)
    var simklClientId: String
        get() = gs("simkl_client_id")
        set(v) = ps("simkl_client_id", v)

    var traktAccess: String
        get() = gs("trakt_access")
        set(v) = ps("trakt_access", v)
    var traktRefresh: String
        get() = gs("trakt_refresh")
        set(v) = ps("trakt_refresh", v)
    var traktExpires: Long
        get() = gl("trakt_expires")
        set(v) = pl("trakt_expires", v)

    var simklAccess: String
        get() = gs("simkl_access")
        set(v) = ps("simkl_access", v)
    var simklRefresh: String
        get() = gs("simkl_refresh")
        set(v) = ps("simkl_refresh", v)
    var simklExpires: Long
        get() = gl("simkl_expires")
        set(v) = pl("simkl_expires", v)

    /** Trakt numbers anime episodes the TVDB way; tell Simkl so. */
    var useTvdbAnime: Boolean
        get() = p.getBoolean("tvdb_anime", true)
        set(v) {
            p.edit().putBoolean("tvdb_anime", v).apply()
        }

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

    fun clearTrakt() {
        p.edit().remove("trakt_access").remove("trakt_refresh").remove("trakt_expires").apply()
    }

    fun clearSimkl() {
        p.edit().remove("simkl_access").remove("simkl_refresh").remove("simkl_expires").apply()
    }

    fun loadSynced(): HashSet<Long> {
        val s = HashSet<Long>()
        if (idsFile.exists()) {
            idsFile.forEachLine { line ->
                val v = line.trim().toLongOrNull()
                if (v != null) {
                    s.add(v)
                }
            }
        }
        return s
    }

    fun saveSynced(s: Set<Long>) {
        val tmp = File(idsFile.parentFile, "synced_ids.tmp")
        tmp.bufferedWriter().use { w ->
            for (v in s) {
                w.write(v.toString())
                w.newLine()
            }
        }
        if (!tmp.renameTo(idsFile)) {
            idsFile.delete()
            tmp.renameTo(idsFile)
        }
        syncedCount = s.size.toLong()
    }

    fun forgetSynced() {
        idsFile.delete()
        syncedCount = 0L
        lastSync = ""
        lastMovies = 0L
        lastEpisodes = 0L
    }
}
