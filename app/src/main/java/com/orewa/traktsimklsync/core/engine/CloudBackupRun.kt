package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.cloudbackup.BackupPlan
import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.data.export.CloudBackupExport
import com.orewa.traktsimklsync.net.http.Guard
import com.orewa.traktsimklsync.net.http.Net
import com.orewa.traktsimklsync.net.http.StopRequested
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Makes one backup file from your AniList, MyAnimeList and Trakt data:
 *
 *   anime-backup.zip: a folder each for AniList, MyAnimeList and Trakt (JSON files inside), and backup-info.json
 *
 * You then save that zip wherever you like (Google Drive, the phone...) with Android's own Save dialog, so no
 * Google login or keys are needed. Every list is written to a temporary file, put in the zip and deleted before the
 * next one starts, so a huge Trakt history is never held in memory. A service that fails does not stop the others.
 * Nothing is changed on AniList, MyAnimeList or Trakt (all reads). Simkl and the sync memory are not used.
 */
internal object CloudBackupRun {
    private fun log(m: String) = SyncEngine.log(m)

    private class Done(val service: String, val name: String, val entries: Int, val bytes: Long)
    private class Failed(val service: String, val name: String, val error: String)

    private fun size(b: Long): String {
        if (b < 1024L) return "$b B"
        if (b < 1024L * 1024L) return (b / 1024L).toString() + " KB"
        val tenths = b * 10L / (1024L * 1024L)
        return (tenths / 10L).toString() + "." + (tenths % 10L).toString() + " MB"
    }

    private fun utcStamp(): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date())
    }

    private fun addEntry(zos: ZipOutputStream, name: String, f: File) {
        zos.putNextEntry(ZipEntry(name))
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                zos.write(buf, 0, n)
            }
        }
        zos.closeEntry()
    }

    fun run(): SyncResult {
        val why = BackupPlan.problem()
        if (why != null) throw SyncError(why)
        val steps = BackupPlan.steps()
        Guard.traktReads.set(0)
        SyncEngine.progressDone = 0
        SyncEngine.progressTotal = steps.size
        log("Anime backup: " + BackupPlan.services().joinToString(", ") + ".")
        log("Nothing is changed on those services: this only reads your lists.")

        val done = ArrayList<Done>()
        val failed = ArrayList<Failed>()
        CloudBackupExport.clearParts()
        val tmp = CloudBackupExport.tmpZip()
        tmp.delete()
        val zos = ZipOutputStream(BufferedOutputStream(FileOutputStream(tmp)))
        var finished = false
        try {
            for (st in steps) {
                SyncEngine.checkStop()
                log("${st.service}: ${st.label}...")
                val f = CloudBackupExport.part(st.fileName)
                try {
                    val entries = f.bufferedWriter(Charsets.UTF_8).use { w -> st.make(w) }
                    SyncEngine.checkStop()
                    val bytes = f.length()
                    addEntry(zos, st.service + "/" + st.fileName, f)
                    done.add(Done(st.service, st.fileName, entries, bytes))
                    log("  added ${st.service}/${st.fileName}: $entries entries, ${size(bytes)}")
                } catch (e: StopRequested) {
                    throw e
                } catch (e: SyncError) {
                    // No internet: every other list would fail the same way, so end the run (it can be started again).
                    if (e.transient) throw e
                    failed.add(Failed(st.service, st.fileName, e.message ?: "failed"))
                    log("  FAILED ${st.service}/${st.fileName}: ${e.message}")
                } catch (e: Exception) {
                    failed.add(Failed(st.service, st.fileName, e.toString()))
                    log("  FAILED ${st.service}/${st.fileName}: $e")
                } finally {
                    f.delete()
                    SyncEngine.progressDone = SyncEngine.progressDone + 1
                }
            }

            // A small note about this backup, inside the zip (no logins, keys or names).
            val info = JSONObject()
            info.put("app", Net.APP_NAME)
            info.put("version", Net.APP_VERSION)
            info.put("created_utc", utcStamp())
            val doneArr = JSONArray()
            for (d in done) {
                doneArr.put(JSONObject().put("service", d.service).put("file", d.name).put("entries", d.entries).put("bytes", d.bytes))
            }
            info.put("files", doneArr)
            val failArr = JSONArray()
            for (x in failed) {
                failArr.put(JSONObject().put("service", x.service).put("file", x.name).put("error", x.error))
            }
            info.put("failed", failArr)
            zos.putNextEntry(ZipEntry("backup-info.json"))
            zos.write(info.toString(2).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            finished = true
        } finally {
            try {
                zos.close()
            } catch (e: Exception) {
                // already closed or broken: the file is dropped below if the run did not finish
            }
            CloudBackupExport.clearParts()
            if (!finished) tmp.delete()
        }

        var entriesTotal = 0
        for (d in done) entriesTotal += d.entries
        val sb = StringBuilder()
        for (d in done) {
            sb.append(d.service).append("/").append(d.name).append(": ")
                .append(d.entries).append(" entries, ").append(size(d.bytes)).append("\n")
        }
        for (x in failed) {
            sb.append("FAILED ").append(x.service).append("/").append(x.name).append(": ").append(x.error).append("\n")
        }
        val detail = sb.toString().trim()
        log("Requests this run: Trakt ${Guard.traktReads.get()} read(s). 0 changes made to your Trakt account.")

        if (done.isEmpty()) {
            tmp.delete()
            val first = if (failed.isEmpty()) "no list could be made" else failed[0].error
            val m = "Nothing was backed up: $first"
            log(m)
            return SyncResult(false, m, 0, 0, detail = detail)
        }
        val zipSize = tmp.length()
        val head = "${done.size} file(s), $entriesTotal entries, zip ${size(zipSize)}"
        if (!CloudBackupExport.commit(head + "\n" + detail)) {
            tmp.delete()
            throw SyncError("Could not keep the backup file on this phone (is the storage full?).")
        }
        if (failed.isNotEmpty()) {
            val m = "Partly backed up: ${done.size} file(s) in the zip, ${failed.size} failed (see the log). Save the zip from Tools."
            log(m)
            return SyncResult(false, m, 0, 0, read = done.size, detail = detail)
        }
        val m = "Backup ready: $head. Save it from Tools (for example to Google Drive)."
        log(m)
        return SyncResult(true, m, 0, 0, read = done.size, detail = detail)
    }
}
