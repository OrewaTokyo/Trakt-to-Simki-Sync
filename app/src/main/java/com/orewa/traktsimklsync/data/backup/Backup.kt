package com.orewa.traktsimklsync.data.backup

import com.orewa.traktsimklsync.core.retry.UnmatchedMeta
import com.orewa.traktsimklsync.data.store.StateFiles
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Backup / restore of the sync memory as one .json file (no logins, no secrets, no webhook; it does include your Client IDs).
 * Handy before reinstalling or when switching between debug and release builds.
 */
object Backup {
    const val FORMAT = "trakt-simkl-sync-backup"

    class Summary(
        val json: JSONObject,
        val plays: Int,
        val unmatched: Int,
        val exportedAt: String,
        val traktAccount: String,
        val simklAccount: String
    )

    /** Built with a loop on purpose: passing Kotlin collections to the Java JSONArray constructor can fail to compile. */
    private fun longArray(values: Collection<Long>): JSONArray {
        val a = JSONArray()
        for (v in values) {
            a.put(v)
        }
        return a
    }

    fun export(): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        val o = JSONObject()
        o.put("format", FORMAT)
        o.put("version", 1)
        o.put("exportedAt", f.format(Date()))
        o.put("traktAccount", Store.traktAccountId)
        o.put("simklAccount", Store.simklAccountId)
        o.put("cursor", Store.traktCursor)
        o.put("stamp", Store.traktHistoryStamp)
        o.put("lastFullRead", Store.lastFullRead)
        o.put("lastSync", Store.lastSync)
        val opts = JSONObject()
        opts.put("anime", Store.useTvdbAnime)
        opts.put("rescueAnime", Store.rescueAnime)
        opts.put("autoSync", Store.autoSync)
        opts.put("wifiOnly", Store.autoWifiOnly)
        opts.put("discordOnIdle", Store.discordOnIdle)
        opts.put("deepCheckDays", Store.deepCheckDays)
        o.put("options", opts)
        o.put("synced", longArray(StateFiles.syncedSet().toSet()))
        o.put("unmatched", longArray(StateFiles.unmatchedSet().toSet()))
        val titleObj = JSONObject()
        for ((title, count) in StateFiles.loadUnmatchedTitles()) {
            titleObj.put(title, count)
        }
        o.put("unmatchedTitles", titleObj)
        val overrideArr = JSONArray()
        for (v in StateFiles.loadOverrides()) {
            overrideArr.put(v)
        }
        o.put("numberingOverrides", overrideArr)
        val modeObj = JSONObject()
        for ((k, v) in StateFiles.loadRetryModes()) {
            modeObj.put(k, v)
        }
        o.put("retryModes", modeObj)
        val metaObj = JSONObject()
        for ((k, v) in StateFiles.loadUnmatchedMeta()) {
            metaObj.put(k, JSONArray().put(v.retryAfter).put(v.tries))
        }
        o.put("unmatchedMeta", metaObj)
        val ids = JSONObject()
        ids.put("trakt", Store.traktClientId)
        ids.put("simkl", Store.simklClientId)
        ids.put("traktRedirect", Store.traktRedirect)
        o.put("clientIds", ids)
        return o.toString()
    }

    fun parse(text: String): Summary {
        val o = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw SyncError("That file is not a backup from this app.")
        }
        if (o.optString("format") != FORMAT || o.optInt("version", 0) != 1) {
            throw SyncError("That file is not a backup from this app.")
        }
        val plays = o.optJSONArray("synced")?.length() ?: 0
        val unmatched = o.optJSONArray("unmatched")?.length() ?: 0
        return Summary(
            o, plays, unmatched, o.optString("exportedAt"), o.optString("traktAccount"), o.optString("simklAccount")
        )
    }

    /** Non-empty text when the backup belongs to different accounts than the ones connected now. */
    fun mismatch(s: Summary): String {
        val parts = ArrayList<String>()
        if (s.traktAccount.isNotEmpty() && Store.traktAccountId.isNotEmpty() && s.traktAccount != Store.traktAccountId) {
            parts.add("Trakt")
        }
        if (s.simklAccount.isNotEmpty() && Store.simklAccountId.isNotEmpty() && s.simklAccount != Store.simklAccountId) {
            parts.add("Simkl")
        }
        return parts.joinToString(" and ")
    }

    private fun longs(a: JSONArray?): HashSet<Long> {
        val s = HashSet<Long>()
        if (a != null) {
            for (i in 0 until a.length()) {
                s.add(a.optLong(i))
            }
        }
        return s
    }

    fun apply(s: Summary) {
        val o = s.json
        StateFiles.replaceSynced(longs(o.optJSONArray("synced")))
        StateFiles.replaceUnmatched(longs(o.optJSONArray("unmatched")))

        val titles = LinkedHashMap<String, Int>()
        val t = o.optJSONObject("unmatchedTitles")
        if (t != null) {
            val keys = t.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                titles[k] = t.optInt(k, 0)
            }
        }
        StateFiles.saveUnmatchedTitles(titles)

        val overrides = HashSet<String>()
        val ov = o.optJSONArray("numberingOverrides")
        if (ov != null) {
            for (i in 0 until ov.length()) {
                val v = ov.optString(i)
                if (v.isNotEmpty()) overrides.add(v)
            }
        }
        StateFiles.saveOverrides(overrides)

        val modes = HashMap<String, String>()
        val mo = o.optJSONObject("retryModes")
        if (mo != null) {
            val ks = mo.keys()
            while (ks.hasNext()) {
                val k = ks.next()
                val v = mo.optString(k)
                if (v.isNotEmpty()) modes[k] = v
            }
        }
        StateFiles.saveRetryModes(modes)

        val meta = HashMap<String, UnmatchedMeta>()
        val me = o.optJSONObject("unmatchedMeta")
        if (me != null) {
            val ks2 = me.keys()
            while (ks2.hasNext()) {
                val k = ks2.next()
                val pair = me.optJSONArray(k)
                if (pair != null && pair.length() >= 2) meta[k] = UnmatchedMeta(pair.optLong(0), pair.optInt(1, 1))
            }
        }
        StateFiles.saveUnmatchedMeta(meta)

        Store.traktCursor = o.optString("cursor")
        Store.traktHistoryStamp = o.optString("stamp")
        Store.lastFullRead = o.optLong("lastFullRead", 0L)
        Store.lastSync = o.optString("lastSync")

        val opts = o.optJSONObject("options")
        if (opts != null) {
            Store.useTvdbAnime = opts.optBoolean("anime", true)
            Store.rescueAnime = opts.optBoolean("rescueAnime", true)
            Store.autoWifiOnly = opts.optBoolean("wifiOnly", true)
            Store.discordOnIdle = opts.optBoolean("discordOnIdle", false)
            val dd = opts.optInt("deepCheckDays", 7)
            Store.deepCheckDays = if (dd == 0 || dd == 7 || dd == 30) dd else 7
        }

        // Fill in only what is empty now, so a restore never overwrites keys you already entered.
        val ids = o.optJSONObject("clientIds")
        if (ids != null) {
            if (Store.traktClientId.isEmpty()) Store.traktClientId = ids.optString("trakt")
            if (Store.simklClientId.isEmpty()) Store.simklClientId = ids.optString("simkl")
            if (Store.traktRedirect.isEmpty()) Store.traktRedirect = ids.optString("traktRedirect")
        }
        if (Store.traktAccountId.isEmpty()) Store.traktAccountId = s.traktAccount
        if (Store.simklAccountId.isEmpty()) Store.simklAccountId = s.simklAccount
    }
}
