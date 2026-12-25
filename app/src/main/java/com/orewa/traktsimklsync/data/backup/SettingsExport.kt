package com.orewa.traktsimklsync.data.backup

import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.data.store.TitleRules
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import org.json.JSONObject

/**
 * Your OPTIONS (not your logins, keys or sync memory) as a small JSON file, to move to a new phone: the switches and
 * intervals under Settings, the AniList / MyAnimeList names, and your title rules (titles matched by hand or ignored).
 * Logins, secrets and the Discord webhook are never written. Loading it changes only the options present in the file.
 */
object SettingsExport {
    private const val MAGIC = "trakt-simkl-sync-settings"

    fun export(): String {
        val o = JSONObject()
        o.put("app", MAGIC)
        o.put("version", 1)
        val v = JSONObject()
        v.put("useTvdbAnime", Store.useTvdbAnime)
        v.put("rescueAnime", Store.rescueAnime)
        v.put("parallelAccounts", Store.parallelAccounts)
        v.put("deepCheckDays", Store.deepCheckDays)
        v.put("autoSync", Store.autoSync)
        v.put("autoWifiOnly", Store.autoWifiOnly)
        v.put("autoIntervalHours", Store.autoIntervalHours)
        v.put("autoCharging", Store.autoCharging)
        v.put("autoQuietNoChange", Store.autoQuietNoChange)
        v.put("discordOnIdle", Store.discordOnIdle)
        v.put("syncRatingsWithSync", Store.syncRatingsWithSync)
        v.put("syncWatchlistWithSync", Store.syncWatchlistWithSync)
        v.put("backupTrakt", Store.backupTrakt)
        v.put("anilistUser", Store.anilistUser)
        v.put("malUser", Store.malUser)
        v.put("malClientId", Store.malClientId)
        o.put("settings", v)
        val matches = JSONArray()
        for ((key, m) in TitleRules.matchList()) {
            matches.put(JSONObject().put("key", key).put("simkl", m.simkl).put("label", m.label))
        }
        o.put("matches", matches)
        val ignored = JSONArray()
        for ((key, label) in TitleRules.ignoredList()) ignored.put(JSONObject().put("key", key).put("label", label))
        o.put("ignored", ignored)
        return o.toString(2)
    }

    /** Applies a settings file. Returns how many options and rules were loaded. */
    fun apply(text: String): Int {
        val o = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw SyncError("This is not a settings file.")
        }
        if (o.optString("app") != MAGIC) throw SyncError("This is not a settings file from this app.")
        val v = o.optJSONObject("settings") ?: throw SyncError("The file has no settings in it.")
        var n = 0
        fun flag(name: String, set: (Boolean) -> Unit) {
            if (v.has(name) && !v.isNull(name)) {
                set(v.optBoolean(name))
                n++
            }
        }
        fun str(name: String, set: (String) -> Unit) {
            if (v.has(name) && !v.isNull(name)) {
                set(v.optString(name))
                n++
            }
        }
        flag("useTvdbAnime") { Store.useTvdbAnime = it }
        flag("rescueAnime") { Store.rescueAnime = it }
        flag("parallelAccounts") { Store.parallelAccounts = it }
        flag("autoSync") { Store.autoSync = it }
        flag("autoWifiOnly") { Store.autoWifiOnly = it }
        flag("autoCharging") { Store.autoCharging = it }
        flag("autoQuietNoChange") { Store.autoQuietNoChange = it }
        flag("discordOnIdle") { Store.discordOnIdle = it }
        flag("syncRatingsWithSync") { Store.syncRatingsWithSync = it }
        flag("syncWatchlistWithSync") { Store.syncWatchlistWithSync = it }
        flag("backupTrakt") { Store.backupTrakt = it }
        str("anilistUser") { Store.anilistUser = it }
        str("malUser") { Store.malUser = it }
        str("malClientId") { Store.malClientId = it }
        if (v.has("deepCheckDays")) {
            val d = v.optInt("deepCheckDays", 7)
            Store.deepCheckDays = if (d == 0 || d == 30) d else 7
            n++
        }
        if (v.has("autoIntervalHours")) {
            val h = v.optInt("autoIntervalHours", 24)
            Store.autoIntervalHours = if (h == 6 || h == 12) h else 24
            n++
        }
        val matches = o.optJSONArray("matches")
        if (matches != null) {
            for (i in 0 until matches.length()) {
                val m = matches.optJSONObject(i) ?: continue
                val key = m.optString("key", "")
                val id = m.optInt("simkl", 0)
                if (key.isNotEmpty() && id > 0) {
                    TitleRules.setMatch(key, id, m.optString("label", key))
                    n++
                }
            }
        }
        val ignored = o.optJSONArray("ignored")
        if (ignored != null) {
            for (i in 0 until ignored.length()) {
                val m = ignored.optJSONObject(i) ?: continue
                val key = m.optString("key", "")
                if (key.isNotEmpty()) {
                    TitleRules.ignore(key, m.optString("label", key))
                    n++
                }
            }
        }
        return n
    }
}
