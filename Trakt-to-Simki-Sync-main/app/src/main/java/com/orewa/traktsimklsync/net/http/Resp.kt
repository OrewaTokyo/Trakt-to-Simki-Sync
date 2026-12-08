package com.orewa.traktsimklsync.net.http

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

class Resp(val status: Int, val body: String, private val headers: Map<String, String>) {
    fun header(name: String): String? = headers[name.lowercase()]

    /** Parsed once, however many times obj() / arr() are called. */
    private val parsed: Any? by lazy {
        val t = body.trim()
        if (t.isEmpty()) {
            null
        } else {
            try {
                JSONTokener(t).nextValue()
            } catch (e: Exception) {
                null
            }
        }
    }

    fun obj(): JSONObject? = parsed as? JSONObject
    fun arr(): JSONArray? = parsed as? JSONArray
}
