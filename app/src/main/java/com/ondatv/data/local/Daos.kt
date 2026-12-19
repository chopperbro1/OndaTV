package com.ondatv.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.ondatv.data.model.ContentKind
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY id")
    fun observeAll(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE id = :id")
    suspend fun byId(id: Long): PlaylistEntity?

    @Query("SELECT COUNT(*) FROM playlists")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(playlist: PlaylistEntity): Long

    @Upsert
    suspend fun upsert(playlist: PlaylistEntity)

    @Query("UPDATE playlists SET lastSyncedAt = :at WHERE id = :id")
    suspend fun markSynced(id: Long, at: Long)

    @Query("UPDATE playlists SET epgUrl = :url WHERE id = :id")
    suspend fun setEpgUrl(id: Long, url: String)

    @Query("UPDATE playlists SET serverUrl = :url WHERE id = :id")
    suspend fun setServerUrl(id: Long, url: String)

    @Query("UPDATE playlists SET m3uUrl = :url WHERE id = :id")
    suspend fun setM3uUrl(id: Long, url: String)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories WHERE playlistId = :playlistId AND kind = :kind ORDER BY sortIndex, name")
    fun observe(playlistId: Long, kind: ContentKind): Flow<List<CategoryEntity>>

    @Upsert
    suspend fun upsertAll(rows: List<CategoryEntity>)

    @Query("DELETE FROM categories WHERE playlistId = :playlistId AND kind = :kind")
    suspend fun clear(playlistId: Long, kind: ContentKind)
}

/** One row of the per-language content counts shown in Settings. */
data class LanguageCountRow(
    /** The ISO code, or null for untagged rows. */
    val language: String?,
    val n: Int,
)

@Dao
interface LiveStreamDao {
    @Query(
        """
        SELECT * FROM live_streams
        WHERE playlistId = :playlistId
          AND (:categoryId IS NULL OR categoryId = :categoryId)
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY num IS NULL, num, name
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun page(
        playlistId: Long,
        categoryId: String?,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<LiveStreamEntity>

    /**
     * A page across several categories at once — the generalized bucket
     * filter, which owns a set of provider category ids rather than one.
     */
    @Query(
        """
        SELECT * FROM live_streams
        WHERE playlistId = :playlistId
          AND categoryId IN (:categoryIds)
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY num IS NULL, num, name
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun pageInCategories(
        playlistId: Long,
        categoryIds: List<String>,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<LiveStreamEntity>

    /**
     * A page of the favourited channels only.
     *
     * Filtered here rather than over a loaded page: with 60 rows a page, a
     * favourite further down the catalogue would otherwise stay missing until
     * the viewer had scrolled to it.
     *
     * The key is spelled out to match `PlaybackKeys` exactly, because
     * favourites store that string and nothing else to join on;
     * `PlaybackKeysTest` pins the format so the two cannot drift apart.
     * `EXISTS` rather than a join keeps `SELECT *` to this table's columns.
     */
    @Query(
        """
        SELECT * FROM live_streams
        WHERE playlistId = :playlistId
          AND EXISTS (
              SELECT 1 FROM favorites
              WHERE favorites.playlistId = :playlistId
                AND favorites.mediaKey = 'live:' || live_streams.playlistId || ':' || live_streams.streamId
          )
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY num IS NULL, num, name
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun favoritePage(
        playlistId: Long,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<LiveStreamEntity>

    @Query(
        """
        SELECT * FROM live_streams
        WHERE playlistId = :playlistId
          AND (:categoryId IS NULL OR categoryId = :categoryId)
        ORDER BY num IS NULL, num, name
        """
    )
    fun observe(playlistId: Long, categoryId: String?): Flow<List<LiveStreamEntity>>

    @Query("SELECT * FROM live_streams WHERE playlistId = :playlistId AND streamId = :streamId")
    suspend fun byStreamId(playlistId: Long, streamId: Int): LiveStreamEntity?

    /**
     * Search is a `LIKE` scan rather than FTS on purpose: an FTS index over a
     * 300k-row catalogue costs more to build during every sync than it saves
     * on the handful of searches a TV user performs, and `LIKE 'x%'` still
     * uses the `(playlistId, name)` index for prefix matches.
     */
    @Query(
        """
        SELECT * FROM live_streams
        WHERE playlistId = :playlistId AND name LIKE '%' || :query || '%' ESCAPE '\'
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY CASE WHEN name LIKE :query || '%' ESCAPE '\' THEN 0 ELSE 1 END, name
        LIMIT :limit
        """
    )
    suspend fun search(
        playlistId: Long,
        query: String,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
    ): List<LiveStreamEntity>

    @Query("SELECT COUNT(*) FROM live_streams WHERE playlistId = :playlistId")
    suspend fun count(playlistId: Long): Int

    @Upsert
    suspend fun upsertAll(rows: List<LiveStreamEntity>)

    @Query("DELETE FROM live_streams WHERE playlistId = :playlistId")
    suspend fun clear(playlistId: Long)

    /**
     * How much content carries each language tag, across all three sections.
     *
     * Powers the counts shown beside each choice in Settings, so the viewer
     * can see what a filter would actually leave before committing to it —
     * a provider that tags nothing should look like it tags nothing.
     */
    @Query(
        """
        SELECT language, COUNT(*) AS n FROM (
            SELECT language FROM live_streams WHERE playlistId = :playlistId
            UNION ALL
            SELECT language FROM movies WHERE playlistId = :playlistId
            UNION ALL
            SELECT language FROM series WHERE playlistId = :playlistId
        )
        GROUP BY language
        ORDER BY n DESC
        """
    )
    suspend fun languageCounts(playlistId: Long): List<LanguageCountRow>
}

@Dao
interface MovieDao {
    @Query(
        """
        SELECT * FROM movies
        WHERE playlistId = :playlistId
          AND (:categoryId IS NULL OR categoryId = :categoryId)
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY name
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun page(
        playlistId: Long,
        categoryId: String?,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<MovieEntity>

    /** A page of the favourited movies only; see [LiveStreamDao.favoritePage]. */
    @Query(
        """
        SELECT * FROM movies
        WHERE playlistId = :playlistId
          AND EXISTS (
              SELECT 1 FROM favorites
              WHERE favorites.playlistId = :playlistId
                AND favorites.mediaKey = 'movie:' || movies.playlistId || ':' || movies.streamId
          )
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY name
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun favoritePage(
        playlistId: Long,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<MovieEntity>

    @Query("SELECT * FROM movies WHERE playlistId = :playlistId ORDER BY addedAt DESC, id DESC LIMIT :limit")
    suspend fun recentlyAdded(playlistId: Long, limit: Int): List<MovieEntity>

    @Query("SELECT * FROM movies WHERE playlistId = :playlistId AND streamId = :streamId")
    suspend fun byStreamId(playlistId: Long, streamId: Int): MovieEntity?

    @Query(
        """
        SELECT * FROM movies
        WHERE playlistId = :playlistId AND name LIKE '%' || :query || '%' ESCAPE '\'
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY CASE WHEN name LIKE :query || '%' ESCAPE '\' THEN 0 ELSE 1 END, name
        LIMIT :limit
        """
    )
    suspend fun search(
        playlistId: Long,
        query: String,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
    ): List<MovieEntity>

    @Query("SELECT COUNT(*) FROM movies WHERE playlistId = :playlistId")
    suspend fun count(playlistId: Long): Int

    @Upsert
    suspend fun upsertAll(rows: List<MovieEntity>)

    @Query("UPDATE movies SET plot = :plot, durationSecs = :duration, director = :director, actors = :actors, releaseDate = :release, posterUrl = COALESCE(:poster, posterUrl), containerExtension = :container WHERE playlistId = :playlistId AND streamId = :streamId")
    suspend fun enrich(
        playlistId: Long,
        streamId: Int,
        plot: String?,
        duration: Int?,
        director: String?,
        actors: String?,
        release: String?,
        poster: String?,
        container: String,
    )

    @Query("DELETE FROM movies WHERE playlistId = :playlistId")
    suspend fun clear(playlistId: Long)
}

@Dao
interface SeriesDao {
    @Query(
        """
        SELECT * FROM series
        WHERE playlistId = :playlistId
          AND (:categoryId IS NULL OR categoryId = :categoryId)
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY name
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun page(
        playlistId: Long,
        categoryId: String?,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<SeriesEntity>

    /** A page of the favourited series only; see [LiveStreamDao.favoritePage]. */
    @Query(
        """
        SELECT * FROM series
        WHERE playlistId = :playlistId
          AND EXISTS (
              SELECT 1 FROM favorites
              WHERE favorites.playlistId = :playlistId
                AND favorites.mediaKey = 'series:' || series.playlistId || ':' || series.seriesId
          )
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY name
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun favoritePage(
        playlistId: Long,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<SeriesEntity>

    @Query("SELECT * FROM series WHERE playlistId = :playlistId ORDER BY addedAt DESC, id DESC LIMIT :limit")
    suspend fun recentlyAdded(playlistId: Long, limit: Int): List<SeriesEntity>

    @Query("SELECT * FROM series WHERE playlistId = :playlistId AND seriesId = :seriesId")
    suspend fun bySeriesId(playlistId: Long, seriesId: Int): SeriesEntity?

    @Query(
        """
        SELECT * FROM series
        WHERE playlistId = :playlistId AND name LIKE '%' || :query || '%' ESCAPE '\'
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY CASE WHEN name LIKE :query || '%' ESCAPE '\' THEN 0 ELSE 1 END, name
        LIMIT :limit
        """
    )
    suspend fun search(
        playlistId: Long,
        query: String,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
    ): List<SeriesEntity>

    @Query("SELECT COUNT(*) FROM series WHERE playlistId = :playlistId")
    suspend fun count(playlistId: Long): Int

    @Upsert
    suspend fun upsertAll(rows: List<SeriesEntity>)

    @Query("DELETE FROM series WHERE playlistId = :playlistId")
    suspend fun clear(playlistId: Long)
}

@Dao
interface EpisodeDao {
    @Query("SELECT * FROM episodes WHERE playlistId = :playlistId AND seriesId = :seriesId ORDER BY season, episodeNum")
    suspend fun forSeries(playlistId: Long, seriesId: Int): List<EpisodeEntity>

    @Query("SELECT * FROM episodes WHERE playlistId = :playlistId AND episodeId = :episodeId")
    suspend fun byEpisodeId(playlistId: Long, episodeId: String): EpisodeEntity?

    @Upsert
    suspend fun upsertAll(rows: List<EpisodeEntity>)

    @Query("DELETE FROM episodes WHERE playlistId = :playlistId AND seriesId = :seriesId")
    suspend fun clearSeries(playlistId: Long, seriesId: Int)

    @Query("DELETE FROM episodes WHERE playlistId = :playlistId")
    suspend fun clear(playlistId: Long)

    /**
     * Clears cached episodes for [playlistId] while preserving any episode row
     * currently referenced by `watch_progress` (`episode:<playlistId>:<episodeId>`),
     * so Continue Watching items remain playable after an Xtream sync.
     */
    @Query(
        """
        DELETE FROM episodes
        WHERE playlistId = :playlistId
          AND NOT EXISTS (
              SELECT 1 FROM watch_progress
              WHERE watch_progress.playlistId = :playlistId
                AND watch_progress.mediaKey = 'episode:' || episodes.playlistId || ':' || episodes.episodeId
          )
        """
    )
    suspend fun clearExceptInProgress(playlistId: Long)
}

@Dao
interface EpgDao {
    /**
     * Now-and-next for one channel: the programme covering [now] plus what
     * follows. Ordering by `startMillis` first lets the `(playlistId, channelId,
     * startMillis)` index do the sorting; the tie-breakers only order
     * programmes that start together, so that the same one is always picked.
     */
    @Query(
        """
        SELECT * FROM epg_listings
        WHERE playlistId = :playlistId AND channelId = :channelId AND endMillis > :now
        ORDER BY startMillis, endMillis, id
        LIMIT :limit
        """
    )
    suspend fun upcoming(playlistId: Long, channelId: String, now: Long, limit: Int): List<EpgListingEntity>

    /** The programme on air right now for a batch of channels, for list rows. */
    @Query(
        """
        SELECT * FROM epg_listings
        WHERE playlistId = :playlistId
          AND channelId IN (:channelIds)
          AND startMillis <= :now AND endMillis > :now
        """
    )
    suspend fun onNow(playlistId: Long, channelIds: List<String>, now: Long): List<EpgListingEntity>

    /**
     * Every programme overlapping a time window, for the guide grid.
     * Ordered by channel then start so the caller can group without sorting.
     *
     * `endMillis, id` settle exact ties. `GuideMath.cells` keeps the first of
     * several listings for one slot, and without them "first" was whatever
     * SQLite returned, so the title could differ from one query to the next.
     */
    @Query(
        """
        SELECT * FROM epg_listings
        WHERE playlistId = :playlistId
          AND channelId IN (:channelIds)
          AND endMillis > :fromMillis AND startMillis < :toMillis
        ORDER BY channelId, startMillis, endMillis, id
        """
    )
    suspend fun inWindow(
        playlistId: Long,
        channelIds: List<String>,
        fromMillis: Long,
        toMillis: Long,
    ): List<EpgListingEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(rows: List<EpgListingEntity>)

    /**
     * Blocking insert, for the XMLTV import.
     *
     * The pull parser hands out batches from a synchronous callback, and the
     * import already runs on an IO dispatcher, so suspending there would mean
     * wrapping every batch in `runBlocking` for no benefit. Must not be called
     * from the main thread.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertAllBlocking(rows: List<EpgListingEntity>)

    /** Drops programmes that ended before [before], keeping the table bounded. */
    @Query("DELETE FROM epg_listings WHERE playlistId = :playlistId AND endMillis < :before")
    suspend fun pruneBefore(playlistId: Long, before: Long)

    @Query("DELETE FROM epg_listings WHERE playlistId = :playlistId")
    suspend fun clear(playlistId: Long)

    /**
     * The newest row id in the playlist's guide, or null when it has none.
     *
     * Ids are `AUTOINCREMENT`, so every row a later import writes has a larger
     * one; [deleteUpTo] uses that to drop exactly the rows that predate it.
     */
    @Query("SELECT MAX(id) FROM epg_listings WHERE playlistId = :playlistId")
    suspend fun maxId(playlistId: Long): Long?

    /** Drops the playlist's guide rows with an id up to [maxId]; see [maxId]. */
    @Query("DELETE FROM epg_listings WHERE playlistId = :playlistId AND id <= :maxId")
    suspend fun deleteUpTo(playlistId: Long, maxId: Long)

    /** Drops guide rows inserted after [baselineId] when an EPG import fails partway. */
    @Query("DELETE FROM epg_listings WHERE playlistId = :playlistId AND id > :baselineId")
    suspend fun deleteAfter(playlistId: Long, baselineId: Long)

    @Query("SELECT COUNT(*) FROM epg_listings WHERE playlistId = :playlistId")
    suspend fun count(playlistId: Long): Int

    /** Whether the playlist has any guide at all; cheaper than [count] for a yes/no. */
    @Query("SELECT EXISTS(SELECT 1 FROM epg_listings WHERE playlistId = :playlistId)")
    suspend fun hasAny(playlistId: Long): Boolean

    /** Latest programme end in the playlist's stored guide, or null when it has none. */
    @Query("SELECT MAX(endMillis) FROM epg_listings WHERE playlistId = :playlistId")
    suspend fun latestEnd(playlistId: Long): Long?
}

@Dao
interface WatchProgressDao {
    @Query(
        """
        SELECT * FROM watch_progress
        WHERE playlistId = :playlistId
          AND durationMs > 0
          AND CAST(positionMs AS REAL) / durationMs BETWEEN 0.01 AND 0.95
        ORDER BY updatedAt DESC
        LIMIT :limit
        """
    )
    fun observeContinueWatching(playlistId: Long, limit: Int): Flow<List<WatchProgressEntity>>

    @Query("SELECT * FROM watch_progress WHERE mediaKey = :mediaKey")
    suspend fun byKey(mediaKey: String): WatchProgressEntity?

    @Query("SELECT * FROM watch_progress WHERE mediaKey IN (:mediaKeys)")
    suspend fun byKeys(mediaKeys: List<String>): List<WatchProgressEntity>

    @Upsert
    suspend fun upsert(row: WatchProgressEntity)

    @Query("DELETE FROM watch_progress WHERE mediaKey = :mediaKey")
    suspend fun delete(mediaKey: String)
}

@Dao
interface FavoriteDao {
    @Query("SELECT mediaKey FROM favorites WHERE playlistId = :playlistId")
    fun observeKeys(playlistId: Long): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE mediaKey = :mediaKey)")
    suspend fun isFavorite(mediaKey: String): Boolean

    @Upsert
    suspend fun add(row: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE mediaKey = :mediaKey")
    suspend fun remove(mediaKey: String)
}


@Dao
interface MetadataDao {
    @Query("SELECT * FROM metadata WHERE mediaKey = :mediaKey")
    suspend fun byKey(mediaKey: String): MetadataEntity?

    @Query("SELECT * FROM metadata WHERE mediaKey IN (:mediaKeys)")
    suspend fun byKeys(mediaKeys: List<String>): List<MetadataEntity>

    @Upsert
    suspend fun upsert(metadata: MetadataEntity)

    /** Used when the viewer changes an API key: the old results may be wrong. */
    @Query("DELETE FROM metadata WHERE source = :source")
    suspend fun clearSource(source: String)
}
