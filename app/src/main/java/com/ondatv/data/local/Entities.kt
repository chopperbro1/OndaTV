package com.ondatv.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.ondatv.data.model.ContentKind
import com.ondatv.data.model.PlaylistKind

/*
 * Every content table is keyed by `playlistId` with a cascading delete, so
 * removing a playlist takes its whole catalogue with it in one statement
 * rather than six passes.
 *
 * Index choices follow how the UI actually reads: always "rows for this
 * playlist, in this category, sorted by name", plus a name index for search.
 */

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val kind: PlaylistKind,
    val serverUrl: String,
    val username: String,
    val password: String,
    val m3uUrl: String,
    val epgUrl: String,
    val lastSyncedAt: Long?,
    /**
     * Newline-joined backup addresses, in failover order. A string column
     * rather than a child table: the list is tiny, always read with its
     * playlist, and never queried on its own. Appended last to match the
     * `ADD COLUMN` in MIGRATION_3_4.
     */
    val backupUrls: String,
)

@Entity(
    tableName = "categories",
    primaryKeys = ["playlistId", "kind", "categoryId"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("playlistId", "kind")],
)
data class CategoryEntity(
    val playlistId: Long,
    val kind: ContentKind,
    val categoryId: String,
    val name: String,
    /** Provider ordering, preserved so categories don't reshuffle per sync. */
    val sortIndex: Int,
)

@Entity(
    tableName = "live_streams",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [
        Index("playlistId", "streamId", unique = true),
        Index("playlistId", "categoryId"),
        Index("playlistId", "name"),
        Index("playlistId", "epgChannelId"),
    ],
)
data class LiveStreamEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val streamId: Int,
    val name: String,
    val logoUrl: String?,
    val categoryId: String?,
    val epgChannelId: String?,
    val directUrl: String?,
    val isAdult: Boolean,
    val num: Int?,
    /**
     * ISO 639-1 code read off the provider's own tagging at sync time, or null
     * when nothing recognisable was found. Null is *untagged*, a state the
     * viewer's language filter treats according to its own toggle — never as a
     * language in its own right.
     */
    val language: String?,
)

@Entity(
    tableName = "movies",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [
        Index("playlistId", "streamId", unique = true),
        Index("playlistId", "categoryId"),
        Index("playlistId", "name"),
    ],
)
data class MovieEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val streamId: Int,
    val name: String,
    val posterUrl: String?,
    val categoryId: String?,
    val containerExtension: String,
    val rating: Double,
    val plot: String?,
    val genre: String?,
    val releaseDate: String?,
    val durationSecs: Int?,
    val director: String?,
    val actors: String?,
    val tmdbId: String?,
    val directUrl: String?,
    val addedAt: Long?,
    /** See [LiveStreamEntity.language]. */
    val language: String?,
)

@Entity(
    tableName = "series",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [
        Index("playlistId", "seriesId", unique = true),
        Index("playlistId", "categoryId"),
        Index("playlistId", "name"),
    ],
)
data class SeriesEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val seriesId: Int,
    val name: String,
    val posterUrl: String?,
    val categoryId: String?,
    val plot: String?,
    val genre: String?,
    val actors: String?,
    val director: String?,
    val releaseDate: String?,
    val rating: Double,
    val tmdbId: String?,
    val addedAt: Long?,
    /** See [LiveStreamEntity.language]. */
    val language: String?,
)

@Entity(
    tableName = "episodes",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [
        Index("playlistId", "episodeId", unique = true),
        Index("playlistId", "seriesId", "season", "episodeNum"),
    ],
)
data class EpisodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val seriesId: Int,
    val episodeId: String,
    val season: Int,
    val episodeNum: Int,
    val title: String,
    val containerExtension: String,
    val plot: String?,
    val stillUrl: String?,
    val durationSecs: Int?,
    val airDate: String?,
    val directUrl: String?,
)

@Entity(
    tableName = "epg_listings",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [
        // The only guide query the UI makes is "what is on this channel around
        // now", so the index leads with the channel and then the window.
        Index("playlistId", "channelId", "startMillis"),
        Index("playlistId", "endMillis"),
    ],
)
data class EpgListingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val channelId: String,
    val startMillis: Long,
    val endMillis: Long,
    val title: String,
    val description: String?,
)

/**
 * Playback position, keyed by a stable media key rather than a row id.
 *
 * A catalogue re-sync reassigns autogenerated ids, so storing progress against
 * one would silently reset every title the user had part-watched.
 */
@Entity(
    tableName = "watch_progress",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("playlistId", "updatedAt")],
)
data class WatchProgressEntity(
    @PrimaryKey val mediaKey: String,
    val playlistId: Long,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val title: String,
    val posterUrl: String?,
    val kind: ContentKind,
)

@Entity(
    tableName = "favorites",
    primaryKeys = ["mediaKey"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("playlistId")],
)
data class FavoriteEntity(
    val mediaKey: String,
    val playlistId: Long,
    val addedAt: Long,
)

/**
 * Metadata fetched from TMDB or TVDB for one title.
 *
 * Keyed by [mediaKey] rather than by a provider id for the same reason watch
 * progress is (see `PlaybackKeys`): a re-sync reassigns row ids, and keying on
 * one would throw the whole cache away every refresh.
 *
 * Deliberately *not* foreign-keyed to the playlist. The cache is keyed by a
 * value that already contains the playlist id, and keeping it independent
 * means removing and re-adding a playlist does not force every description to
 * be fetched again — which, at one request per title, is the difference
 * between a few seconds and a rate-limit.
 */
@Entity(tableName = "metadata")
data class MetadataEntity(
    @PrimaryKey val mediaKey: String,
    /** `tmdb` or `tvdb`, so a later lookup knows which key it came from. */
    val source: String,
    val remoteId: String?,
    val overview: String?,
    val posterUrl: String?,
    val backdropUrl: String?,
    val rating: Double?,
    val year: String?,
    val genres: String?,
    val fetchedAt: Long,
    /**
     * A miss, remembered.
     *
     * Providers mangle titles ("Movie.Name.2019.1080p.WEB"), and some of those
     * will never match anything. Without a negative cache every visit to such
     * a title re-queries, which is both slow and the fastest way to spend an
     * API quota on nothing.
     */
    val notFound: Boolean,
)
