package com.orewa.traktsimklsync.net

import com.orewa.traktsimklsync.core.engine.Reports
import com.orewa.traktsimklsync.net.http.Net

/** Looks at this project's own GitHub releases (the build workflow publishes one per good build). */
object GitHub {
    const val LATEST = "https://api.github.com/repos/OrewaTokyo/Trakt-to-Simki-Sync/releases/latest"

    class Release(val build: Int, val url: String)

    fun latest(): Release? {
        val r = Net.call("GET", LATEST, mapOf("Accept" to "application/vnd.github+json"), retries = 1)
        val o = r.obj() ?: return null
        if (r.status != 200) return null
        val build = Reports.buildNumber(o.optString("tag_name"))
        val url = o.optString("html_url")
        return if (build > 0 && url.startsWith("https://github.com/")) Release(build, url) else null
    }
}
