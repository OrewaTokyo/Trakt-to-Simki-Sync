package com.orewa.traktsimklsync.core

import com.orewa.traktsimklsync.core.model.Play
import org.json.JSONObject

/** Builds Trakt-style history entries and turns them into plays, for the tests. */
object TestPlays {
    fun movieJson(id: Long, watched: String, trakt: Int): JSONObject = JSONObject(
        """{"id":$id,"watched_at":"$watched","type":"movie",
            "movie":{"title":"Movie $trakt","year":2020,"ids":{"trakt":$trakt,"imdb":"tt$trakt","tmdb":9$trakt}}}"""
    )

    fun episodeJson(id: Long, watched: String, season: Int, number: Int): JSONObject = JSONObject(
        """{"id":$id,"watched_at":"$watched","type":"episode",
            "episode":{"season":$season,"number":$number},
            "show":{"title":"Big Show","year":2015,"ids":{"trakt":77,"imdb":"tt7777","tvdb":4242,"slug":"big-show"}}}"""
    )

    fun onePieceJson(id: Long, watched: String, season: Int, number: Int, tvdb: Long?): JSONObject {
        val epIds = if (tvdb == null) "" else ""","ids":{"trakt":$id,"tvdb":$tvdb}"""
        return JSONObject(
            """{"id":$id,"watched_at":"$watched","type":"episode",
                "episode":{"season":$season,"number":$number$epIds},
                "show":{"title":"One Piece","year":1999,"ids":{"trakt":5,"imdb":"tt0388629","tvdb":81797,"tmdb":37854,"slug":"one-piece"}}}"""
        )
    }

    fun plays(vararg e: JSONObject): List<Play> = e.mapNotNull { Play.fromJson(it) }
}
