package com.ondatv.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ondatv.data.model.Playlist
import com.ondatv.data.model.PlaylistKind
import com.ondatv.data.remote.pairing.PairingInfo
import com.ondatv.data.remote.pairing.PairingServer
import com.ondatv.data.remote.pairing.PairingSubmission
import com.ondatv.data.remote.redactErrorText
import com.ondatv.data.repo.MetadataRepository
import com.ondatv.data.repo.PlaylistRepository
import com.ondatv.data.repo.SyncManager
import com.ondatv.data.repo.SyncState
import com.ondatv.data.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

    private val pairingLock = Any()
    private var pairingDesired = false
    private var pairingClosed = false

    /**
     * Starts phone entry while Onboarding is in the foreground. Safe to call
     * repeatedly and off the main thread.
     */
    fun startPairing() {
        synchronized(pairingLock) {
            if (pairingClosed) return
            pairingDesired = true
        }
        viewModelScope.launch(Dispatchers.IO) {
            val shouldStart = synchronized(pairingLock) {
                pairingDesired && !pairingClosed
            }
            if (!shouldStart) return@launch
            pairing.start()
            val shouldStop = synchronized(pairingLock) {
                !pairingDesired || pairingClosed
            }
            if (shouldStop) pairing.stop()
        }
    }

    /**
     * Stops phone entry when Onboarding leaves the foreground, invalidating the
     * pairing code. Safe to call repeatedly.
     */
    fun stopPairing() {
        synchronized(pairingLock) { pairingDesired = false }
        viewModelScope.launch(Dispatchers.IO) {
            val shouldStop = synchronized(pairingLock) {
                !pairingDesired || pairingClosed
            }
            if (shouldStop) pairing.stop()
        }
    }

    override fun onCleared() {
        synchronized(pairingLock) {
            pairingDesired = false
            pairingClosed = true
        }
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

            var stored: Playlist? = null
            try {
                val created = playlists.create(draft)
                stored = created
                _state.update { it.copy(syncStep = "Loading catalogue") }
                when (val result = sync.sync(created)) {
                    is SyncState.Failed -> {
                        withContext(NonCancellable) {
                            runCatching { playlists.delete(created.id) }
                        }
                        _state.update {
                            it.copy(
                                isSubmitting = false,
                                syncStep = null,
                                error = redactErrorText(result.message),
                            )
                        }
                    }
                    else -> {
                        storeKeys(tmdb = current.tmdbKey, tvdb = current.tvdbKey)
                        _state.update {
                            it.copy(
                                isSubmitting = false,
                                createdPlaylistId = created.id,
                                syncStep = null,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                stored?.let { created ->
                    withContext(NonCancellable) {
                        runCatching { playlists.delete(created.id) }
                    }
                }
                throw e
            } catch (e: Exception) {
                stored?.let { created ->
                    withContext(NonCancellable) {
                        runCatching { playlists.delete(created.id) }
                    }
                }
                _state.update {
                    it.copy(
                        isSubmitting = false,
                        syncStep = null,
                        error = e.message?.let(::redactErrorText)
                            ?: "Something went wrong. Check the details and try again.",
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
