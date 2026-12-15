package com.orewa.traktsimklsync.data.store

import android.content.Context
import java.io.File

/**
 * Your own decisions about single titles, shared by every Simkl account:
 *  - a MATCH says "this Trakt title is that Simkl title" (picked in Tools > Unmatched titles). A matched title is sent
 *    with its Simkl id only, which is the most reliable way to name a title to Simkl.
 *  - an IGNORE says "never send this title": its plays are skipped and it is no longer listed as unmatched.
 * Titles are named by the same key the sync uses: "movie:<Trakt id>" or "show:<Trakt id>".
 */
object TitleRules {
    class Match(val simkl: Int, val label: String)

    private val lock = Any()
    private var dir: File? = null
    private val matches = LinkedHashMap<String, Match>()
    private val ignored = LinkedHashMap<String, String>()

    fun init(ctx: Context) {
        synchronized(lock) {
            if (dir != null) return
            val d = ctx.applicationContext.filesDir
            dir = d
            for (line in FileIo.readLines(File(d, "title_matches.txt"))) {
                val p = line.split('\t')
                val id = if (p.size >= 3) p[1].toIntOrNull() else null
                if (id != null && id > 0 && p[0].isNotEmpty()) matches[p[0]] = Match(id, p[2])
            }
            for (line in FileIo.readLines(File(d, "title_ignored.txt"))) {
                val i = line.indexOf('\t')
                if (i > 0) ignored[line.substring(0, i)] = line.substring(i + 1)
            }
        }
    }

    private fun save() {
        val d = dir ?: return
        FileIo.tryWrite(File(d, "title_matches.txt"), matches.entries.joinToString("\n") { it.key + "\t" + it.value.simkl + "\t" + it.value.label })
        FileIo.tryWrite(File(d, "title_ignored.txt"), ignored.entries.joinToString("\n") { it.key + "\t" + it.value })
    }

    /** title key -> Simkl id, for every matched title. */
    fun matchIds(): Map<String, Int> = synchronized(lock) {
        val m = HashMap<String, Int>()
        for ((k, v) in matches) m[k] = v.simkl
        m
    }

    fun matchList(): List<Pair<String, Match>> = synchronized(lock) { matches.entries.map { Pair(it.key, it.value) } }

    fun ignoredKeys(): Set<String> = synchronized(lock) { HashSet(ignored.keys) }

    fun ignoredList(): List<Pair<String, String>> = synchronized(lock) { ignored.entries.map { Pair(it.key, it.value) } }

    fun setMatch(key: String, simkl: Int, label: String) = synchronized(lock) {
        matches[key] = Match(simkl, label)
        ignored.remove(key)
        save()
    }

    fun removeMatch(key: String) = synchronized(lock) {
        matches.remove(key)
        save()
    }

    fun ignore(key: String, label: String) = synchronized(lock) {
        ignored[key] = label
        matches.remove(key)
        save()
    }

    fun unignore(key: String) = synchronized(lock) {
        ignored.remove(key)
        save()
    }
}
