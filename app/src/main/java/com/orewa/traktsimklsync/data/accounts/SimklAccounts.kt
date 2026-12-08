package com.orewa.traktsimklsync.data.accounts

import android.content.Context
import android.content.SharedPreferences
import com.orewa.traktsimklsync.data.store.Store
import java.io.File

/**
 * The list of Simkl accounts (at least two can be used at once). The list itself is kept in the app's main
 * settings ("simkl_accounts" = ids in order); each account has its own settings file and its own folder.
 *
 * An app that was installed before accounts existed has ONE set of Simkl settings and files. That set is moved
 * into the first account the first time this version starts, so nothing has to be entered or synced again.
 */
object SimklAccounts {
    private const val REG_KEY = "simkl_accounts"
    private const val SEQ_KEY = "simkl_account_seq"

    private lateinit var app: Context
    private lateinit var reg: SharedPreferences
    private lateinit var root: File

    @Volatile
    private var list: List<SimklAccount> = emptyList()

    fun init(ctx: Context) {
        app = ctx.applicationContext
        reg = app.getSharedPreferences("sync", Context.MODE_PRIVATE)
        root = File(app.filesDir, "accounts")
        if (!reg.contains(REG_KEY)) migrateLegacy()
        reload()
    }

    private fun prefsName(id: String) = "simkl_account_$id"

    private fun open(id: String): SimklAccount {
        val acc = SimklAccount(id, app.getSharedPreferences(prefsName(id), Context.MODE_PRIVATE), File(root, id))
        acc.migrateSecrets()
        return acc
    }

    private fun ids(): List<String> = (reg.getString(REG_KEY, "") ?: "").split(",").filter { it.isNotBlank() }

    private fun saveIds(l: List<String>) {
        reg.edit().putString(REG_KEY, l.joinToString(",")).commit()
    }

    private fun reload() {
        val old = list.associateBy { it.id }
        list = ids().map { old[it] ?: open(it) }
    }

    // ---- the list ----
    fun all(): List<SimklAccount> = list

    fun get(id: String): SimklAccount? = list.firstOrNull { it.id == id }

    /** Accounts that have a saved login. */
    fun connected(): List<SimklAccount> = list.filter { it.connected }

    /** Accounts with a login that can be used right now. */
    fun usable(): List<SimklAccount> = list.filter { it.connected && !it.unreadable && it.clientId.isNotEmpty() }

    fun anyConnected(): Boolean = list.any { it.connected }
    fun anyUsable(): Boolean = list.any { it.connected && !it.unreadable }
    fun anyBroken(): Boolean = list.any { it.unreadable }

    /** Adds an empty account. [label] empty = "Simkl 1", "Simkl 2"... (the first number not used yet). */
    fun add(label: String = ""): SimklAccount {
        synchronized(this) {
            val seq = reg.getInt(SEQ_KEY, 0) + 1
            reg.edit().putInt(SEQ_KEY, seq).commit()
            val id = "a$seq"
            val acc = open(id)
            var name = label.trim()
            if (name.isEmpty()) {
                var n = 1
                val used = list.map { it.label }.toSet()
                while (used.contains("Simkl $n")) n++
                name = "Simkl $n"
            }
            acc.label = name
            saveIds(ids() + id)
            reload()
            return acc
        }
    }

    /** Removes the account with its login, settings and sync memory. Trakt is not touched. */
    fun remove(id: String) {
        synchronized(this) {
            val acc = get(id) ?: return
            acc.files.deleteAll()
            acc.wipePrefs()
            app.deleteSharedPreferences(prefsName(id))
            saveIds(ids().filter { it != id })
            reload()
        }
    }

    // ---- totals for the screens ----
    fun syncedTotal(): Long = list.sumOf { it.syncedCount }
    fun unmatchedPlaysTotal(): Long = list.sumOf { it.unmatchedCount }
    fun unmatchedTitlesTotal(): Long = list.sumOf { it.unmatchedTitleCount }
    fun gapTotal(): Long = list.sumOf { it.gapCount }
    fun anyVerify(): Boolean = list.any { it.hasVerify }

    // ---- bulk actions ----
    /** Forget what was synced, for every account (their keys and logins stay). */
    fun forgetAll() {
        for (a in list) a.files.forgetAll()
        Store.lastSync = ""
        Store.lastMovies = 0L
        Store.lastEpisodes = 0L
        Store.lastMessage = ""
    }

    fun resetAllCursors() {
        for (a in list) a.resetCursor()
    }

    fun clearAllUnmatched() {
        for (a in list) a.files.clearUnmatched()
    }

    // ---- one-time move of the single-account settings ----
    private fun migrateLegacy() {
        val old = reg
        val hasSettings = (old.getString("simkl_client_id", "") ?: "").isNotEmpty() ||
            (old.getString("simkl_access", "") ?: "").isNotEmpty()
        val oldDir = app.filesDir
        val legacyFiles = listOf(
            "synced_ids.txt", "unmatched_ids.txt", "unmatched_titles.txt", "unmatched_meta.txt",
            "numbering_overrides.txt", "retry_modes.txt", "verify_gaps.txt", "gap_tried.txt", "last_verify.txt"
        )
        val hasFiles = legacyFiles.any { File(oldDir, it).exists() }
        if (!hasSettings && !hasFiles) {
            reg.edit().putString(REG_KEY, "").commit()
            return
        }
        val id = "a1"
        val acc = open(id)
        acc.label = "Simkl 1"
        acc.clientId = old.getString("simkl_client_id", "") ?: ""
        // Copy the saved (already encrypted) login as it is.
        val access = old.getString("simkl_access", "") ?: ""
        val refresh = old.getString("simkl_refresh", "") ?: ""
        val prefs = app.getSharedPreferences(prefsName(id), Context.MODE_PRIVATE)
        val ed = prefs.edit()
        if (access.isNotEmpty()) ed.putString("access", access)
        if (refresh.isNotEmpty()) ed.putString("refresh", refresh)
        ed.putLong("expires", old.getLong("simkl_expires", 0L))
        ed.putString("simkl_user", old.getString("simkl_account", "") ?: "")
        ed.putString("plan", old.getString("simkl_plan", "") ?: "")
        ed.putInt("left", old.getInt("simkl_left", -1))
        ed.putString("left_day", old.getString("simkl_left_day", "") ?: "")
        ed.putString("stamp", old.getString("trakt_history_stamp", "") ?: "")
        ed.putString("cursor", old.getString("trakt_cursor", "") ?: "")
        ed.putLong("last_full_read", old.getLong("last_full_read", 0L))
        ed.putString("last_sync", old.getString("last_sync", "") ?: "")
        ed.putLong("last_movies", old.getLong("last_movies", 0L))
        ed.putLong("last_episodes", old.getLong("last_episodes", 0L))
        ed.putString("last_message", old.getString("last_message", "") ?: "")
        ed.putLong("synced_count", old.getLong("synced_count", 0L))
        ed.putLong("unmatched_count", old.getLong("unmatched_count", 0L))
        ed.putLong("unmatched_title_count", old.getLong("unmatched_title_count", 0L))
        ed.putLong("gap_count", old.getLong("gap_count", 0L))
        ed.putBoolean("has_verify", old.getBoolean("has_verify", false))
        ed.commit()
        // Move the sync memory files into the account's own folder.
        val target = File(root, id)
        target.mkdirs()
        for (n in legacyFiles) {
            val f = File(oldDir, n)
            if (f.exists() && !f.renameTo(File(target, n))) {
                try {
                    f.copyTo(File(target, n), overwrite = true)
                    f.delete()
                } catch (e: Exception) {
                    // the next sync simply re-sends what it cannot find
                }
            }
        }
        // The old single-account keys are not needed any more.
        val rm = old.edit()
        for (k in listOf(
            "simkl_client_id", "simkl_access", "simkl_refresh", "simkl_expires", "simkl_account", "simkl_plan",
            "simkl_left", "simkl_left_day", "trakt_history_stamp", "trakt_cursor", "last_full_read", "synced_count",
            "unmatched_count", "unmatched_title_count", "gap_count", "has_verify"
        )) rm.remove(k)
        rm.putString(REG_KEY, id).putInt(SEQ_KEY, 1)
        rm.commit()
    }
}
