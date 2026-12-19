package com.ondatv.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ondatv.data.model.Playlist
import com.ondatv.data.model.PlaylistKind
import com.ondatv.data.remote.pairing.PairingInfo
import com.ondatv.data.remote.pairing.PairingServer
import com.ondatv.data.remote.pairing.PairingSubmission
import com.ondatv.data.repo.MetadataRepository
import com.ondatv.data.repo.PlaylistRepository
import com.ondatv.data.repo.SyncManager
import com.ondatv.data.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class OnboardingUiState(
    val kind: PlaylistKind = PlaylistKind.XTREAM,
    val name: String = "",
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val m3uUrl: String = "",
    val epgUrl: String = "",
    /** Comma-separated while typing; split and checked on submit. */
    val backupUrls: String = "",
    val tmdbKey: String = "",
    val tvdbKey: String = "",
    val isSubmitting: Boolean = false,
    val error: String? = null,
    /** Set once the playlist is stored and its first sync has finished. */
    val createdPlaylistId: Long? = null,
    /** Progress line from the initial sync. */
    val syncStep: String? = null,
    /** The fields were filled in from a phone and not yet submitted. */
    val receivedFromPhone: Boolean = false,
)

class OnboardingViewModel(
    private val playlists: PlaylistRepository,
    private val sync: SyncManager,
    private val settings: SettingsStore,
    private val metadata: MetadataRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(OnboardingUiState())
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    private val pairing = PairingServer()

    /** Where a phone can enter the details, or null when that is not possible. */
    val pairingInfo: StateFlow<PairingInfo?> = pairing.info

    init {
        viewModelScope.launch {
            pairing.submission.filterNotNull().collect(::fillFromPhone)
        }
    }

    /**
     * Starts phone entry; called when the screen appears. It runs until this
     * ViewModel is cleared, which is when the screen leaves the back stack.
     */
    fun startPairing() {
        viewModelScope.launch(Dispatchers.IO) { pairing.start() }
    }

    override fun onCleared() {
        pairing.stop()
    }

    /**
     * Replaces the whole form, blanks included, so that a leftover value such
     * as another provider's backup server is not combined with the new login.
     * The metadata API keys are the exception: a blank key from the phone does
     * not wipe one already typed on the TV. Never submits: the user checks the
     * details and presses Connect.
     */
    private fun fillFromPhone(submission: PairingSubmission) = _state.update {
        it.copy(
            kind = submission.kind,
            name = submission.name,
            serverUrl = submission.serverUrl,
            username = submission.username,
            password = submission.password,
            m3uUrl = submission.m3uUrl,
            epgUrl = submission.epgUrl,
            backupUrls = submission.backupUrls,
            tmdbKey = submission.tmdbKey.ifBlank { it.tmdbKey },
            tvdbKey = submission.tvdbKey.ifBlank { it.tvdbKey },
            error = null,
            receivedFromPhone = true,
        )
    }

    fun setKind(kind: PlaylistKind) = _state.update { it.copy(kind = kind, error = null) }
    fun setName(value: String) = _state.update { it.copy(name = value, error = null) }
    fun setServerUrl(value: String) = _state.update { it.copy(serverUrl = value, error = null) }
    fun setUsername(value: String) = _state.update { it.copy(username = value, error = null) }
    fun setPassword(value: String) = _state.update { it.copy(password = value, error = null) }
    fun setM3uUrl(value: String) = _state.update { it.copy(m3uUrl = value, error = null) }
    fun setEpgUrl(value: String) = _state.update { it.copy(epgUrl = value, error = null) }
    fun setBackupUrls(value: String) = _state.update { it.copy(backupUrls = value, error = null) }
    fun setTmdbKey(value: String) = _state.update { it.copy(tmdbKey = value, error = null) }
    fun setTvdbKey(value: String) = _state.update { it.copy(tvdbKey = value, error = null) }

    /**
     * Validates, stores, and runs the first sync.
     *
     * The first sync is part of onboarding rather than deferred: landing on an
     * empty home screen and waiting for a background job to populate it is the
     * single worst first run an IPTV app can have, and on a large provider the
     * import takes long enough that the user needs to see it happening.
     */
    fun submit() {
        if (_state.value.isSubmitting) return

        // Checked before anything is stored, so a typo in a backup address is
        // reported on this form instead of being saved and failing later.
        val backups = parseBackupUrls(_state.value.backupUrls)
        if (backups.any { !isHttpUrl(it) }) {
            _state.update { it.copy(error = BACKUP_URL_ERROR) }
            return
        }

        _state.update {
            it.copy(
                isSubmitting = true,
                error = null,
                syncStep = "Checking credentials",
                receivedFromPhone = false,
            )
        }

        viewModelScope.launch {
            val current = _state.value
            val draft = Playlist(
                name = current.name.ifBlank {
                    // A sensible default so the user is not forced to type a
                    // name on a D-pad keyboard just to get going.
                    if (current.kind == PlaylistKind.XTREAM) "My provider" else "My playlist"
                },
                kind = current.kind,
                serverUrl = current.serverUrl,
                username = current.username,
                password = current.password,
                m3uUrl = current.m3uUrl,
                epgUrl = current.epgUrl,
                backupUrls = backups,
            )

            try {
                val stored = playlists.create(draft)
                storeKeys(tmdb = current.tmdbKey, tvdb = current.tvdbKey)
                _state.update { it.copy(syncStep = "Loading catalogue") }
                sync.sync(stored)
                _state.update {
                    it.copy(isSubmitting = false, createdPlaylistId = stored.id, syncStep = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isSubmitting = false,
                        syncStep = null,
                        error = e.message ?: "Something went wrong. Check the details and try again.",
                    )
                }
            }
        }
    }

    /**
     * Saves any non-blank metadata key that changed, dropping cached results
     * from that service. Blank fields leave any stored key alone, as
     * onboarding has no clear control.
     */
    private suspend fun storeKeys(tmdb: String, tvdb: String) {
        val nextTmdb = tmdb.trim()
        val nextTvdb = tvdb.trim()
        if (nextTmdb.isEmpty() && nextTvdb.isEmpty()) return
        val previous = settings.current()
        if (nextTmdb.isNotEmpty() && previous.tmdb != nextTmdb) {
            settings.setTmdbKey(nextTmdb)
            metadata.clearSource(MetadataRepository.SOURCE_TMDB)
        }
        if (nextTvdb.isNotEmpty() && previous.tvdb != nextTvdb) {
            settings.setTvdbKey(nextTvdb)
            metadata.clearSource(MetadataRepository.SOURCE_TVDB)
        }
    }

    companion object {
        const val BACKUP_URL_ERROR = "Backup servers must start with http:// or https://"

        /**
         * Splits the comma-separated backup field into trimmed, non-blank
         * addresses in the order typed. Lives here rather than in the screen so
         * the phone entry flow can reuse it unchanged.
         */
        fun parseBackupUrls(raw: String): List<String> =
            raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        private fun isHttpUrl(url: String): Boolean =
            url.startsWith("http://") || url.startsWith("https://")
    }
}
