package com.orewa.traktsimklsync.core.cloudbackup

import com.orewa.traktsimklsync.data.store.Store
import com.orewa.traktsimklsync.net.anilist.AniList
import com.orewa.traktsimklsync.net.mal.Mal
import com.orewa.traktsimklsync.net.trakt.TraktBackup
import java.io.Writer

/** One file of a backup: which service it belongs to, its name on Drive, and how to write it. [make] returns the entry count. */
class BackupStep(val service: String, val fileName: String, val label: String, val make: (Writer) -> Int)

/** What Cloud backup will save, worked out from the saved settings. */
object BackupPlan {
    const val ROOT_FOLDER = "Anime Backups"
    const val ANILIST = "AniList"
    const val MAL = "MyAnimeList"
    const val TRAKT = "Trakt"

    /** Trakt lists that are saved as they come (read-only). File name, Trakt path, what to call it in the log. */
    private val TRAKT_LISTS = listOf(
        Triple("trakt_watched_movies.json", "/users/me/watched/movies", "watched movies"),
        Triple("trakt_watched_shows.json", "/users/me/watched/shows", "watched shows"),
        Triple("trakt_ratings.json", "/users/me/ratings", "ratings"),
        Triple("trakt_watchlist.json", "/users/me/watchlist", "watchlist"),
        Triple("trakt_collection_movies.json", "/users/me/collection/movies", "movie collection"),
        Triple("trakt_collection_shows.json", "/users/me/collection/shows", "show collection"),
        Triple("trakt_favorites.json", "/users/me/favorites", "favorites")
    )

    /** The services that will be backed up (a service with nothing filled in is skipped). */
    fun services(): List<String> {
        val out = ArrayList<String>()
        if (Store.anilistUser.isNotEmpty()) out.add(ANILIST)
        if (Store.malUser.isNotEmpty() && Store.malClientId.isNotEmpty()) out.add(MAL)
        if (Store.backupTrakt && Store.traktConnected && Store.traktClientId.isNotEmpty()) out.add(TRAKT)
        return out
    }

    /** Why a backup cannot start right now, or null when it can. */
    fun problem(): String? {
        if (Store.googleClientId.isEmpty() || Store.googleClientSecret.isEmpty()) {
            return "Save the Google Client ID and Client secret first (Settings, Cloud backup)."
        }
        if (Store.googleUnreadable) return "The saved Google login can't be read any more. Reconnect Google Drive (Settings, Cloud backup)."
        if (!Store.googleConnected) return "Connect Google Drive first (Settings, Cloud backup)."
        if (services().isEmpty()) {
            return "Nothing to back up yet: add an AniList or MyAnimeList username, or turn Trakt on (Settings, Cloud backup)."
        }
        return null
    }

    /** Every file of the backup, in the order it is made. Each is made, uploaded and deleted before the next one. */
    fun steps(): List<BackupStep> {
        val out = ArrayList<BackupStep>()
        val services = services()
        if (services.contains(ANILIST)) {
            val user = Store.anilistUser
            val token = Store.anilistToken
            out.add(BackupStep(ANILIST, "anilist_anime.json", "anime list") { w -> AniList.write(user, token, "ANIME", w) })
            out.add(BackupStep(ANILIST, "anilist_manga.json", "manga list") { w -> AniList.write(user, token, "MANGA", w) })
        }
        if (services.contains(MAL)) {
            val user = Store.malUser
            val id = Store.malClientId
            out.add(BackupStep(MAL, "mal_anime.json", "anime list") { w -> Mal.write(user, id, "anime", Mal.ANIME_FIELDS, w) })
            out.add(BackupStep(MAL, "mal_manga.json", "manga list") { w -> Mal.write(user, id, "manga", Mal.MANGA_FIELDS, w) })
        }
        if (services.contains(TRAKT)) {
            for ((file, path, label) in TRAKT_LISTS) {
                out.add(BackupStep(TRAKT, file, label) { w -> TraktBackup.streamArray(path, w) })
            }
            out.add(BackupStep(TRAKT, "trakt_history.json", "watch history") { w -> TraktBackup.streamArray("/sync/history", w) })
            out.add(BackupStep(TRAKT, "trakt_lists.json", "custom lists") { w -> TraktBackup.writeLists(w) })
        }
        return out
    }
}
