package com.orewa.traktsimklsync.ui.tabs

/**
 * Pure helpers for the Log screen (no Android classes, so they are unit tested). A log line looks like
 * "17:42:11  [Simkl 2] Done. Simkl added 0 movies": time, two spaces, then the Simkl account's name in brackets
 * when more than one account is synced. Lines without that tag are general (Trakt, the app).
 */
object LogLines {
    private val TAG = Regex("^\\d\\d:\\d\\d:\\d\\d {2}\\[([^\\]]+)\\] ")

    /** The account name of a line ("Simkl 2"), or null for a general line. */
    fun tagOf(line: String): String? {
        val m = TAG.find(line) ?: return null
        return m.groupValues[1]
    }

    /** Account names that appear in [lines], in order of first appearance. */
    fun tagsIn(lines: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (l in lines) {
            val t = tagOf(l)
            if (t != null) out.add(t)
        }
        return out.toList()
    }

    fun isProblem(l: String): Boolean {
        val s = l.lowercase()
        return s.contains("error") || s.contains("could not") || s.contains("failed") || s.contains("stopp") ||
            s.contains("not matched") || s.contains("blocked") || s.contains("held back")
    }

    /** The lines of one account (null = all), only problems, and only those containing the search text. */
    fun filter(lines: List<String>, tag: String?, problemsOnly: Boolean, query: String): List<String> {
        val q = query.trim().lowercase()
        val out = ArrayList<String>()
        for (l in lines) {
            if (tag != null && tagOf(l) != tag) continue
            if (problemsOnly && !isProblem(l)) continue
            if (q.isNotEmpty() && !l.lowercase().contains(q)) continue
            out.add(l)
        }
        return out
    }

    /** One block of the grouped log: [tag] null = general lines. */
    class Section(val tag: String?, val lines: List<String>)

    /** General lines first, then one section per account (in [order], then any other in order of appearance). Empty ones are left out. */
    fun sections(lines: List<String>, order: List<String>): List<Section> {
        val general = ArrayList<String>()
        val byTag = LinkedHashMap<String, ArrayList<String>>()
        for (t in order) byTag[t] = ArrayList()
        for (l in lines) {
            val t = tagOf(l)
            if (t == null) {
                general.add(l)
            } else {
                var list = byTag[t]
                if (list == null) {
                    list = ArrayList()
                    byTag[t] = list
                }
                list.add(l)
            }
        }
        val out = ArrayList<Section>()
        if (general.isNotEmpty()) out.add(Section(null, general))
        for ((t, ls) in byTag) if (ls.isNotEmpty()) out.add(Section(t, ls))
        return out
    }
}
