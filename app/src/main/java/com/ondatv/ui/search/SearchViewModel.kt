package com.ondatv.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ondatv.data.repo.CatalogRepository
import com.ondatv.data.repo.MetadataRepository
import com.ondatv.data.repo.PlaybackKeys
import com.ondatv.data.repo.SearchResults
import com.ondatv.data.repo.TitleMetadata
import com.ondatv.data.settings.LanguageFilter
import com.ondatv.data.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val results: SearchResults = SearchResults(),
    val isSearching: Boolean = false,
    /** Cached descriptions only; search never fetches. See BrowseUiState. */
    val metadata: Map<String, TitleMetadata> = emptyMap(),
)

@OptIn(FlowPreview::class)
class SearchViewModel(
    private val catalog: CatalogRepository,
    private val metadata: MetadataRepository,
    private val settings: SettingsStore,
) : ViewModel() {

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private val queries = MutableStateFlow("")
    private var playlistId: Long? = null

    /** The active language filter; a change re-runs the open search. */
    private var languageFilter = LanguageFilter()

    init {
        viewModelScope.launch {
            // Debounced because a `LIKE` scan over a few hundred thousand rows
            // is not free, and TV text entry emits a keystroke per D-pad
            // press — searching on every one would queue a query per letter.
            queries.debounce(DEBOUNCE_MS).collectLatest { query ->
                runSearch(query)
            }
        }
        viewModelScope.launch {
            settings.languageFilter.collectLatest { filter ->
                if (filter != languageFilter) {
                    languageFilter = filter
                    // Only re-run what is already on screen; with no query
                    // there are no results to refresh.
                    val query = _state.value.query
                    if (playlistId != null && query.isNotBlank()) runSearch(query)
                }
            }
        }
    }

    fun bind(id: Long) {
        playlistId = id
    }

    fun setQuery(value: String) {
        val searching = value.trim().length >= 2
        _state.update {
            it.copy(
                query = value,
                isSearching = searching,
                results = if (searching) it.results else SearchResults(),
            )
        }
        queries.value = value
    }

    private suspend fun runSearch(query: String) {
        val id = playlistId ?: run {
            _state.update { it.copy(isSearching = false) }
            return
        }
        if (query.trim().length < 2) {
            _state.update { it.copy(results = SearchResults(), isSearching = false) }
            return
        }
        _state.update { it.copy(isSearching = true) }
        try {
            val results = catalog.search(
                id,
                query,
                languageFilter.preferredLanguage,
                languageFilter.includeUntagged,
            )
            _state.update { it.copy(results = results, isSearching = false) }
            val keys = results.movies.map { movie -> PlaybackKeys.of(movie) } +
                results.series.map { series -> PlaybackKeys.series(series.playlistId, series.seriesId) }
            val found = runCatching { metadata.cached(keys) }.getOrNull().orEmpty()
            if (found.isNotEmpty()) _state.update { it.copy(metadata = found) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _state.update { it.copy(isSearching = false) }
        }
    }

    private companion object {
        const val DEBOUNCE_MS = 300L
    }
}
