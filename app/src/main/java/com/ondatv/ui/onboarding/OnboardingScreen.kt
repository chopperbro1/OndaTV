package com.ondatv.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ondatv.data.model.PlaylistKind
import com.ondatv.ui.common.TvTextField
import com.ondatv.ui.common.dpadFieldEscape
import com.ondatv.ui.common.focusBorder
import com.ondatv.ui.common.focusableCard
import com.ondatv.ui.common.ambientBackground
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaGlass
import com.ondatv.ui.theme.OndaLive
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaSurface
import com.ondatv.ui.theme.OndaSurfaceVariant
import com.ondatv.ui.theme.Overscan

/**
 * First-run playlist setup.
 *
 * Deliberately one scrolling column rather than a wizard: entering a URL,
 * username and password on a D-pad keyboard is slow enough without paging
 * between steps, and keeping every field on one screen means a typo is fixed
 * where it is seen.
 */
@Composable
fun OnboardingScreen(
    viewModel: OnboardingViewModel,
    onDone: (Long) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val pairingInfo by viewModel.pairingInfo.collectAsStateWithLifecycle()
    val firstField = remember { FocusRequester() }

    LaunchedEffect(state.createdPlaylistId) {
        state.createdPlaylistId?.let(onDone)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.startPairing()
                Lifecycle.Event.ON_STOP -> viewModel.stopPairing()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stopPairing()
        }
    }

    // Focus the first field on entry; without this the D-pad has nowhere to
    // start and the first press appears to do nothing.
    LaunchedEffect(state.kind) {
        runCatching { firstField.requestFocus() }
    }

    Box(
        Modifier
            .fillMaxSize()
            .ambientBackground()
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Overscan.horizontal, vertical = Overscan.vertical),
        ) {
            Text("OndaTV", style = MaterialTheme.typography.displayLarge)
            Spacer(Modifier.height(8.dp))
            Text(
                "Connect an Xtream Codes account or an M3U playlist URL to start watching.",
                style = MaterialTheme.typography.bodyLarge,
                color = OndaOnSurfaceMuted,
            )
            Spacer(Modifier.height(28.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                KindChip(
                    label = "Xtream Codes",
                    selected = state.kind == PlaylistKind.XTREAM,
                    enabled = !state.isSubmitting,
                    onClick = { viewModel.setKind(PlaylistKind.XTREAM) },
                )
                KindChip(
                    label = "M3U / M3U8 URL",
                    selected = state.kind == PlaylistKind.M3U,
                    enabled = !state.isSubmitting,
                    onClick = { viewModel.setKind(PlaylistKind.M3U) },
                )
            }

            Spacer(Modifier.height(24.dp))

            Column(
                Modifier.width(760.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (state.kind) {
                    PlaylistKind.XTREAM -> {
                        TvTextField(
                            label = "Server URL",
                            value = state.serverUrl,
                            onValueChange = viewModel::setServerUrl,
                            placeholder = "http://example.com:8080",
                            enabled = !state.isSubmitting,
                            keyboardType = KeyboardType.Uri,
                            modifier = Modifier.focusRequester(firstField),
                        )
                        TvTextField(
                            label = "Username",
                            value = state.username,
                            onValueChange = viewModel::setUsername,
                            enabled = !state.isSubmitting,
                        )
                        TvTextField(
                            label = "Password",
                            value = state.password,
                            onValueChange = viewModel::setPassword,
                            enabled = !state.isSubmitting,
                            isPassword = true,
                        )
                        TvTextField(
                            label = "Backup servers (optional, comma-separated)",
                            value = state.backupUrls,
                            onValueChange = viewModel::setBackupUrls,
                            placeholder = "http://backup.example.com:8080, http://…",
                            enabled = !state.isSubmitting,
                            keyboardType = KeyboardType.Uri,
                        )
                    }

                    PlaylistKind.M3U -> {
                        TvTextField(
                            label = "Playlist URL",
                            value = state.m3uUrl,
                            onValueChange = viewModel::setM3uUrl,
                            placeholder = "http://example.com/get.php?username=…",
                            enabled = !state.isSubmitting,
                            keyboardType = KeyboardType.Uri,
                            modifier = Modifier.focusRequester(firstField),
                        )
                        TvTextField(
                            label = "XMLTV guide URL (optional)",
                            value = state.epgUrl,
                            onValueChange = viewModel::setEpgUrl,
                            placeholder = "Leave blank to use the playlist's own guide",
                            enabled = !state.isSubmitting,
                            keyboardType = KeyboardType.Uri,
                        )
                        TvTextField(
                            label = "Backup servers (optional, comma-separated)",
                            value = state.backupUrls,
                            onValueChange = viewModel::setBackupUrls,
                            placeholder = "http://backup.example.com/get.php?…, http://…",
                            enabled = !state.isSubmitting,
                            keyboardType = KeyboardType.Uri,
                        )
                    }
                }

                TvTextField(
                    label = "Playlist name",
                    value = state.name,
                    onValueChange = viewModel::setName,
                    placeholder = "Optional",
                    enabled = !state.isSubmitting,
                )

                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Descriptions and artwork (optional)",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = "Most IPTV providers send little more than a title. With an API " +
                            "key, films are described by The Movie Database and series by " +
                            "TheTVDB. Both are free for personal use, and the app works " +
                            "without them.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = OndaOnSurfaceMuted,
                        modifier = Modifier.width(760.dp),
                    )
                }
                TvTextField(
                    label = "TMDB API key (films)",
                    value = state.tmdbKey,
                    onValueChange = viewModel::setTmdbKey,
                    placeholder = "themoviedb.org · Settings · API · API Key (v3 auth)",
                    enabled = !state.isSubmitting,
                    isPassword = true,
                )
                TvTextField(
                    label = "TheTVDB API key (series)",
                    value = state.tvdbKey,
                    onValueChange = viewModel::setTvdbKey,
                    placeholder = "thetvdb.com · Dashboard · API Keys",
                    enabled = !state.isSubmitting,
                    isPassword = true,
                    imeAction = ImeAction.Done,
                )
            }

            // Above Connect rather than below it: nothing here takes focus, and
            // the D-pad cannot scroll to content past the last focusable item.
            pairingInfo?.let { info ->
                Spacer(Modifier.height(28.dp))
                PhoneEntrySection(info, title = "Enter on your phone") {
                    if (state.receivedFromPhone) {
                        Text(
                            "Received from your phone — check and press Connect",
                            style = MaterialTheme.typography.bodyMedium,
                            color = OndaAccent,
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))

            Button(
                onClick = viewModel::submit,
                enabled = !state.isSubmitting,
            ) {
                Text(if (state.isSubmitting) "Connecting…" else "Connect")
            }

            if (state.syncStep != null) {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "${state.syncStep}…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = OndaOnSurfaceMuted,
                )
            }

            if (state.error != null) {
                Spacer(Modifier.height(16.dp))
                Box(
                    Modifier
                        .width(760.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(OndaLive.copy(alpha = 0.14f))
                        .padding(16.dp)
                ) {
                    Text(
                        text = state.error.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            Spacer(Modifier.height(Overscan.vertical))
        }
    }
}

@Composable
private fun KindChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color.White.copy(alpha = 0.18f) else OndaGlass)
            .focusBorder(if (focused) Color.White else Color.Transparent)
            .focusableCard(onFocusChanged = { focused = it }, enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 12.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
        )
    }
}
