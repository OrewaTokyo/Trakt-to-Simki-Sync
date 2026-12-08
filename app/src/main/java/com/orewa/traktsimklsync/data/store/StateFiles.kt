package com.orewa.traktsimklsync.data.store

import android.content.Context
import com.orewa.traktsimklsync.core.retry.UnmatchedMeta
import java.io.File

/**
 * The sync memory, kept in small text files in the app's private folder:
 *  synced_ids.txt, unmatched_ids.txt         - Trakt play ids (see IdSet)
 *  unmatched_titles.txt                      - "count<TAB>title"
 *  unmatched_meta.txt                        - "item key<TAB>retry-after<TAB>tries" (see Cooldown)
 *  numbering_overrides.txt, retry_modes.txt  - how shows that needed a special form are sent
 *  verify_gaps.txt, gap_tried.txt, last_verify.txt, last_log.txt
 * Every file is replaced atomically, so a crash cannot leave a broken one.
 */
object StateFiles {
    private lateinit var dir: File

    fun init(ctx: Context) {
        dir = ctx.applicationContext.filesDir
        Usage.init(dir)
        RunLog.init(dir)
    }

    private fun f(name: String): File = File(dir, name)

    // ---- play ids ----
    fun syncedSet(): IdSet = IdSet(f("synced_ids.txt"))
    fun unmatchedSet(): IdSet = IdSet(f("unmatched_ids.txt"))

    fun commitSynced(s: IdSet) {
        s.flush()
        Store.syncedCount = s.size.toLong()
    }

    fun commitUnmatched(s: IdSet) {
        s.flush()
        Store.unmatchedCount = s.size.toLong()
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
        Store.unmatchedTitleCount = m.size.toLong()
    }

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
        Store.gapCount = s.size.toLong()
    }

    /** Titles that were already re-sent by Fix gaps; Verify does not offer them again (the gap is not a missing play). */
    fun loadGapTried(): HashSet<String> = loadSet("gap_tried.txt")

    fun addGapTried(keys: Set<String>) {
        val s = loadGapTried()
        s.addAll(keys)
        saveSet("gap_tried.txt", s)
    }

    fun saveVerify(text: String) {
        if (FileIo.tryWrite(f("last_verify.txt"), text)) Store.hasVerify = true
    }

    fun loadVerify(): String = FileIo.readText(f("last_verify.txt"))

    // ---- log of the last run ----
    fun saveLastLog(text: String) {
        FileIo.tryWrite(f("last_log.txt"), text)
    }

    fun loadLastLog(): String = FileIo.readText(f("last_log.txt"))

    // ---- resets ----
    /** Titles Simkl could not match are tried again on the next sync (which re-reads the full Trakt history). */
    fun clearUnmatched() {
        f("unmatched_ids.txt").delete()
        f("unmatched_titles.txt").delete()
        f("unmatched_meta.txt").delete()
        f("gap_tried.txt").delete()
        Store.unmatchedCount = 0L
        Store.unmatchedTitleCount = 0L
        Store.resetCursor()
    }

    /** Forget everything the app remembers about what was synced. Keys and logins stay. */
    fun forgetAll() {
        for (n in listOf(
            "synced_ids.txt", "unmatched_ids.txt", "unmatched_titles.txt", "unmatched_meta.txt",
            "numbering_overrides.txt", "retry_modes.txt", "verify_gaps.txt", "gap_tried.txt"
        )) {
            f(n).delete()
        }
        Store.gapCount = 0L
        Store.syncedCount = 0L
        Store.unmatchedCount = 0L
        Store.unmatchedTitleCount = 0L
        Store.resetCursor()
        Store.lastSync = ""
        Store.lastMovies = 0L
        Store.lastEpisodes = 0L
        Store.lastMessage = ""
        Store.lastFullRead = 0L
    }
}
