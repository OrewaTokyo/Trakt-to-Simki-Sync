package com.orewa.traktsimklsync.core.engine

import com.orewa.traktsimklsync.core.cloudbackup.BackupPlan
import com.orewa.traktsimklsync.core.model.SyncResult
import com.orewa.traktsimklsync.data.export.BackupStaging
import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.google.Drive
import com.orewa.traktsimklsync.net.google.Google
import com.orewa.traktsimklsync.net.http.Guard
import com.orewa.traktsimklsync.net.http.Net
import com.orewa.traktsimklsync.net.http.StopRequested
import com.orewa.traktsimklsync.net.http.SyncError
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Saves your AniList, MyAnimeList and Trakt data to your own Google Drive as JSON files:
 *
 *   Anime Backups / 2026-12-10_143012 / AniList | MyAnimeList | Trakt / *.json  (+ backup-info.json)
 *
 * Every file is written to the phone's cache, uploaded and deleted before the next one starts. A service that fails
 * does not stop the others. Nothing is changed on AniList, MyAnimeList or Trakt (all reads), and nothing on Drive is
 * ever deleted or overwritten: each backup is a new folder. Simkl and the sync memory are not used.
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

    fun run(): SyncResult {
        val why = BackupPlan.problem()
        if (why != null) throw SyncError(why)
        val steps = BackupPlan.steps()
        Guard.traktReads.set(0)
        SyncEngine.progressDone = 0
        SyncEngine.progressTotal = steps.size + 1
        log("Cloud backup: " + BackupPlan.services().joinToString(", ") + " to Google Drive.")
        log("Nothing is changed on those services: this only reads your lists.")

        log("Signing in to Google...")
        val drive = Drive(Google.accessToken())
        SyncEngine.checkStop()
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date())
        val root = drive.ensureFolder(BackupPlan.ROOT_FOLDER, "root")
        val runDir = drive.ensureFolder(stamp, root)
        log("Drive folder: ${BackupPlan.ROOT_FOLDER}/$stamp")

        val dirs = HashMap<String, String>()
        val done = ArrayList<Done>()
        val failed = ArrayList<Failed>()
        BackupStaging.clear()
        try {
            for (st in steps) {
                SyncEngine.checkStop()
                log("${st.service}: ${st.label}...")
                val f = BackupStaging.file(st.fileName)
                try {
                    val entries = f.bufferedWriter(Charsets.UTF_8).use { w -> st.make(w) }
                    SyncEngine.checkStop()
                    val bytes = f.length()
                    val dir = dirs.getOrPut(st.service) { drive.ensureFolder(st.service, runDir) }
                    drive.upload(st.fileName, dir, f)
                    done.add(Done(st.service, st.fileName, entries, bytes))
                    log("  saved ${st.service}/${st.fileName}: $entries entries, ${size(bytes)}")
                } catch (e: StopRequested) {
                    throw e
                } catch (e: SyncError) {
                    // No internet: every other file would fail the same way, so end the run (it can be started again).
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

            // A small note about this backup, next to its files (no logins, keys or names).
            SyncEngine.checkStop()
            val info = JSONObject()
            info.put("app", Net.APP_NAME)
            info.put("version", Net.APP_VERSION)
            info.put("created_utc", utcStamp())
            info.put("folder", stamp)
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
            val infoFile = BackupStaging.file("backup-info.json")
            try {
                infoFile.writeText(info.toString(2), Charsets.UTF_8)
                drive.upload("backup-info.json", runDir, infoFile)
            } catch (e: StopRequested) {
                throw e
            } catch (e: Exception) {
                log("  could not save backup-info.json: ${e.message}")
            } finally {
                infoFile.delete()
                SyncEngine.progressDone = SyncEngine.progressDone + 1
            }
        } finally {
            BackupStaging.clear()
        }

        var entriesTotal = 0
        for (d in done) entriesTotal += d.entries
        val sb = StringBuilder()
        sb.append("Folder: ").append(BackupPlan.ROOT_FOLDER).append("/").append(stamp).append("\n")
        for (d in done) {
            sb.append("saved ").append(d.service).append("/").append(d.name).append(": ")
                .append(d.entries).append(" entries, ").append(size(d.bytes)).append("\n")
        }
        for (x in failed) {
            sb.append("FAILED ").append(x.service).append("/").append(x.name).append(": ").append(x.error).append("\n")
        }
        val detail = sb.toString().trim()
        log("Requests this run: Trakt ${Guard.traktReads.get()} read(s). 0 changes made to your Trakt account.")

        if (done.isEmpty()) {
            val first = if (failed.isEmpty()) "no file could be made" else failed[0].error
            val m = "Nothing was backed up: $first"
            log(m)
            return SyncResult(false, m, 0, 0, detail = detail)
        }
        if (failed.isNotEmpty()) {
            val m = "Partly backed up: ${done.size} file(s) saved, ${failed.size} failed (see the log)."
            log(m)
            return SyncResult(false, m, 0, 0, read = done.size, detail = detail)
        }
        val m = "Backed up ${done.size} file(s), $entriesTotal entries, to Google Drive: ${BackupPlan.ROOT_FOLDER}/$stamp"
        log(m)
        return SyncResult(true, m, 0, 0, read = done.size, detail = detail)
    }
}
