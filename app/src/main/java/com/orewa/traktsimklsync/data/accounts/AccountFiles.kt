package com.orewa.traktsimklsync.data.accounts

import com.orewa.traktsimklsync.core.engine.Ledger
import com.orewa.traktsimklsync.core.engine.LedgerEntry
import com.orewa.traktsimklsync.core.retry.UnmatchedMeta
import com.orewa.traktsimklsync.data.store.FileIo
import com.orewa.traktsimklsync.data.store.IdSet
import java.io.File

/**
 * The sync memory of ONE Simkl account, kept in small text files in that account's own folder
 * (files/accounts/<id>/):
 *  synced_ids.txt, unmatched_ids.txt         - Trakt play ids (see IdSet)
 *  unmatched_titles.txt                      - "count<TAB>title"
 *  unmatched_meta.txt                        - "item key<TAB>retry-after<TAB>tries" (see Cooldown)
 *  numbering_overrides.txt, retry_modes.txt  - how shows that needed a special form are sent
 *  verify_gaps.txt, gap_tried.txt, last_verify.txt
 * Every file is replaced atomically, so a crash cannot leave a broken one.
 */
class AccountFiles(private val acc: SimklAccount, val dir: File) {
    init {
        dir.mkdirs()
    }

    private fun f(name: String): File = File(dir, name)

    // ---- play ids ----
    fun syncedSet(): IdSet = IdSet(f("synced_ids.txt"))
    fun unmatchedSet(): IdSet = IdSet(f("unmatched_ids.txt"))

    fun commitSynced(s: IdSet) {
        s.flush()
        acc.syncedCount = s.size.toLong()
    }

    fun commitUnmatched(s: IdSet) {
        s.flush()
        acc.unmatchedCount = s.size.toLong()
    }

    /** Replaces the remembered plays (used by Restore). */
    fun replaceSynced(ids: Collection<Long>) {
        val s = IdSet(f("synced_ids.txt"), load = false)
        s.addAll(ids)
        commitSynced(s)
    }

    fun replaceUnmatched(ids: Collection<Long>) {
        val s = IdSet(f("unmatched_ids.txt"), load = false)
        s.addAll(ids)
        commitUnmatched(s)
    }

    // ---- simple line files ----
    private fun loadSet(name: String): HashSet<String> {
        val s = HashSet<String>()
        for (line in FileIo.readLines(f(name))) {
            val v = line.trim()
            if (v.isNotEmpty()) s.add(v)
        }
        return s
    }

    private fun saveSet(name: String, s: Set<String>) {
        FileIo.tryWrite(f(name), s.joinToString("\n"))
    }

    /** Shows that only matched on Simkl after switching the season numbering; sent that way from now on. */
    /** What is on Simkl, by Trakt history id: used by Undo, removals and "was this synced?". */
    fun loadLedger(): LinkedHashMap<Long, LedgerEntry> {
        val m = LinkedHashMap<Long, LedgerEntry>()
        for (line in FileIo.readLines(f("ledger.tsv"))) {
            val e = Ledger.decode(line) ?: continue
            m[e.play.id] = e
        }
        return m
    }

    fun saveLedger(m: Map<Long, LedgerEntry>) {
        FileIo.tryWrite(f("ledger.tsv"), m.values.joinToString("\n") { Ledger.encode(it) })
    }

    /** Titles behind the gap keys, for choosing which ones to fix. */
    fun loadGapNames(): Map<String, String> = FileIo.readLines(f("gap_names.tsv")).mapNotNull {
        val i = it.indexOf('\t')
        if (i > 0) Pair(it.substring(0, i), it.substring(i + 1)) else null
    }.toMap()

    fun saveGapNames(m: Map<String, String>) {
        FileIo.tryWrite(f("gap_names.tsv"), m.entries.joinToString("\n") { it.key + "\t" + it.value.replace('\n', ' ') })
    }

    fun loadUndone(): List<Long> = loadSet("undone_ids.txt").mapNotNull { it.toLongOrNull() }
    fun addUndone(ids: Collection<Long>) = saveSet("undone_ids.txt", loadSet("undone_ids.txt") + ids.map { it.toString() })
    fun clearUndone() {
        f("undone_ids.txt").delete()
    }

    fun loadOverrides(): HashSet<String> = loadSet("numbering_overrides.txt")
    fun saveOverrides(s: Set<String>) = saveSet("numbering_overrides.txt", s)

    private fun loadPairs(name: String): LinkedHashMap<String, String> {
        val m = LinkedHashMap<String, String>()
        for (line in FileIo.readLines(f(name))) {
            val i = line.indexOf('\t')
            if (i > 0) {
                val k = line.substring(0, i).trim()
                val v = line.substring(i + 1)
                if (k.isNotEmpty() && v.isNotEmpty()) m[k] = v
            }
        }
        return m
    }

    private fun savePairs(name: String, m: Map<String, String>) {
        FileIo.tryWrite(f(name), m.entries.joinToString("\n") { it.key + "\t" + it.value })
    }

    /** "show:<trakt id>" -> the retry form that worked ("episode-ids", "only-imdb", ...). */
    fun loadRetryModes(): HashMap<String, String> {
        val m = HashMap<String, String>()
        for ((k, v) in loadPairs("retry_modes.txt")) m[k] = v.trim()
        return m
    }

    fun saveRetryModes(m: Map<String, String>) = savePairs("retry_modes.txt", m)

    /** Titles Simkl could not match, with how many plays each has. */
    fun loadUnmatchedTitles(): LinkedHashMap<String, Int> {
        val m = LinkedHashMap<String, Int>()
        for (line in FileIo.readLines(f("unmatched_titles.txt"))) {
            val i = line.indexOf('\t')
            if (i > 0) {
                val c = line.substring(0, i).toIntOrNull()
                val t = line.substring(i + 1)
                if (c != null && t.isNotEmpty()) m[t] = c
            }
        }
        return m
    }

    fun saveUnmatchedTitles(m: Map<String, Int>) {
        FileIo.tryWrite(f("unmatched_titles.txt"), m.entries.joinToString("\n") { it.value.toString() + "\t" + it.key })
        acc.unmatchedTitleCount = m.size.toLong()
    }

    /** "show:<id>" / "movie:<id>" -> the title's label, for the titles Simkl could not match (so one can be matched by hand). */
    fun loadUnmatchedKeys(): LinkedHashMap<String, String> = loadPairs("unmatched_keys.txt")

    fun saveUnmatchedKeys(m: Map<String, String>) = savePairs("unmatched_keys.txt", m)

    /** What the ratings / watchlist syncs already sent to this account (so they send only what changed). */
    fun loadLibrarySet(name: String): HashSet<String> = loadSet(name)

    fun saveLibrarySet(name: String, s: Set<String>) = saveSet(name, s)

    /** Per-title wait before the next try ("show:<id>" -> when, how many failures). */
    fun loadUnmatchedMeta(): HashMap<String, UnmatchedMeta> {
        val m = HashMap<String, UnmatchedMeta>()
        for (line in FileIo.readLines(f("unmatched_meta.txt"))) {
            val parts = line.split('\t')
            if (parts.size >= 3) {
                val at = parts[1].toLongOrNull()
                val tries = parts[2].toIntOrNull()
                if (parts[0].isNotEmpty() && at != null && tries != null) m[parts[0]] = UnmatchedMeta(at, tries)
            }
        }
        return m
    }

    fun saveUnmatchedMeta(m: Map<String, UnmatchedMeta>) {
        FileIo.tryWrite(
            f("unmatched_meta.txt"),
            m.entries.joinToString("\n") { it.key + "\t" + it.value.retryAfter + "\t" + it.value.tries }
        )
    }

    // ---- Verify / Fix gaps ----
    /** Titles Verify found gaps in ("movie:<id>" / "show:<id>"), for the one-tap repair. */
    fun loadGapKeys(): HashSet<String> = loadSet("verify_gaps.txt")

    fun saveGapKeys(s: Set<String>) {
        saveSet("verify_gaps.txt", s)
        acc.gapCount = s.size.toLong()
    }

    /** Titles that were already re-sent by Fix gaps; Verify does not offer them again (the gap is not a missing play). */
    fun loadGapTried(): HashSet<String> = loadSet("gap_tried.txt")

    fun addGapTried(keys: Set<String>) {
        val s = loadGapTried()
        s.addAll(keys)
        saveSet("gap_tried.txt", s)
    }

    fun saveVerify(text: String) {
        if (FileIo.tryWrite(f("last_verify.txt"), text)) acc.hasVerify = true
    }

    fun loadVerify(): String = FileIo.readText(f("last_verify.txt"))

    // ---- resets ----
    /** Titles Simkl could not match are tried again on the next sync (which re-reads the full Trakt history). */
    fun clearUnmatched() {
        f("unmatched_ids.txt").delete()
        f("unmatched_titles.txt").delete()
        f("unmatched_meta.txt").delete()
        f("unmatched_keys.txt").delete()
        f("gap_tried.txt").delete()
        acc.unmatchedCount = 0L
        acc.unmatchedTitleCount = 0L
        acc.resetCursor()
    }

    /** Forget everything remembered about what was synced to this account. Its key and login stay. */
    fun forgetAll() {
        for (n in listOf(
            "synced_ids.txt", "unmatched_ids.txt", "unmatched_titles.txt", "unmatched_meta.txt",
            "numbering_overrides.txt", "retry_modes.txt", "verify_gaps.txt", "gap_tried.txt",
            "unmatched_keys.txt", "last_verify.txt", "ratings_sent.txt", "watchlist_sent.txt",
            "dropped_sent.txt", "ledger.tsv", "undone_ids.txt", "gap_names.tsv"
        )) {
            f(n).delete()
        }
        acc.gapCount = 0L
        acc.hasVerify = false
        acc.syncedCount = 0L
        acc.unmatchedCount = 0L
        acc.unmatchedTitleCount = 0L
        acc.resetCursor()
        acc.lastSync = ""
        acc.lastMovies = 0L
        acc.lastEpisodes = 0L
        acc.lastMessage = ""
        acc.lastFullRead = 0L
    }

    /** Removes the whole folder (when the account is removed). */
    internal fun deleteAll() {
        dir.deleteRecursively()
    }
}
