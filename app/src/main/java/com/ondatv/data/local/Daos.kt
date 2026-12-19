package com.ondatv.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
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

    /**
     * Writes [playlist] only if its row still exists; returns the number of
     * rows changed. Unlike [upsert], this can never re-create a playlist that
     * was deleted in the meantime.
     */
    @Update
    suspend fun updateExisting(playlist: PlaylistEntity): Int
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
    /**
     * A page of the whole section. Split from [pageInCategory] rather than one
     * query with `(:categoryId IS NULL OR categoryId = :categoryId)`: that
     * nullable OR stops SQLite using either index for the category.
     * The trailing id makes the order total, so LIMIT/OFFSET pages can
     * neither repeat nor skip rows that tie on every other key.
     */
    @Query(
        """
        SELECT * FROM live_streams
        WHERE playlistId = :playlistId
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY num IS NULL, num, name, streamId
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun page(
        playlistId: Long,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<LiveStreamEntity>

    /**
     * A page of one category, through the `(playlistId, categoryId)` index.
     * `+name` keeps SQLite from walking the `(playlistId, name)` index in
     * order instead and filtering the whole section for the category
     * (verified with EXPLAIN QUERY PLAN on the v4 schema).
     */
    @Query(
        """
        SELECT * FROM live_streams
        WHERE playlistId = :playlistId
          AND categoryId = :categoryId
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY num IS NULL, num, name, streamId
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun pageInCategory(
        playlistId: Long,
        categoryId: String,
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
        ORDER BY num IS NULL, num, name, streamId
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
     *
     * Driven from `favorites` (a handful of rows, via its playlistId index)
     * joined to the content table on `(playlistId, streamId)`, the id parsed
     * back out of the key; the full-key equality then rejects any key that
     * merely starts with the same digits. The old correlated `EXISTS`
     * walked every row of the section to find a few favourites.
     */
    @Query(
        """
        SELECT l.* FROM favorites
        INNER JOIN live_streams AS l
            ON l.playlistId = favorites.playlistId
           AND l.streamId = CAST(substr(favorites.mediaKey, length('live:' || favorites.playlistId || ':') + 1) AS INTEGER)
           AND favorites.mediaKey = 'live:' || l.playlistId || ':' || l.streamId
        WHERE favorites.playlistId = :playlistId
          AND (:language IS NULL OR l.language = :language
               OR (:includeUntagged != 0 AND l.language IS NULL))
        ORDER BY l.num IS NULL, l.num, l.name, l.streamId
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
        ORDER BY num IS NULL, num, name, streamId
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
        ORDER BY CASE WHEN name LIKE :query || '%' ESCAPE '\' THEN 0 ELSE 1 END, name, streamId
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
    /**
     * A page of the whole section. Split from [pageInCategory] rather than one
     * query with `(:categoryId IS NULL OR categoryId = :categoryId)`: that
     * nullable OR stops SQLite using either index for the category.
     * The trailing id makes the order total, so LIMIT/OFFSET pages can
     * neither repeat nor skip rows that tie on every other key.
     */
    @Query(
        """
        SELECT * FROM movies
        WHERE playlistId = :playlistId
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY name, streamId
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun page(
        playlistId: Long,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<MovieEntity>

    /**
     * A page of one category, through the `(playlistId, categoryId)` index.
     * `+name` keeps SQLite from walking the `(playlistId, name)` index in
     * order instead and filtering the whole section for the category
     * (verified with EXPLAIN QUERY PLAN on the v4 schema).
     */
    @Query(
        """
        SELECT * FROM movies
        WHERE playlistId = :playlistId
          AND categoryId = :categoryId
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY +name, streamId
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun pageInCategory(
        playlistId: Long,
        categoryId: String,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<MovieEntity>

    /** A page of the favourited movies only; see [LiveStreamDao.favoritePage]. */
    @Query(
        """
        SELECT m.* FROM favorites
        INNER JOIN movies AS m
            ON m.playlistId = favorites.playlistId
           AND m.streamId = CAST(substr(favorites.mediaKey, length('movie:' || favorites.playlistId || ':') + 1) AS INTEGER)
           AND favorites.mediaKey = 'movie:' || m.playlistId || ':' || m.streamId
        WHERE favorites.playlistId = :playlistId
          AND (:language IS NULL OR m.language = :language
               OR (:includeUntagged != 0 AND m.language IS NULL))
        ORDER BY m.name, m.streamId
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
        ORDER BY CASE WHEN name LIKE :query || '%' ESCAPE '\' THEN 0 ELSE 1 END, name, streamId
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
    /**
     * A page of the whole section. Split from [pageInCategory] rather than one
     * query with `(:categoryId IS NULL OR categoryId = :categoryId)`: that
     * nullable OR stops SQLite using either index for the category.
     * The trailing id makes the order total, so LIMIT/OFFSET pages can
     * neither repeat nor skip rows that tie on every other key.
     */
    @Query(
        """
        SELECT * FROM series
        WHERE playlistId = :playlistId
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY name, seriesId
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun page(
        playlistId: Long,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<SeriesEntity>

    /**
     * A page of one category, through the `(playlistId, categoryId)` index.
     * `+name` keeps SQLite from walking the `(playlistId, name)` index in
     * order instead and filtering the whole section for the category
     * (verified with EXPLAIN QUERY PLAN on the v4 schema).
     */
    @Query(
        """
        SELECT * FROM series
        WHERE playlistId = :playlistId
          AND categoryId = :categoryId
          AND (:language IS NULL OR language = :language
               OR (:includeUntagged != 0 AND language IS NULL))
        ORDER BY +name, seriesId
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun pageInCategory(
        playlistId: Long,
        categoryId: String,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<SeriesEntity>

    /** A page of the favourited series only; see [LiveStreamDao.favoritePage]. */
    @Query(
        """
        SELECT s.* FROM favorites
        INNER JOIN series AS s
            ON s.playlistId = favorites.playlistId
           AND s.seriesId = CAST(substr(favorites.mediaKey, length('series:' || favorites.playlistId || ':') + 1) AS INTEGER)
           AND favorites.mediaKey = 'series:' || s.playlistId || ':' || s.seriesId
        WHERE favorites.playlistId = :playlistId
          AND (:language IS NULL OR s.language = :language
               OR (:includeUntagged != 0 AND s.language IS NULL))
        ORDER BY s.name, s.seriesId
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
        ORDER BY CASE WHEN name LIKE :query || '%' ESCAPE '\' THEN 0 ELSE 1 END, name, seriesId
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
     * Clears cached episodes for [playlistId], except every episode of a
     * series that has at least one episode in `watch_progress`
     * (`episode:<playlistId>:<episodeId>`).
     *
     * Whole series are kept, not just the in-progress rows: the episode list
     * is served from this cache whenever it is non-empty, so keeping only the
     * one being watched made the series show that single episode after every
     * sync. Series nobody is watching are dropped and fetched again on view.
     *
     * The subquery is driven from `watch_progress` (playlistId index) into
     * the `(playlistId, episodeId)` unique index, the id taken back out of
     * the key.
     */
    @Query(
        """
        DELETE FROM episodes
        WHERE playlistId = :playlistId
          AND seriesId NOT IN (
              SELECT e.seriesId FROM watch_progress AS w
              INNER JOIN episodes AS e
                  ON e.playlistId = w.playlistId
                 AND e.episodeId = substr(w.mediaKey, length('episode:' || w.playlistId || ':') + 1)
              WHERE w.playlistId = :playlistId
                AND substr(w.mediaKey, 1, length('episode:' || w.playlistId || ':')) = 'episode:' || w.playlistId || ':'
          )
        """
    )
    suspend fun clearExceptInProgress(playlistId: Long)
}

@Dao
interface EpgDao {
    /*
     * The channel-scoped queries below write `+endMillis` on purpose. The unary
     * plus disqualifies the `(playlistId, endMillis)` index for that term, so
     * SQLite uses `(playlistId, channelId, startMillis)` instead of scanning
     * every programme in the playlist ending after now and temp-sorting them.
     * EXPLAIN QUERY PLAN on the v4 schema, before → after:
     *   upcoming: endMillis index + TEMP B-TREE → channel index (playlistId=?
     *             AND channelId=?), temp sort only for the tie-break terms
     *   onNow:    endMillis index → channel index (… AND startMillis<?)
     *   inWindow: endMillis index + TEMP B-TREE → channel index
     *             (… AND startMillis<?), temp sort only for the last two terms
     */
    /**
     * Now-and-next for one channel: the programme covering [now] plus what
     * follows. Ordering by `startMillis` first lets the `(playlistId, channelId,
     * startMillis)` index do the sorting; the tie-breakers only order
     * programmes that start together, so that the same one is always picked.
     */
    @Query(
        """
        SELECT * FROM epg_listings
        WHERE playlistId = :playlistId AND channelId = :channelId AND +endMillis > :now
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
          AND startMillis <= :now AND +endMillis > :now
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
          AND +endMillis > :fromMillis AND startMillis < :toMillis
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

    /**
     * Drops every cached entry whose key starts with one of the given
     * prefixes — the `PlaybackKeys` prefixes of a removed playlist.
     * Prefixes are compared with `substr`, not `LIKE`, so no character in
     * them acts as a wildcard.
     */
    @Query(
        "DELETE FROM metadata WHERE " +
            "substr(mediaKey, 1, length(:a)) = :a OR substr(mediaKey, 1, length(:b)) = :b OR " +
            "substr(mediaKey, 1, length(:c)) = :c OR substr(mediaKey, 1, length(:d)) = :d"
    )
    suspend fun deleteWithPrefixes(a: String, b: String, c: String, d: String)
}
