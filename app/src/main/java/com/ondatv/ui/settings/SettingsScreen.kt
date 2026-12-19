package com.ondatv.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ondatv.data.local.LanguageCountRow
import com.ondatv.data.model.Playlist
import com.ondatv.data.remote.CatalogException
import com.ondatv.data.remote.pairing.CatalogueLoad
import com.ondatv.data.remote.pairing.ConfigHandler
import com.ondatv.data.remote.pairing.ConfigServer
import com.ondatv.data.remote.pairing.PairingInfo
import com.ondatv.data.remote.pairing.SavedKeys
import com.ondatv.data.remote.redactUrlCredentials
import com.ondatv.data.repo.CatalogCounts
import com.ondatv.data.repo.CatalogRepository
import com.ondatv.data.repo.MetadataRepository
import com.ondatv.data.repo.PlaylistRepository
import com.ondatv.data.repo.SyncManager
import com.ondatv.data.repo.SyncState
import com.ondatv.data.settings.LanguageFilter
import com.ondatv.data.settings.SettingsStore
import com.ondatv.data.settings.activeIdAfterDelete
import com.ondatv.ui.common.OndaButton
import com.ondatv.ui.common.autoFocus
import com.ondatv.ui.common.OndaButtonVariant
import com.ondatv.ui.common.OndaDivider
import com.ondatv.ui.common.OndaSpinner
import com.ondatv.ui.common.OndaSurfaceCard
import com.ondatv.ui.common.SectionHeader
import com.ondatv.ui.common.TvTextField
import com.ondatv.ui.common.ambientBackground
import com.ondatv.ui.common.hairlineBorder
import com.ondatv.ui.onboarding.PhoneEntrySection
import com.ondatv.ui.onboarding.ServerLifecycle
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaAccentBorder
import com.ondatv.ui.theme.OndaAccentSoft
import com.ondatv.ui.theme.OndaHairline
import com.ondatv.ui.theme.OndaLive
import com.ondatv.ui.theme.OndaLiveSoft
import com.ondatv.ui.theme.OndaOnSurface
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaOnSurfaceSecondary
import com.ondatv.ui.theme.OndaRadius
import com.ondatv.ui.theme.OndaSurfaceElevated
import com.ondatv.ui.theme.Overscan
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class SettingsUiState(
    val playlist: Playlist? = null,
    val isLoadingPlaylist: Boolean = true,
    /** Every playlist, in id order; [playlist] is the one that is open. */
    val playlists: List<Playlist> = emptyList(),
    val counts: CatalogCounts? = null,
    val syncState: SyncState = SyncState.Idle,
    val tmdbKey: String = "",
    val tvdbKey: String = "",
    /** Set once a key has been saved, so the viewer gets some acknowledgement. */
    val keysSaved: Boolean = false,
    /** `stream`, `square` or `fill`; see `VideoFitMode`. */
    val videoFit: String = "square",
    /** Guide times as 24-hour, or 12-hour with AM/PM when false. */
    val guideClock24Hour: Boolean = true,
    /** Dialogue boost on the player's audio; see `DialogueBoostProcessor`. */
    val dialogueBoost: Boolean = false,
    /** The active language filter, and what each choice would leave. */
    val languageFilter: LanguageFilter = LanguageFilter(),
    val languageCounts: List<LanguageCountRow> = emptyList(),
    /** The playlist shown here was deleted from a phone, so the screen must close. */
    val playlistRemoved: Boolean = false,
)

class SettingsViewModel(
    private val catalog: CatalogRepository,
    private val playlists: PlaylistRepository,
    private val sync: SyncManager,
    private val settings: SettingsStore,
    private val metadata: MetadataRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    private val phoneConfig = ConfigServer(PhoneConfigHandler())

    /** Where a phone can manage keys and playlists, or null when that is not possible. */
    val phoneConfigInfo: StateFlow<PairingInfo?> = phoneConfig.info

    init {
        viewModelScope.launch {
            catalog.playlists().collect { all -> _state.update { it.copy(playlists = all) } }
        }
        viewModelScope.launch {
            val keys = settings.current()
            val fit = settings.currentVideoAspect()
            val clock24Hour = settings.currentGuideClock24Hour()
            val dialogueBoost = settings.currentDialogueBoost()
            val filter = settings.currentLanguageFilter()
            _state.update {
                it.copy(
                    tmdbKey = keys.tmdb,
                    tvdbKey = keys.tvdb,
                    videoFit = fit,
                    guideClock24Hour = clock24Hour,
                    dialogueBoost = dialogueBoost,
                    languageFilter = filter,
                )
            }
        }
        viewModelScope.launch {
            sync.state.collectLatest { syncState ->
                _state.update { it.copy(syncState = syncState) }
                // A finished sync changed everything this screen shows about
                // the playlist: when it last synced, the counts, and the
                // per-language counts. All three were loaded once on bind and
                // never again, so a refresh that worked looked like one that
                // had done nothing.
                if (syncState is SyncState.Done) reloadPlaylist()
            }
        }
    }

    fun bind(playlistId: Long) {
        viewModelScope.launch {
            _state.update {
                it.copy(playlist = catalog.playlist(playlistId), isLoadingPlaylist = false)
            }
            refreshCounts()
            // Language counts need the playlist, and are what the language
            // section is built from.
            runCatching { catalog.languageCounts(playlistId) }
                .onSuccess { rows -> _state.update { it.copy(languageCounts = rows) } }
        }
    }

    private suspend fun reloadPlaylist() {
        val id = _state.value.playlist?.id ?: return
        _state.update { it.copy(playlist = catalog.playlist(id)) }
        refreshCounts()
        runCatching { catalog.languageCounts(id) }
            .onSuccess { rows -> _state.update { it.copy(languageCounts = rows) } }
    }

    private suspend fun refreshCounts() {
        val id = _state.value.playlist?.id ?: return
        _state.update { it.copy(counts = catalog.counts(id)) }
    }

    private val phoneConfigLifecycle = ServerLifecycle(
        scope = viewModelScope,
        onStart = phoneConfig::start,
        onStop = phoneConfig::stop,
        isRunning = { phoneConfig.info.value != null },
    )

    /**
     * Starts the phone page while Settings is in the foreground. Safe to call
     * repeatedly and off the main thread.
     */
    fun startPhoneConfig() = phoneConfigLifecycle.start()

    /**
     * Stops the phone page when Settings leaves the foreground, ending active
     * sessions and invalidating the pairing code. Safe to call repeatedly.
     */
    fun stopPhoneConfig() = phoneConfigLifecycle.stop()

    override fun onCleared() {
        phoneConfigLifecycle.close()
    }

    fun resync() {
        val playlist = _state.value.playlist ?: return
        sync.requestSync(playlist)
    }

    fun setTmdbKey(value: String) = _state.update { it.copy(tmdbKey = value, keysSaved = false) }

    fun setTvdbKey(value: String) = _state.update { it.copy(tvdbKey = value, keysSaved = false) }

    /**
     * Saves the video fit mode. Applied from the next playback: the player
     * reads it when it starts, so a change never restarts a stream mid-watch.
     */
    fun setVideoFit(mode: String) {
        _state.update { it.copy(videoFit = mode) }
        viewModelScope.launch { settings.setVideoAspect(mode) }
    }

    /** Saves how programme times are written; an open guide follows at once. */
    fun setGuideClock24Hour(value: Boolean) {
        _state.update { it.copy(guideClock24Hour = value) }
        viewModelScope.launch { settings.setGuideClock24Hour(value) }
    }

    /** Saves dialogue boost; a stream that is already playing follows at once. */
    fun setDialogueBoost(value: Boolean) {
        _state.update { it.copy(dialogueBoost = value) }
        viewModelScope.launch { settings.setDialogueBoost(value) }
    }

    /** Picks the catalogue language; null shows everything. */
    fun setPreferredLanguage(code: String?) {
        _state.update { it.copy(languageFilter = it.languageFilter.copy(preferredLanguage = code)) }
        viewModelScope.launch { settings.setPreferredLanguage(code) }
    }

    /** Toggles whether untagged rows ride along with a chosen language. */
    fun setIncludeUntagged(value: Boolean) {
        _state.update { it.copy(languageFilter = it.languageFilter.copy(includeUntagged = value)) }
        viewModelScope.launch { settings.setIncludeUntagged(value) }
    }

    fun saveKeys() {
        viewModelScope.launch {
            val next = _state.value
            storeKeys(tmdb = next.tmdbKey, tvdb = next.tvdbKey)
            _state.update { it.copy(keysSaved = true) }
        }
    }

    /**
     * Saves the keys, and drops anything already cached from a changed one.
     * Null leaves a key alone.
     *
     * The cache is keyed by title, not by key, so results fetched with a wrong
     * or expired key — including the remembered misses — would otherwise
     * outlive it and make a corrected key look as though it had not worked.
     */
    private suspend fun storeKeys(tmdb: String?, tvdb: String?) {
        val previous = settings.current()
        if (tmdb != null && previous.tmdb != tmdb.trim()) {
            settings.setTmdbKey(tmdb)
            metadata.clearSource(MetadataRepository.SOURCE_TMDB)
        }
        if (tvdb != null && previous.tvdb != tvdb.trim()) {
            settings.setTvdbKey(tvdb)
            metadata.clearSource(MetadataRepository.SOURCE_TVDB)
        }
    }

    /** True from a Remove press until that removal has finished. */
    private var removing = false

    /**
     * Removes the playlist and, by cascade, its whole catalogue.
     *
     * Not while a sync runs: it would go on writing rows for the missing
     * playlist (the button is disabled then too, but a press can land just
     * as a sync starts). A second press while the first is still deleting is
     * ignored, so the screen is not closed twice.
     */
    fun removePlaylist(onRemoved: () -> Unit) {
        val playlist = _state.value.playlist ?: return
        if (removing || sync.state.value is SyncState.Running) return
        removing = true
        viewModelScope.launch {
            try {
                deleteAndRepoint(playlist.id)
                onRemoved()
            } finally {
                removing = false
            }
        }
    }

    /** Deletes a playlist, moving the stored choice on if it was the one. */
    private suspend fun deleteAndRepoint(id: Long) {
        playlists.delete(id)
        val stored = settings.currentActivePlaylistId()
        val next = activeIdAfterDelete(stored, id, remaining = catalog.playlists().first())
        if (next != stored) settings.setActivePlaylistId(next)
    }

    /** Makes another playlist the one the app opens on, then hands over to it. */
    fun switchPlaylist(id: Long, onSwitched: (Long) -> Unit) {
        viewModelScope.launch {
            // It may have been deleted from a phone a moment ago.
            if (catalog.playlist(id) == null) return@launch
            settings.setActivePlaylistId(id)
            onSwitched(id)
        }
    }

    /**
     * Carries out what is submitted on the phone page. Runs on the server's
     * threads, so it touches the screen only through [_state].
     */
    private inner class PhoneConfigHandler : ConfigHandler {

        override suspend fun playlists(): List<Playlist> = catalog.playlists().first()

        override suspend fun savedKeys(): SavedKeys =
            settings.current().let { SavedKeys(tmdb = it.hasTmdb, tvdb = it.hasTvdb) }

        override suspend fun applyKeys(tmdb: String?, tvdb: String?) {
            storeKeys(tmdb, tvdb)
            // Only the fields that were submitted: the other one may hold
            // something being typed on the TV right now.
            _state.update { it.copy(tmdbKey = tmdb ?: it.tmdbKey, tvdbKey = tvdb ?: it.tvdbKey) }
        }

        override suspend fun addPlaylist(draft: Playlist): CatalogueLoad =
            loadCatalogue(playlists.create(draft))

        override suspend fun updatePlaylist(edited: Playlist): CatalogueLoad {
            val updated = playlists.updateChecked(edited)
            if (edited.id == _state.value.playlist?.id) reloadPlaylist()
            return if (updated.connectionChanged) {
                loadCatalogue(updated.playlist)
            } else {
                CatalogueLoad.NOT_NEEDED
            }
        }

        override suspend fun deletePlaylist(id: Long) {
            // The button on this screen is disabled during a sync for the same
            // reason: the sync would go on writing rows for a missing playlist.
            if (sync.state.value is SyncState.Running) {
                throw CatalogException(
                    "The TV is loading a catalogue. Try again when that has finished."
                )
            }
            deleteAndRepoint(id)
        }

        override suspend fun activePlaylistId(): Long? = settings.currentActivePlaylistId()

        override suspend fun activatePlaylist(id: Long) = settings.setActivePlaylistId(id)

        override fun onDeleteAnswered(id: Long) {
            _state.update { if (it.playlist?.id == id) it.copy(playlistRemoved = true) else it }
        }

        private fun loadCatalogue(playlist: Playlist): CatalogueLoad {
            // requestSync drops a request made while another sync is running,
            // and the phone should not be told otherwise.
            if (sync.state.value is SyncState.Running) return CatalogueLoad.BUSY
            sync.requestSync(playlist)
            return CatalogueLoad.STARTED
        }
    }
}

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    playlistId: Long,
    onPlaylistRemoved: () -> Unit,
    onSwitchPlaylist: (Long) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    val phoneConfigInfo by viewModel.phoneConfigInfo.collectAsStateWithLifecycle()

    LaunchedEffect(playlistId) { viewModel.bind(playlistId) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.startPhoneConfig()
                Lifecycle.Event.ON_STOP -> viewModel.stopPhoneConfig()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stopPhoneConfig()
        }
    }

    LaunchedEffect(state.playlistRemoved) {
        if (state.playlistRemoved) onPlaylistRemoved()
    }

    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()

    Column(
        Modifier
            .fillMaxSize()
            .ambientBackground()
            .verticalScroll(scrollState)
            .padding(horizontal = Overscan.horizontal, vertical = Overscan.vertical),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineLarge, color = OndaOnSurface)

        val playlist = state.playlist
        if (playlist == null) {
            if (!state.isLoadingPlaylist) {
                OndaSurfaceCard(Modifier.fillMaxWidth()) {
                    Text(
                        "No playlist configured.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = OndaOnSurfaceMuted,
                    )
                }
            }
            // The keys are not playlist-scoped, so they stay reachable even
            // with nothing configured.
            VideoSection(state = state, viewModel = viewModel)
            AudioSection(state = state, viewModel = viewModel)
            GuideClockSection(state = state, viewModel = viewModel)
            LanguageSection(state = state, viewModel = viewModel)
            PhoneConfigSection(phoneConfigInfo)
            MetadataKeysSection(state = state, viewModel = viewModel)
            return@Column
        }

        OndaSurfaceCard(Modifier.fillMaxWidth()) {
            InfoRow("Playlist", playlist.name)
            OndaDivider()
            InfoRow("Type", kindLabel(playlist))
            OndaDivider()
            InfoRow("Source", redactedSource(playlist))
            OndaDivider()
            InfoRow(
                "Guide",
                // The guide URL carries the account password as a query
                // parameter; a settings screen on a shared TV should not.
                playlist.epgUrl.ifBlank { "None" }.let(::redactCredentials),
            )
            OndaDivider()
            InfoRow(
                "Last synced",
                playlist.lastSyncedAt
                    ?.let { DateFormat.getDateTimeInstance().format(Date(it)) }
                    ?: "Never",
            )

            state.counts?.let { counts ->
                OndaDivider()
                InfoRow(
                    "Catalogue",
                    "${counts.live} channels  ·  ${counts.movies} movies  ·  " +
                        "${counts.series} series  ·  ${counts.epg} guide entries",
                )
            }

            Spacer(Modifier.height(18.dp))

            val syncing = state.syncState is SyncState.Running
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                // These are the first focusable elements on the screen, so Up from
                // them found nothing: focus was dropped and the screen was left
                // scrolled away from the playlist details. Up here keeps focus and
                // brings the top of the screen back into view instead.
                modifier = Modifier.onPreviewKeyEvent { event ->
                    if (event.key != Key.DirectionUp) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyDown) {
                        scope.launch { scrollState.animateScrollTo(0) }
                    }
                    true
                },
            ) {
                // Stays enabled while syncing. Disabling the button that holds
                // focus takes the focus away, and a TV with nothing focused does
                // not answer the remote; a second press is simply ignored by
                // SyncManager.requestSync.
                // The screen's first control takes focus on arrival, so the
                // remote works at once instead of after a seeding key press.
                OndaButton(
                    onClick = viewModel::resync,
                    variant = OndaButtonVariant.Primary,
                    modifier = Modifier.autoFocus(),
                ) {
                    Text(if (syncing) "Refreshing…" else "Refresh catalogue")
                }
                OndaButton(
                    onClick = { viewModel.removePlaylist(onPlaylistRemoved) },
                    enabled = !syncing,
                    variant = OndaButtonVariant.Destructive,
                ) {
                    Text("Remove playlist")
                }
            }

            (state.syncState as? SyncState.Running)?.let {
                Spacer(Modifier.height(14.dp))
                val statusShape = RoundedCornerShape(OndaRadius.sm)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(statusShape)
                        .background(OndaSurfaceElevated)
                        .hairlineBorder(OndaHairline, statusShape)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OndaSpinner(size = 18.dp, strokeWidth = 2.dp)
                    Column {
                        Text(
                            text = it.fraction
                                ?.let { f -> "${it.step}… ${(f * 100).toInt()}%" }
                                ?: "${it.step}…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = OndaOnSurface,
                        )
                        Text(
                            text = "You can leave this screen; the refresh carries on.",
                            style = MaterialTheme.typography.bodySmall,
                            color = OndaOnSurfaceMuted,
                        )
                    }
                }
            }
            (state.syncState as? SyncState.Done)?.let {
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "Catalogue refreshed at " +
                        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.finishedAt)) +
                        ": ${it.counts.live} channels, ${it.counts.movies} movies, " +
                        "${it.counts.series} series.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = OndaAccent,
                )
            }
            (state.syncState as? SyncState.Failed)?.let {
                Spacer(Modifier.height(14.dp))
                val errorShape = RoundedCornerShape(OndaRadius.sm)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(errorShape)
                        .background(OndaLiveSoft)
                        .hairlineBorder(OndaLive.copy(alpha = 0.36f), errorShape)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = it.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = OndaOnSurface,
                    )
                }
            }
        }

        // Below the buttons rather than with the details above them: those
        // must stay the first focusable elements, for the Up handling there.
        PlaylistsSection(
            playlists = state.playlists,
            openId = playlist.id,
            onOpen = { viewModel.switchPlaylist(it, onSwitchPlaylist) },
        )

        VideoSection(state = state, viewModel = viewModel)
        AudioSection(state = state, viewModel = viewModel)
        GuideClockSection(state = state, viewModel = viewModel)
        LanguageSection(state = state, viewModel = viewModel)
        PhoneConfigSection(phoneConfigInfo)
        MetadataKeysSection(state = state, viewModel = viewModel)
    }
}

/**
 * Every playlist, with a button to switch to each one that is not open.
 *
 * "Open" means the playlist this screen belongs to. The one the app starts on
 * is usually the same, but a phone can choose another without moving the TV.
 */
@Composable
private fun PlaylistsSection(
    playlists: List<Playlist>,
    openId: Long,
    onOpen: (Long) -> Unit,
) {
    OndaSurfaceCard(Modifier.fillMaxWidth()) {
        SectionHeader("Playlists")
        playlists.forEachIndexed { index, playlist ->
            if (index > 0) OndaDivider()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = playlist.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = OndaOnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = kindLabel(playlist) + "  ·  " + redactedSource(playlist),
                        style = MaterialTheme.typography.bodySmall,
                        color = OndaOnSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(16.dp))
                if (playlist.id == openId) {
                    val badgeShape = RoundedCornerShape(OndaRadius.sm)
                    Box(
                        Modifier
                            .clip(badgeShape)
                            .background(OndaAccentSoft)
                            .hairlineBorder(OndaAccentBorder, badgeShape)
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "✓ Open",
                            style = MaterialTheme.typography.titleSmall,
                            color = OndaAccent,
                        )
                    }
                } else {
                    OndaButton(
                        onClick = { onOpen(playlist.id) },
                        variant = OndaButtonVariant.Secondary,
                    ) { Text("Open") }
                }
            }
        }
    }
}

private fun kindLabel(playlist: Playlist): String =
    if (playlist.isXtream) "Xtream Codes" else "M3U"

private fun redactedSource(playlist: Playlist): String =
    if (playlist.isXtream) {
        redactCredentials(playlist.normalizedServerUrl)
    } else {
        summarizeM3uSource(playlist.m3uUrl)
    }

/**
 * Summarizes an M3U playlist URL to `scheme://host[:port]` so secret path
 * tokens and query credentials are never echoed on the TV screen.
 */
internal fun summarizeM3uSource(url: String): String {
    val parsed = url.trim().toHttpUrlOrNull() ?: return redactCredentials(url)
    val host = if (':' in parsed.host) "[${parsed.host}]" else parsed.host
    val defaultPort = HttpUrl.defaultPort(parsed.scheme)
    return if (parsed.port == defaultPort) {
        "${parsed.scheme}://$host"
    } else {
        "${parsed.scheme}://$host:${parsed.port}"
    }
}

/**
 * The catalogue language filter.
 *
 * Choices are the languages the provider actually tagged, each with the number
 * of titles it would leave — a filter that would empty the screen should look
 * like it would before it is switched on. Untagged rows follow the toggle:
 * excluded by default, the strict reading of "only French", but includable
 * for providers whose tagging is sparse.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguageSection(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
) {
    val filter = state.languageFilter
    val untagged = state.languageCounts.firstOrNull { it.language == null }?.n ?: 0

    OndaSurfaceCard(Modifier.fillMaxWidth()) {
        SectionHeader("Language")
        Text(
            text = "Show only content in one language, read from the tags your " +
                "provider puts on channels and titles. Untagged titles follow " +
                "the toggle below.",
            style = MaterialTheme.typography.bodyMedium,
            color = OndaOnSurfaceMuted,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))

        // Wraps rather than scrolls, so every choice is on screen at once. A plain
        // Row clipped at the screen edge: a provider tagging nine languages lost
        // the ninth, and the clipped chip stayed focusable at zero width, so a
        // stray Down press could select a language the viewer could not see,
        // and the whole catalogue then looked empty with no checkmark anywhere.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            LanguageOption(
                label = "All languages",
                selected = filter.preferredLanguage == null,
                onClick = { viewModel.setPreferredLanguage(null) },
            )
            state.languageCounts
                .filter { it.language != null }
                .forEach { row ->
                    val code = row.language!!
                    val name = java.util.Locale.forLanguageTag(code).displayLanguage
                    LanguageOption(
                        label = "$name (${row.n})",
                        selected = filter.preferredLanguage == code,
                        onClick = { viewModel.setPreferredLanguage(code) },
                    )
                }
        }

        if (filter.preferredLanguage != null && untagged > 0) {
            Spacer(Modifier.height(14.dp))
            OndaDivider()
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OndaButton(
                    onClick = { viewModel.setIncludeUntagged(!filter.includeUntagged) },
                    variant = if (filter.includeUntagged) {
                        OndaButtonVariant.Selected
                    } else {
                        OndaButtonVariant.Secondary
                    },
                ) {
                    Text(
                        if (filter.includeUntagged) {
                            "✓ Include untagged ($untagged)"
                        } else {
                            "Include untagged ($untagged)"
                        }
                    )
                }
                Spacer(Modifier.width(14.dp))
                Text(
                    text = "Titles your provider gave no language for.",
                    style = MaterialTheme.typography.bodySmall,
                    color = OndaOnSurfaceMuted,
                )
            }
        }
    }
}

@Composable
private fun LanguageOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    OndaButton(
        onClick = onClick,
        variant = if (selected) OndaButtonVariant.Selected else OndaButtonVariant.Secondary,
    ) {
        Text(if (selected) "✓ $label" else label)
    }
}

/**
 * Video fit: how a stream's pixels map onto the screen.
 *
 * Square pixels is the default because panels routinely squash scope content
 * into a 16:9 frame with a compensating sample aspect ratio — this
 * catalogue's 4K pipeline arrives as 3840x1608 with SAR 0.744 on both live
 * channels and films. Honouring that ratio fills the screen and hides the
 * bars; reading the pixels as square puts the bars back. The other two
 * options cover panels that do the opposite, and filling the screen outright.
 */
@Composable
private fun VideoSection(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
) {
    OndaSurfaceCard(Modifier.fillMaxWidth()) {
        SectionHeader("Video")
        Text(
            text = "How playback fits a stream to the screen. Most streams look " +
                "identical under every option; 4K content that a provider " +
                "squashed into a 16:9 frame shows its black bars only under " +
                "Square pixels.",
            style = MaterialTheme.typography.bodyMedium,
            color = OndaOnSurfaceMuted,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FitOption("Square pixels", "square", state.videoFit, viewModel)
            FitOption("Stream as declared", "stream", state.videoFit, viewModel)
            FitOption("Fill screen", "fill", state.videoFit, viewModel)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Applies from the next playback.",
            style = MaterialTheme.typography.bodySmall,
            color = OndaOnSurfaceMuted,
        )
    }
}

@Composable
private fun FitOption(
    label: String,
    value: String,
    selected: String,
    viewModel: SettingsViewModel,
) {
    val isSelected = selected == value
    OndaButton(
        onClick = { viewModel.setVideoFit(value) },
        variant = if (isSelected) OndaButtonVariant.Selected else OndaButtonVariant.Secondary,
    ) {
        Text(if (isSelected) "✓ $label" else label)
    }
}

/**
 * Audio: dialogue boost.
 *
 * The description says up front that turning it on makes the TV decode the
 * sound itself, because a viewer with a soundbar or receiver would otherwise
 * notice surround passthrough stop and reasonably conclude something broke.
 */
@Composable
private fun AudioSection(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
) {
    OndaSurfaceCard(Modifier.fillMaxWidth()) {
        SectionHeader("Audio")
        Text(
            text = "Dialogue boost makes voices easier to follow against music and " +
                "effects. While it is on, the TV decodes the sound itself instead of " +
                "passing surround audio through to a soundbar or receiver; " +
                "passthrough works again when it is off.",
            style = MaterialTheme.typography.bodyMedium,
            color = OndaOnSurfaceMuted,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DialogueBoostOption("Off", false, state.dialogueBoost, viewModel)
            DialogueBoostOption("On", true, state.dialogueBoost, viewModel)
        }
    }
}

@Composable
private fun DialogueBoostOption(
    label: String,
    value: Boolean,
    selected: Boolean,
    viewModel: SettingsViewModel,
) {
    val isSelected = selected == value
    OndaButton(
        onClick = { viewModel.setDialogueBoost(value) },
        variant = if (isSelected) OndaButtonVariant.Selected else OndaButtonVariant.Secondary,
    ) {
        Text(if (isSelected) "✓ $label" else label)
    }
}

/** Guide clock: whether programme times read as 24-hour or with AM/PM. */
@Composable
private fun GuideClockSection(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
) {
    OndaSurfaceCard(Modifier.fillMaxWidth()) {
        SectionHeader("Guide clock")
        Text(
            text = "How programme times are shown in the guide. 12-hour adds AM/PM.",
            style = MaterialTheme.typography.bodyMedium,
            color = OndaOnSurfaceMuted,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ClockOption("24-hour", true, state.guideClock24Hour, viewModel)
            ClockOption("12-hour", false, state.guideClock24Hour, viewModel)
        }
    }
}

@Composable
private fun ClockOption(
    label: String,
    value: Boolean,
    selected: Boolean,
    viewModel: SettingsViewModel,
) {
    val isSelected = selected == value
    OndaButton(
        onClick = { viewModel.setGuideClock24Hour(value) },
        variant = if (isSelected) OndaButtonVariant.Selected else OndaButtonVariant.Secondary,
    ) {
        Text(if (isSelected) "✓ $label" else label)
    }
}

/**
 * Points a phone at the page that manages the keys and playlists. Directly
 * above the key fields: nothing in it takes focus, so it is on screen only
 * when something focusable near it is.
 */
@Composable
private fun PhoneConfigSection(info: PairingInfo?) {
    if (info == null) return
    PhoneEntrySection(
        info = info,
        title = "Configure with your phone",
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            "The same page holds the TMDB and TheTVDB keys and the playlist editor. " +
                "Changes save immediately, and the page stops when you leave Settings.",
            style = MaterialTheme.typography.bodyMedium,
            color = OndaOnSurfaceMuted,
        )
    }
}

/**
 * Where the viewer puts their own TMDB and TheTVDB keys.
 *
 * The app ships none. Both services issue a key free to anyone who asks, but
 * they licence it to the person who asked — a key committed to a public
 * repository is both a terms violation and a quota everyone shares.
 */
@Composable
private fun MetadataKeysSection(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
) {
    OndaSurfaceCard(Modifier.fillMaxWidth()) {
        SectionHeader("Descriptions and artwork")
        Text(
            text = "Most IPTV providers send little more than a title. With an API " +
                "key, films are described by The Movie Database and series by " +
                "TheTVDB. Both are free for personal use, and the app works " +
                "without them.",
            style = MaterialTheme.typography.bodyMedium,
            color = OndaOnSurfaceMuted,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            TvTextField(
                label = "TMDB API key (films)",
                value = state.tmdbKey,
                onValueChange = viewModel::setTmdbKey,
                placeholder = "themoviedb.org · Settings · API · API Key (v3 auth)",
                isPassword = true,
                modifier = Modifier.weight(1f),
            )
            TvTextField(
                label = "TheTVDB API key (series)",
                value = state.tvdbKey,
                onValueChange = viewModel::setTvdbKey,
                placeholder = "thetvdb.com · Dashboard · API Keys",
                isPassword = true,
                imeAction = ImeAction.Done,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OndaButton(
                onClick = viewModel::saveKeys,
                variant = OndaButtonVariant.Primary,
            ) { Text("Save keys") }
            if (state.keysSaved) {
                Spacer(Modifier.width(14.dp))
                Text(
                    text = "Saved. Descriptions are fetched as titles are opened.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = OndaAccent,
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = OndaOnSurfaceMuted,
            modifier = Modifier.width(176.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = OndaOnSurfaceSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * A URL with any credential query values or userinfo masked, for display.
 *
 * Delegates to the shared data-layer helper so TV and phone pages mask
 * consistently.
 */
internal fun redactCredentials(url: String): String = redactUrlCredentials(url)
