package com.ondatv.ui.detail

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ondatv.data.model.EpgListing
import com.ondatv.data.model.Episode
import com.ondatv.ui.common.autoFocus
import com.ondatv.ui.common.ArtworkImage
import com.ondatv.ui.common.LiveBadge
import com.ondatv.ui.common.ProgressStripe
import com.ondatv.ui.common.SectionHeader
import com.ondatv.ui.common.StatusMessage
import com.ondatv.ui.common.focusBorder
import com.ondatv.ui.common.focusableCard
import com.ondatv.ui.home.guideTimeFormat
import com.ondatv.ui.player.PlaybackRequest
import com.ondatv.ui.player.formatDuration
import com.ondatv.ui.common.ambientBackground
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaGlass
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaSurface
import com.ondatv.ui.theme.OndaSurfaceVariant
import com.ondatv.ui.theme.Overscan
import java.text.SimpleDateFormat

/**
 * One detail screen for all three content kinds.
 *
 * They share the same shape — artwork on the left, metadata and actions on the
 * right, a list underneath — and splitting them into three screens would mean
 * three copies of the same focus and overscan handling.
 */
@Composable
fun DetailScreen(
    viewModel: DetailViewModel,
    target: DetailTarget,
    onPlay: (PlaybackRequest) -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(target) { viewModel.load(target) }

    Box(
        Modifier
            .fillMaxSize()
            .ambientBackground()
    ) {
        when {
            state.isLoading -> StatusMessage(text = "Loading…")

            state.error != null -> StatusMessage(
                text = "Unavailable",
                detail = state.error,
                action = { Button(onClick = onBack) { Text("Back") } },
            )

            state.channel != null -> ChannelDetail(state, viewModel, onPlay)
            state.movie != null -> MovieDetail(state, viewModel, onPlay)
            state.series != null -> SeriesDetail(state, viewModel, onPlay)
        }
    }
}

@Composable
private fun ChannelDetail(
    state: DetailUiState,
    viewModel: DetailViewModel,
    onPlay: (PlaybackRequest) -> Unit,
) {
    val channel = state.channel ?: return
    val now = System.currentTimeMillis()
    // Wall-clock times in the viewer's own timezone.
    val clockFormat = remember(state.guideClock24Hour) { guideTimeFormat(state.guideClock24Hour) }

    Row(
        Modifier
            .fillMaxSize()
            .padding(horizontal = Overscan.horizontal, vertical = Overscan.vertical),
        horizontalArrangement = Arrangement.spacedBy(40.dp),
    ) {
        Column(Modifier.width(360.dp)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(OndaSurface)
            ) {
                ArtworkImage(
                    url = channel.logoUrl,
                    contentDescription = channel.name,
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(28.dp),
                )
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // Takes the width the Favorites button leaves, so the pair
                // still lines up with the artwork above.
                Button(
                    onClick = { viewModel.channelRequest()?.let(onPlay) },
                    modifier = Modifier.weight(1f).autoFocus(),
                ) {
                    Text("Watch live")
                }
                FavoriteButton(state.isFavorite, viewModel::toggleFavorite)
            }
        }

        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiveBadge()
                Spacer(Modifier.width(12.dp))
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.headlineLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(24.dp))

            if (state.guide.isEmpty()) {
                Text(
                    text = "No guide data for this channel.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = OndaOnSurfaceMuted,
                )
            } else {
                SectionHeader("Guide")
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(
                        items = state.guide,
                        key = { index, listing -> "${listing.id}-${listing.startMillis}-$index" },
                    ) { _, listing ->
                        GuideRow(listing = listing, now = now, clockFormat = clockFormat)
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideRow(listing: EpgListing, now: Long, clockFormat: SimpleDateFormat) {
    val isNow = listing.isLiveAt(now)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isNow) OndaSurfaceVariant else Color.Transparent)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = clockFormat.format(listing.startMillis),
                style = MaterialTheme.typography.labelMedium,
                color = if (isNow) OndaAccent else OndaOnSurfaceMuted,
                modifier = Modifier.width(78.dp),
            )
            Text(
                text = listing.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        listing.description?.let {
            Spacer(Modifier.height(4.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = OndaOnSurfaceMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 78.dp),
            )
        }
        if (isNow) {
            Spacer(Modifier.height(8.dp))
            ProgressStripe(
                progress = listing.progressAt(now),
                modifier = Modifier.padding(start = 78.dp),
            )
        }
    }
}

@Composable
private fun MovieDetail(
    state: DetailUiState,
    viewModel: DetailViewModel,
    onPlay: (PlaybackRequest) -> Unit,
) {
    val movie = state.movie ?: return

    Row(
        Modifier
            .fillMaxSize()
            .padding(horizontal = Overscan.horizontal, vertical = Overscan.vertical),
        horizontalArrangement = Arrangement.spacedBy(40.dp),
    ) {
        Box(
            Modifier
                .width(260.dp)
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(12.dp))
        ) {
            ArtworkImage(
                url = movie.posterUrl ?: state.metadata?.posterUrl,
                contentDescription = movie.name,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                text = movie.name,
                style = MaterialTheme.typography.headlineLarge,
            )
            Spacer(Modifier.height(10.dp))
            // The provider's own values first, TMDB's only where it left a
            // gap: the provider's data describes the file that will actually
            // play, and a mismatched lookup describing a different cut of the
            // film is worse than a blank.
            val fetched = state.metadata
            MetaLine(
                listOfNotNull(
                    movie.releaseDate?.take(4) ?: fetched?.year,
                    movie.genre ?: fetched?.genres,
                    movie.durationSecs?.let { formatDuration(it * 1000L) },
                    (movie.rating.takeIf { it > 0 } ?: fetched?.rating)
                        ?.let { "★ %.1f".format(it) },
                )
            )

            Spacer(Modifier.height(24.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.resumeMs > 0) {
                    Button(
                        onClick = { viewModel.movieRequest(resume = true)?.let(onPlay) },
                        modifier = Modifier.autoFocus(),
                    ) {
                        Text("Resume from ${formatDuration(state.resumeMs)}")
                    }
                    Button(onClick = { viewModel.movieRequest(resume = false)?.let(onPlay) }) {
                        Text("Start over")
                    }
                } else {
                    Button(
                        onClick = { viewModel.movieRequest(resume = false)?.let(onPlay) },
                        modifier = Modifier.autoFocus(),
                    ) {
                        Text("Play")
                    }
                }
                FavoriteButton(state.isFavorite, viewModel::toggleFavorite)
            }

            val plot = movie.plot?.takeIf { it.isNotBlank() }
            val borrowedPlot = plot == null
            (plot ?: fetched?.overview)?.let {
                Spacer(Modifier.height(24.dp))
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = OndaOnSurfaceMuted,
                    modifier = Modifier.width(820.dp),
                )
                if (borrowedPlot) {
                    Spacer(Modifier.height(8.dp))
                    // Credited because TMDB's terms ask that it be, and
                    // because a viewer should know the description did not
                    // come from the stream they are about to watch.
                    Text(
                        text = "Description from The Movie Database",
                        style = MaterialTheme.typography.labelMedium,
                        color = OndaOnSurfaceMuted.copy(alpha = 0.7f),
                    )
                }
            }

            movie.director?.let {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Director: $it",
                    style = MaterialTheme.typography.bodySmall,
                    color = OndaOnSurfaceMuted,
                )
            }
            movie.actors?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Cast: $it",
                    style = MaterialTheme.typography.bodySmall,
                    color = OndaOnSurfaceMuted,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(820.dp),
                )
            }
        }
    }
}

@Composable
private fun SeriesDetail(
    state: DetailUiState,
    viewModel: DetailViewModel,
    onPlay: (PlaybackRequest) -> Unit,
) {
    val series = state.series ?: return

    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = Overscan.horizontal, vertical = Overscan.vertical)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            Box(
                Modifier
                    .width(200.dp)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(12.dp))
            ) {
                ArtworkImage(
                    // A provider with no artwork at all is common; the
                    // fetched poster is better than an empty grey well.
                    url = series.posterUrl ?: state.metadata?.posterUrl,
                    contentDescription = series.name,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Column(Modifier.fillMaxWidth()) {
                Text(series.name, style = MaterialTheme.typography.headlineLarge)
                Spacer(Modifier.height(10.dp))
                val fetched = state.metadata
                MetaLine(
                    listOfNotNull(
                        series.releaseDate?.take(4) ?: fetched?.year,
                        series.genre ?: fetched?.genres,
                        state.seasons.size.takeIf { it > 0 }?.let { "$it season${if (it == 1) "" else "s"}" },
                        (series.rating.takeIf { it > 0 } ?: fetched?.rating)
                            ?.let { "★ %.1f".format(it) },
                    )
                )
                val plot = series.plot?.takeIf { it.isNotBlank() }
                val borrowedPlot = plot == null
                (plot ?: fetched?.overview)?.let {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = OndaOnSurfaceMuted,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (borrowedPlot) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Description from TheTVDB",
                            style = MaterialTheme.typography.labelMedium,
                            color = OndaOnSurfaceMuted.copy(alpha = 0.7f),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        // Above the episode row, so Up from the episodes reaches it.
        Row(Modifier.padding(start = 240.dp)) {
            FavoriteButton(state.isFavorite, viewModel::toggleFavorite)
        }

        Spacer(Modifier.height(20.dp))

        when {
            state.episodes.isEmpty() -> Text(
                text = "Loading episodes…",
                style = MaterialTheme.typography.bodyMedium,
                color = OndaOnSurfaceMuted,
            )

            else -> {
                if (state.seasons.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.seasons) { season ->
                            SeasonChip(
                                season = season,
                                selected = season == (state.selectedSeason ?: state.seasons.first()),
                                onClick = { viewModel.selectSeason(season) },
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }

                LazyRow(
                    // The row takes focus, not the first card: a card inside a
                    // LazyRow is recycled, so asking it to claim focus would
                    // yank the viewer back to the start of the season every
                    // time scrolling brought it around again. Focusing the
                    // group hands focus to its first child once.
                    modifier = Modifier
                        .focusGroup()
                        .autoFocus(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(state.episodesInSelectedSeason, key = { it.episodeId }) { episode ->
                        EpisodeCard(
                            episode = episode,
                            onClick = { viewModel.episodeRequest(episode)?.let(onPlay) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Adds the channel, movie or series to Favorites: the rail's Favorites entry in
 * its section, and the first section of the browse grid under "All".
 */
@Composable
private fun FavoriteButton(isFavorite: Boolean, onToggle: () -> Unit) {
    Button(onClick = onToggle) {
        Text(if (isFavorite) "★ In Favorites" else "☆ Add to Favorites")
    }
}

@Composable
private fun SeasonChip(season: Int, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color.White.copy(alpha = 0.18f) else OndaGlass)
            .focusBorder(if (focused) Color.White else Color.Transparent, radius = 8)
            .focusableCard(onFocusChanged = { focused = it }, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp)
    ) {
        Text("Season $season", style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun EpisodeCard(episode: Episode, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier
            .width(280.dp)
            .focusableCard(onFocusChanged = { focused = it }, onClick = onClick)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                .background(OndaSurfaceVariant)
                .focusBorder(if (focused) Color.White else Color.Transparent)
        ) {
            ArtworkImage(
                url = episode.stillUrl,
                contentDescription = episode.title,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "${episode.episodeNum}. ${episode.title}",
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = if (focused) MaterialTheme.colorScheme.onSurface else OndaOnSurfaceMuted,
        )
        episode.durationSecs?.let {
            Text(
                text = formatDuration(it * 1000L),
                style = MaterialTheme.typography.bodySmall,
                color = OndaOnSurfaceMuted,
            )
        }
    }
}

/** Dot-separated metadata line, skipping anything absent. */
@Composable
private fun MetaLine(parts: List<String>) {
    if (parts.isEmpty()) return
    Text(
        text = parts.joinToString("  ·  "),
        style = MaterialTheme.typography.titleSmall,
        color = OndaOnSurfaceMuted,
    )
}
