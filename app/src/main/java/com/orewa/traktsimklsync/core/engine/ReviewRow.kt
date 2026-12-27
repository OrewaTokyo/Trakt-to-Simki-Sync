package com.orewa.traktsimklsync.core.engine

/** One episode (or the movie itself) in the review list, with every new play of it. */
class ReviewEpisode(val name: String, val ids: List<Long>)

/** One title in the "review before sending" list. */
class ReviewRow(val key: String, val label: String, val isMovie: Boolean, val episodes: List<ReviewEpisode>)
