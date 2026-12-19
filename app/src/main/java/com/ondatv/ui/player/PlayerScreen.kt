package com.ondatv.ui.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.os.Build
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ondatv.MainActivity
import com.ondatv.ui.common.LiveBadge
import com.ondatv.ui.common.OndaButton
import com.ondatv.ui.common.OndaButtonVariant
import com.ondatv.ui.common.OndaSpinner
import com.ondatv.ui.common.focusLift
import com.ondatv.ui.common.focusRing
import com.ondatv.ui.common.hairlineBorder
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaFocus
import com.ondatv.ui.theme.OndaHairlineStrong
import com.ondatv.ui.theme.OndaInk
import com.ondatv.ui.theme.OndaLive
import com.ondatv.ui.theme.OndaLiveSoft
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaOnSurfaceSecondary
import com.ondatv.ui.theme.OndaRadius
import com.ondatv.ui.theme.OndaScrims
import com.ondatv.ui.theme.OndaSurface
import com.ondatv.ui.theme.OndaSurfaceElevated
import com.ondatv.ui.theme.Overscan
import kotlinx.coroutines.delay

/**
 * Full-screen playback.
 *
 * Media3's own `PlayerView` renders the video — reimplementing a surface and
 * subtitle layer in Compose would gain nothing — but its controls are
 * switched off and replaced with a Compose overlay, because the stock controls
 * are built for touch and are nearly undrivable with a D-pad.
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    viewModel: PlayerViewModel,
    request: PlaybackRequest,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val focusRequester = remember { FocusRequester() }
    val transportRequester = remember { FocusRequester() }
    val errorFocusRequester = remember { FocusRequester() }

    /**
     * Whether focus has moved down into the transport buttons.
     *
     * The screen handles remote keys itself so that OK and left/right act on
     * playback in one press, which is what a viewer expects. But `onKeyEvent`
     * on this Box also sees keys bubbling up from any focused descendant, so
     * while a button is focused those same handlers would swallow the presses
     * meant for it — left/right would seek instead of walking the row. This
     * flag hands the keys over for as long as the row has them.
     */
    var transportFocused by remember { mutableStateOf(false) }

    // Snapshot read of the activity's PiP flag, so this recomposes on entry/exit.
    val inPip = (context as? MainActivity)?.pictureInPicture == true

    val enterPip: () -> Unit = {
        val activity = context as? ComponentActivity
        if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                activity.enterPictureInPictureMode(
                    // Fixed 16:9: Android requires a PiP aspect between 1:2.39
                    // and 2.39:1, and TV content letterboxes to 16:9 in this
                    // player anyway.
                    PictureInPictureParams.Builder()
                        .setAspectRatio(Rational(16, 9))
                        .build()
                )
            }
        }
    }

    // Leaving PiP destroys the Controls overlay that held focus (the PiP
    // button itself), and Compose drops focus with it — on a TV that can
    // leave the remote dead. Walk focus back to the screen box on exit.
    // (Runs once harmlessly at composition start, when inPip is false.)
    LaunchedEffect(inPip) {
        if (!inPip) {
            transportFocused = false
            runCatching { focusRequester.requestFocus() }
        }
    }

    LaunchedEffect(request.url) { viewModel.start(context, request) }

    // The player keeps the whole screen's focus: every remote key is handled
    // here rather than by whatever card happened to be focused before.
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }

    // Playback failed: the dialog's primary action takes focus, so the first
    // OK press retries rather than toggling the dead player behind the dialog.
    // Keyed on inPip too: the dialog is hidden in PiP, so expanding from PiP
    // must re-run this to give the dialog focus when it becomes visible again.
    LaunchedEffect(state.error, inPip) {
        if (state.error != null && !inPip) runCatching { errorFocusRequester.requestFocus() }
    }

    // Pause and save progress when the activity stops (Home pressed, TV slept,
    // or PiP dismissed). Intentionally ON_STOP rather than ON_PAUSE so PiP
    // continues playing while visible.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.pauseForBackground()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        onDispose { viewModel.stop() }
    }

    // Watching television is not inactivity, but nothing in a playing video
    // looks like a user event to the power service, so the box's screensaver
    // — and then the screen itself — kicks in on its idle timer mid-film. The
    // keep-screen-on flag is the documented way to hold the display while a
    // window is up; it is cleared on leaving the player, so ambient mode
    // resumes on every other screen.
    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    // Controls fade out after a few idle seconds, as on every other TV player.
    // Never while a button is focused, though: hiding them would destroy the
    // focused view, and a TV app that loses focus altogether stops responding
    // to the remote entirely — focus is where key events are delivered. Focus
    // is also walked back to the screen *before* the row goes, for the same
    // reason.
    LaunchedEffect(state.controlsVisible, state.isPlaying, transportFocused, inPip) {
        if (state.controlsVisible && state.isPlaying && !transportFocused && !inPip) {
            delay(CONTROLS_TIMEOUT_MS)
            runCatching { focusRequester.requestFocus() }
            viewModel.setControlsVisible(false)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            // Deliberately *not* filled with an opaque colour. `PlayerView`
            // renders into a `SurfaceView`, which lives on its own layer
            // below the app's window and shows through a transparent hole the
            // view punches in it. Painting the window opaque over that area
            // leaves the hole unpunched — SurfaceFlinger then reports the
            // window with `TransparentRegion count=0` and the only thing on
            // screen is the SurfaceView's own opaque black background layer.
            // The black the viewer sees behind letterboxed video comes from
            // the window background in `themes.xml` and from the shutter
            // below, neither of which sits over the video.
            .focusRequester(focusRequester)
            .focusable()
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                // An error dialog is up: its buttons own the keys. Back still
                // leaves — on a TV, Back always means "out" — and every other
                // press is refused here, because falling through to the play
                // handlers underneath would let OK toggle a player that has
                // already failed and Down focus a transport row sitting behind
                // the dialog.
                if (state.error != null) {
                    return@onKeyEvent when (event.key) {
                        Key.Back -> {
                            onExit()
                            true
                        }
                        else -> false
                    }
                }
                // Any key press brings the controls back first; it does not
                // also act, so the viewer can see what they are about to do.
                if (!state.controlsVisible && event.key != Key.Back) {
                    viewModel.setControlsVisible(true)
                    return@onKeyEvent true
                }
                if (transportFocused) {
                    // The row has focus: everything but an escape upward is
                    // its to deal with.
                    return@onKeyEvent when (event.key) {
                        Key.DirectionUp -> {
                            runCatching { focusRequester.requestFocus() }
                            true
                        }
                        // Back leaves playback even from here. Spending a Back
                        // press on moving focus instead is the sort of thing
                        // that makes a viewer press it four times and end up
                        // somewhere unexpected: on a TV, Back means "out".
                        Key.Back -> {
                            onExit()
                            true
                        }
                        else -> false
                    }
                }
                when (event.key) {
                    Key.DirectionDown -> {
                        viewModel.setControlsVisible(true)
                        runCatching { transportRequester.requestFocus() }
                        true
                    }
                    // `Key.NumPadEnter` is not `Key.Enter`: it is a separate
                    // keycode, and it is what the OK button sends on Fire TV
                    // and several third-party remotes. Leaving it out is why
                    // those remotes appear to have a dead select button in so
                    // many TV apps.
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar,
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
                        viewModel.togglePlayPause()
                        viewModel.setControlsVisible(true)
                        true
                    }
                    Key.DirectionRight, Key.MediaFastForward -> {
                        viewModel.seekBy(SEEK_STEP_MS)
                        viewModel.setControlsVisible(true)
                        true
                    }
                    Key.DirectionLeft, Key.MediaRewind -> {
                        viewModel.seekBy(-SEEK_STEP_MS)
                        viewModel.setControlsVisible(true)
                        true
                    }
                    Key.Back -> {
                        onExit()
                        true
                    }
                    else -> false
                }
            }
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    // The same keep-awake as the window flag, attached to the
                    // view that actually shows the video, so the flag survives
                    // even if the window-level one is cleared by a mistake.
                    keepScreenOn = true
                    // Letterbox rather than crop: IPTV streams are frequently
                    // mislabelled, and cropping cuts off scoreboards and
                    // subtitles burned into the frame.
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    // The letterbox bars, and the one place the black has to
                    // live.
                    //
                    // In RESIZE_MODE_FIT the SurfaceView is sized to the
                    // video, so the bars above and below it are *outside* it
                    // and show whatever is behind the window. With the screen
                    // no longer painting itself opaque — which is what used
                    // to hide the video entirely — that was the launcher
                    // showing through, which is the grey.
                    //
                    // This is a real View background rather than a Compose
                    // one, and that distinction is the whole point: the
                    // transparent region that lets a SurfaceView show through
                    // is gathered from the View hierarchy, where SurfaceView
                    // adds its own rect back after an opaque parent subtracts
                    // its. Compose draws into the window canvas, outside that
                    // machinery, so a `Modifier.background` here covers the
                    // video instead of framing it.
                    setBackgroundColor(android.graphics.Color.BLACK)
                }
            },
            update = { view ->
                view.player = viewModel.player
                // Video fit is chosen in Settings. Fill crops; the other two
                // letterbox, and Square ignores the sample aspect ratio so
                // scope content that a panel pre-squashed to 16:9 gets its
                // bars back.
                view.resizeMode = if (state.videoFit == VideoFitMode.FILL) {
                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                } else {
                    AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
                val squareAspect = VideoFit.targetAspect(
                    state.videoWidth,
                    state.videoHeight,
                    state.videoFit,
                )
                if (squareAspect != null) {
                    view.findViewById<AspectRatioFrameLayout>(
                        androidx.media3.ui.R.id.exo_content_frame,
                    )?.setAspectRatio(squareAspect)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (state.isStalled && state.error == null && !inPip) {
            val stallShape = RoundedCornerShape(OndaRadius.xl)
            Column(
                Modifier
                    .align(Alignment.Center)
                    .shadow(16.dp, stallShape, clip = false)
                    .clip(stallShape)
                    .background(OndaSurface.copy(alpha = if (state.isReconnecting) 0.92f else 0.82f))
                    .hairlineBorder(OndaHairlineStrong, stallShape)
                    .padding(horizontal = 28.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                OndaSpinner(size = 34.dp, strokeWidth = 3.dp)
                Spacer(Modifier.height(14.dp))
                Text(
                    text = if (state.isReconnecting) "Reconnecting…" else "Buffering…",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
                if (state.isReconnecting) {
                    Spacer(Modifier.height(4.dp))
                    // Said out loud, because a silent spinner is
                    // indistinguishable from a frozen one.
                    Text(
                        text = "Attempt ${state.reconnectAttempt} of " +
                            "${PlayerViewModel.MAX_RECONNECT_ATTEMPTS} · " +
                            "the stream dropped",
                        style = MaterialTheme.typography.bodySmall,
                        color = OndaOnSurfaceMuted,
                    )
                }
            }
        }

        state.error?.takeIf { !inPip }?.let { message ->
            val dialogShape = RoundedCornerShape(OndaRadius.xl)
            Column(
                Modifier
                    .align(Alignment.Center)
                    .widthIn(min = 340.dp, max = 500.dp)
                    .shadow(22.dp, dialogShape, clip = false)
                    .clip(dialogShape)
                    .background(OndaSurfaceElevated.copy(alpha = 0.96f))
                    .hairlineBorder(OndaLive.copy(alpha = 0.42f), dialogShape)
                    .padding(horizontal = 32.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(OndaLiveSoft)
                        .hairlineBorder(OndaLive.copy(alpha = 0.35f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = OndaLive,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "Playback failed",
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = OndaOnSurfaceMuted,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(22.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OndaButton(
                        onClick = viewModel::retry,
                        variant = OndaButtonVariant.Primary,
                        modifier = Modifier.focusRequester(errorFocusRequester),
                    ) { Text("Try again") }
                    OndaButton(
                        onClick = onExit,
                        variant = OndaButtonVariant.Secondary,
                    ) { Text("Back") }
                }
            }
        }

        // In PiP the system window controls own focus and the app window is
        // tiny; the overlays return when the window is expanded again.
        val overlayVisible = state.controlsVisible && !inPip
        AnimatedVisibility(
            visible = overlayVisible,
            enter = fadeIn(tween(180, easing = FastOutSlowInEasing)) +
                slideInVertically(tween(180, easing = FastOutSlowInEasing)) { -it / 4 },
            exit = fadeOut(tween(150, easing = FastOutSlowInEasing)) +
                slideOutVertically(tween(150, easing = FastOutSlowInEasing)) { -it / 4 },
            modifier = Modifier.align(Alignment.TopStart),
        ) {
            TopOverlay(state = state)
        }

        AnimatedVisibility(
            visible = overlayVisible,
            enter = fadeIn(tween(180, easing = FastOutSlowInEasing)) +
                slideInVertically(tween(180, easing = FastOutSlowInEasing)) { it / 4 },
            exit = fadeOut(tween(150, easing = FastOutSlowInEasing)) +
                slideOutVertically(tween(150, easing = FastOutSlowInEasing)) { it / 4 },
            modifier = Modifier.align(Alignment.BottomStart),
        ) {
            Controls(
                state = state,
                viewModel = viewModel,
                transportRequester = transportRequester,
                transportFocused = transportFocused,
                onTransportFocusChanged = { transportFocused = it },
                onPictureInPicture = enterPip,
            )
        }
    }
}

@Composable
private fun TopOverlay(
    state: PlayerUiState,
    modifier: Modifier = Modifier,
) {
    val request = state.request ?: return

    Column(
        modifier
            .fillMaxWidth()
            .background(OndaScrims.playerTop)
            .padding(
                start = Overscan.horizontal,
                end = Overscan.horizontal,
                top = Overscan.vertical,
                bottom = 36.dp,
            )
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (request.isLive) {
                LiveBadge()
                Spacer(Modifier.width(12.dp))
            }
            Text(
                text = request.title,
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        request.subtitle?.let {
            Spacer(Modifier.height(4.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = OndaOnSurfaceSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Controls(
    state: PlayerUiState,
    viewModel: PlayerViewModel,
    transportRequester: FocusRequester,
    transportFocused: Boolean,
    onTransportFocusChanged: (Boolean) -> Unit,
    onPictureInPicture: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val request = state.request ?: return

    Column(
        modifier
            .fillMaxWidth()
            // A scrim, because white text over an arbitrary video frame is
            // unreadable about a third of the time.
            .background(OndaScrims.playerBottom)
            .padding(
                start = Overscan.horizontal,
                end = Overscan.horizontal,
                top = 44.dp,
                bottom = Overscan.vertical,
            )
    ) {
        if (!request.isLive && state.durationMs > 0) {
            val fraction = (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
            PlayerScrubber(progress = fraction)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = formatDuration(state.positionMs),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                )
                Text(
                    text = formatDuration(state.durationMs),
                    style = MaterialTheme.typography.labelLarge,
                    color = OndaOnSurfaceMuted,
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        Row(
            Modifier
                .focusGroup()
                .onFocusChanged { onTransportFocusChanged(it.hasFocus) },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!request.isLive) {
                TransportButton(
                    icon = Icons.Rounded.FastRewind,
                    label = "Back 15 seconds",
                    onClick = { viewModel.seekBy(-SEEK_STEP_MS) },
                )
            }
            TransportButton(
                icon = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                label = if (state.isPlaying) "Pause" else "Play",
                onClick = viewModel::togglePlayPause,
                // Focus lands here first, so the most-used control is one
                // press away rather than at the end of a row.
                modifier = Modifier.focusRequester(transportRequester),
            )
            if (!request.isLive) {
                TransportButton(
                    icon = Icons.Rounded.FastForward,
                    label = "Forward 15 seconds",
                    onClick = { viewModel.seekBy(SEEK_STEP_MS) },
                )
            }
            // Absent rather than disabled until there is a key to store: an
            // episode whose series is unknown would offer a dead button.
            if (state.favoriteKey != null) {
                OndaButton(
                    onClick = viewModel::toggleFavorite,
                    variant = if (state.isFavorite) OndaButtonVariant.Selected else OndaButtonVariant.Secondary,
                    modifier = Modifier.onKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        // Match the activation keys TransportButton accepts so
                        // Fire TV / third-party remotes that send Spacebar or
                        // NumPadEnter instead of OK don't appear broken.
                        when (event.key) {
                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar,
                            Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
                                viewModel.toggleFavorite(); true
                            }
                            else -> false
                        }
                    },
                ) {
                    Text(if (state.isFavorite) "★ In Favorites" else "☆ Add to Favorites")
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                TransportButton(
                    icon = Icons.Rounded.PictureInPictureAlt,
                    label = "Picture in picture",
                    onClick = onPictureInPicture,
                )
            }

            Spacer(Modifier.width(10.dp))

            // The hint stays, but only while the buttons are not in use — once
            // the viewer has found them it is just noise.
            if (!transportFocused) {
                Text(
                    text = if (request.isLive) {
                        "OK pause · Down for controls · Back exit"
                    } else {
                        "OK play or pause · Left and right seek 15 seconds · " +
                            "Down for controls"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = OndaOnSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Pill-capped timeline scrubber with a crisp playhead dot. */
@Composable
private fun PlayerScrubber(
    progress: Float,
    modifier: Modifier = Modifier,
) {
    val clamped = progress.coerceIn(0f, 1f)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val thumbSize = 11.dp
        val trackShape = RoundedCornerShape(50)
        Box(
            Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(trackShape)
                .background(Color.White.copy(alpha = 0.24f))
        ) {
            Box(
                Modifier
                    .fillMaxWidth(clamped)
                    .height(5.dp)
                    .clip(trackShape)
                    .background(OndaAccent)
            )
        }
        val thumbOffset = ((maxWidth - thumbSize) * clamped).coerceAtLeast(0.dp)
        Box(
            Modifier
                .offset(x = thumbOffset)
                .size(thumbSize)
                .shadow(4.dp, CircleShape, clip = false)
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

/**
 * One round transport control.
 *
 * Deliberately a real focusable button rather than a glyph that reacts to a
 * key handler somewhere else: on a TV the only way to tell that something can
 * be operated is that focus lands on it and it visibly changes.
 */
@Composable
private fun TransportButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val fill by animateColorAsState(
        targetValue = if (focused) Color.White else OndaSurfaceElevated.copy(alpha = 0.80f),
        animationSpec = tween(OndaFocus.durationMillis),
        label = "transportFill",
    )
    val tint by animateColorAsState(
        targetValue = if (focused) OndaInk else Color.White,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "transportIcon",
    )
    Box(
        modifier
            .focusLift(focused, scale = 1.08f, elevation = OndaFocus.buttonShadow, shape = CircleShape)
            .size(46.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(CircleShape)
            .background(fill)
            .focusRing(
                focused = focused,
                shape = CircleShape,
                restingColor = OndaHairlineStrong,
            )
            .focusable(interactionSource = remember { MutableInteractionSource() })
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                // The same activation keys the screen-level handler accepts:
                // some remotes send Spacebar or a media key where others send
                // OK, and a button that ignores them looks broken while its
                // neighbours work.
                when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar,
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
                        onClick(); true
                    }
                    else -> false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
    }
}

/** `h:mm:ss`, or `m:ss` under an hour — the shape a viewer expects. */
fun formatDuration(millis: Long): String {
    if (millis <= 0) return "0:00"
    val totalSeconds = millis / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

private const val CONTROLS_TIMEOUT_MS = 4_000L
private const val SEEK_STEP_MS = 15_000L
