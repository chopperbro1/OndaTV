package com.ondatv.data.model

/** Which of the three catalogue sections a category or title belongs to. */
enum class ContentKind { LIVE, MOVIE, SERIES }

/** A provider category ("Sports", "4K Movies", …) within one [ContentKind]. */
data class Category(
    val id: String,
    val playlistId: Long,
    val name: String,
    val kind: ContentKind,
)

/** A live channel. */
data class LiveStream(
    val id: Long = 0,
    val playlistId: Long,
    /** Xtream `stream_id`; for M3U entries, a stable hash of the stream URL. */
    val streamId: Int,
    val name: String,
    val logoUrl: String? = null,
    val categoryId: String? = null,
    /** `tvg-id` / `epg_channel_id` — the key that joins a channel to the guide. */
    val epgChannelId: String? = null,
    /** Set for M3U playlists, where the URL is given rather than derived. */
    val directUrl: String? = null,
    val isAdult: Boolean = false,
    /** Provider-declared channel number, used as the default sort key. */
    val num: Int? = null,
)

/** An on-demand movie. */
data class Movie(
    val id: Long = 0,
    val playlistId: Long,
    val streamId: Int,
    val name: String,
    val posterUrl: String? = null,
    val categoryId: String? = null,
    /** Container to append to the play URL (`mp4`, `mkv`, …). */
    val containerExtension: String = "mp4",
    val rating: Double = 0.0,
    val plot: String? = null,
    val genre: String? = null,
    val releaseDate: String? = null,
    val durationSecs: Int? = null,
    val director: String? = null,
    val actors: String? = null,
    val tmdbId: String? = null,
    val directUrl: String? = null,
    val addedAt: Long? = null,
)

/** A series shell; its episodes are fetched on demand. */
data class Series(
    val id: Long = 0,
    val playlistId: Long,
    val seriesId: Int,
    val name: String,
    val posterUrl: String? = null,
    val categoryId: String? = null,
    val plot: String? = null,
    val genre: String? = null,
    val actors: String? = null,
    val director: String? = null,
    val releaseDate: String? = null,
    val rating: Double = 0.0,
    val tmdbId: String? = null,
    val addedAt: Long? = null,
)

/** One episode of a [Series]. */
data class Episode(
    val id: Long = 0,
    val playlistId: Long,
    val seriesId: Int,
    /** Xtream episode id — the path component in a `/series/` play URL. */
    val episodeId: String,
    val season: Int,
    val episodeNum: Int,
    val title: String,
    val containerExtension: String = "mp4",
    val plot: String? = null,
    val stillUrl: String? = null,
    val durationSecs: Int? = null,
    val airDate: String? = null,
    val directUrl: String? = null,
)

/** One guide entry. [startMillis] and [endMillis] are epoch millis, UTC. */
data class EpgListing(
    val id: Long = 0,
    val playlistId: Long,
    val channelId: String,
    val startMillis: Long,
    val endMillis: Long,
    val title: String,
    val description: String? = null,
) {
    fun isLiveAt(now: Long): Boolean = now in startMillis until endMillis

    /** Fraction elapsed in 0f..1f, for the progress bar on a channel card. */
    fun progressAt(now: Long): Float {
        val span = endMillis - startMillis
        if (span <= 0L) return 0f
        return ((now - startMillis).toFloat() / span).coerceIn(0f, 1f)
    }
}

/**
 * How far through a title the viewer got.
 *
 * Keyed by [mediaKey] — see `PlaybackKeys` — so a movie, an episode and a
 * channel never collide, and so the key survives a catalogue re-sync that
 * reassigns local row ids.
 */
data class WatchProgress(
    val mediaKey: String,
    val playlistId: Long,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    /** Denormalised so "Continue watching" renders without a join per row. */
    val title: String,
    val posterUrl: String? = null,
    val kind: ContentKind,
) {
    val fraction: Float
        get() = if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

    /**
     * Whether the title counts as finished.
     *
     * The last 5% counts as "watched" so credits don't leave a title
     * stuck in Continue Watching forever.
     */
    val isFinished: Boolean get() = fraction >= 0.95f
}
