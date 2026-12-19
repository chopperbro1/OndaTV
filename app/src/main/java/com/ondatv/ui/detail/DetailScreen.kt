package com.ondatv.ui.detail

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.ondatv.data.model.EpgListing
import com.ondatv.data.model.Episode
import com.ondatv.data.repo.PlaybackKeys
import com.ondatv.ui.common.ArtworkImage
import com.ondatv.ui.common.LiveBadge
import com.ondatv.ui.common.OndaButton
import com.ondatv.ui.common.OndaButtonVariant
import com.ondatv.ui.common.OndaDivider
import com.ondatv.ui.common.OndaSurfaceCard
import com.ondatv.ui.common.ProgressStripe
import com.ondatv.ui.common.SectionHeader
import com.ondatv.ui.common.StatusMessage
import com.ondatv.ui.common.ambientBackground
import com.ondatv.ui.common.artworkShadow
import com.ondatv.ui.common.autoFocus
import com.ondatv.ui.common.focusLift
import com.ondatv.ui.common.focusLiftScaleOnly
import com.ondatv.ui.common.focusRing
import com.ondatv.ui.common.focusableCard
import com.ondatv.ui.common.hairlineBorder
import com.ondatv.ui.home.guideTimeFormat
import com.ondatv.ui.player.PlaybackRequest
import com.ondatv.ui.player.formatDuration
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaAccentBorder
import com.ondatv.ui.theme.OndaAccentSoft
import com.ondatv.ui.theme.OndaFocus
import com.ondatv.ui.theme.OndaGlass
import com.ondatv.ui.theme.OndaHairline
import com.ondatv.ui.theme.OndaHairlineStrong
import com.ondatv.ui.theme.OndaInk
import com.ondatv.ui.theme.OndaLive
import com.ondatv.ui.theme.OndaOnSurface
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaOnSurfaceSecondary
import com.ondatv.ui.theme.OndaRadius
import com.ondatv.ui.theme.OndaScrims
import com.ondatv.ui.theme.OndaSurface
import com.ondatv.ui.theme.OndaSurfaceElevated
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

    val backdropUrl = state.metadata?.backdropUrl
        ?: state.movie?.posterUrl
        ?: state.series?.posterUrl
    val isBackdropNative = state.metadata?.backdropUrl != null

    Box(
        Modifier
            .fillMaxSize()
            .ambientBackground()
    ) {
        if (!backdropUrl.isNullOrBlank()) {
            DetailBackdrop(url = backdropUrl, isBackdropNative = isBackdropNative)
        }

        when {
            state.isLoading -> StatusMessage(text = "Loading…")

            state.error != null -> StatusMessage(
                text = "Unavailable",
                detail = state.error,
                icon = Icons.Rounded.ErrorOutline,
                iconTint = OndaLive,
                action = {
                    OndaButton(
                        onClick = onBack,
                        variant = OndaButtonVariant.Primary,
                        modifier = Modifier.autoFocus(),
                    ) {
                        Text("Back")
                    }
                },
            )

            state.channel != null -> ChannelDetail(state, viewModel, onPlay)
            state.movie != null -> MovieDetail(state, viewModel, onPlay)
            state.series != null -> SeriesDetail(state, viewModel, onPlay)
        }
    }
}

/**
 * Dimmed artwork backdrop behind movie and series detail screens.
 *
 * Rendered via the existing Coil image loader and masked by two cheap linear
 * gradient scrims so text stays high-contrast without any runtime blur cost.
 */
@Composable
private fun DetailBackdrop(url: String, isBackdropNative: Boolean) {
    val context = LocalContext.current
    val request = remember(context, url) {
        ImageRequest.Builder(context)
            .data(url)
            .size(640, 360)
            .build()
    }
    Box(Modifier.fillMaxSize()) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = if (isBackdropNative) 0.30f else 0.14f,
            modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().background(OndaScrims.heroHorizontal))
        Box(Modifier.fillMaxSize().background(OndaScrims.heroVertical))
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
    val artworkShape = RoundedCornerShape(OndaRadius.lg)

    Row(
        Modifier
            .fillMaxSize()
            .padding(horizontal = Overscan.horizontal, vertical = Overscan.vertical),
        horizontalArrangement = Arrangement.spacedBy(36.dp),
    ) {
        Column(Modifier.width(340.dp)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .shadow(14.dp, artworkShape, clip = false)
                    .clip(artworkShape)
                    .background(
                        Brush.verticalGradient(listOf(OndaSurfaceElevated, OndaSurface))
                    )
                    .hairlineBorder(OndaHairlineStrong, artworkShape)
            ) {
                ArtworkImage(
                    url = channel.logoUrl,
                    contentDescription = channel.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(28.dp),
                )
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // Takes the width the Favorites button leaves, so the pair
                // still lines up with the artwork above.
                OndaButton(
                    onClick = { viewModel.channelRequest()?.let(onPlay) },
                    variant = OndaButtonVariant.Primary,
                    modifier = Modifier.weight(1f).autoFocus(),
                ) {
                    Text("Watch live")
                }
                FavoriteButton(state.isFavorite, viewModel::toggleFavorite)
            }
        }

        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiveBadge()
                Spacer(Modifier.width(12.dp))
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.headlineLarge,
                    color = OndaOnSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(22.dp))

            if (state.guide.isEmpty()) {
                OndaSurfaceCard(Modifier.fillMaxWidth()) {
                    Text(
                        text = "No guide data for this channel.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = OndaOnSurfaceMuted,
                    )
                }
            } else {
                SectionHeader("Guide")
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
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
    val shape = RoundedCornerShape(OndaRadius.md)
    // Focusable (nothing happens on OK), so the D-pad can walk down the list
    // and the list scrolls to follow: otherwise everything below the first
    // screenful could never be seen.
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (isNow) OndaSurfaceVariant.copy(alpha = 0.90f) else OndaSurface.copy(alpha = 0.72f))
            .focusRing(
                focused = focused,
                shape = shape,
                restingColor = if (isNow) OndaLive.copy(alpha = 0.40f) else OndaHairline,
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isNow) {
                Box(
                    Modifier
                        .width(3.dp)
                        .height(14.dp)
                        .clip(CircleShape)
                        .background(OndaLive)
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = clockFormat.format(listing.startMillis),
                style = MaterialTheme.typography.labelMedium,
                color = if (isNow) OndaLive else OndaOnSurfaceMuted,
                modifier = Modifier.width(if (isNow) 67.dp else 78.dp),
            )
            Text(
                text = listing.title,
                style = MaterialTheme.typography.titleSmall,
                color = if (isNow) OndaOnSurface else OndaOnSurfaceSecondary,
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
            Spacer(Modifier.height(9.dp))
            ProgressStripe(
                progress = listing.progressAt(now),
                color = OndaLive,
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
    val posterShape = RoundedCornerShape(OndaRadius.lg)

    Row(
        Modifier
            .fillMaxSize()
            .padding(horizontal = Overscan.horizontal, vertical = Overscan.vertical),
        horizontalArrangement = Arrangement.spacedBy(36.dp),
    ) {
        Box(
            Modifier
                .width(240.dp)
                .aspectRatio(2f / 3f)
                .shadow(16.dp, posterShape, clip = false)
                .clip(posterShape)
                .background(OndaSurfaceVariant)
                .hairlineBorder(OndaHairlineStrong, posterShape)
        ) {
            ArtworkImage(
                url = movie.posterUrl ?: state.metadata?.posterUrl,
                contentDescription = movie.name,
                modifier = Modifier.fillMaxSize(),
            )
        }

        val scroll = rememberScrollState()
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(scroll)
        ) {
            Text(
                text = movie.name,
                style = MaterialTheme.typography.headlineLarge,
                color = OndaOnSurface,
            )
            Spacer(Modifier.height(12.dp))
            // The provider's own values first, TMDB's only where it left a
            // gap: the provider's data describes the file that will actually
            // play, and a mismatched lookup describing a different cut of the
            // film is worse than a blank.
            val fetched = state.metadata
            MetaPills(
                listOfNotNull(
                    movie.releaseDate?.take(4) ?: fetched?.year,
                    movie.genre ?: fetched?.genres,
                    movie.durationSecs?.let { formatDuration(it * 1000L) },
                    (movie.rating.takeIf { it > 0 } ?: fetched?.rating)
                        ?.let { "★ %.1f".format(it) },
                )
            )

            Spacer(Modifier.height(22.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.resumeMs > 0) {
                    OndaButton(
                        onClick = { viewModel.movieRequest(resume = true)?.let(onPlay) },
                        variant = OndaButtonVariant.Primary,
                        modifier = Modifier.autoFocus(),
                    ) {
                        Text("Resume from ${formatDuration(state.resumeMs)}")
                    }
                    OndaButton(
                        onClick = { viewModel.movieRequest(resume = false)?.let(onPlay) },
                        variant = OndaButtonVariant.Secondary,
                    ) {
                        Text("Start over")
                    }
                } else {
                    OndaButton(
                        onClick = { viewModel.movieRequest(resume = false)?.let(onPlay) },
                        variant = OndaButtonVariant.Primary,
                        modifier = Modifier.autoFocus(),
                    ) {
                        Text("Play")
                    }
                }
                FavoriteButton(state.isFavorite, viewModel::toggleFavorite)
            }

            val plot = movie.plot?.takeIf { it.isNotBlank() }
            val borrowedPlot = plot == null
            val description = plot ?: fetched?.overview
            if (description != null || movie.director != null || movie.actors != null) {
                Spacer(Modifier.height(22.dp))
                ReadableTextBlock(scroll) { expanded ->
                    description?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyLarge,
                            color = OndaOnSurfaceSecondary,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (borrowedPlot) {
                            Spacer(Modifier.height(8.dp))
                            // Credited because TMDB's terms ask that it be, and
                            // because a viewer should know the description did not
                            // come from the stream they are about to watch.
                            Text(
                                text = "Description from The Movie Database",
                                style = MaterialTheme.typography.labelMedium,
                                color = OndaOnSurfaceMuted.copy(alpha = 0.72f),
                            )
                        }
                    }

                    if (movie.director != null || movie.actors != null) {
                        Spacer(Modifier.height(18.dp))
                        OndaDivider()
                        Spacer(Modifier.height(14.dp))
                    }

                    movie.director?.let {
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
                            // The whole cast once the viewer has moved here to read it.
                            maxLines = if (expanded) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The plot and credits of a movie as one focusable block, so the D-pad can
 * reach text that runs below the screen. While it has focus, Down and Up
 * scroll [scroll] (the page) a step at a time; at either end they move
 * focus on as usual. Its content is told when it is focused, to show
 * anything it shortens in full.
 */
@Composable
private fun ReadableTextBlock(
    scroll: androidx.compose.foundation.ScrollState,
    content: @Composable (expanded: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val shape = RoundedCornerShape(OndaRadius.md)
    Column(
        Modifier
            .fillMaxWidth()
            .focusRing(focused = focused, shape = shape, restingColor = Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> if (scroll.canScrollForward) {
                        scope.launch { scroll.animateScrollBy(TEXT_SCROLL_STEP_PX) }
                        true
                    } else {
                        false
                    }
                    Key.DirectionUp -> if (scroll.value > 0) {
                        scope.launch { scroll.animateScrollBy(-TEXT_SCROLL_STEP_PX) }
                        true
                    } else {
                        false
                    }
                    else -> false
                }
            }
            .focusable()
            .padding(horizontal = 6.dp, vertical = 6.dp)
    ) {
        content(focused)
    }
}

private const val TEXT_SCROLL_STEP_PX = 240f

@Composable
private fun SeriesDetail(
    state: DetailUiState,
    viewModel: DetailViewModel,
    onPlay: (PlaybackRequest) -> Unit,
) {
    val series = state.series ?: return
    val posterShape = RoundedCornerShape(OndaRadius.lg)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Overscan.horizontal, vertical = Overscan.vertical)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Box(
                Modifier
                    .width(142.dp)
                    .aspectRatio(2f / 3f)
                    .shadow(14.dp, posterShape, clip = false)
                    .clip(posterShape)
                    .background(OndaSurfaceVariant)
                    .hairlineBorder(OndaHairlineStrong, posterShape)
            ) {
                ArtworkImage(
                    // A provider with no artwork at all is common; the
                    // fetched poster is better than an empty grey well.
                    url = series.posterUrl ?: state.metadata?.posterUrl,
                    contentDescription = series.name,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Column(Modifier.weight(1f)) {
                Text(
                    text = series.name,
                    style = MaterialTheme.typography.headlineLarge,
                    color = OndaOnSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                val fetched = state.metadata
                MetaPills(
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
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = OndaOnSurfaceSecondary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (borrowedPlot) {
                        Spacer(Modifier.height(5.dp))
                        Text(
                            text = "Description from TheTVDB",
                            style = MaterialTheme.typography.labelMedium,
                            color = OndaOnSurfaceMuted.copy(alpha = 0.72f),
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                // Above the season and episode rows, so Up from the episodes reaches it.
                // Takes focus while there are no episodes to focus — loading,
                // failed or none listed — so the remote is never left dead.
                FavoriteButton(
                    state.isFavorite,
                    viewModel::toggleFavorite,
                    modifier = if (state.episodes.isEmpty()) Modifier.autoFocus() else Modifier,
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        when {
            state.episodes.isEmpty() && state.episodesError != null -> Text(
                text = "Could not load the episodes. ${state.episodesError}",
                style = MaterialTheme.typography.bodyMedium,
                color = OndaOnSurfaceMuted,
            )

            state.episodes.isEmpty() && state.episodesLoading -> Text(
                text = "Loading episodes…",
                style = MaterialTheme.typography.bodyMedium,
                color = OndaOnSurfaceMuted,
            )

            state.episodes.isEmpty() -> Text(
                text = "No episodes are listed for this series.",
                style = MaterialTheme.typography.bodyMedium,
                color = OndaOnSurfaceMuted,
            )

            else -> {
                if (state.seasons.size > 1) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        items(state.seasons) { season ->
                            SeasonChip(
                                season = season,
                                selected = season == (state.selectedSeason ?: state.seasons.first()),
                                onClick = { viewModel.selectSeason(season) },
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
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
                    contentPadding = PaddingValues(vertical = 6.dp),
                ) {
                    itemsIndexed(
                        items = state.episodesInSelectedSeason,
                        key = { index, episode -> "${episode.episodeId}#$index" },
                    ) { _, episode ->
                        val savedMs = state.episodeProgressMs[PlaybackKeys.of(episode)] ?: 0L
                        val durationMs = (episode.durationSecs ?: 0) * 1000L
                        val progress = if (savedMs > 0L && durationMs > 0L) {
                            (savedMs.toFloat() / durationMs).coerceIn(0f, 1f)
                        } else {
                            null
                        }
                        EpisodeCard(
                            episode = episode,
                            progress = progress,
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
private fun FavoriteButton(isFavorite: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    OndaButton(
        onClick = onToggle,
        variant = if (isFavorite) OndaButtonVariant.Selected else OndaButtonVariant.Secondary,
        modifier = modifier,
    ) {
        Text(if (isFavorite) "★ In Favorites" else "☆ Add to Favorites")
    }
}

@Composable
private fun SeasonChip(season: Int, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(OndaRadius.sm)
    val fill by animateColorAsState(
        targetValue = when {
            focused -> Color.White
            selected -> OndaAccentSoft
            else -> OndaGlass
        },
        animationSpec = tween(OndaFocus.durationMillis),
        label = "seasonFill",
    )
    val textColor by animateColorAsState(
        targetValue = when {
            focused -> OndaInk
            selected -> OndaOnSurface
            else -> OndaOnSurfaceMuted
        },
        animationSpec = tween(OndaFocus.durationMillis),
        label = "seasonText",
    )
    Box(
        Modifier
            .focusLift(focused, OndaFocus.buttonScale, OndaFocus.cardShadow, shape)
            .clip(shape)
            .background(fill)
            .focusRing(
                focused = focused,
                shape = shape,
                restingColor = if (selected) OndaAccentBorder else OndaHairline,
            )
            .focusableCard(onFocusChanged = { focused = it }, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(
            text = "Season $season",
            style = MaterialTheme.typography.titleSmall,
            color = textColor,
        )
    }
}

@Composable
private fun EpisodeCard(
    episode: Episode,
    progress: Float?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(OndaRadius.md)
    val titleColor by animateColorAsState(
        targetValue = if (focused) OndaOnSurface else OndaOnSurfaceSecondary,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "episodeTitle",
    )

    Column(
        Modifier
            .width(236.dp)
            .focusLiftScaleOnly(focused, OndaFocus.largeCardScale)
            .focusableCard(onFocusChanged = { focused = it }, onClick = onClick)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .artworkShadow(focused, OndaFocus.cardShadow, shape)
                .clip(shape)
                .background(OndaSurfaceVariant)
        ) {
            ArtworkImage(
                url = episode.stillUrl,
                contentDescription = episode.title,
                modifier = Modifier.fillMaxSize(),
            )
            Box(Modifier.fillMaxSize().background(OndaScrims.cardSheen))
            episode.durationSecs?.let { secs ->
                val pillShape = RoundedCornerShape(OndaRadius.xs)
                Text(
                    text = formatDuration(secs * 1000L),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(pillShape)
                        .background(Color.Black.copy(alpha = 0.72f))
                        .hairlineBorder(Color.White.copy(alpha = 0.14f), pillShape)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (progress != null && progress > 0f) {
                ProgressStripe(
                    progress = progress,
                    color = OndaAccent,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .focusRing(focused = focused, shape = shape, restingColor = OndaHairline)
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "${episode.episodeNum}. ${episode.title}",
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = titleColor,
        )
    }
}

/** Pill-style metadata tags, wrapping cleanly and skipping absent fields. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetaPills(parts: List<String>) {
    if (parts.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        parts.forEach { part ->
            val isRating = part.startsWith("★")
            val shape = RoundedCornerShape(OndaRadius.sm)
            Box(
                Modifier
                    .clip(shape)
                    .background(if (isRating) OndaAccentSoft else OndaSurfaceElevated.copy(alpha = 0.85f))
                    .hairlineBorder(
                        color = if (isRating) OndaAccentBorder else OndaHairlineStrong,
                        shape = shape,
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = part,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isRating) OndaAccent else OndaOnSurfaceSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
