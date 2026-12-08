package com.orewa.traktsimklsync.net.trakt

import android.util.JsonReader
import android.util.JsonToken
import com.orewa.traktsimklsync.core.model.WatchedTitle
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Reads Trakt's "watched movies / watched shows" lists as a stream, keeping only what Verify needs
 * (title, year, ids, episode count). The multi-megabyte answer is never held in memory as one text or tree.
 */
object WatchedParser {
    fun parse(input: InputStream, isMovie: Boolean): List<WatchedTitle> {
        val out = ArrayList<WatchedTitle>()
        JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { r ->
            r.beginArray()
            while (r.hasNext()) {
                val t = readEntry(r, isMovie)
                if (t != null) out.add(t)
            }
            r.endArray()
        }
        return out
    }

    private fun readEntry(r: JsonReader, isMovie: Boolean): WatchedTitle? {
        var title: String? = null
        var year = 0
        var ids: Map<String, String> = emptyMap()
        var episodes = 0
        var seen = false
        r.beginObject()
        while (r.hasNext()) {
            val name = r.nextName()
            if ((name == "movie" && isMovie) || (name == "show" && !isMovie)) {
                seen = true
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "title" -> title = readString(r)
                        "year" -> year = readInt(r)
                        "ids" -> ids = readIds(r)
                        else -> r.skipValue()
                    }
                }
                r.endObject()
            } else if (name == "seasons" && !isMovie) {
                episodes = readSeasons(r)
            } else {
                r.skipValue()
            }
        }
        r.endObject()
        if (!seen) return null
        return WatchedTitle(title, year, ids, isMovie, if (isMovie) 1 else episodes)
    }

    private fun readString(r: JsonReader): String? {
        return when (r.peek()) {
            JsonToken.NULL -> {
                r.nextNull()
                null
            }
            JsonToken.STRING, JsonToken.NUMBER -> r.nextString()
            else -> {
                r.skipValue()
                null
            }
        }
    }

    private fun readInt(r: JsonReader): Int {
        return when (r.peek()) {
            JsonToken.NUMBER -> r.nextInt()
            JsonToken.NULL -> {
                r.nextNull()
                0
            }
            else -> {
                r.skipValue()
                0
            }
        }
    }

    private fun readIds(r: JsonReader): Map<String, String> {
        val m = HashMap<String, String>()
        r.beginObject()
        while (r.hasNext()) {
            val k = r.nextName()
            val v = readString(r)
            if (v != null && v.isNotEmpty() && v != "0") m[k] = v
        }
        r.endObject()
        return m
    }

    /** Watched episodes in real seasons (season 0 = specials is not counted). */
    private fun readSeasons(r: JsonReader): Int {
        var total = 0
        r.beginArray()
        while (r.hasNext()) {
            var number = -1
            var count = 0
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "number" -> number = readInt(r)
                    "episodes" -> {
                        // normally a list of watched episodes; a plain number is accepted too
                        when (r.peek()) {
                            JsonToken.BEGIN_ARRAY -> {
                                r.beginArray()
                                while (r.hasNext()) {
                                    r.skipValue()
                                    count++
                                }
                                r.endArray()
                            }
                            JsonToken.NUMBER -> count = r.nextInt()
                            else -> r.skipValue()
                        }
                    }
                    else -> r.skipValue()
                }
            }
            r.endObject()
            if (number > 0) total += count
        }
        r.endArray()
        return total
    }
}
