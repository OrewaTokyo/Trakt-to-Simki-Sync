package com.orewa.traktsimklsync.data.backup

import com.orewa.traktsimklsync.core.engine.Filter
import com.orewa.traktsimklsync.core.engine.Ledger
import com.orewa.traktsimklsync.core.retry.UnmatchedMeta
import com.orewa.traktsimklsync.data.accounts.SimklAccount
import com.orewa.traktsimklsync.data.accounts.SimklAccounts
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
 *
 * Version 2 holds one block per Simkl account. Version 1 files (made before several accounts were possible) hold a single
 * account's memory; they are restored into the first Simkl account.
 */
object Backup {
    const val FORMAT = "trakt-simkl-sync-backup"
    private const val VERSION = 2
    private val LIBRARY_FILES = listOf("ratingsSent" to "ratings_sent.txt", "watchlistSent" to "watchlist_sent.txt",
        "droppedSent" to "dropped_sent.txt", "undone" to "undone_ids.txt")

    class Summary(
        val json: JSONObject,
        val plays: Int,
        val unmatched: Int,
        val exportedAt: String,
        val traktAccount: String,
        /** The Simkl user ids found in the file (one per account block). */
        val simklAccounts: List<String>,
        val accountCount: Int
    )

    /** Built with a loop on purpose: passing Kotlin collections to the Java JSONArray constructor can fail to compile. */
    private fun longArray(values: Collection<Long>): JSONArray {
        val a = JSONArray()
        for (v in values) {
            a.put(v)
        }
        return a
    }

    private fun exportAccount(acc: SimklAccount): JSONObject {
        val files = acc.files
        val o = JSONObject()
        o.put("id", acc.id)
        o.put("label", acc.label)
        o.put("clientId", acc.clientId)
        o.put("simklAccount", acc.simklUserId)
        o.put("cursor", acc.traktCursor)
        o.put("stamp", acc.traktHistoryStamp)
        o.put("lastFullRead", acc.lastFullRead)
        o.put("lastSync", acc.lastSync)
        o.put("synced", longArray(files.syncedSet().toSet()))
        o.put("unmatched", longArray(files.unmatchedSet().toSet()))
        val titleObj = JSONObject()
        for ((title, count) in files.loadUnmatchedTitles()) {
            titleObj.put(title, count)
        }
        o.put("unmatchedTitles", titleObj)
        val overrideArr = JSONArray()
        for (v in files.loadOverrides()) {
            overrideArr.put(v)
        }
        o.put("numberingOverrides", overrideArr)
        val modeObj = JSONObject()
        for ((k, v) in files.loadRetryModes()) {
            modeObj.put(k, v)
        }
        o.put("retryModes", modeObj)
        val metaObj = JSONObject()
        for ((k, v) in files.loadUnmatchedMeta()) {
            metaObj.put(k, JSONArray().put(v.retryAfter).put(v.tries))
        }
        o.put("unmatchedMeta", metaObj)
        val keyObj = JSONObject()
        for ((k, v) in files.loadUnmatchedKeys()) keyObj.put(k, v)
        o.put("unmatchedKeys", keyObj)
        o.put("ledger", JSONArray(files.loadLedger().values.map { Ledger.encode(it) }))
        val fl = acc.filter
        o.put("filter", JSONArray(listOf(fl.movies, fl.shows, fl.anime, fl.from, fl.to)))
        for ((field, name) in LIBRARY_FILES) o.put(field, JSONArray(files.loadLibrarySet(name).toList()))
        return o
    }

    fun export(): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        val o = JSONObject()
        o.put("format", FORMAT)
        o.put("version", VERSION)
        o.put("exportedAt", f.format(Date()))
        o.put("traktAccount", Store.traktAccountId)
        val opts = JSONObject()
        opts.put("anime", Store.useTvdbAnime)
        opts.put("rescueAnime", Store.rescueAnime)
        opts.put("autoSync", Store.autoSync)
        opts.put("wifiOnly", Store.autoWifiOnly)
        opts.put("discordOnIdle", Store.discordOnIdle)
        opts.put("deepCheckDays", Store.deepCheckDays)
        o.put("options", opts)
        val accounts = JSONArray()
        for (acc in SimklAccounts.all()) accounts.put(exportAccount(acc))
        o.put("accounts", accounts)
        val ids = JSONObject()
        ids.put("trakt", Store.traktClientId)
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
        val version = o.optInt("version", 0)
        if (o.optString("format") != FORMAT || (version != 1 && version != 2)) {
            throw SyncError("That file is not a backup from this app.")
        }
        var plays = 0
        var unmatched = 0
        val users = ArrayList<String>()
        var count = 0
        for (block in blocks(o)) {
            count++
            plays += block.optJSONArray("synced")?.length() ?: 0
            unmatched += block.optJSONArray("unmatched")?.length() ?: 0
            val u = block.optString("simklAccount")
            if (u.isNotEmpty()) users.add(u)
        }
        return Summary(o, plays, unmatched, o.optString("exportedAt"), o.optString("traktAccount"), users, count)
    }

    /** The per-account blocks of a backup. A version 1 file is one block (its own top level). */
    private fun blocks(o: JSONObject): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        if (o.optInt("version", 0) == 1) {
            out.add(o)
            return out
        }
        val arr = o.optJSONArray("accounts") ?: return out
        for (i in 0 until arr.length()) {
            val b = arr.optJSONObject(i)
            if (b != null) out.add(b)
        }
        return out
    }

    /**
     * The Simkl account a backup block belongs to on this phone: the one with the same Simkl user, else the one
     * with the same id that is not known to be another user. null = none (a new account is created).
     */
    private fun target(block: JSONObject, isV1: Boolean): SimklAccount? {
        val user = block.optString("simklAccount")
        val all = SimklAccounts.all()
        if (user.isNotEmpty()) {
            val same = all.firstOrNull { it.simklUserId == user }
            if (same != null) return same
        }
        if (isV1) return all.firstOrNull()
        val id = block.optString("id")
        val byId = all.firstOrNull { it.id == id }
        if (byId != null && (user.isEmpty() || byId.simklUserId.isEmpty() || byId.simklUserId == user)) return byId
        return null
    }

    /** Non-empty text when the backup belongs to different accounts than the ones connected now. */
    fun mismatch(s: Summary): String {
        val parts = ArrayList<String>()
        if (s.traktAccount.isNotEmpty() && Store.traktAccountId.isNotEmpty() && s.traktAccount != Store.traktAccountId) {
            parts.add("Trakt")
        }
        val isV1 = s.json.optInt("version", 0) == 1
        for (block in blocks(s.json)) {
            val user = block.optString("simklAccount")
            if (user.isEmpty()) continue
            val id = block.optString("id")
            val t = if (isV1) SimklAccounts.all().firstOrNull() else SimklAccounts.get(id)
            if (t != null && t.simklUserId.isNotEmpty() && t.simklUserId != user &&
                SimklAccounts.all().none { it.simklUserId == user }
            ) {
                parts.add("Simkl")
                break
            }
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

    private fun applyAccount(acc: SimklAccount, o: JSONObject) {
        val files = acc.files
        files.replaceSynced(longs(o.optJSONArray("synced")))
        files.replaceUnmatched(longs(o.optJSONArray("unmatched")))

        val titles = LinkedHashMap<String, Int>()
        val t = o.optJSONObject("unmatchedTitles")
        if (t != null) {
            val keys = t.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                titles[k] = t.optInt(k, 0)
            }
        }
        files.saveUnmatchedTitles(titles)

        val overrides = HashSet<String>()
        val ov = o.optJSONArray("numberingOverrides")
        if (ov != null) {
            for (i in 0 until ov.length()) {
                val v = ov.optString(i)
                if (v.isNotEmpty()) overrides.add(v)
            }
        }
        files.saveOverrides(overrides)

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
        files.saveRetryModes(modes)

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
        files.saveUnmatchedMeta(meta)

        val keyObj = o.optJSONObject("unmatchedKeys")
        if (keyObj != null) {
            val names = LinkedHashMap<String, String>()
            val ks3 = keyObj.keys()
            while (ks3.hasNext()) {
                val k = ks3.next()
                names[k] = keyObj.optString(k)
            }
            files.saveUnmatchedKeys(names)
        }
        val rows = o.optJSONArray("ledger")
        if (rows != null) {
            val entries = (0 until rows.length()).mapNotNull { Ledger.decode(rows.optString(it)) }
            files.saveLedger(entries.associateBy { it.play.id })
        }
        val fl = o.optJSONArray("filter")
        if (fl != null && fl.length() == 5) {
            acc.filter = Filter(fl.optBoolean(0, true), fl.optBoolean(1, true), fl.optBoolean(2, true), fl.optString(3), fl.optString(4))
        }
        for ((field, name) in LIBRARY_FILES) {
            val arr = o.optJSONArray(field) ?: continue
            val set = HashSet<String>()
            for (i in 0 until arr.length()) set.add(arr.optString(i))
            files.saveLibrarySet(name, set)
        }

        acc.traktCursor = o.optString("cursor")
        acc.traktHistoryStamp = o.optString("stamp")
        acc.lastFullRead = o.optLong("lastFullRead", 0L)
        acc.lastSync = o.optString("lastSync")
        // Fill in only what is empty now, so a restore never overwrites a key you already entered.
        if (acc.clientId.isEmpty()) acc.clientId = o.optString("clientId")
        if (acc.simklUserId.isEmpty()) acc.simklUserId = o.optString("simklAccount")
    }

    fun apply(s: Summary) {
        val o = s.json
        val isV1 = o.optInt("version", 0) == 1
        for (block in blocks(o)) {
            var acc = target(block, isV1)
            if (acc == null) {
                acc = SimklAccounts.add(block.optString("label"))
            }
            applyAccount(acc, block)
        }
        if (isV1) {
            // Version 1 stored the Simkl Client ID in the shared "clientIds" block.
            val first = SimklAccounts.all().firstOrNull()
            val sid = o.optJSONObject("clientIds")?.optString("simkl") ?: ""
            if (first != null && first.clientId.isEmpty() && sid.isNotEmpty()) first.clientId = sid
        }

        val opts = o.optJSONObject("options")
        if (opts != null) {
            Store.useTvdbAnime = opts.optBoolean("anime", true)
            Store.rescueAnime = opts.optBoolean("rescueAnime", true)
            Store.autoWifiOnly = opts.optBoolean("wifiOnly", true)
            Store.discordOnIdle = opts.optBoolean("discordOnIdle", false)
            val dd = opts.optInt("deepCheckDays", 7)
            Store.deepCheckDays = if (dd == 0 || dd == 7 || dd == 30) dd else 7
        }

        val ids = o.optJSONObject("clientIds")
        if (ids != null) {
            if (Store.traktClientId.isEmpty()) Store.traktClientId = ids.optString("trakt")
            if (Store.traktRedirect.isEmpty()) Store.traktRedirect = ids.optString("traktRedirect")
        }
        if (Store.traktAccountId.isEmpty()) Store.traktAccountId = s.traktAccount
    }
}
