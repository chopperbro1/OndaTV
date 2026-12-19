package com.ondatv.ui.player

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.annotation.OptIn
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.ondatv.data.model.ContentKind
import com.ondatv.data.remote.CATALOG_USER_AGENT
import com.ondatv.data.remote.Http
import com.ondatv.data.remote.redactErrorText
import com.ondatv.data.repo.CatalogRepository
import com.ondatv.data.repo.PlaybackKeys
import com.ondatv.data.settings.DialogueBoostFlag
import com.ondatv.data.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Scrubber position and duration for VOD playback.
 *
 * Kept separate from [PlayerUiState] so 1-second position ticks recompose only
 * the visible VOD scrubber instead of the entire player screen and PlayerView.
 */
data class PlaybackProgress(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
)

data class PlayerUiState(
    val request: PlaybackRequest? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = true,
    val error: String? = null,
    val controlsVisible: Boolean = true,
    /** How the stream's pixels map onto the screen; see [VideoFitMode]. */
    val videoFit: VideoFitMode = VideoFit.parse("square"),
    /** The decoded video's pixel size, 0 until the first frame is measured. */
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    /**
     * Set while a dropped stream is being picked back up.
     *
     * A stream that dies and never comes back is the single most common
     * complaint about IPTV players: the picture goes black, nothing is said,
     * and the only way out is to back out and start the title again. So a
     * failure that looks transient does not go straight to [error] — it
     * reconnects on a backoff and says so, and only gives up after
     * [PlayerViewModel.MAX_RECONNECT_ATTEMPTS] tries.
     */
    val isReconnecting: Boolean = false,
    /** 1-based attempt number, for the "attempt 2 of 6" line. */
    val reconnectAttempt: Int = 0,
    val isFavorite: Boolean = false,
    /**
     * The key this session's favourite is stored under; see [favoriteKeyFor].
     *
     * Null until it is resolved, or for good if it cannot be, and the controls
     * offer no favourite button while it is.
     */
    val favoriteKey: String? = null,
) {
    /** True when there is nothing to show but a spinner. */
    val isStalled: Boolean get() = isBuffering || isReconnecting

    /** True while active playback or recovery should prevent the screen from sleeping. */
    val keepAwake: Boolean get() = isPlaying || isBuffering || isReconnecting
}

/**
 * The key a favourite is stored under for what is playing as [mediaKey], or
 * null when there is none.
 *
 * A channel or movie is favourited under its own media key. An episode is not:
 * what gets favourited is its series, and no Favorites query looks up an
 * `episode:` key, so storing one would orphan it. [seriesIdForEpisode] is the
 * episode's series, and is ignored for every other kind.
 */
internal fun favoriteKeyFor(mediaKey: String, seriesIdForEpisode: Int?): String? {
    // Limited, because the last part is the provider's own id and may itself
    // contain a colon.
    val parts = mediaKey.split(":", limit = 3)
    if (parts.size != 3 || parts[2].isEmpty()) return null
    val playlistId = parts[1].toLongOrNull() ?: return null
    return when (parts[0]) {
        "live", "movie", "series" -> mediaKey
        "episode" -> seriesIdForEpisode?.let { PlaybackKeys.series(playlistId, it) }
        else -> null
    }
}

/**
 * Owns the ExoPlayer instance for one playback session.
 *
 * The player lives in the ViewModel rather than the composable so it survives
 * recomposition and configuration changes without tearing down the decoder —
 * on a TV box, re-initialising a hardware decoder mid-stream shows as a
 * multi-second black screen.
 */
@OptIn(UnstableApi::class)
class PlayerViewModel(
    private val catalog: CatalogRepository,
    private val settings: SettingsStore,
    private val appScope: CoroutineScope,
) : ViewModel() {

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val _progress = MutableStateFlow(PlaybackProgress())
    val progress: StateFlow<PlaybackProgress> = _progress.asStateFlow()

    /**
     * The player, as Compose state.
     *
     * This has to be observable, and a plain field is not. The screen hands
     * the player to its `PlayerView` from an `AndroidView` update block, and
     * that block only re-runs when something it *reads* changes. [start] is
     * called from a `LaunchedEffect`, which runs after the first composition
     * — so at the moment the update block first ran, a plain field was still
     * null, and nothing ever told Compose to look again.
     *
     * The symptom was not an obvious one: `PlayerView` never received the
     * player, so no real surface reached the renderer, Media3 fell back to a
     * `PlaceholderSurface`, and the video decoder happily decoded every
     * frame into nowhere. Audio played, the picture stayed black, and
     * nothing anywhere reported an error.
     */
    var player: ExoPlayer? by mutableStateOf(null)
        private set

    /** The pending reconnect, so it can be cancelled on retry or teardown. */
    private var reconnectJob: Job? = null

    /** The running position poll, so a second `start` cannot stack another. */
    private var positionJob: Job? = null

    /**
     * The last position known to have been reached while the stream was
     * healthy.
     *
     * Kept beside [PlaybackProgress.positionMs] rather than read from the player
     * at the moment of failure: an error resets ExoPlayer's own position to
     * zero, so a resume point captured after that silently restarts a film
     * from its beginning. Updated only by healthy polls, so a stall freezes
     * it at the last good value.
     */
    private var lastGoodPositionMs = 0L

    /**
     * The failure that started the current run of reconnects, so that when
     * they run out the viewer is told what actually went wrong. Cleared once
     * the stream plays again.
     */
    private var lastError: PlaybackException? = null

    /** Last positive duration observed from the player, for progress snapshots. */
    private var lastKnownDurationMs = 0L

    /** True between ON_STOP and ON_START; suppresses background reconnects and polling. */
    private var isBackgrounded = false

    /**
     * True when a transient failure or active reconnect was interrupted while
     * backgrounded and should resume once the player returns to the foreground.
     */
    private var pendingReconnectOnForeground = false

    private val listener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            // Square-pixel mode needs the raw geometry to letterbox against.
            _state.update {
                it.copy(videoWidth = videoSize.width, videoHeight = videoSize.height)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                // Frames are flowing again. Clear the reconnect counter so a
                // stream that drops once an hour all evening keeps getting the
                // full six attempts each time, instead of exhausting them over
                // the course of the night and then dying for good.
                reconnectJob?.cancel()
                reconnectJob = null
                pendingReconnectOnForeground = false
                lastError = null
                _state.update {
                    it.copy(isReconnecting = false, reconnectAttempt = 0, error = null)
                }
            }
            val duration = player?.duration?.takeIf { d -> d > 0 }
            if (duration != null) {
                lastKnownDurationMs = duration
                val current = _state.value
                if (current.request?.isLive != true && current.controlsVisible && !isBackgrounded) {
                    _progress.update { it.copy(durationMs = duration) }
                }
            }
            _state.update {
                it.copy(isBuffering = playbackState == Player.STATE_BUFFERING)
            }
            if (playbackState == Player.STATE_ENDED) {
                val request = _state.value.request
                if (request?.isLive == true) {
                    // A live channel has no end. Reaching it means the provider
                    // closed the connection, which is a drop like any other, so
                    // it is reconnected rather than treated as "finished".
                    scheduleReconnect()
                } else if (request != null) {
                    // Finished: drop the progress row so the title leaves Continue
                    // Watching rather than sitting at 99%.
                    viewModelScope.launch { catalog.clearProgress(request.mediaKey) }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val request = _state.value.request
            lastError = error
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                request?.isLive == true
            ) {
                if (!isBackgrounded) {
                    val exo = player
                    if (exo != null) {
                        reconnectJob?.cancel()
                        reconnectJob = null
                        pendingReconnectOnForeground = false
                        _state.update {
                            it.copy(
                                error = null,
                                isBuffering = true,
                                isReconnecting = false,
                            )
                        }
                        exo.seekToDefaultPosition()
                        exo.prepare()
                        exo.playWhenReady = true
                        return
                    }
                }
                scheduleReconnect()
                return
            }
            // A stream the server says is gone (404, 410…) will not come back
            // in the next 45 seconds of backoff: say so now. A 403 is still
            // retried — it is usually the account's connection limit.
            if (isTransient(error) && !isPermanentHttpStatus(httpStatusOf(error))) {
                scheduleReconnect()
            } else {
                reconnectJob?.cancel()
                reconnectJob = null
                pendingReconnectOnForeground = false
                _state.update {
                    it.copy(
                        error = describe(error),
                        isBuffering = false,
                        isReconnecting = false,
                    )
                }
            }
        }
    }

    /**
     * Whether a failure is worth retrying rather than reporting.
     *
     * Network faults, timeouts and dropped connections are the normal weather
     * of IPTV and almost always clear on their own. A rejected HTTP status is
     * included because the usual cause is the account's connection limit, which
     * frees up as soon as the other device stops.
     *
     * Decoder and container failures are *not* retried: the box cannot play
     * this format, and it will not be able to in four seconds either, so
     * retrying would only hide the real answer behind a spinner.
     */
    private fun isTransient(error: PlaybackException): Boolean = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_TIMEOUT,
        PlaybackException.ERROR_CODE_UNSPECIFIED,
        -> true
        else -> false
    }

    /**
     * Re-prepares the stream after a backoff, keeping the viewer's place.
     *
     * The delay climbs 1, 2, 4, 8, 15, 15 s. Backing off matters as much as
     * retrying: hammering a provider that has just hit its connection limit is
     * how an account gets itself blocked.
     */
    private fun scheduleReconnect() {
        if (isBackgrounded) {
            pendingReconnectOnForeground = true
            reconnectJob?.cancel()
            reconnectJob = null
            return
        }
        if (reconnectJob?.isActive == true) return
        val attempt = _state.value.reconnectAttempt + 1
        if (attempt > MAX_RECONNECT_ATTEMPTS) {
            _state.update {
                it.copy(
                    isReconnecting = false,
                    isBuffering = false,
                    error = "Lost the connection to this stream and could not " +
                        "get it back after $MAX_RECONNECT_ATTEMPTS tries." +
                        lastError?.let { e -> " " + describe(e) }.orEmpty(),
                )
            }
            return
        }

        // Resume where it stopped, not where the title began. The position is
        // the last one a healthy poll saw, not the player's own — an error has
        // already reset that to zero by the time this runs, which is the same
        // trap `retry()` avoids. Live goes to the live edge instead, which is
        // what preparing an unseekable window does anyway.
        val resumeAt = lastGoodPositionMs
        _state.update {
            it.copy(
                isReconnecting = true,
                reconnectAttempt = attempt,
                error = null,
                controlsVisible = true,
            )
        }

        reconnectJob = viewModelScope.launch {
            delay(RECONNECT_BACKOFF_MS[(attempt - 1).coerceAtMost(RECONNECT_BACKOFF_MS.lastIndex)])
            if (isBackgrounded) {
                pendingReconnectOnForeground = true
                return@launch
            }
            val exo = player ?: return@launch
            val request = _state.value.request ?: return@launch
            openWithResume(exo, request.url, request.isLive, resumeAt)
            exo.prepare()
            exo.playWhenReady = true
        }
    }

    /**
     * Points [exo] at [url], resuming a VOD title at [startPositionMs].
     *
     * The `setMediaItem(item, startPositionMs)` overload is honoured at
     * prepare time, so the position rides through `prepare` declaratively
     * rather than racing a `seekTo` against the reset that `setMediaItem`
     * performs. Live ignores the position: preparing an unseekable window
     * lands on the live edge anyway, which is where a dropped channel belongs.
     */
    private fun openWithResume(
        exo: ExoPlayer,
        url: String,
        isLive: Boolean,
        startPositionMs: Long,
    ) {
        val item = MediaItem.fromUri(url)
        if (!isLive && startPositionMs > 0) {
            exo.setMediaItem(item, startPositionMs)
        } else {
            exo.setMediaItem(item)
        }
    }

    suspend fun start(context: Context, request: PlaybackRequest) {
        if (_state.value.request?.url == request.url && player != null) return
        release()

        val fit = VideoFit.parse(settings.currentVideoAspect())
        _state.value = PlayerUiState(request = request, isBuffering = true, videoFit = fit)
        // A new title resumes from where it was asked to start, whatever the
        // last one reached. Not from zero: a stream that drops before the
        // first poll — a connection-limit refusal on open is the usual case —
        // would otherwise be reconnected at the beginning, and the next save
        // would overwrite the viewer's resume point with that.
        lastGoodPositionMs = if (request.isLive) 0L else request.startPositionMs.coerceAtLeast(0L)
        lastKnownDurationMs = 0L
        _progress.value = PlaybackProgress(positionMs = lastGoodPositionMs, durationMs = 0L)
        loadFavorite(request)

        // Read before the player exists, so its first buffer already follows
        // the setting; changes after that reach the processor directly.
        DialogueBoostFlag.enabled.set(settings.currentDialogueBoost())
        val appContext = context.applicationContext
        val exo = ExoPlayer.Builder(appContext, dialogueBoostRenderers(appContext))
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory()))
            .setLoadControl(loadControl(request.isLive))
            // Request media audio focus so playback ducks for system sounds and
            // pauses when another app takes focus (Google TV requirement), and
            // pause if headphones or Bluetooth audio disconnect.
            .setHandleAudioBecomingNoisy(true)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .build()
            .apply {
                addListener(listener)
                setMediaItem(MediaItem.fromUri(request.url))
                if (!request.isLive && request.startPositionMs > 0) {
                    seekTo(request.startPositionMs)
                }
                prepare()
                playWhenReady = !isBackgrounded
            }

        player = exo
        if (!request.isLive && !isBackgrounded) {
            trackPosition()
        }
    }

    /**
     * The default renderers, with [DialogueBoostProcessor] in the audio sink.
     *
     * The processor is always in the chain and switches itself on and off, so
     * the setting can change mid-playback without rebuilding the player — a
     * rebuild would re-initialise the video decoder, which on a TV box is a
     * multi-second black screen.
     *
     * The sink itself is built in one of two modes, chosen from
     * `DialogueBoostFlag.enabled` when the player is built:
     *
     * - **Boost on:** `DefaultAudioSink.Builder()` with no Context. Such a sink
     *   keeps the static, PCM-only default capabilities and never starts an
     *   audio-capabilities receiver, so it reports AC-3, E-AC-3 and DTS as
     *   unsupported. The renderer then decodes those formats on the box, and
     *   the PCM passes through [DialogueBoostProcessor]. A Context-built sink
     *   cannot be made to do this: it reads the HDMI sink's capabilities and
     *   its receiver overwrites any capabilities set on the builder.
     * - **Boost off:** `DefaultAudioSink.Builder(context)`, the device's real
     *   capabilities, so passthrough to a soundbar or receiver works as normal.
     *
     * Because the choice is made here, a changed setting decides decode versus
     * passthrough from the next playback; within the current one only the
     * processor's on/off follows it.
     */
    private fun dialogueBoostRenderers(context: Context): RenderersFactory {
        val appContext = context.applicationContext
        return object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                val builder = if (DialogueBoostFlag.enabled.get()) {
                    DefaultAudioSink.Builder()
                } else {
                    DefaultAudioSink.Builder(appContext)
                }
                return builder
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(DialogueBoostProcessor()))
                    .build()
            }
        }.setEnableDecoderFallback(true)
    }

    /**
     * Resolves what favouriting [request] would store, and whether it already
     * is one.
     *
     * Launched rather than awaited, so the database never holds up the picture.
     */
    private fun loadFavorite(request: PlaybackRequest) {
        viewModelScope.launch {
            // Only an episode needs looking up; every other key is its own answer.
            val seriesId = if (request.mediaKey.startsWith("episode:")) {
                val episodeId = request.mediaKey.split(":", limit = 3).getOrNull(2)
                episodeId?.let { catalog.episode(request.playlistId, it)?.seriesId }
            } else {
                null
            }
            val key = favoriteKeyFor(request.mediaKey, seriesId) ?: return@launch
            val favorite = catalog.isFavorite(key)
            _state.update {
                // Another title may have started meanwhile; its state is not
                // this one's to write.
                if (it.request == request) {
                    it.copy(favoriteKey = key, isFavorite = favorite)
                } else {
                    it
                }
            }
        }
    }

    /**
     * Buffering policy.
     *
     * Live IPTV is served by hosts with wildly variable throughput, so the
     * live buffer is deliberately deep — a short buffer is the usual cause of
     * the stutter-every-few-seconds complaint on cheap providers. On-demand
     * uses Media3's defaults, which are already tuned for seeking.
     */
    private fun loadControl(isLive: Boolean): DefaultLoadControl =
        if (isLive) {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ 15_000,
                    /* maxBufferMs = */ 60_000,
                    /* bufferForPlaybackMs = */ 2_500,
                    /* bufferForPlaybackAfterRebufferMs = */ 5_000,
                )
                .build()
        } else {
            DefaultLoadControl.Builder().build()
        }

    /**
     * The HTTP stack playback uses.
     *
     * Shares the app's OkHttp client so it inherits the same redirect and
     * timeout behaviour, and sends the same player User-Agent the catalogue
     * uses — a number of providers serve a placeholder clip, or refuse
     * outright, to a UA they do not recognise.
     *
     * Cross-protocol redirects are allowed because IPTV hosts routinely
     * bounce an `http://` stream request to an `https://` CDN, and Media3
     * blocks that by default.
     */
    private fun dataSourceFactory(): DataSource.Factory =
        OkHttpDataSource.Factory(Http.media)
            .setUserAgent(CATALOG_USER_AGENT)

    /** Polls position for the scrubber and persists progress periodically. */
    private fun trackPosition() {
        // `start` can run twice for one ViewModel — navigating away and back
        // into playback does it — and two loops would double-poll the scrubber
        // and double-write progress. One loop at a time.
        positionJob?.cancel()
        if (_state.value.request?.isLive == true || isBackgrounded) return
        positionJob = viewModelScope.launch {
            var sinceLastSave = 0L
            while (isActive) {
                val exo = player ?: break
                if (!isBackgrounded) {
                    // While the stream is down, the player's own position is
                    // meaningless — an error zeroes it, and polling that over the
                    // state would both snap the scrubber back to the start and
                    // leave `retry()` nothing to resume from. So during a stall
                    // nothing is polled, recorded or saved: the last good values
                    // stay on screen exactly where the picture stopped.
                    val current = _state.value
                    val stalled = current.isReconnecting || current.error != null
                    if (!stalled && current.request?.isLive != true) {
                        val position = exo.currentPosition
                        val duration = exo.duration.takeIf { it > 0 } ?: lastKnownDurationMs
                        if (position > 0) lastGoodPositionMs = position
                        if (duration > 0) lastKnownDurationMs = duration
                        if (current.controlsVisible) {
                            _progress.value = PlaybackProgress(position, duration)
                        }

                        sinceLastSave += POSITION_POLL_MS
                        // Written every 10 s rather than every tick: a write per second
                        // is pointless disk churn, and 10 s is a tolerable amount of
                        // progress to lose if the box is unplugged.
                        if (sinceLastSave >= PROGRESS_SAVE_MS) {
                            sinceLastSave = 0
                            persistProgress(snapshotProgress())
                        }
                    }
                }
                delay(POSITION_POLL_MS)
            }
        }
    }

    private fun emitCurrentProgress() {
        val exo = player ?: return
        val current = _state.value
        if (current.request?.isLive == true || isBackgrounded) return
        val stalled = current.isReconnecting || current.error != null
        val duration = exo.duration.takeIf { it > 0 } ?: lastKnownDurationMs
        val position = if (!stalled && exo.currentPosition > 0) {
            exo.currentPosition
        } else {
            lastGoodPositionMs
        }
        if (duration > 0) lastKnownDurationMs = duration
        _progress.value = PlaybackProgress(position, duration)
    }

    private class ProgressSnapshot(
        val request: PlaybackRequest,
        val positionMs: Long,
        val durationMs: Long,
    )

    private fun snapshotProgress(): ProgressSnapshot? {
        val current = _state.value
        val request = current.request ?: return null
        if (request.kind == ContentKind.LIVE) return null
        val exo = player ?: return null
        val duration = exo.duration.takeIf { it > 0 }
            ?: lastKnownDurationMs.takeIf { it > 0 }
            ?: return null
        val stalled = current.isReconnecting || current.error != null
        val position = if (!stalled && exo.currentPosition > 0) {
            exo.currentPosition
        } else {
            lastGoodPositionMs
        }
        if (position <= 0L) return null
        return ProgressSnapshot(request, position, duration)
    }

    private fun persistProgress(snapshot: ProgressSnapshot?) {
        if (snapshot == null) return
        appScope.launch {
            runCatching {
                catalog.saveProgress(
                    mediaKey = snapshot.request.mediaKey,
                    playlistId = snapshot.request.playlistId,
                    positionMs = snapshot.positionMs,
                    durationMs = snapshot.durationMs,
                    title = snapshot.request.title,
                    posterUrl = snapshot.request.posterUrl,
                    kind = snapshot.request.kind,
                )
            }
        }
    }

    /**
     * Pauses playback and saves progress when the activity enters the
     * background or a PiP window is dismissed (`Lifecycle.Event.ON_STOP`).
     */
    fun pauseForBackground() {
        val hadPendingJob = reconnectJob?.isActive == true
        val wasReconnecting = hadPendingJob || _state.value.isReconnecting
        isBackgrounded = true
        if (wasReconnecting) {
            pendingReconnectOnForeground = true
        }
        reconnectJob?.cancel()
        reconnectJob = null
        positionJob?.cancel()
        positionJob = null
        if (wasReconnecting) {
            _state.update {
                it.copy(
                    isReconnecting = false,
                    reconnectAttempt = if (hadPendingJob) (it.reconnectAttempt - 1).coerceAtLeast(0) else it.reconnectAttempt,
                )
            }
        }
        val snapshot = snapshotProgress()
        player?.pause()
        persistProgress(snapshot)
    }

    /**
     * Resumes position polling and any deferred reconnect when returning to the
     * foreground (`Lifecycle.Event.ON_START`).
     */
    fun onForeground() {
        val wasBackgrounded = isBackgrounded
        isBackgrounded = false
        if (!wasBackgrounded) return
        if (player == null) return
        if (_state.value.request?.isLive != true) {
            trackPosition()
            if (_state.value.controlsVisible) emitCurrentProgress()
        }
        if (pendingReconnectOnForeground) {
            pendingReconnectOnForeground = false
            scheduleReconnect()
        }
    }

    fun play() {
        if (_state.value.isReconnecting || isBackgrounded) return
        val exo = player ?: return
        if (exo.playbackState == Player.STATE_ENDED && _state.value.request?.isLive != true) {
            // Played to the end: Play starts it again, rather than doing
            // nothing at the last frame.
            exo.seekTo(0)
            lastGoodPositionMs = 0L
        }
        if (exo.playbackState == Player.STATE_IDLE) {
            if (_state.value.request?.isLive == true) {
                exo.seekToDefaultPosition()
            }
            exo.prepare()
        }
        exo.play()
    }

    fun pause() {
        if (_state.value.isReconnecting) return
        player?.pause()
    }

    fun togglePlayPause() {
        // A stream being reconnected is neither playing nor paused; toggling
        // it would fight the reconnect's own prepare and playWhenReady.
        if (_state.value.isReconnecting) return
        val exo = player ?: return
        if (exo.isPlaying) pause() else play()
    }

    /** Seeks by [deltaMs], clamped so a long press cannot run off the end. */
    fun seekBy(deltaMs: Long) {
        val exo = player ?: return
        val current = _state.value
        if (current.request?.isLive == true) return
        // Reconnecting or failed: the player's own position is meaningless
        // (an error has reset it to zero), and a seek would move the resume
        // point the reconnect is about to use.
        if (current.isReconnecting || current.error != null) return
        val duration = exo.duration
        val target = (exo.currentPosition + deltaMs).coerceAtLeast(0)
        val clamped = if (duration > 0) target.coerceAtMost(duration) else target
        exo.seekTo(clamped)
        lastGoodPositionMs = clamped
        val knownDuration = duration.takeIf { it > 0 } ?: lastKnownDurationMs
        if (_state.value.controlsVisible) {
            _progress.value = PlaybackProgress(clamped, knownDuration)
        }
    }

    /** Adds what is playing to Favorites, or takes it out; an episode means its series. */
    fun toggleFavorite() {
        val current = _state.value
        val request = current.request ?: return
        val key = current.favoriteKey ?: return
        viewModelScope.launch {
            val now = catalog.toggleFavorite(key, request.playlistId)
            _state.update { if (it.request == request) it.copy(isFavorite = now) else it }
        }
    }

    fun setControlsVisible(visible: Boolean) {
        _state.update { it.copy(controlsVisible = visible) }
        if (visible && _state.value.request?.isLive != true) {
            emitCurrentProgress()
        }
    }

    /** Retries now, at the viewer's request, and restores their six attempts. */
    fun retry() {
        val request = _state.value.request ?: return
        val exo = player ?: return
        reconnectJob?.cancel()
        reconnectJob = null
        if (isBackgrounded) {
            pendingReconnectOnForeground = true
            _state.update { it.copy(error = null, isReconnecting = false, reconnectAttempt = 0) }
            return
        }
        pendingReconnectOnForeground = false
        _state.update {
            it.copy(
                error = null,
                isBuffering = true,
                isReconnecting = false,
                reconnectAttempt = 0,
            )
        }
        openWithResume(exo, request.url, request.isLive, lastGoodPositionMs)
        exo.prepare()
        exo.playWhenReady = true
    }

    /** Synchronously snapshots progress, tears the player down, and persists on [appScope]. */
    fun stop() {
        val snapshot = snapshotProgress()
        release()
        persistProgress(snapshot)
    }

    private fun release() {
        // Before the player goes, or the reconnect wakes up holding a released
        // ExoPlayer and prepares it from another screen.
        reconnectJob?.cancel()
        reconnectJob = null
        positionJob?.cancel()
        positionJob = null
        pendingReconnectOnForeground = false
        player?.let {
            it.removeListener(listener)
            it.release()
        }
        player = null
    }

    override fun onCleared() {
        super.onCleared()
        stop()
    }

    /**
     * Turns a Media3 failure into something a viewer can act on.
     *
     * The raw messages are decoder and source class names, which tell an
     * end user nothing. The distinctions that matter in IPTV are: the provider
     * refused us, the stream is gone, or the box cannot decode it.
     */
    private fun describe(error: PlaybackException): String =
        describePlaybackError(error.errorCode, error.localizedMessage, httpStatusOf(error))

    companion object {
        private const val POSITION_POLL_MS = 1_000L
        private const val PROGRESS_SAVE_MS = 10_000L

        /** How many times a dropped stream is picked back up before giving up. */
        const val MAX_RECONNECT_ATTEMPTS = 6

        /** Backoff per attempt; the last value repeats if it runs out. */
        private val RECONNECT_BACKOFF_MS =
            longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 15_000)
    }
}

/**
 * Turns a Media3 error code and message into a viewer-friendly string, with
 * any embedded URL credentials redacted from fallback messages.
 */
internal fun describePlaybackError(
    errorCode: Int,
    localizedMessage: String?,
    httpStatus: Int? = null,
): String =
    // Media3 reports a missing stream as a bad HTTP status, not as "file not
    // found", so the status itself is what tells them apart.
    if (errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && (httpStatus == 404 || httpStatus == 410)) {
        "This stream is no longer on the provider's server."
    } else when (errorCode) {
        PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ->
            "Playback fell behind the live broadcast."
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
            "The provider refused this stream. The account may be at its " +
                "connection limit — try closing other devices."
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "Could not reach the stream. Check the network and try again."
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            "This stream is no longer on the provider's server."
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
            "This device cannot decode this stream's format."
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
            "The stream's format could not be read."
        else -> localizedMessage?.takeIf { it.isNotBlank() }?.let(::redactErrorText)
            ?: "Playback failed."
    }

/** The HTTP status behind [error], if it was a rejected HTTP response. */
internal fun httpStatusOf(error: Throwable): Int? {
    var cause: Throwable? = error
    while (cause != null) {
        if (cause is HttpDataSource.InvalidResponseCodeException) return cause.responseCode
        cause = cause.cause
    }
    return null
}

/**
 * Whether an HTTP status means the stream is gone or the request can never
 * work, so retrying is pointless. 403 is deliberately not one: IPTV panels use
 * it for "connection limit reached", which clears when another device stops.
 * 408 and 429 are about timing, and are retried too.
 */
internal fun isPermanentHttpStatus(status: Int?): Boolean =
    status == 400 || status == 404 || status == 405 || status == 410 || status == 451
