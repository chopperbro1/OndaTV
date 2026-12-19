package com.ondatv.ui.search

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ondatv.data.repo.PlaybackKeys
import com.ondatv.ui.common.ChannelCard
import com.ondatv.ui.common.PosterCard
import com.ondatv.ui.common.SectionHeader
import com.ondatv.ui.common.StatusMessage
import com.ondatv.ui.common.ambientBackground
import com.ondatv.ui.common.cardMeta
import com.ondatv.ui.common.dpadFieldEscape
import com.ondatv.ui.common.focusRing
import com.ondatv.ui.common.primaryGenre
import com.ondatv.ui.home.BrowseDestination
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaFocus
import com.ondatv.ui.theme.OndaHairlineStrong
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaOnSurfaceSubtle
import com.ondatv.ui.theme.OndaRadius
import com.ondatv.ui.theme.OndaSurface
import com.ondatv.ui.theme.OndaSurfaceElevated
import com.ondatv.ui.theme.Overscan

/**
 * Search across all three sections.
 *
 * Results are grouped into rows per section rather than merged into one list,
 * because a channel, a film and a series are different things to act on and a
 * mixed grid makes the user read every tile to find out which is which.
 */
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    playlistId: Long,
    onNavigate: (BrowseDestination) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val fieldFocus = remember { FocusRequester() }

    // Typing straight away only on a fresh search. Back from a result, the
    // query is still there and the viewer is reading results: the field gets
    // focus, but the keyboard stays closed until OK.
    val startEditing = remember { state.query.isEmpty() }

    LaunchedEffect(playlistId) { viewModel.bind(playlistId) }
    LaunchedEffect(Unit) { runCatching { fieldFocus.requestFocus() } }

    Column(
        Modifier
            .fillMaxSize()
            .ambientBackground()
            .padding(horizontal = Overscan.horizontal, vertical = Overscan.vertical)
    ) {
        SearchField(
            value = state.query,
            onValueChange = viewModel::setQuery,
            frameRequester = fieldFocus,
            startEditing = startEditing,
        )

        Spacer(Modifier.height(22.dp))

        when {
            state.query.trim().length < 2 -> StatusMessage(
                text = "Search channels, movies and series",
                detail = "Type at least two characters.",
                icon = Icons.Rounded.Search,
            )

            state.isSearching && state.results.isEmpty -> StatusMessage(text = "Searching…")

            state.results.isEmpty -> StatusMessage(
                text = "Nothing matched that search",
                detail = "Try a shorter or differently spelled term.",
                icon = Icons.Rounded.SearchOff,
            )

            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                if (state.results.live.isNotEmpty()) {
                    item(key = "section-channels") {
                        Column {
                            SectionHeader("Channels")
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                contentPadding = PaddingValues(vertical = 6.dp),
                            ) {
                                items(state.results.live, key = { it.streamId }) { channel ->
                                    ChannelCard(
                                        name = channel.name,
                                        logoUrl = channel.logoUrl,
                                        channelNumber = channel.num,
                                        onClick = { onNavigate(BrowseDestination.Channel(channel.streamId)) },
                                    )
                                }
                            }
                            Spacer(Modifier.height(22.dp))
                        }
                    }
                }

                if (state.results.movies.isNotEmpty()) {
                    item(key = "section-movies") {
                        Column {
                            SectionHeader("Movies")
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                contentPadding = PaddingValues(vertical = 6.dp),
                            ) {
                                items(state.results.movies, key = { it.streamId }) { movie ->
                                    PosterCard(
                                        title = movie.name,
                                        imageUrl = movie.posterUrl,
                                        subtitle = cardMeta(
                                            movie.releaseDate?.take(4)
                                                ?: state.metadata[PlaybackKeys.of(movie)]?.year,
                                            primaryGenre(movie.genre),
                                        ),
                                        rating = movie.rating.takeIf { it > 0 }
                                            ?: state.metadata[PlaybackKeys.of(movie)]?.rating,
                                        onClick = { onNavigate(BrowseDestination.Movie(movie.streamId)) },
                                    )
                                }
                            }
                            Spacer(Modifier.height(22.dp))
                        }
                    }
                }

                if (state.results.series.isNotEmpty()) {
                    item(key = "section-series") {
                        Column {
                            SectionHeader("Series")
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                contentPadding = PaddingValues(vertical = 6.dp),
                            ) {
                                items(state.results.series, key = { it.seriesId }) { series ->
                                    PosterCard(
                                        title = series.name,
                                        imageUrl = series.posterUrl,
                                        subtitle = cardMeta(
                                            series.releaseDate?.take(4)
                                                ?: state.metadata[PlaybackKeys.series(series.playlistId, series.seriesId)]?.year,
                                            primaryGenre(series.genre),
                                        ),
                                        rating = series.rating.takeIf { it > 0 }
                                            ?: state.metadata[PlaybackKeys.series(series.playlistId, series.seriesId)]?.rating,
                                        onClick = { onNavigate(BrowseDestination.Series(series.seriesId)) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The query field, with the same two-stage editing as `TvTextField`: the
 * D-pad stops on the frame, and OK starts editing, which opens the keyboard.
 * Back with the keyboard closed stops editing and leaves focus on the frame
 * rather than dropping it, so the next Back leaves the screen as expected.
 */
@Composable
private fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    frameRequester: FocusRequester,
    startEditing: Boolean,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(startEditing) }
    val fieldRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(editing) {
        if (editing) {
            withFrameNanos { }
            if (runCatching { fieldRequester.requestFocus() }.isFailure) editing = false
        }
    }

    val shape = RoundedCornerShape(OndaRadius.lg)
    val fill by animateColorAsState(
        targetValue = if (focused || editing) OndaSurfaceElevated else OndaSurface,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "searchFill",
    )
    val iconTint by animateColorAsState(
        targetValue = if (focused || editing) OndaAccent else OndaOnSurfaceMuted,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "searchIcon",
    )

    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(fill)
            .focusRing(
                focused = focused || editing,
                shape = shape,
                restingColor = OndaHairlineStrong,
                focusedColor = if (editing) OndaAccent else Color.White,
            )
            .focusRequester(frameRequester)
            .onFocusChanged { focused = it.hasFocus }
            .onPreviewKeyEvent { event ->
                // OK on the frame starts editing; while editing, OK reopens a
                // keyboard that Back has closed.
                if (event.type == KeyEventType.KeyUp && event.key in SEARCH_OPEN_KEYS) {
                    if (editing) keyboard?.show() else editing = true
                }
                false
            }
            .clickable { editing = true }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = "Search channels, movies and series",
                    style = MaterialTheme.typography.titleMedium,
                    color = OndaOnSurfaceSubtle,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = MaterialTheme.typography.titleMedium.fontSize,
                ),
                cursorBrush = SolidColor(OndaAccent),
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Search,
                    autoCorrectEnabled = false,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusProperties { canFocus = editing }
                    .focusRequester(fieldRequester)
                    .onPreviewKeyEvent { event ->
                        // Back with the keyboard already closed (an open one
                        // takes Back itself): stop editing, keep focus here.
                        if (event.key != Key.Back) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyUp) {
                            editing = false
                            runCatching { frameRequester.requestFocus() }
                        }
                        true
                    }
                    .dpadFieldEscape()
                    .onFocusChanged { if (!it.isFocused && editing) editing = false },
            )
        }
    }
}

/** Keys that start editing the search field and open the on-screen keyboard. */
private val SEARCH_OPEN_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)
