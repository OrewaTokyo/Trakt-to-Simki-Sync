package com.orewa.traktsimklsync.net.google

import com.orewa.traktsimklsync.net.http.Net
import com.orewa.traktsimklsync.net.http.Resp
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Text helpers for Drive requests (no network, so they can be unit tested). */
object DriveNames {
    const val FOLDER_MIME = "application/vnd.google-apps.folder"

    /** Drive query strings quote values with ' and escape ' and \ with a backslash. */
    fun escape(s: String): String = s.replace("\\", "\\\\").replace("'", "\\'")

    fun folderQuery(name: String, parent: String): String =
        "name='" + escape(name) + "' and mimeType='" + FOLDER_MIME + "' and '" + escape(parent) + "' in parents and trashed=false"
}

/**
 * The few Google Drive calls Cloud backup needs: find or create a folder, and upload a new file into it.
 * Nothing is ever deleted, changed or downloaded (the Guard allows nothing else). [token] is a short-lived access token.
 */
class Drive(private val token: String) {
    private companion object {
        const val API = "https://www.googleapis.com/drive/v3"
        const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
    }

    private fun auth(): Map<String, String> = mapOf("Authorization" to "Bearer $token")

    private fun fail(what: String, r: Resp): Nothing {
        val body = r.body
        val hint = if (r.status == 401) {
            " The Google login was refused: reconnect Google Drive in Settings."
        } else if (body.contains("storageQuotaExceeded")) {
            " Your Google Drive is full."
        } else if (body.contains("accessNotConfigured") || body.contains("has not been used in project")) {
            " Turn on the Google Drive API for your project in Google Cloud (APIs & Services > Library)."
        } else if (r.status == 403) {
            " Google refused access. Check that your Google account is a test user (or the app is in production)."
        } else {
            ""
        }
        throw SyncError("Google Drive $what failed (${r.status}).$hint ${body.take(160)}".trim())
    }

    /** Finds (or creates) a folder called [name] inside [parent] ("root" is My Drive). Returns its id. */
    fun ensureFolder(name: String, parent: String): String {
        val q = DriveNames.folderQuery(name, parent)
        val found = Net.call("GET", "$API/files?q=${Net.enc(q)}&fields=files(id)&pageSize=1", auth())
        if (found.status != 200) fail("folder lookup", found)
        val files = found.obj()?.optJSONArray("files")
        if (files != null && files.length() > 0) {
            val id = files.getJSONObject(0).optString("id", "")
            if (id.isNotEmpty()) return id
        }
        val meta = JSONObject()
        meta.put("name", name)
        meta.put("mimeType", DriveNames.FOLDER_MIME)
        meta.put("parents", JSONArray().put(parent))
        val made = Net.call("POST", "$API/files?fields=id", auth(), json = meta)
        if (made.status != 200) fail("folder creation", made)
        val id = made.obj()?.optString("id", "") ?: ""
        if (id.isEmpty()) throw SyncError("Google Drive created the folder '$name' but did not say where.")
        return id
    }

    /** Uploads [file] as a new JSON file called [name] inside [parent]. The file is streamed from disk. */
    fun upload(name: String, parent: String, file: File) {
        val boundary = "tsbackup" + System.currentTimeMillis()
        val meta = JSONObject()
        meta.put("name", name)
        meta.put("parents", JSONArray().put(parent))
        val head = (
            "--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + meta.toString() +
                "\r\n--" + boundary + "\r\nContent-Type: application/json\r\n\r\n"
            ).toByteArray(Charsets.UTF_8)
        val tail = ("\r\n--" + boundary + "--").toByteArray(Charsets.UTF_8)
        val r = Net.postFile(
            "$UPLOAD/files?uploadType=multipart&fields=id", auth(),
            "multipart/related; boundary=$boundary", head, file, tail
        )
        if (r.status != 200) fail("upload of $name", r)
    }
}
