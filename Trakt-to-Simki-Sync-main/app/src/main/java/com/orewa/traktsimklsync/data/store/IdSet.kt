package com.orewa.traktsimklsync.data.store

import java.io.File

/**
 * A set of Trakt play ids kept in a text file (one id per line). New ids are appended instead of rewriting
 * the whole file after every batch; the file is only rewritten (atomically) after ids were removed.
 */
class IdSet(private val file: File, load: Boolean = true) {
    private val set = HashSet<Long>()
    private val pending = ArrayList<Long>()
    private var rewrite = false

    init {
        if (load) {
            for (line in FileIo.readLines(file)) {
                val v = line.trim().toLongOrNull()
                if (v != null) set.add(v)
            }
        } else {
            rewrite = true
        }
    }

    val size: Int get() = set.size

    fun contains(id: Long): Boolean = set.contains(id)

    fun addAll(ids: Collection<Long>) {
        for (id in ids) {
            if (set.add(id)) pending.add(id)
        }
    }

    fun removeAll(ids: Collection<Long>) {
        for (id in ids) {
            if (set.remove(id)) rewrite = true
        }
    }

    fun clear() {
        set.clear()
        pending.clear()
        rewrite = true
    }

    fun toSet(): Set<Long> = HashSet(set)

    /** Writes pending changes to disk. */
    fun flush() {
        if (rewrite) {
            val sb = StringBuilder()
            for (v in set) sb.append(v).append('\n')
            FileIo.writeAtomic(file, sb.toString())
            pending.clear()
            rewrite = false
        } else if (pending.isNotEmpty()) {
            val lines = ArrayList<String>(pending.size)
            for (v in pending) lines.add(v.toString())
            FileIo.appendLines(file, lines)
            pending.clear()
        }
    }
}
