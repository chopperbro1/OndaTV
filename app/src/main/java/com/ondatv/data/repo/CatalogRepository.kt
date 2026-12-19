package com.ondatv.data.repo

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.ondatv.data.local.EpisodeEntity
import com.ondatv.data.local.LanguageCountRow
import com.ondatv.data.local.OndaDatabase
import com.ondatv.data.local.WatchProgressEntity
import com.ondatv.data.local.toModel
import com.ondatv.data.model.Category
import com.ondatv.data.model.ContentKind
import com.ondatv.data.model.EpgListing
import com.ondatv.data.model.Episode
import com.ondatv.data.model.LiveStream
import com.ondatv.data.model.Movie
import com.ondatv.data.model.Playlist
import com.ondatv.data.model.Series
import com.ondatv.data.model.WatchProgress
import com.ondatv.data.remote.xtream.XtSeriesInfoResponse
import com.ondatv.data.remote.xtream.XtVodInfo
import com.ondatv.data.remote.xtream.XtreamClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Read side of the catalogue.
 *
 * Everything the UI shows comes from Room, never straight from the network, so
 * the app opens to content instantly and works while a provider is
 * unreachable. The one exception is [episodesFor], because Xtream only exposes
 * episodes per series and fetching all of them up front would mean one request
 * per series — thousands on a real provider.
 */
class CatalogRepository(
    private val db: OndaDatabase,
    private val xtream: XtreamClient,
) {

    fun playlists(): Flow<List<Playlist>> =
        db.playlists().observeAll().map { rows -> rows.map { it.toModel() } }

    suspend fun playlist(id: Long): Playlist? = db.playlists().byId(id)?.toModel()

    suspend fun hasPlaylist(): Boolean = db.playlists().count() > 0

    fun categories(playlistId: Long, kind: ContentKind): Flow<List<Category>> =
        db.categories().observe(playlistId, kind).map { rows -> rows.map { it.toModel() } }

    suspend fun liveStreams(
        playlistId: Long,
        categoryId: String?,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<LiveStream> =
        if (categoryId == null) {
            db.liveStreams().page(playlistId, language, includeUntagged, limit, offset)
        } else {
            db.liveStreams().pageInCategory(playlistId, categoryId, language, includeUntagged, limit, offset)
        }
            .map { it.toModel() }

    /** Channels across a set of categories — the generalized bucket filter. */
    suspend fun liveStreamsInCategories(
        playlistId: Long,
        categoryIds: List<String>,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<LiveStream> = pageInCategoryChunks(
        categoryIds = categoryIds,
        limit = limit,
        offset = offset,
    ) { chunk, chunkLimit, chunkOffset ->
        db.liveStreams()
            .pageInCategories(playlistId, chunk, language, includeUntagged, chunkLimit, chunkOffset)
            .map { it.toModel() }
    }

    suspend fun movies(
        playlistId: Long,
        categoryId: String?,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<Movie> =
        if (categoryId == null) {
            db.movies().page(playlistId, language, includeUntagged, limit, offset)
        } else {
            db.movies().pageInCategory(playlistId, categoryId, language, includeUntagged, limit, offset)
        }
            .map { it.toModel() }

    suspend fun series(
        playlistId: Long,
        categoryId: String?,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<Series> =
        if (categoryId == null) {
            db.series().page(playlistId, language, includeUntagged, limit, offset)
        } else {
            db.series().pageInCategory(playlistId, categoryId, language, includeUntagged, limit, offset)
        }
            .map { it.toModel() }

    /**
     * The favourited channels, paged like [liveStreams].
     *
     * The language filter applies here as it does to every other browse query;
     * a favourite it hides comes back when the filter is lifted.
     */
    suspend fun favoriteLiveStreams(
        playlistId: Long,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<LiveStream> =
        db.liveStreams().favoritePage(playlistId, language, includeUntagged, limit, offset)
            .map { it.toModel() }

    /** The favourited movies; see [favoriteLiveStreams]. */
    suspend fun favoriteMovies(
        playlistId: Long,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<Movie> =
        db.movies().favoritePage(playlistId, language, includeUntagged, limit, offset)
            .map { it.toModel() }

    /** The favourited series; see [favoriteLiveStreams]. */
    suspend fun favoriteSeries(
        playlistId: Long,
        language: String?,
        includeUntagged: Boolean,
        limit: Int,
        offset: Int,
    ): List<Series> =
        db.series().favoritePage(playlistId, language, includeUntagged, limit, offset)
            .map { it.toModel() }

    /**
     * Per-language content counts, for the choices shown in Settings.
     *
     * Reads all three sections so one number describes what a filter would
     * leave across the whole catalogue rather than per tab.
     */
    suspend fun languageCounts(playlistId: Long): List<LanguageCountRow> =
        db.liveStreams().languageCounts(playlistId)

    suspend fun recentMovies(playlistId: Long, limit: Int = 20): List<Movie> =
        db.movies().recentlyAdded(playlistId, limit).map { it.toModel() }

    suspend fun recentSeries(playlistId: Long, limit: Int = 20): List<Series> =
        db.series().recentlyAdded(playlistId, limit).map { it.toModel() }

    suspend fun movie(playlistId: Long, streamId: Int): Movie? =
        db.movies().byStreamId(playlistId, streamId)?.toModel()

    suspend fun seriesById(playlistId: Long, seriesId: Int): Series? =
        db.series().bySeriesId(playlistId, seriesId)?.toModel()

    /** One episode by its provider episode id, for resuming a Continue Watching row. */
    suspend fun episode(playlistId: Long, episodeId: String): Episode? =
        db.episodes().byEpisodeId(playlistId, episodeId)?.toModel()

    suspend fun liveStream(playlistId: Long, streamId: Int): LiveStream? =
        db.liveStreams().byStreamId(playlistId, streamId)?.toModel()

    suspend fun counts(playlistId: Long): CatalogCounts = CatalogCounts(
        live = db.liveStreams().count(playlistId),
        movies = db.movies().count(playlistId),
        series = db.series().count(playlistId),
        epg = db.epg().count(playlistId),
    )

    /**
     * Episodes for one series, fetching them from the panel on first view.
     *
     * Cached rows are returned immediately when present; otherwise the panel's
     * `get_series_info` is called once and the result stored. [forceRefresh]
     * bypasses the cache for a user-initiated refresh.
     */
    suspend fun episodesFor(
        playlist: Playlist,
        seriesId: Int,
        forceRefresh: Boolean = false,
    ): List<Episode> {
        if (!forceRefresh) {
            val cached = db.episodes().forSeries(playlist.id, seriesId)
            if (cached.isNotEmpty()) return cached.map { it.toModel() }
        }
        if (!playlist.isXtream) {
            // M3U episodes are imported wholesale during the sync; there is no
            // per-series endpoint to fall back on.
            return db.episodes().forSeries(playlist.id, seriesId).map { it.toModel() }
        }

        val info = xtream.seriesInfo(playlist, seriesId)
        val rows = episodeRowsFrom(playlist.id, seriesId, info)

        if (rows.isNotEmpty()) {
            // One transaction, so a reader never sees the series emptied, and
            // a failure part-way keeps the old episodes.
            db.withTransaction {
                db.episodes().clearSeries(playlist.id, seriesId)
                db.episodes().upsertAll(rows)
            }
        }
        return rows.sortedWith(compareBy({ it.season }, { it.episodeNum })).map { it.toModel() }
    }

    /**
     * Now-and-next for a channel.
     *
     * Prefers the stored XMLTV guide; falls back to the panel's per-channel
     * `get_short_epg` when the playlist has no guide loaded, so a channel
     * detail still shows something useful.
     */
    suspend fun nowAndNext(playlist: Playlist, stream: LiveStream, limit: Int = 4): List<EpgListing> {
        val channelId = stream.epgChannelId
        if (!channelId.isNullOrBlank()) {
            val stored = db.epg().upcoming(playlist.id, channelId, System.currentTimeMillis(), limit)
            if (stored.isNotEmpty()) return stored.map { it.toModel() }
        }
        if (!playlist.isXtream) return emptyList()

        val entries = try {
            xtream.shortEpg(playlist, stream.streamId, limit)
        } catch (e: CancellationException) {
            // Not a failed lookup: the caller is gone, and must not carry on
            // as if the panel had answered with nothing.
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        return entries
            .mapNotNull { entry ->
                val start = entry.startMillis ?: return@mapNotNull null
                val end = entry.endMillis ?: return@mapNotNull null
                EpgListing(
                    playlistId = playlist.id,
                    channelId = channelId.orEmpty(),
                    startMillis = start,
                    endMillis = end,
                    title = entry.title.orEmpty().ifEmpty { "—" },
                    description = entry.description,
                )
            }
    }

    /** What is on right now across a batch of channels, for list rows. */
    suspend fun onNow(playlistId: Long, channels: List<LiveStream>): Map<String, EpgListing> {
        val ids = channels.mapNotNull { it.epgChannelId?.takeIf(String::isNotBlank) }.distinct()
        if (ids.isEmpty()) return emptyMap()
        // SQLite caps a statement at 999 bound parameters by default, so the
        // channel list is queried in chunks rather than one giant IN clause.
        return ids.chunked(900).flatMap { chunk ->
            db.epg().onNow(playlistId, chunk, System.currentTimeMillis())
        }.associateBy({ it.channelId }, { it.toModel() })
    }

    /**
     * All programmes overlapping `[fromMillis, toMillis)` for a batch of
     * channels, grouped by guide channel id — the guide grid's window load.
     * Chunked like [onNow] for the same SQLite parameter limit.
     */
    suspend fun listingsInWindow(
        playlistId: Long,
        channels: List<LiveStream>,
        fromMillis: Long,
        toMillis: Long,
    ): Map<String, List<EpgListing>> {
        val ids = channels.mapNotNull { it.epgChannelId?.takeIf(String::isNotBlank) }.distinct()
        if (ids.isEmpty()) return emptyMap()
        return ids.chunked(900).flatMap { chunk ->
            db.epg().inWindow(playlistId, chunk, fromMillis, toMillis)
        }.map { it.toModel() }.groupBy { it.channelId }
    }

    /** How many guide programmes this playlist has at all; zero means the
     *  guide has nothing to show and the Live tab falls back to cards. */
    suspend fun epgCount(playlistId: Long): Int = db.epg().count(playlistId)

    /**
     * Whether this playlist has any guide programmes, for the same decision as
     * [epgCount] without counting a table that can hold hundreds of thousands
     * of rows on every guide page load.
     */
    suspend fun hasEpg(playlistId: Long): Boolean = db.epg().hasAny(playlistId)

    // MARK: - Progress and favourites

    fun continueWatching(playlistId: Long, limit: Int = 20): Flow<List<WatchProgress>> =
        db.watchProgress().observeContinueWatching(playlistId, limit)
            .map { rows -> rows.map { it.toModel() } }

    suspend fun progressFor(mediaKey: String): WatchProgress? =
        db.watchProgress().byKey(mediaKey)?.toModel()

    /**
     * Progress for many titles in one query, by media key; titles with none
     * are absent. For grids and episode lists, where a lookup per row would be
     * a query per tile. Chunked for SQLite's bound-parameter limit, like [onNow].
     */
    suspend fun progressFor(mediaKeys: List<String>): Map<String, WatchProgress> {
        if (mediaKeys.isEmpty()) return emptyMap()
        return mediaKeys.distinct().chunked(900)
            .flatMap { chunk -> db.watchProgress().byKeys(chunk) }
            .associate { it.mediaKey to it.toModel() }
    }

    /**
     * Records playback position.
     *
     * Positions in the first 1% are ignored so an accidental open does not
     * fill Continue Watching, and a title past 95% is deleted rather than
     * stored so finished titles leave the row instead of sitting at the end.
     */
    suspend fun saveProgress(
        mediaKey: String,
        playlistId: Long,
        positionMs: Long,
        durationMs: Long,
        title: String,
        posterUrl: String?,
        kind: ContentKind,
    ) {
        // Live channels have no meaningful position to resume from.
        if (kind == ContentKind.LIVE || durationMs <= 0L) return

        val fraction = positionMs.toFloat() / durationMs
        if (fraction >= 0.95f) {
            db.watchProgress().delete(mediaKey)
            return
        }
        if (fraction < 0.01f) return

        ignoringRemovedPlaylist(playlistId, Unit) {
            db.watchProgress().upsert(
                WatchProgressEntity(
                    mediaKey = mediaKey,
                    playlistId = playlistId,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    updatedAt = System.currentTimeMillis(),
                    title = title,
                    posterUrl = posterUrl,
                    kind = kind,
                )
            )
        }
    }

    /**
     * Runs a write keyed to [playlistId], and treats a foreign-key refusal
     * because that playlist has been removed (say, while its player was still
     * open) as a no-op returning [fallback]. Any other failure is rethrown.
     */
    private suspend fun <T> ignoringRemovedPlaylist(playlistId: Long, fallback: T, write: suspend () -> T): T =
        try {
            write()
        } catch (e: SQLiteConstraintException) {
            if (db.playlists().byId(playlistId) != null) throw e
            fallback
        }

    suspend fun clearProgress(mediaKey: String) = db.watchProgress().delete(mediaKey)

    fun favoriteKeys(playlistId: Long): Flow<Set<String>> =
        db.favorites().observeKeys(playlistId).map { it.toSet() }

    /**
     * [movie] with the gaps filled from the panel's `get_vod_info`.
     *
     * `get_vod_streams` usually has no plot, director, cast or runtime; those
     * live in the per-title info. Only fields the stored row lacks are filled,
     * so nothing the sync saved is overwritten. Returns [movie] itself when the
     * playlist is not Xtream or the call fails: a detail screen without a
     * plot is better than one with an error.
     */
    suspend fun withPanelDetails(playlist: Playlist, movie: Movie): Movie {
        if (!playlist.isXtream) return movie
        // Already enriched by an earlier visit (or a generous panel): no request.
        if (!movie.plot.isNullOrBlank() && !movie.director.isNullOrBlank() && !movie.actors.isNullOrBlank()) {
            return movie
        }
        val info = try {
            xtream.vodInfo(playlist, movie.streamId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return movie
        }
        val merged = mergePanelDetails(movie, info)
        if (merged != movie) {
            // Stored, so the next visit is answered from Room. A failed write
            // costs only that.
            try {
                db.movies().enrich(
                    playlistId = movie.playlistId,
                    streamId = movie.streamId,
                    plot = merged.plot,
                    duration = merged.durationSecs,
                    director = merged.director,
                    actors = merged.actors,
                    release = merged.releaseDate,
                    poster = merged.posterUrl,
                    container = merged.containerExtension,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not worth failing the detail screen over.
            }
        }
        return merged
    }

    suspend fun isFavorite(mediaKey: String): Boolean = db.favorites().isFavorite(mediaKey)

    suspend fun toggleFavorite(mediaKey: String, playlistId: Long): Boolean {
        return if (db.favorites().isFavorite(mediaKey)) {
            db.favorites().remove(mediaKey)
            false
        } else {
            ignoringRemovedPlaylist(playlistId, fallback = false) {
                db.favorites().add(
                    com.ondatv.data.local.FavoriteEntity(
                        mediaKey = mediaKey,
                        playlistId = playlistId,
                        addedAt = System.currentTimeMillis(),
                    )
                )
                true
            }
        }
    }

    // MARK: - Search

    /**
     * Searches all three sections at once.
     *
     * Each section is capped independently so one enormous Movies catalogue
     * cannot crowd out the two channels that actually matched.
     *
     * The language filter applies here exactly as it does to browsing: search
     * that ignored it would surface Arabic channels for an English viewer.
     */
    suspend fun search(
        playlistId: Long,
        query: String,
        language: String?,
        includeUntagged: Boolean,
        perSection: Int = 30,
    ): SearchResults {
        val trimmed = query.trim()
        if (trimmed.length < 2) return SearchResults()
        // `%` and `_` are LIKE wildcards; a user typing them should search for
        // the literal character, not match everything. The backslash is the
        // escape character declared in the queries below.
        val escaped = trimmed.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return SearchResults(
            live = db.liveStreams().search(playlistId, escaped, language, includeUntagged, perSection).map { it.toModel() },
            movies = db.movies().search(playlistId, escaped, language, includeUntagged, perSection).map { it.toModel() },
            series = db.series().search(playlistId, escaped, language, includeUntagged, perSection).map { it.toModel() },
        )
    }
}

data class CatalogCounts(val live: Int, val movies: Int, val series: Int, val epg: Int)

data class SearchResults(
    val live: List<LiveStream> = emptyList(),
    val movies: List<Movie> = emptyList(),
    val series: List<Series> = emptyList(),
) {
    val isEmpty: Boolean get() = live.isEmpty() && movies.isEmpty() && series.isEmpty()
    val total: Int get() = live.size + movies.size + series.size
}

/** Max bind parameters per SQLite `IN (...)` clause (safely under the 999 limit on API 23–29). */
internal const val SQLITE_IN_CHUNK_SIZE: Int = 900

/**
 * Comparator matching SQLite's `ORDER BY num IS NULL, num, name`:
 * non-null integer `num` ascending, nulls last, then `name` in UTF-8 unsigned
 * byte order (matching SQLite's default BINARY collation).
 *
 * Caveat: custom SQLite collations or non-UTF-8 database encodings would differ
 * from UTF-8 BINARY comparison.
 */
internal val LIVE_STREAM_SQLITE_ORDER: Comparator<LiveStream> = Comparator { a, b ->
    val aNull = a.num == null
    val bNull = b.num == null
    if (aNull != bNull) return@Comparator if (aNull) 1 else -1
    if (a.num != null && b.num != null) {
        val byNum = a.num.compareTo(b.num)
        if (byNum != 0) return@Comparator byNum
    }
    val byName = compareUtf8Binary(a.name, b.name)
    if (byName != 0) return@Comparator byName
    // The queries' final `streamId` tie-breaker.
    a.streamId.compareTo(b.streamId)
}

/**
 * [a] and [b] compared as their UTF-8 bytes would be, unsigned — SQLite's
 * BINARY collation — without encoding either string.
 *
 * UTF-8 byte order is code-point order, so comparing code points is enough.
 * UTF-16 `char` order is not the same (a surrogate pair sorts below U+E000
 * as chars but above it as code points), which is why this does not just
 * use [String.compareTo]. An unpaired surrogate is encoded by the JDK as
 * `?`, so it compares as `?` here too.
 */
internal fun compareUtf8Binary(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = utf8CodePointAt(a, i)
        val cb = utf8CodePointAt(b, j)
        if (ca != cb) return ca - cb
        i += if (ca >= 0x10000) 2 else 1
        j += if (cb >= 0x10000) 2 else 1
    }
    return (a.length - i).compareTo(0) - (b.length - j).compareTo(0)
}

/** The code point at [index], with an unpaired surrogate read as `?` as [String.toByteArray] does. */
private fun utf8CodePointAt(s: String, index: Int): Int {
    val c = s[index]
    if (Character.isHighSurrogate(c) && index + 1 < s.length && Character.isLowSurrogate(s[index + 1])) {
        return Character.toCodePoint(c, s[index + 1])
    }
    return if (Character.isSurrogate(c)) '?'.code else c.code
}

/**
 * The episode rows to cache for one `get_series_info` reply.
 *
 * Rows without a provider id are dropped, and a repeated id keeps its first
 * row only: panels do send duplicates, and two rows with one id crash the
 * episode row's keyed lazy list. Stills go through [httpUrl], like every
 * other artwork URL, so a non-http source is never handed to the loader.
 */
internal fun episodeRowsFrom(
    playlistId: Long,
    seriesId: Int,
    info: XtSeriesInfoResponse,
): List<EpisodeEntity> =
    info.episodes.flatMap { (season, episodes) ->
        episodes.mapIndexed { index, episode ->
            EpisodeEntity(
                playlistId = playlistId,
                seriesId = seriesId,
                episodeId = episode.id.orEmpty(),
                season = episode.season ?: season,
                episodeNum = episode.episodeNum ?: (index + 1),
                title = episode.title?.takeIf { it.isNotBlank() }
                    ?: "Episode ${episode.episodeNum ?: (index + 1)}",
                containerExtension = containerExtensionOrDefault(episode.containerExtension),
                plot = episode.plot,
                stillUrl = httpUrl(episode.stillUrl),
                durationSecs = episode.durationSecs,
                airDate = episode.airDate,
                directUrl = httpUrl(episode.directSource),
            )
        }
    }
        .filter { it.episodeId.isNotEmpty() }
        .distinctBy { it.episodeId }

/**
 * [movie] with the gaps filled from [info]. Only fields the stored row lacks
 * are filled, so nothing the sync saved is overwritten. The container is
 * taken from the panel only when the row has none, so the stored extension
 * and the one playback uses stay the same value.
 */
internal fun mergePanelDetails(movie: Movie, info: XtVodInfo): Movie {
    fun String?.orInfo(value: String?) = this?.takeIf { it.isNotBlank() } ?: value?.takeIf { it.isNotBlank() }
    return movie.copy(
        posterUrl = movie.posterUrl ?: httpUrl(info.movieImage),
        plot = movie.plot.orInfo(info.plot),
        genre = movie.genre.orInfo(info.genre),
        releaseDate = movie.releaseDate.orInfo(info.releaseDate),
        durationSecs = movie.durationSecs ?: info.durationSecs?.takeIf { it > 0 },
        director = movie.director.orInfo(info.director),
        actors = movie.actors.orInfo(info.actors),
        tmdbId = movie.tmdbId.orInfo(info.tmdbId),
        containerExtension = movie.containerExtension.trim().ifEmpty { null }
            ?: containerExtensionOrDefault(info.containerExtension),
    )
}

/**
 * Fetches a paged slice of live streams across [categoryIds].
 *
 * Keeps a single SQL query for the normal `<= chunkSize` case, and falls back
 * to chunked queries merged in [LIVE_STREAM_SQLITE_ORDER] when `categoryIds`
 * exceeds SQLite's bind-parameter ceiling.
 */
internal suspend fun pageInCategoryChunks(
    categoryIds: List<String>,
    limit: Int,
    offset: Int,
    chunkSize: Int = SQLITE_IN_CHUNK_SIZE,
    fetchChunk: suspend (chunk: List<String>, chunkLimit: Int, chunkOffset: Int) -> List<LiveStream>,
): List<LiveStream> {
    if (categoryIds.isEmpty() || limit <= 0) return emptyList()
    val distinct = categoryIds.distinct()
    if (distinct.size <= chunkSize) {
        return fetchChunk(distinct, limit, offset)
    }
    val safeOffset = offset.coerceAtLeast(0)
    val window = (safeOffset.toLong() + limit.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    return distinct.chunked(chunkSize)
        .flatMap { chunk -> fetchChunk(chunk, window, 0) }
        .sortedWith(LIVE_STREAM_SQLITE_ORDER)
        .drop(safeOffset)
        .take(limit)
}
