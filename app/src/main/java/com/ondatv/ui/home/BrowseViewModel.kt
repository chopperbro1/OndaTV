package com.ondatv.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ondatv.data.model.Category
import com.ondatv.data.model.ContentKind
import com.ondatv.data.model.EpgListing
import com.ondatv.data.model.LiveStream
import com.ondatv.data.model.Movie
import com.ondatv.data.model.Playlist
import com.ondatv.data.remote.redactErrorText
import com.ondatv.data.model.Series
import com.ondatv.data.model.WatchProgress
import com.ondatv.data.repo.CatalogRepository
import com.ondatv.data.repo.CategoryClassifier
import com.ondatv.data.repo.LiveBucket
import com.ondatv.data.repo.MetadataRepository
import com.ondatv.data.repo.PlaybackKeys
import com.ondatv.data.repo.TitleMetadata
import com.ondatv.data.repo.SyncManager
import com.ondatv.data.repo.SyncState
import com.ondatv.data.settings.LanguageFilter
import com.ondatv.data.settings.LiveViewMode
import com.ondatv.data.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One tile in a browse grid, flattened so the grid does not switch on type. */
sealed interface BrowseItem {
    val key: String
    val title: String
    val imageUrl: String?

    /**
     * The key this tile's cached metadata is stored under, or null for a tile
     * that has none. Live channels have none: TMDB and TheTVDB describe
     * titles, not broadcast streams, and the guide already covers what is on.
     *
     * Not the key to test for a favourite: that is [favoriteKey], which
     * channels do have.
     */
    val mediaKey: String?

    /**
     * The key this tile is favourited under, as `PlaybackKeys` builds it.
     *
     * The same string as [mediaKey] for movies and series. Separate because a
     * channel can be favourited but has no metadata: giving it a [mediaKey]
     * would send every channel on a page through the metadata lookup.
     */
    val favoriteKey: String?

    data class Channel(
        val stream: LiveStream,
        val now: EpgListing?,
        val nowProgress: Float?,
    ) : BrowseItem {
        override val key get() = "live-${stream.streamId}"
        override val title get() = stream.name
        override val imageUrl get() = stream.logoUrl
        override val mediaKey: String? get() = null
        override val favoriteKey get() = PlaybackKeys.of(stream)
    }

    data class MovieItem(val movie: Movie, val progress: Float?) : BrowseItem {
        override val key get() = "movie-${movie.streamId}"
        override val title get() = movie.name
        override val imageUrl get() = movie.posterUrl
        override val mediaKey get() = PlaybackKeys.of(movie)
        override val favoriteKey get() = mediaKey
    }

    data class SeriesItem(val series: Series) : BrowseItem {
        override val key get() = "series-${series.seriesId}"
        override val title get() = series.name
        override val imageUrl get() = series.posterUrl
        override val mediaKey get() = PlaybackKeys.series(series.playlistId, series.seriesId)
        override val favoriteKey get() = mediaKey
    }
}

data class BrowseUiState(
    val playlist: Playlist? = null,
    val kind: ContentKind = ContentKind.LIVE,
    val categories: List<Category> = emptyList(),
    /** `null` means "All", the implicit first entry in the category list. */
    val selectedCategoryId: String? = null,
    val items: List<BrowseItem> = emptyList(),
    val continueWatching: List<WatchProgress> = emptyList(),
    /** [BrowseItem.favoriteKey]s the viewer favourited, so the grid can open a "Favorites" section. */
    val favoriteMediaKeys: Set<String> = emptySet(),
    /**
     * The language filter in force, as an ISO code, or null for every
     * language. Lets an empty grid say that the filter emptied it, rather
     * than sending the viewer to re-sync a catalogue that is fine.
     */
    val activeLanguage: String? = null,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val reachedEnd: Boolean = false,
    val syncState: SyncState = SyncState.Idle,
    val error: String? = null,
    /**
     * Cached descriptions and artwork, by media key.
     *
     * Read from the local cache only — never fetched here. A grid page is 60
     * tiles and scrolls into the thousands, so looking titles up from a list
     * screen would mean thousands of requests and an API key suspended within
     * the hour. Entries appear once a title has been opened, which is also
     * when the lookup for it actually happened.
     */
    val metadata: Map<String, TitleMetadata> = emptyMap(),
    /** Live TV presentation: the time-grid guide, or the channel cards. */
    val liveViewMode: LiveViewMode = LiveViewMode.GUIDE,
    /** Guide times as 24-hour, or 12-hour with AM/PM when false. */
    val guideClock24Hour: Boolean = true,
    /** Start of the guide's visible time window; see [GuideMath]. */
    val guideWindowStart: Long = GuideMath.initialWindowStart(System.currentTimeMillis()),
    /** Programmes inside the guide window, by guide channel id. */
    val guideListings: Map<String, List<EpgListing>> = emptyMap(),
    /**
     * False only once the playlist is known to have no guide data at all,
     * which swaps the guide for an explanation and a cards button.
     */
    val guideEpgAvailable: Boolean = true,
    /** True once a window load has completed; focus seeding waits for it,
     *  so the first focused cell is a programme, not a placeholder. */
    val guideLoaded: Boolean = false,
    /**
     * The window [guideListings] were loaded for. Differs from
     * [guideWindowStart] between a page turn and its load landing, while the
     * rows still hold the previous window's programmes.
     */
    val guideListingsWindowStart: Long? = null,
    /**
     * Generalized live bucket filter (News, Sports, …); null shows every
     * provider category. Selecting a bucket clears the rail selection and
     * vice versa — the two are alternative ways to narrow the same grid.
     */
    val liveBucket: LiveBucket? = null,
    /**
     * True while the rail's Favorites entry is selected, in any section. Its
     * own flag rather than a category or a [LiveBucket], because it is neither
     * something the provider sent nor derived from what it sent. Excludes both
     * of those selections: picking any one of the three clears the others.
     */
    val favoritesOnly: Boolean = false,
)

/**
 * Drives the three browse tabs.
 *
 * Items are paged out of Room rather than loaded whole: a live catalogue
 * routinely has 50,000 channels and 100,000 movies, and materialising that
 * into a Compose list would stall the UI thread for seconds and then run the
 * device out of memory.
 */
class BrowseViewModel(
    private val catalog: CatalogRepository,
    private val sync: SyncManager,
    private val metadata: MetadataRepository,
    private val settings: SettingsStore,
) : ViewModel() {

    private val _state = MutableStateFlow(BrowseUiState())
    val state: StateFlow<BrowseUiState> = _state.asStateFlow()

    private var pageJob: Job? = null
    private var offset = 0

    /** The active language filter; changes reset the grid and reload it. */
    private var languageFilter = LanguageFilter()

    init {
        viewModelScope.launch {
            sync.state.collectLatest { syncState ->
                _state.update { it.copy(syncState = syncState) }
                // A finished sync replaced the catalogue underneath us, so the
                // current page is stale.
                if (syncState is SyncState.Done) reload()
            }
        }
        viewModelScope.launch {
            settings.languageFilter.collectLatest { filter ->
                if (filter != languageFilter) {
                    languageFilter = filter
                    _state.update { it.copy(activeLanguage = filter.preferredLanguage) }
                    // Only reload what is already on screen; before bind() the
                    // grid is empty anyway and the next loadPage picks the
                    // filter up.
                    if (_state.value.playlist != null) reload()
                }
            }
        }
        viewModelScope.launch {
            settings.liveViewMode.collectLatest { mode ->
                _state.update { it.copy(liveViewMode = mode) }
            }
        }
        viewModelScope.launch {
            // Only how times are written changes, so there is nothing to reload.
            settings.guideClock24Hour.collectLatest { use24Hour ->
                _state.update { it.copy(guideClock24Hour = use24Hour) }
            }
        }
    }

    fun bind(playlistId: Long) {
        if (_state.value.playlist?.id == playlistId) return
        viewModelScope.launch {
            val playlist = catalog.playlist(playlistId) ?: return@launch
            _state.update { it.copy(playlist = playlist) }
            observeCategories(playlist.id, _state.value.kind)
            observeContinueWatching(playlist.id)
            observeFavorites(playlist.id)
            reload()
        }
    }

    fun selectKind(kind: ContentKind) {
        if (_state.value.kind == kind) return
        _state.update {
            it.copy(
                kind = kind,
                selectedCategoryId = null,
                // Cleared like the other two selections. A bucket kept from an
                // earlier visit to Live TV was resolved against the categories
                // still in state — the previous section's, as the new list has
                // not arrived when the reload runs — so coming back showed a
                // wrong or empty grid.
                liveBucket = null,
                favoritesOnly = false,
                items = emptyList(),
            )
        }
        _state.value.playlist?.let { observeCategories(it.id, kind) }
        reload()
    }

    fun selectCategory(categoryId: String?) {
        val current = _state.value
        // Under Favorites the category is null too, so without the last check
        // picking "All" from there would look like no change.
        if (current.selectedCategoryId == categoryId &&
            current.liveBucket == null &&
            !current.favoritesOnly
        ) {
            return
        }
        _state.update {
            it.copy(
                selectedCategoryId = categoryId,
                liveBucket = null,
                favoritesOnly = false,
                items = emptyList(),
            )
        }
        reload()
    }

    fun selectBucket(bucket: LiveBucket?) {
        if (_state.value.liveBucket == bucket && !_state.value.favoritesOnly) return
        _state.update {
            it.copy(
                liveBucket = bucket,
                selectedCategoryId = null,
                favoritesOnly = false,
                items = emptyList(),
            )
        }
        reload()
    }

    /** Narrows the current section to what the viewer favourited. */
    fun selectFavorites() {
        val current = _state.value
        if (current.favoritesOnly &&
            current.selectedCategoryId == null &&
            current.liveBucket == null
        ) {
            return
        }
        _state.update {
            it.copy(
                favoritesOnly = true,
                selectedCategoryId = null,
                liveBucket = null,
                items = emptyList(),
            )
        }
        reload()
    }

    /** Back to "All", whichever section and selection the viewer is in. */
    fun showAll() = selectCategory(null)

    fun refresh() {
        val cached = _state.value.playlist ?: return
        // The cached copy can be stale (an address rotated to a backup, a
        // phone edit), so read the stored playlist at the moment of asking.
        viewModelScope.launch {
            val playlist = catalog.playlist(cached.id) ?: cached
            sync.requestSync(playlist)
        }
    }

    fun setLiveViewMode(mode: LiveViewMode) {
        if (_state.value.liveViewMode == mode) return
        _state.update { it.copy(liveViewMode = mode) }
        viewModelScope.launch { settings.setLiveViewMode(mode) }
        if (mode == LiveViewMode.GUIDE) loadGuideListings()
    }

    /** Pages the guide window by [deltaMillis], clamped to the retained depth. */
    fun shiftGuideWindow(deltaMillis: Long) {
        val current = _state.value
        if (current.kind != ContentKind.LIVE) return
        val shifted = GuideMath.shiftWindow(
            current.guideWindowStart,
            deltaMillis,
            System.currentTimeMillis(),
        )
        if (shifted == current.guideWindowStart) return
        _state.update { it.copy(guideWindowStart = shifted) }
        loadGuideListings()
    }

    private var guideJob: Job? = null

    /**
     * Loads the programmes inside the current guide window for every channel
     * page loaded so far. Runs after the page lands, like the metadata merge:
     * the channel rows are useful immediately, the programme titles a beat
     * later.
     */
    private fun loadGuideListings() {
        val current = _state.value
        val playlist = current.playlist ?: return
        if (current.kind != ContentKind.LIVE) return
        val channels = current.items.mapNotNull { (it as? BrowseItem.Channel)?.stream }
        guideJob?.cancel()
        guideJob = viewModelScope.launch {
            val from = _state.value.guideWindowStart
            val listings = catalog.listingsInWindow(
                playlist.id,
                channels,
                from,
                GuideMath.windowEnd(from),
            )
            val available = catalog.hasEpg(playlist.id)
            _state.update {
                it.copy(
                    guideListings = listings,
                    guideEpgAvailable = available,
                    guideLoaded = true,
                    guideListingsWindowStart = from,
                )
            }
        }
    }

    private var categoryJob: Job? = null

    private fun observeCategories(playlistId: Long, kind: ContentKind) {
        categoryJob?.cancel()
        categoryJob = viewModelScope.launch {
            catalog.categories(playlistId, kind).collectLatest { categories ->
                _state.update { it.copy(categories = categories) }
            }
        }
    }

    private var progressJob: Job? = null

    private fun observeContinueWatching(playlistId: Long) {
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            catalog.continueWatching(playlistId).collectLatest { rows ->
                _state.update { it.copy(continueWatching = rows) }
                // Continue Watching is the one row where a cache hit is close
                // to guaranteed: every title in it has been opened, which is
                // exactly what fills the cache.
                mergeCachedMetadata(rows.map { row -> row.mediaKey })
            }
        }
    }

    private var favoritesJob: Job? = null

    private fun observeFavorites(playlistId: Long) {
        favoritesJob?.cancel()
        favoritesJob = viewModelScope.launch {
            catalog.favoriteKeys(playlistId).collectLatest { keys ->
                val changed = keys != _state.value.favoriteMediaKeys
                _state.update { it.copy(favoriteMediaKeys = keys) }
                // The Favorites list is paged out of Room, so it goes stale
                // when a title is added or removed on its detail screen. Only
                // on a real change: Room re-emits after any write to the
                // table, and a reload for nothing would cost the viewer their
                // place. Reloading writes no favourites, so it cannot loop.
                if (changed && _state.value.favoritesOnly) reload()
            }
        }
    }

    /**
     * Adds any cached metadata for [mediaKeys] to the state.
     *
     * Merged rather than replaced: pages accumulate as the viewer scrolls, and
     * the Continue Watching row updates independently of the grid, so
     * overwriting would blank whichever of the two was not the last to load.
     *
     * Keys with nothing cached are simply absent, which the cards read as
     * "nothing extra to show" — the common case until a title is opened.
     */
    private fun mergeCachedMetadata(mediaKeys: List<String>) {
        if (mediaKeys.isEmpty()) return
        viewModelScope.launch {
            val found = runCatching { metadata.cached(mediaKeys) }.getOrNull() ?: return@launch
            if (found.isEmpty()) return@launch
            _state.update { it.copy(metadata = it.metadata + found) }
        }
    }

    private fun reload() {
        offset = 0
        _state.update {
            it.copy(
                items = emptyList(),
                reachedEnd = false,
                isLoading = true,
                error = null,
                guideWindowStart = GuideMath.initialWindowStart(System.currentTimeMillis()),
                guideListings = emptyMap(),
                guideEpgAvailable = true,
                guideLoaded = false,
                guideListingsWindowStart = null,
            )
        }
        loadPage(replace = true)
    }

    /** Called when focus nears the end of the grid. */
    fun loadMore() {
        val current = _state.value
        if (current.isLoading || current.isLoadingMore || current.reachedEnd) return
        _state.update { it.copy(isLoadingMore = true) }
        loadPage(replace = false)
    }

    private fun loadPage(replace: Boolean) {
        val current = _state.value
        val playlist = current.playlist ?: return
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            try {
                val page = when (current.kind) {
                    ContentKind.LIVE -> loadChannels(playlist, current.selectedCategoryId)
                    ContentKind.MOVIE -> loadMovies(playlist, current.selectedCategoryId)
                    ContentKind.SERIES -> loadSeries(playlist, current.selectedCategoryId)
                }
                offset += page.size
                _state.update {
                    it.copy(
                        items = if (replace) page else it.items + page,
                        isLoading = false,
                        isLoadingMore = false,
                        reachedEnd = page.size < PAGE_SIZE,
                    )
                }
                // After the tiles are on screen, not before: this is one
                // indexed lookup, but a grid should never wait on it.
                mergeCachedMetadata(page.mapNotNull { item -> item.mediaKey })
                if (current.kind == ContentKind.LIVE) loadGuideListings()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        error = e.message?.let(::redactErrorText) ?: "Could not load this section.",
                    )
                }
            }
        }
    }

    private suspend fun loadChannels(playlist: Playlist, categoryId: String?): List<BrowseItem> {
        val bucket = _state.value.liveBucket
        val streams = if (_state.value.favoritesOnly) {
            catalog.favoriteLiveStreams(
                playlist.id,
                languageFilter.preferredLanguage,
                languageFilter.includeUntagged,
                PAGE_SIZE,
                offset,
            )
        } else if (bucket != null) {
            // The bucket owns a set of provider categories; classification is
            // derived from their names at read time (see CategoryClassifier).
            val ids = _state.value.categories
                .filter { CategoryClassifier.bucketFor(it.name) == bucket }
                .map { it.id }
            if (ids.isEmpty()) {
                emptyList()
            } else {
                catalog.liveStreamsInCategories(
                    playlist.id,
                    ids,
                    languageFilter.preferredLanguage,
                    languageFilter.includeUntagged,
                    PAGE_SIZE,
                    offset,
                )
            }
        } else {
            catalog.liveStreams(
                playlist.id,
                categoryId,
                languageFilter.preferredLanguage,
                languageFilter.includeUntagged,
                PAGE_SIZE,
                offset,
            )
        }
        // One guide lookup for the whole page rather than one per tile.
        val now = catalog.onNow(playlist.id, streams)
        val timestamp = System.currentTimeMillis()
        return streams.map { stream ->
            val listing = stream.epgChannelId?.let { now[it] }
            BrowseItem.Channel(
                stream = stream,
                now = listing,
                nowProgress = listing?.progressAt(timestamp),
            )
        }
    }

    private suspend fun loadMovies(playlist: Playlist, categoryId: String?): List<BrowseItem> {
        val movies = if (_state.value.favoritesOnly) {
            catalog.favoriteMovies(
                playlist.id,
                languageFilter.preferredLanguage,
                languageFilter.includeUntagged,
                PAGE_SIZE,
                offset,
            )
        } else {
            catalog.movies(
                playlist.id,
                categoryId,
                languageFilter.preferredLanguage,
                languageFilter.includeUntagged,
                PAGE_SIZE,
                offset,
            )
        }
        // One query for the page rather than one per tile.
        val progress = catalog.progressFor(movies.map { PlaybackKeys.of(it) })
        return movies.map { movie ->
            BrowseItem.MovieItem(
                movie = movie,
                progress = progress[PlaybackKeys.of(movie)]?.fraction,
            )
        }
    }

    private suspend fun loadSeries(playlist: Playlist, categoryId: String?): List<BrowseItem> {
        val series = if (_state.value.favoritesOnly) {
            catalog.favoriteSeries(
                playlist.id,
                languageFilter.preferredLanguage,
                languageFilter.includeUntagged,
                PAGE_SIZE,
                offset,
            )
        } else {
            catalog.series(
                playlist.id,
                categoryId,
                languageFilter.preferredLanguage,
                languageFilter.includeUntagged,
                PAGE_SIZE,
                offset,
            )
        }
        return series.map { BrowseItem.SeriesItem(it) }
    }

    companion object {
        /**
         * Tiles fetched per page.
         *
         * Six rows of a seven-wide grid, so a page always more than fills the
         * screen and the next one loads before the user reaches the bottom.
         */
        const val PAGE_SIZE = 60
    }
}
