package com.ondatv.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ondatv.data.model.ContentKind
import com.ondatv.data.model.EpgListing
import com.ondatv.data.model.Episode
import com.ondatv.data.model.LiveStream
import com.ondatv.data.model.Movie
import com.ondatv.data.model.Playlist
import com.ondatv.data.remote.redactErrorText
import com.ondatv.data.model.Series
import com.ondatv.data.remote.xtream.XtreamUrls
import com.ondatv.data.repo.CatalogRepository
import com.ondatv.data.repo.MetadataRepository
import com.ondatv.data.repo.PlaybackKeys
import com.ondatv.data.repo.TitleMetadata
import com.ondatv.data.settings.SettingsStore
import com.ondatv.ui.player.PlaybackRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the detail screen is showing. */
sealed interface DetailTarget {
    data class Channel(val playlistId: Long, val streamId: Int) : DetailTarget
    data class MovieTarget(val playlistId: Long, val streamId: Int) : DetailTarget
    data class SeriesTarget(val playlistId: Long, val seriesId: Int) : DetailTarget
}

data class DetailUiState(
    val playlist: Playlist? = null,
    val isLoading: Boolean = true,
    val error: String? = null,
    val channel: LiveStream? = null,
    val guide: List<EpgListing> = emptyList(),
    /** [guide] times as 24-hour, or 12-hour with AM/PM when false. */
    val guideClock24Hour: Boolean = true,
    val movie: Movie? = null,
    val series: Series? = null,
    val episodes: List<Episode> = emptyList(),
    /** True while a series' episode list is being fetched. */
    val episodesLoading: Boolean = false,
    /** Why the episode list could not be loaded; the series page itself stays. */
    val episodesError: String? = null,
    val selectedSeason: Int? = null,
    /** Resume position for the movie, if there is one. */
    val resumeMs: Long = 0,
    /** Resume position per episode media key, for the series episode row. */
    val episodeProgressMs: Map<String, Long> = emptyMap(),
    val isFavorite: Boolean = false,
    /**
     * Descriptions and artwork from TMDB or TheTVDB.
     *
     * Null until the lookup finishes, or for good if no API key is set. The
     * screen renders without waiting for it: a description that arrives a
     * moment late is fine, a detail screen that blocks on a third-party
     * request is not.
     */
    val metadata: TitleMetadata? = null,
) {
    val seasons: List<Int> get() = episodes.map { it.season }.distinct().sorted()

    val episodesInSelectedSeason: List<Episode>
        get() {
            val season = selectedSeason ?: seasons.firstOrNull() ?: return emptyList()
            return episodes.filter { it.season == season }
        }
}

class DetailViewModel(
    private val catalog: CatalogRepository,
    private val metadata: MetadataRepository,
    private val settings: SettingsStore,
) : ViewModel() {

    private val _state = MutableStateFlow(DetailUiState())
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    /** The target currently populated in [_state], to avoid full reloads on return from player. */
    private var loadedTarget: DetailTarget? = null

    init {
        viewModelScope.launch {
            settings.guideClock24Hour.collectLatest { use24Hour ->
                _state.update { it.copy(guideClock24Hour = use24Hour) }
            }
        }
    }

    fun load(target: DetailTarget) {
        if (loadedTarget == target && !_state.value.isLoading && _state.value.error == null) {
            viewModelScope.launch {
                runCatching { refreshProgressAndFavorite(target) }
            }
            return
        }
        loadedTarget = null
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, error = null) }
            try {
                when (target) {
                    is DetailTarget.Channel -> loadChannel(target)
                    is DetailTarget.MovieTarget -> loadMovie(target)
                    is DetailTarget.SeriesTarget -> loadSeries(target)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        error = e.message?.let(::redactErrorText) ?: "Could not load this title.",
                    )
                }
            }
        }
    }

    private suspend fun refreshProgressAndFavorite(target: DetailTarget) {
        val current = _state.value
        when (target) {
            is DetailTarget.Channel -> {
                val channel = current.channel ?: return
                val favorite = catalog.isFavorite(PlaybackKeys.of(channel))
                _state.update { it.copy(isFavorite = favorite) }
            }
            is DetailTarget.MovieTarget -> {
                val movie = current.movie ?: return
                val key = PlaybackKeys.of(movie)
                val resume = catalog.progressFor(key)?.positionMs ?: 0L
                val favorite = catalog.isFavorite(key)
                _state.update { it.copy(resumeMs = resume, isFavorite = favorite) }
            }
            is DetailTarget.SeriesTarget -> {
                val playlist = current.playlist ?: return
                val series = current.series ?: return
                val favorite = catalog.isFavorite(PlaybackKeys.series(playlist.id, series.seriesId))
                val episodes = current.episodes
                val progress = if (episodes.isNotEmpty()) {
                    val saved = catalog.progressFor(episodes.map { PlaybackKeys.of(it) })
                    episodes.associate { episode ->
                        val key = PlaybackKeys.of(episode)
                        key to (saved[key]?.positionMs ?: 0L)
                    }
                } else {
                    current.episodeProgressMs
                }
                _state.update { it.copy(isFavorite = favorite, episodeProgressMs = progress) }
            }
        }
    }

    private suspend fun loadChannel(target: DetailTarget.Channel) {
        val playlist = catalog.playlist(target.playlistId) ?: return playlistGone()
        val channel = catalog.liveStream(target.playlistId, target.streamId)
        if (channel == null) {
            _state.update { it.copy(isLoading = false, error = "This channel is no longer in the catalogue.") }
            return
        }
        val guide = catalog.nowAndNext(playlist, channel, limit = 6)
        val favorite = catalog.isFavorite(PlaybackKeys.of(channel))
        loadedTarget = target
        _state.update {
            it.copy(
                playlist = playlist,
                channel = channel,
                guide = guide,
                isLoading = false,
                isFavorite = favorite,
            )
        }
    }

    private suspend fun loadMovie(target: DetailTarget.MovieTarget) {
        val playlist = catalog.playlist(target.playlistId) ?: return playlistGone()
        val movie = catalog.movie(target.playlistId, target.streamId)
        if (movie == null) {
            _state.update { it.copy(isLoading = false, error = "This title is no longer in the catalogue.") }
            return
        }
        val resume = catalog.progressFor(PlaybackKeys.of(movie))?.positionMs ?: 0L
        val favorite = catalog.isFavorite(PlaybackKeys.of(movie))
        loadedTarget = target
        _state.update {
            it.copy(
                playlist = playlist,
                movie = movie,
                resumeMs = resume,
                isFavorite = favorite,
                isLoading = false,
            )
        }
        enrich { metadata.forMovie(PlaybackKeys.of(movie), movie.name) }

        // The VOD list carries little more than a name and a poster; the plot,
        // cast and runtime come from the panel's per-title info call. The
        // screen shows what it has first and fills in when this returns.
        viewModelScope.launch {
            val detailed = catalog.withPanelDetails(playlist, movie)
            if (detailed !== movie) {
                _state.update { current ->
                    if (current.movie?.streamId == movie.streamId) current.copy(movie = detailed) else current
                }
            }
        }
    }

    private suspend fun loadSeries(target: DetailTarget.SeriesTarget) {
        val playlist = catalog.playlist(target.playlistId) ?: return playlistGone()
        val series = catalog.seriesById(target.playlistId, target.seriesId)
        if (series == null) {
            _state.update { it.copy(isLoading = false, error = "This series is no longer in the catalogue.") }
            return
        }
        val favorite = catalog.isFavorite(PlaybackKeys.series(playlist.id, series.seriesId))
        loadedTarget = target
        _state.update {
            it.copy(playlist = playlist, series = series, isFavorite = favorite, isLoading = false)
        }
        enrich {
            metadata.forSeries(
                PlaybackKeys.series(playlist.id, series.seriesId),
                series.name,
            )
        }

        // Episodes come from a second request on Xtream, so the series detail
        // renders first and the episode list fills in. Each episode's saved
        // position rides along, so pressing a half-watched episode resumes it
        // instead of silently starting over — the same rule the movie screen
        // and the Continue Watching row already follow.
        _state.update { it.copy(episodesLoading = true, episodesError = null) }
        val episodes = try {
            catalog.episodesFor(playlist, target.seriesId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The series itself is loaded and worth showing; only its episode
            // section reports the failure.
            _state.update {
                it.copy(
                    episodesLoading = false,
                    episodesError = e.message?.let(::redactErrorText) ?: "Could not load the episodes.",
                )
            }
            return
        }
        // One query for the whole list: a long-running show has hundreds of
        // episodes, and a lookup each held the list back by as many queries.
        val saved = catalog.progressFor(episodes.map { PlaybackKeys.of(it) })
        val progress = episodes.associate { episode ->
            val key = PlaybackKeys.of(episode)
            key to (saved[key]?.positionMs ?: 0L)
        }
        _state.update {
            // A reload keeps the season the viewer was on, if it still exists.
            val seasons = episodes.map { e -> e.season }.toSet()
            val season = it.selectedSeason?.takeIf { s -> s in seasons } ?: episodes.firstOrNull()?.season
            it.copy(
                episodes = episodes,
                episodesLoading = false,
                episodesError = null,
                selectedSeason = season,
                episodeProgressMs = progress,
            )
        }
    }

    /** The playlist was removed: say so, rather than spinning on "Loading…" forever. */
    private fun playlistGone() {
        _state.update { it.copy(isLoading = false, error = "This playlist no longer exists.") }
    }

    /**
     * Runs a metadata lookup alongside the screen rather than in front of it.
     *
     * In its own coroutine so a slow or unreachable service delays nothing:
     * the title, artwork and Play button are already on screen by the time
     * this starts, and if it never finishes the screen is exactly what it
     * would have been without a key at all.
     */
    private fun enrich(fetch: suspend () -> TitleMetadata) {
        viewModelScope.launch {
            val result = runCatching { fetch() }.getOrNull() ?: return@launch
            _state.update { it.copy(metadata = result) }
        }
    }

    fun selectSeason(season: Int) = _state.update { it.copy(selectedSeason = season) }

    /**
     * Adds the channel, movie or series on screen to Favorites, or takes it
     * out.
     *
     * Stored under its `PlaybackKeys` key, which all three have. That is
     * `BrowseItem.favoriteKey` on the browse side, not `mediaKey`: the latter
     * finds cached metadata, and a channel has none.
     */
    fun toggleFavorite() {
        val current = _state.value
        val playlist = current.playlist ?: return
        val key = when {
            current.channel != null -> PlaybackKeys.of(current.channel)
            current.movie != null -> PlaybackKeys.of(current.movie)
            current.series != null -> PlaybackKeys.series(playlist.id, current.series.seriesId)
            else -> return
        }
        viewModelScope.launch {
            val now = catalog.toggleFavorite(key, playlist.id)
            _state.update { it.copy(isFavorite = now) }
        }
    }

    /** Builds the play request for the channel currently shown. */
    fun channelRequest(): PlaybackRequest? {
        val current = _state.value
        val playlist = current.playlist ?: return null
        val channel = current.channel ?: return null
        val now = current.guide.firstOrNull { it.isLiveAt(System.currentTimeMillis()) }
        return PlaybackRequest(
            url = XtreamUrls.live(playlist, channel),
            title = channel.name,
            subtitle = now?.title,
            mediaKey = PlaybackKeys.of(channel),
            playlistId = playlist.id,
            kind = ContentKind.LIVE,
            posterUrl = channel.logoUrl,
        )
    }

    /** [resume] false starts the movie from the beginning. */
    fun movieRequest(resume: Boolean): PlaybackRequest? {
        val current = _state.value
        val playlist = current.playlist ?: return null
        val movie = current.movie ?: return null
        return PlaybackRequest(
            url = XtreamUrls.movie(playlist, movie),
            title = movie.name,
            subtitle = movie.releaseDate?.take(4),
            mediaKey = PlaybackKeys.of(movie),
            playlistId = playlist.id,
            kind = ContentKind.MOVIE,
            posterUrl = movie.posterUrl,
            startPositionMs = if (resume) current.resumeMs else 0L,
        )
    }

    fun episodeRequest(episode: Episode): PlaybackRequest? {
        val current = _state.value
        val playlist = current.playlist ?: return null
        val series = current.series
        return PlaybackRequest(
            url = XtreamUrls.episode(playlist, episode),
            title = series?.name?.let { "$it — ${episode.title}" } ?: episode.title,
            subtitle = "Season ${episode.season}, episode ${episode.episodeNum}",
            mediaKey = PlaybackKeys.of(episode),
            playlistId = playlist.id,
            kind = ContentKind.SERIES,
            posterUrl = episode.stillUrl ?: series?.posterUrl,
            startPositionMs = current.episodeProgressMs[PlaybackKeys.of(episode)] ?: 0L,
        )
    }
}
