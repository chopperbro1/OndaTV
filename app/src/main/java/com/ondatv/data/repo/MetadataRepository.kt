package com.ondatv.data.repo

import com.ondatv.data.local.OndaDatabase
import com.ondatv.data.local.MetadataEntity
import com.ondatv.data.remote.metadata.MetadataAuthException
import com.ondatv.data.remote.metadata.RemoteMetadata
import com.ondatv.data.remote.metadata.TitleCleaner
import com.ondatv.data.remote.metadata.TmdbClient
import com.ondatv.data.remote.metadata.TvdbClient
import com.ondatv.data.settings.SettingsStore
import kotlinx.coroutines.CancellationException

/** Metadata as the UI wants it: whatever is known, from wherever it came. */
data class TitleMetadata(
    val overview: String? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val rating: Double? = null,
    val year: String? = null,
    val genres: String? = null,
    /** Set when a lookup ran and the service had nothing. */
    val notFound: Boolean = false,
) {
    val isEmpty: Boolean
        get() = overview == null && backdropUrl == null && rating == null
}

/**
 * Descriptions and artwork from TMDB (films) and TheTVDB (series).
 *
 * The provider's own data always wins where it exists — it is what the viewer
 * will actually be streaming, and a provider that bothered to fill in a plot
 * usually matched it to the right file. These services fill the gaps, which on
 * a typical IPTV catalogue is most of them.
 *
 * Every lookup is cached in Room, misses included, so a row of twenty cards
 * costs twenty requests once and none thereafter.
 */
class MetadataRepository(
    private val database: OndaDatabase,
    private val settings: SettingsStore,
    private val tmdb: TmdbClient = TmdbClient(),
    private val tvdb: TvdbClient = TvdbClient(),
) {

    private val dao get() = database.metadata()

    // Kept per service: a TVDB lookup that works says nothing about whether
    // the TMDB key does, so it must not clear TMDB's error, and vice versa.
    @Volatile
    private var tmdbAuthError: String? = null

    @Volatile
    private var tvdbAuthError: String? = null

    /** The current auth failure, TMDB's first, for the settings screen to show. */
    val lastAuthError: String?
        get() = tmdbAuthError ?: tvdbAuthError

    private fun setAuthError(source: String, message: String?) {
        when (source) {
            SOURCE_TMDB -> tmdbAuthError = message
            SOURCE_TVDB -> tvdbAuthError = message
        }
    }

    /** True when the viewer has given at least one key. */
    suspend fun isConfigured(): Boolean = settings.current().hasAny

    /**
     * Metadata for a film.
     *
     * [rawTitle] is the provider's name, uncleaned: the cleanup needs the
     * release junk in order to find the year hiding in it.
     */
    suspend fun forMovie(mediaKey: String, rawTitle: String): TitleMetadata =
        lookup(mediaKey, SOURCE_TMDB, rawTitle) { key, title, year ->
            tmdb.searchMovie(key, title, year)
        }

    /** Metadata for a series. */
    suspend fun forSeries(mediaKey: String, rawTitle: String): TitleMetadata =
        lookup(mediaKey, SOURCE_TVDB, rawTitle) { key, title, year ->
            tvdb.searchSeries(key, title, year)
        }

    /** The cache only, for list screens that must not fire a request per card. */
    suspend fun cached(mediaKeys: List<String>): Map<String, TitleMetadata> {
        if (mediaKeys.isEmpty()) return emptyMap()
        // SQLite caps a statement at 999 bound parameters on API 23–29.
        return mediaKeys.distinct().chunked(900)
            .flatMap { chunk -> dao.byKeys(chunk) }
            .associate { it.mediaKey to it.toModel() }
    }

    private suspend fun lookup(
        mediaKey: String,
        source: String,
        rawTitle: String,
        fetch: suspend (apiKey: String, title: String, year: String?) -> RemoteMetadata?,
    ): TitleMetadata {
        dao.byKey(mediaKey)?.let { cached ->
            // A miss is re-tried eventually: catalogues get re-synced with
            // better titles, and a service that was down is not down forever.
            val stale = System.currentTimeMillis() - cached.fetchedAt > MISS_RETRY_MS
            if (!cached.notFound || !stale) return cached.toModel()
        }

        val keys = settings.current()
        val apiKey = when (source) {
            SOURCE_TMDB -> keys.tmdb
            else -> keys.tvdb
        }
        if (apiKey.isBlank()) return TitleMetadata()

        val title = TitleCleaner.clean(rawTitle)
        val year = TitleCleaner.year(rawTitle)

        val remote = try {
            fetch(apiKey, title, year)
        } catch (e: MetadataAuthException) {
            // Surfaced in settings, not thrown at the screen: a bad key should
            // leave the catalogue perfectly usable, just undescribed.
            setAuthError(source, e.message)
            return TitleMetadata()
        } catch (e: CancellationException) {
            // The screen that asked is gone; that is not a failed lookup.
            throw e
        } catch (e: Exception) {
            // Anything else — no network, a 500, a changed response shape — is
            // a missing description and nothing more. It is deliberately not
            // cached as a miss, so it retries on the next visit.
            return TitleMetadata()
        }

        setAuthError(source, null)

        // A year that was asked for and a result that disagrees with it is the
        // wrong title: TMDB falls back to an unfiltered search for some
        // queries, and showing the 1998 remake's plot over the 1972 original
        // is worse than showing none.
        val mismatched = year != null && remote?.year != null && remote.year != year
        val usable = remote?.takeUnless { mismatched }

        val entity = MetadataEntity(
            mediaKey = mediaKey,
            source = source,
            remoteId = usable?.remoteId,
            overview = usable?.overview,
            posterUrl = usable?.posterUrl,
            backdropUrl = usable?.backdropUrl,
            rating = usable?.rating,
            year = usable?.year,
            genres = usable?.genres,
            fetchedAt = System.currentTimeMillis(),
            notFound = usable == null,
        )
        dao.upsert(entity)
        return entity.toModel()
    }

    /** Drops one service's cached results, for when its key changes. */
    suspend fun clearSource(source: String) {
        dao.clearSource(source)
        setAuthError(source, null)
    }

    suspend fun clearAll() {
        clearSource(SOURCE_TMDB)
        clearSource(SOURCE_TVDB)
    }

    companion object {
        const val SOURCE_TMDB = "tmdb"
        const val SOURCE_TVDB = "tvdb"

        /** How long a miss is believed before it is worth asking again. */
        private const val MISS_RETRY_MS = 7L * 24 * 60 * 60 * 1000
    }
}

private fun MetadataEntity.toModel() = TitleMetadata(
    overview = overview,
    posterUrl = posterUrl,
    backdropUrl = backdropUrl,
    rating = rating,
    year = year,
    genres = genres,
    notFound = notFound,
)
