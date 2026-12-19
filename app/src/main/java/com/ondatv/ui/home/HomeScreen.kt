package com.ondatv.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ondatv.data.model.ContentKind
import com.ondatv.data.model.WatchProgress
import com.ondatv.data.repo.CategoryClassifier
import com.ondatv.data.repo.LiveBucket
import com.ondatv.data.repo.SyncState
import com.ondatv.data.settings.LiveViewMode
import com.ondatv.ui.common.AmbientBackground
import com.ondatv.ui.common.ChannelCard
import com.ondatv.ui.common.OndaButton
import com.ondatv.ui.common.OndaButtonVariant
import com.ondatv.ui.common.OndaMark
import com.ondatv.ui.common.OndaSpinner
import com.ondatv.ui.common.PosterCard
import com.ondatv.ui.common.SectionHeader
import com.ondatv.ui.common.StatusMessage
import com.ondatv.ui.common.cardMeta
import com.ondatv.ui.common.focusLift
import com.ondatv.ui.common.focusRing
import com.ondatv.ui.common.focusableCard
import com.ondatv.ui.common.hairlineBorder
import com.ondatv.ui.common.primaryGenre
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaAccentBorder
import com.ondatv.ui.theme.OndaAccentSoft
import com.ondatv.ui.theme.OndaFocus
import com.ondatv.ui.theme.OndaGlass
import com.ondatv.ui.theme.OndaHairline
import com.ondatv.ui.theme.OndaInk
import com.ondatv.ui.theme.OndaLive
import com.ondatv.ui.theme.OndaLiveSoft
import com.ondatv.ui.theme.OndaMetrics
import com.ondatv.ui.theme.OndaOnSurface
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaRadius
import com.ondatv.ui.theme.OndaScrims
import com.ondatv.ui.theme.OndaSurface
import com.ondatv.ui.theme.OndaSurfaceElevated
import com.ondatv.ui.theme.Overscan
import kotlinx.coroutines.launch

/** Where a tile press should take the user. */
sealed interface BrowseDestination {
    data class Channel(val streamId: Int) : BrowseDestination

    /** Play a live channel immediately, without its detail screen (the guide). */
    data class ChannelNow(val streamId: Int) : BrowseDestination
    data class Movie(val streamId: Int) : BrowseDestination
    data class Series(val seriesId: Int) : BrowseDestination
    data class ResumeKey(val mediaKey: String) : BrowseDestination
}

/**
 * The main browse screen: section tabs across the top, category list down the
 * left, content grid filling the rest.
 *
 * The layout follows what a remote can actually drive. Three nested focus
 * regions — tabs, categories, grid — each navigable with one axis of the
 * D-pad, so "up" always means tabs and "left" always means categories, no
 * matter how deep into the grid the user is.
 */
@Composable
fun HomeScreen(
    viewModel: BrowseViewModel,
    playlistId: Long,
    onNavigate: (BrowseDestination) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(playlistId) { viewModel.bind(playlistId) }

    // Where focus last was on this screen: a nav tab ("nav:<index>") or a
    // grid row ("tile:<row key>"). Saveable, so it outlives a trip to a
    // detail screen or the player, when this composition is torn down.
    //
    // Without it, coming back put focus on the first focusable element —
    // the Live TV tab — whichever section the viewer was in, one OK press
    // away from switching sections. The same happened when OK on a section
    // header narrowed the grid: the header holding focus was removed, and
    // focus fell back to Live TV.
    var lastFocus by rememberSaveable { mutableStateOf<String?>(null) }
    // Not saveable: a fresh composition — first launch, or coming back — is
    // exactly when focus has to be put somewhere on purpose.
    var restorePending by remember { mutableStateOf(true) }
    val navRequesters = remember { List(NAV_COUNT) { FocusRequester() } }

    LaunchedEffect(restorePending, lastFocus) {
        if (!restorePending) return@LaunchedEffect
        val target = lastFocus
        // Grid targets are resolved by BrowseGrid once its rows exist.
        if (target != null && target.startsWith(FOCUS_TILE)) return@LaunchedEffect
        val index = target?.removePrefix(FOCUS_NAV)?.toIntOrNull() ?: navIndexOf(state.kind)
        withFrameNanos { }
        runCatching { navRequesters[index].requestFocus() }
        restorePending = false
    }

    AmbientBackground(Modifier.fillMaxSize()) {
      Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(OndaScrims.topBar)
                .padding(top = Overscan.vertical, bottom = 14.dp)
        ) {
            TopNav(
                selected = state.kind,
                onSelect = viewModel::selectKind,
                onOpenSearch = onOpenSearch,
                onOpenSettings = onOpenSettings,
                requesters = navRequesters,
                // Focus reports are ignored while a restore is pending: the
                // fallback focus Compose hands out in the meantime (Live TV) must
                // not overwrite the target being restored.
                onFocused = { index -> if (!restorePending) lastFocus = FOCUS_NAV + index },
                modifier = Modifier.padding(horizontal = Overscan.horizontal),
            )

            SyncBanner(
                syncState = state.syncState,
                modifier = Modifier.padding(horizontal = Overscan.horizontal),
            )
        }

        Row(Modifier.fillMaxSize()) {
            val railModifier = Modifier
                .width(OndaMetrics.railWidth)
                .fillMaxHeight()
                .padding(start = Overscan.horizontal)
            if (state.kind == ContentKind.LIVE) {
                // Generalized buckets over the provider's raw categories:
                // News/Sports/Movies/… derived from category names, so
                // 300 provider spellings collapse to a handful of entries.
                val buckets = remember(state.categories) {
                    val present = state.categories
                        .map { CategoryClassifier.bucketFor(it.name) }
                        .toSet()
                    LiveBucket.entries.filter { it in present }
                }
                BucketRail(
                    buckets = buckets,
                    selected = state.liveBucket,
                    favoritesOnly = state.favoritesOnly,
                    onSelect = viewModel::selectBucket,
                    onSelectFavorites = viewModel::selectFavorites,
                    modifier = railModifier,
                )
            } else {
                CategoryRail(
                    categories = state.categories,
                    selectedId = state.selectedCategoryId,
                    favoritesOnly = state.favoritesOnly,
                    onSelect = viewModel::selectCategory,
                    onSelectFavorites = viewModel::selectFavorites,
                    modifier = railModifier,
                )
            }

            Spacer(Modifier.width(12.dp))
            Box(
                Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .padding(bottom = Overscan.vertical)
                    .background(OndaHairline)
            )
            Spacer(Modifier.width(16.dp))

            Column(Modifier.fillMaxSize()) {
                if (state.kind == ContentKind.LIVE) {
                    val switcherShape = RoundedCornerShape(OndaRadius.md)
                    Row(
                        Modifier
                            .padding(bottom = 10.dp)
                            .clip(switcherShape)
                            .background(OndaSurface.copy(alpha = 0.72f))
                            .hairlineBorder(OndaHairline, switcherShape)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        NavChip(
                            label = "Guide",
                            selected = state.liveViewMode == LiveViewMode.GUIDE,
                            compact = true,
                        ) {
                            viewModel.setLiveViewMode(LiveViewMode.GUIDE)
                        }
                        NavChip(
                            label = "Cards",
                            selected = state.liveViewMode == LiveViewMode.CARDS,
                            compact = true,
                        ) {
                            viewModel.setLiveViewMode(LiveViewMode.CARDS)
                        }
                    }
                }

            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    // A button on an empty or failed section is not worth
                    // restoring to — it may be gone by the time the viewer
                    // comes back — so the section's own tab takes over.
                    .onFocusChanged {
                        if (it.hasFocus && !restorePending && state.items.isEmpty()) {
                            lastFocus = null
                        }
                    },
            ) {
                when {
                    state.isLoading && state.items.isEmpty() ->
                        StatusMessage(text = "Loading…")

                    state.error != null && state.items.isEmpty() -> {
                        // No grid, so no tile to restore to: the tab takes it.
                        LaunchedEffect(Unit) {
                            if (restorePending) lastFocus = null
                        }
                        StatusMessage(
                            text = "Could not load this section",
                            detail = state.error,
                            icon = Icons.Rounded.ErrorOutline,
                            iconTint = OndaLive,
                            action = {
                                OndaButton(
                                    onClick = viewModel::refresh,
                                    variant = OndaButtonVariant.Primary,
                                ) { Text("Refresh catalogue") }
                            },
                        )
                    }

                    // Before the two branches below: the catalogue is fine, so
                    // neither a re-sync nor the language filter is the first
                    // thing to suggest.
                    state.favoritesOnly && state.items.isEmpty() -> {
                        // Coming back from removing the last favourite, the tile
                        // to restore focus to is gone and no grid is composed to
                        // say so. Fall back to the section's tab here instead.
                        LaunchedEffect(Unit) {
                            if (restorePending) lastFocus = null
                        }
                        val message = favoritesEmptyMessage(state)
                        StatusMessage(
                            text = message.title,
                            detail = message.detail,
                            icon = Icons.Rounded.StarOutline,
                            action = {
                                OndaButton(
                                    onClick = {
                                        viewModel.showAll()
                                        // This button goes away with the empty
                                        // state, so hand its focus to the
                                        // section's tab rather than lose it.
                                        lastFocus = null
                                        restorePending = true
                                    },
                                    variant = OndaButtonVariant.Primary,
                                ) { Text("Show all") }
                            },
                        )
                    }

                    state.items.isEmpty() && state.activeLanguage != null -> {
                        LaunchedEffect(Unit) {
                            if (restorePending) lastFocus = null
                        }
                        StatusMessage(
                            text = "Nothing here in ${languageName(state.activeLanguage)}",
                            detail = "The language filter in Settings leaves nothing to show in this section.",
                            icon = Icons.Rounded.Translate,
                            action = {
                                OndaButton(
                                    onClick = onOpenSettings,
                                    variant = OndaButtonVariant.Primary,
                                ) { Text("Open Settings") }
                            },
                        )
                    }

                    state.items.isEmpty() -> {
                        LaunchedEffect(Unit) {
                            if (restorePending) lastFocus = null
                        }
                        StatusMessage(
                            text = "Nothing here yet",
                            detail = "This section is empty. Refresh the catalogue to fetch it again.",
                            icon = Icons.Rounded.Tv,
                            action = {
                                OndaButton(
                                    onClick = viewModel::refresh,
                                    variant = OndaButtonVariant.Primary,
                                ) { Text("Refresh catalogue") }
                            },
                        )
                    }

                    state.kind == ContentKind.LIVE && state.liveViewMode == LiveViewMode.GUIDE ->
                        GuideGrid(
                            state = state,
                            onLoadMore = viewModel::loadMore,
                            onNavigate = onNavigate,
                            onShiftWindow = { viewModel.shiftGuideWindow(it) },
                            onShowCards = { viewModel.setLiveViewMode(LiveViewMode.CARDS) },
                            restoreTarget = lastFocus
                                ?.takeIf { restorePending && it.startsWith(FOCUS_TILE) },
                            onRowFocused = { key ->
                                if (!restorePending) lastFocus = FOCUS_TILE + key
                            },
                            onRestored = { restored ->
                                if (restored) restorePending = false else lastFocus = null
                            },
                        )

                    else -> BrowseGrid(
                        state = state,
                        onLoadMore = viewModel::loadMore,
                        onNavigate = onNavigate,
                        restoreTarget = lastFocus
                            ?.takeIf { restorePending && it.startsWith(FOCUS_TILE) },
                        onRowFocused = { key ->
                            if (!restorePending) lastFocus = FOCUS_TILE + key
                        },
                        onRestored = { restored ->
                            // A row that is gone (filtered out, re-synced)
                            // falls back to the section's own tab.
                            if (restored) restorePending = false else lastFocus = null
                        },
                    )
                }
            }
            }
        }
    }
  }
}

@Composable
private fun TopNav(
    selected: ContentKind,
    onSelect: (ContentKind) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    requesters: List<FocusRequester>,
    onFocused: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Five buttons of equal width sharing the bar evenly, rather than text
    // sitting loose with a gap punched before Search. `weight(1f)` on each is
    // what keeps them even as the labels change length.
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(NAV_GAP),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OndaMark(size = 34.dp)
        Spacer(Modifier.width(4.dp))
        val chip = { index: Int ->
            Modifier.weight(1f).focusRequester(requesters[index])
        }
        NavChip("Live TV", selected == ContentKind.LIVE, chip(0), onFocused = { onFocused(0) }) {
            onSelect(ContentKind.LIVE)
        }
        NavChip("Movies", selected == ContentKind.MOVIE, chip(1), onFocused = { onFocused(1) }) {
            onSelect(ContentKind.MOVIE)
        }
        NavChip("Series", selected == ContentKind.SERIES, chip(2), onFocused = { onFocused(2) }) {
            onSelect(ContentKind.SERIES)
        }
        NavChip("Search", false, chip(3), onFocused = { onFocused(3) }, onClick = onOpenSearch)
        NavChip("Settings", false, chip(4), onFocused = { onFocused(4) }, onClick = onOpenSettings)
    }
}

/** Gap between the nav buttons. */
private val NAV_GAP = 10.dp

/** Live TV, Movies, Series, Search, Settings. */
private const val NAV_COUNT = 5

private const val FOCUS_NAV = "nav:"
private const val FOCUS_TILE = "tile:"

/** Restore target meaning "the first tile of the grid", whatever its key. */

/** The nav tab index of a section. */
private fun navIndexOf(kind: ContentKind): Int = when (kind) {
    ContentKind.LIVE -> 0
    ContentKind.MOVIE -> 1
    ContentKind.SERIES -> 2
}

/** "French" for "fr"; the code itself if the platform has no name for it. */
private fun languageName(code: String?): String =
    code?.let { java.util.Locale.forLanguageTag(it).displayLanguage.ifBlank { it } }.orEmpty()

internal data class EmptyMessage(val title: String, val detail: String)

/**
 * What an empty Favorites list says: that the language filter hides the
 * favourites there are, or else how to add one.
 *
 * Judged by the favourite keys, which are not filtered by language as the
 * list is.
 */
internal fun favoritesEmptyMessage(state: BrowseUiState): EmptyMessage {
    val prefix = when (state.kind) {
        ContentKind.LIVE -> "live"
        ContentKind.MOVIE -> "movie"
        ContentKind.SERIES -> "series"
    } + ":${state.playlist?.id}:"
    val hasFavorites = state.favoriteMediaKeys.any { it.startsWith(prefix) }
    return if (hasFavorites && state.activeLanguage != null) {
        EmptyMessage(
            title = "No favorites in ${languageName(state.activeLanguage)}",
            detail = "You have favorites in this section, but the language filter in Settings hides them.",
        )
    } else {
        EmptyMessage(title = "No favorites yet", detail = favoritesHint(state.kind))
    }
}

/**
 * How to add a favourite in this section, for its empty Favorites list.
 *
 * Live TV names the cards because OK in the guide plays the channel straight
 * away, without the detail screen the Favorites button is on.
 */
private fun favoritesHint(kind: ContentKind): String {
    val open = when (kind) {
        ContentKind.LIVE -> "Open a channel from Cards"
        ContentKind.MOVIE -> "Open a film"
        ContentKind.SERIES -> "Open a series"
    }
    return "$open and choose Add to Favorites, and it will show up here."
}

/**
 * A tab, drawn as a button rather than as loose text.
 *
 * Three states, and each is a real surface, which is easier to read across
 * a room than a transparent label was. Like [com.ondatv.ui.common.GlassButton]
 * it rests on a translucent wash over the backdrop and inverts to a **solid
 * white fill with black text** on focus, never to an accent colour. A selected-but-unfocused tab sits
 * between the two, so the current section stays legible once focus has moved
 * down into the grid.
 */
@Composable
private fun NavChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onFocused: () -> Unit = {},
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(if (compact) OndaRadius.sm else OndaMetrics.cornerRadius)
    val fill by animateColorAsState(
        targetValue = when {
            focused -> Color.White
            selected -> OndaAccentSoft
            else -> if (compact) Color.Transparent else OndaGlass
        },
        animationSpec = tween(OndaFocus.durationMillis),
        label = "navFill",
    )
    val textColor by animateColorAsState(
        targetValue = when {
            focused -> OndaInk
            selected -> OndaOnSurface
            else -> OndaOnSurfaceMuted
        },
        animationSpec = tween(OndaFocus.durationMillis),
        label = "navText",
    )
    val restingBorder = when {
        selected -> OndaAccentBorder
        compact -> Color.Transparent
        else -> OndaHairline
    }

    Box(
        modifier
            .focusLift(
                focused = focused,
                scale = if (compact) 1.03f else OndaFocus.buttonScale,
                elevation = OndaFocus.buttonShadow,
                shape = shape,
            )
            .height(if (compact) 34.dp else OndaMetrics.buttonHeight)
            .clip(shape)
            .background(fill)
            .focusRing(focused = focused, shape = shape, restingColor = restingBorder)
            .focusableCard(
                onFocusChanged = {
                    focused = it
                    if (it) onFocused()
                },
                onClick = onClick,
            )
            .padding(horizontal = if (compact) 16.dp else 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = textColor,
        )
        if (selected && !focused && !compact) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 4.dp)
                    .width(22.dp)
                    .height(2.5.dp)
                    .clip(CircleShape)
                    .background(OndaAccent)
            )
        }
    }
}

/** A one-line sync status, shown only while something is happening. */
@Composable
private fun SyncBanner(syncState: SyncState, modifier: Modifier = Modifier) {
    val text = when (syncState) {
        is SyncState.Running -> syncState.step.let { step ->
            syncState.fraction
                ?.let { "$step… ${(it * 100).toInt()}%" }
                ?: "$step…"
        }
        is SyncState.Failed -> "Catalogue sync failed: ${syncState.message}"
        else -> null
    } ?: return

    val failed = syncState is SyncState.Failed
    val shape = RoundedCornerShape(OndaRadius.sm)
    Row(
        modifier = modifier
            .padding(top = 10.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(if (failed) OndaLiveSoft else OndaSurfaceElevated.copy(alpha = 0.84f))
            .hairlineBorder(
                color = if (failed) OndaLive.copy(alpha = 0.35f) else OndaHairline,
                shape = shape,
            )
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (failed) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = OndaLive,
                modifier = Modifier.size(14.dp),
            )
        } else {
            OndaSpinner(size = 14.dp, strokeWidth = 1.8.dp)
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (failed) OndaOnSurface else OndaOnSurfaceMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Position of the selected row in a rail, which opens with two fixed rows:
 * "All" (0) and "Favorites" (1), then its own entries from 2.
 *
 * [entryIndex] is the selection's place among those entries, or -1 for none.
 * That is also what a selected entry gives once a re-sync has removed it, and
 * it lands on "All" as well. It has to be checked rather than left to the
 * arithmetic, which would turn -1 into the Favorites row.
 */
internal fun railIndexOf(favoritesOnly: Boolean, entryIndex: Int): Int = when {
    favoritesOnly -> 1
    entryIndex < 0 -> 0
    else -> entryIndex + 2
}

private fun selectedRequesterIf(selected: Boolean, requester: FocusRequester): Modifier =
    if (selected) Modifier.focusRequester(requester) else Modifier

/**
 * Makes the category rail behave as a remote user expects from a selection.
 *
 * Without this the rail opened scrolled to the top whatever was selected, so
 * a category picked further down was off screen, and focus arriving from the
 * grid landed on whichever entry happened to be nearest, not on the selected
 * one.
 *
 * - The selected entry is scrolled into view when the selection changes.
 * - Focus arriving in the rail from outside moves on to the selected entry
 *   when it is on screen.
 * - Leaving the rail scrolls the selected entry back into view, so the next
 *   arrival lands on it even if the viewer had scrolled away without picking.
 * - Focus stays here after a pick. Reloading the list rebuilds the Live guide,
 *   which focuses its first programme when it opens, and that used to pull the
 *   viewer out of the rail on every bucket. Only the D-pad takes focus out of
 *   the rail now; a plain `requestFocus()` elsewhere (direction Enter) does not.
 * - A pick that came by touch brings focus along. A tap does not focus the row
 *   it lands on, so focus was still in the list the pick was about to empty.
 *
 * The [requester] must be on the selected entry only. [picked] holds whether
 * the rail itself asked for the next selection change: a change from elsewhere
 * (switching section) must not pull focus here.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Modifier.enterAtSelected(
    listState: LazyListState,
    selectedIndex: Int,
    requester: FocusRequester,
    picked: BooleanArray,
): Modifier {
    val scope = rememberCoroutineScope()
    val hadFocus = remember { booleanArrayOf(false) }
    fun selectedVisible() =
        listState.layoutInfo.visibleItemsInfo.any { it.index == selectedIndex }
    LaunchedEffect(selectedIndex) {
        if (!selectedVisible()) listState.scrollToItem(selectedIndex)
        if (picked[0]) {
            picked[0] = false
            withFrameNanos { }
            runCatching { requester.requestFocus() }
        }
    }
    return onFocusChanged {
        val arrived = it.hasFocus && !hadFocus[0]
        hadFocus[0] = it.hasFocus
        when {
            arrived && selectedVisible() ->
                scope.launch { runCatching { requester.requestFocus() } }
            !it.hasFocus && !selectedVisible() ->
                scope.launch { listState.animateScrollToItem(selectedIndex) }
        }
    }
        .focusProperties {
            exit = { direction ->
                if (direction == FocusDirection.Enter) FocusRequester.Cancel else FocusRequester.Default
            }
        }
        .focusGroup()
}

@Composable
private fun CategoryRail(
    categories: List<com.ondatv.data.model.Category>,
    selectedId: String?,
    favoritesOnly: Boolean,
    onSelect: (String?) -> Unit,
    onSelectFavorites: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val selectedRequester = remember { FocusRequester() }
    val selectedIndex = railIndexOf(favoritesOnly, categories.indexOfFirst { it.id == selectedId })
    val allSelected = !favoritesOnly && selectedId == null
    val picked = remember { booleanArrayOf(false) }
    val pick = { id: String? ->
        // Leaving Favorites is a change even for "All", whose id is the same
        // null that Favorites leaves in [selectedId].
        picked[0] = favoritesOnly || id != selectedId
        onSelect(id)
    }
    val pickFavorites = {
        picked[0] = !favoritesOnly
        onSelectFavorites()
    }
    LazyColumn(
        state = listState,
        modifier = modifier.enterAtSelected(listState, selectedIndex, selectedRequester, picked),
        contentPadding = PaddingValues(bottom = Overscan.vertical),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item(key = "all") {
            CategoryRow(
                "All",
                allSelected,
                selectedRequesterIf(allSelected, selectedRequester),
            ) { pick(null) }
        }
        item(key = "favorites") {
            FavoritesRow(favoritesOnly, selectedRequester, pickFavorites)
        }
        items(categories, key = { "cat:${it.id}" }) { category ->
            CategoryRow(
                category.name,
                selectedId == category.id,
                selectedRequesterIf(selectedId == category.id, selectedRequester),
            ) { pick(category.id) }
        }
    }
}

/**
 * The Live TV counterpart of [CategoryRail]: the same rows and focus handling
 * over generalized buckets, where a null selection is "All".
 *
 * Beside it rather than merged with it: everything worth sharing already is
 * ([CategoryRow], [enterAtSelected]), and a common rail would only trade these
 * few lines for id, label and key parameters.
 */
@Composable
private fun BucketRail(
    buckets: List<LiveBucket>,
    selected: LiveBucket?,
    favoritesOnly: Boolean,
    onSelect: (LiveBucket?) -> Unit,
    onSelectFavorites: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val selectedRequester = remember { FocusRequester() }
    val selectedIndex = railIndexOf(favoritesOnly, buckets.indexOfFirst { it == selected })
    val allSelected = !favoritesOnly && selected == null
    val picked = remember { booleanArrayOf(false) }
    val pick = { bucket: LiveBucket? ->
        // As in [CategoryRail]: Favorites leaves the bucket null, like "All".
        picked[0] = favoritesOnly || bucket != selected
        onSelect(bucket)
    }
    val pickFavorites = {
        picked[0] = !favoritesOnly
        onSelectFavorites()
    }
    LazyColumn(
        state = listState,
        modifier = modifier.enterAtSelected(listState, selectedIndex, selectedRequester, picked),
        contentPadding = PaddingValues(bottom = Overscan.vertical),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item(key = "all") {
            CategoryRow(
                "All",
                allSelected,
                selectedRequesterIf(allSelected, selectedRequester),
            ) { pick(null) }
        }
        item(key = "favorites") {
            FavoritesRow(favoritesOnly, selectedRequester, pickFavorites)
        }
        items(buckets, key = { "bucket:${it.name}" }) { bucket ->
            CategoryRow(
                bucket.label,
                selected == bucket,
                selectedRequesterIf(selected == bucket, selectedRequester),
            ) { pick(bucket) }
        }
    }
}

/**
 * The Favorites entry of either rail, directly under "All".
 *
 * Always there, even with nothing favourited: an entry that appeared only
 * after the first favourite would never tell the viewer it exists, and the
 * empty list behind it explains how to fill it.
 */
@Composable
private fun FavoritesRow(selected: Boolean, requester: FocusRequester, onPick: () -> Unit) {
    CategoryRow("★ Favorites", selected, selectedRequesterIf(selected, requester), onPick)
}

@Composable
private fun CategoryRow(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(OndaMetrics.rowCornerRadius)
    val background by animateColorAsState(
        targetValue = when {
            focused -> Color.White
            selected -> OndaAccentSoft
            else -> Color.Transparent
        },
        animationSpec = tween(OndaFocus.durationMillis),
        label = "categoryFill",
    )
    val textColor by animateColorAsState(
        targetValue = when {
            focused -> OndaInk
            selected -> OndaOnSurface
            else -> OndaOnSurfaceMuted
        },
        animationSpec = tween(OndaFocus.durationMillis),
        label = "categoryText",
    )
    Row(
        modifier
            .fillMaxWidth()
            // Compact rows with a quiet light focus highlight and no scale or
            // shadow — the category rail is the one place the lift is
            // suppressed, so a long list scrolls without jostling.
            .clip(shape)
            .background(background)
            .then(
                if (selected && !focused) Modifier.hairlineBorder(OndaAccentBorder, shape) else Modifier
            )
            .focusableCard(onFocusChanged = { focused = it }, onClick = onClick)
            .padding(horizontal = OndaMetrics.rowHPadding, vertical = OndaMetrics.rowVPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected && !focused) {
            Box(
                Modifier
                    .width(3.dp)
                    .height(14.dp)
                    .clip(CircleShape)
                    .background(OndaAccent)
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = textColor,
        )
    }
}

/**
 * The content grid.
 *
 * Live TV gets wide 16:9 channel tiles, Movies and Series get 2:3 posters, so
 * the column count differs per section. Both are a single
 * [LazyVerticalGrid] — not a row-of-rows — because a flat grid is what a
 * D-pad can traverse predictably in two dimensions.
 *
 * Continue Watching is a full-width item *inside* this grid rather than a
 * sibling above it. As a sibling it stayed pinned while the catalogue
 * scrolled underneath, permanently eating a band of the screen; as the first
 * grid item it scrolls away with everything else, and the catalogue gets the
 * whole height once it is out of view.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun BrowseGrid(
    state: BrowseUiState,
    onLoadMore: () -> Unit,
    onNavigate: (BrowseDestination) -> Unit,
    restoreTarget: String?,
    onRowFocused: (String) -> Unit,
    onRestored: (Boolean) -> Unit,
) {
    // Remembered on exactly what it reads. The state also changes for sync
    // progress, metadata merges and the guide, and regrouping every loaded
    // tile for each of those is wasted work once thousands have loaded.
    val rows = remember(
        state.items,
        state.categories,
        state.favoriteMediaKeys,
        state.continueWatching,
        state.selectedCategoryId,
        state.favoritesOnly,
        state.kind,
    ) { buildGridRows(state) }
    val gridState = rememberLazyGridState()
    val columns = if (state.kind == ContentKind.LIVE) 4 else 6

    // Focus restoration, one shot per request. The requester is attached only
    // to the row being restored, never permanently: a lazy item that always
    // claims focus would yank the viewer back to it whenever scrolling
    // recomposed it.
    val restoreRequester = remember { FocusRequester() }
    val restoreKey = restoreTarget?.removePrefix(FOCUS_TILE)
    LaunchedEffect(restoreTarget, rows.size) {
        if (restoreTarget == null) return@LaunchedEffect
        val index = rows.indexOfFirst { it.key == restoreKey }
        if (index < 0) {
            onRestored(false)
            return@LaunchedEffect
        }
        if (gridState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
            gridState.scrollToItem(index)
        }
        withFrameNanos { }
        onRestored(runCatching { restoreRequester.requestFocus() }.isSuccess)
    }
    // Applied to every row's outermost element: records focus on it, and
    // carries the requester when it is the row being restored.
    fun rowModifier(key: String): Modifier =
        Modifier
            .then(if (key == restoreKey) Modifier.focusRequester(restoreRequester) else Modifier)
            .onFocusChanged { if (it.hasFocus) onRowFocused(key) }

    // Fetch the next page once the user is within two rows of the end, so the
    // grid never visibly runs out underneath them. The count is rows, which
    // include section headers — that is what the user actually scrolls through.
    LaunchedEffect(gridState, rows.size) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { lastVisible ->
                if (lastVisible >= rows.size - (columns * 2)) onLoadMore()
            }
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = gridState,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        contentPadding = PaddingValues(
            top = 6.dp,
            end = Overscan.horizontal,
            bottom = Overscan.vertical,
        ),
        // Down from the last row has nothing below it in the grid, so the
        // focus search used to escape to whatever sat lower on screen: a rail
        // entry, which changed the viewer's place for no reason. The bottom of
        // the grid is a wall. The search reaches this only after trying the
        // rows not yet composed, so a longer list still scrolls.
        modifier = Modifier
            .fillMaxSize()
            .focusProperties {
                exit = { direction ->
                    if (direction == FocusDirection.Down) FocusRequester.Cancel else FocusRequester.Default
                }
            }
            .focusGroup(),
    ) {
        gridItems(
            items = rows,
            key = { it.key },
            span = { row ->
                when (row) {
                    is GridRow.Carousel, is GridRow.Header -> GridItemSpan(maxLineSpan)
                    is GridRow.Tile -> GridItemSpan(1)
                }
            },
            contentType = { row ->
                when (row) {
                    is GridRow.Carousel -> "carousel"
                    is GridRow.Header -> "header"
                    is GridRow.Tile -> when (row.item) {
                        is BrowseItem.Channel -> "channel"
                        is BrowseItem.MovieItem -> "movie"
                        is BrowseItem.SeriesItem -> "series"
                    }
                }
            },
        ) { row ->
            when (row) {
                is GridRow.Carousel -> Column(rowModifier(row.key)) {
                    SectionHeader(row.title)
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(
                            top = 6.dp,
                            bottom = 6.dp,
                            end = Overscan.horizontal,
                        ),
                    ) {
                        items(row.items, key = { it.mediaKey }) { progress ->
                            val fetched = state.metadata[progress.mediaKey]
                            PosterCard(
                                title = progress.title,
                                imageUrl = progress.posterUrl ?: fetched?.posterUrl,
                                subtitle = fetched?.let {
                                    cardMeta(it.year, primaryGenre(it.genres))
                                },
                                rating = fetched?.rating,
                                progress = progress.fraction,
                                onClick = {
                                    onNavigate(BrowseDestination.ResumeKey(progress.mediaKey))
                                },
                            )
                        }
                    }
                }

                is GridRow.Header -> {
                    // Display-only. Headers used to be focusable, as a shortcut
                    // to the category in the rail, but that put a stop between
                    // every section: Down from the last row of tiles landed on
                    // a heading instead of the next tiles, and OK on one
                    // replaced the grid under the viewer. The rail already
                    // selects a category.
                    SectionHeader(row.title)
                }

                is GridRow.Tile -> when (val browseItem = row.item) {
                    is BrowseItem.Channel -> ChannelCard(
                        modifier = rowModifier(row.key),
                        name = browseItem.stream.name,
                        logoUrl = browseItem.stream.logoUrl,
                        channelNumber = browseItem.stream.num,
                        nowTitle = browseItem.now?.title,
                        nowProgress = browseItem.nowProgress,
                        onClick = {
                            onNavigate(BrowseDestination.Channel(browseItem.stream.streamId))
                        },
                    )

                    is BrowseItem.MovieItem -> PosterCard(
                        modifier = rowModifier(row.key),
                        title = browseItem.movie.name,
                        imageUrl = browseItem.movie.posterUrl ?: fetchedFor(state, browseItem),
                        subtitle = cardMeta(
                            browseItem.movie.releaseDate?.take(4)
                                ?: state.metadata[browseItem.mediaKey]?.year,
                            primaryGenre(
                                browseItem.movie.genre
                                    ?: state.metadata[browseItem.mediaKey]?.genres,
                            ),
                        ),
                        rating = browseItem.movie.rating.takeIf { it > 0 }
                            ?: state.metadata[browseItem.mediaKey]?.rating,
                        progress = browseItem.progress,
                        onClick = {
                            onNavigate(BrowseDestination.Movie(browseItem.movie.streamId))
                        },
                    )

                    is BrowseItem.SeriesItem -> PosterCard(
                        modifier = rowModifier(row.key),
                        title = browseItem.series.name,
                        imageUrl = browseItem.series.posterUrl ?: fetchedFor(state, browseItem),
                        subtitle = cardMeta(
                            browseItem.series.releaseDate?.take(4)
                                ?: state.metadata[browseItem.mediaKey]?.year,
                            primaryGenre(
                                browseItem.series.genre
                                    ?: state.metadata[browseItem.mediaKey]?.genres,
                            ),
                        ),
                        rating = browseItem.series.rating.takeIf { it > 0 }
                            ?: state.metadata[browseItem.mediaKey]?.rating,
                        onClick = {
                            onNavigate(BrowseDestination.Series(browseItem.series.seriesId))
                        },
                    )
                }
            }
        }
    }
}

/**
 * One row of the grid: a Continue Watching carousel, a section header, or a
 * single tile.
 */
internal sealed interface GridRow {
    val key: String

    /** A full-width horizontal carousel (Continue Watching). */
    data class Carousel(
        override val key: String,
        val title: String,
        val items: List<WatchProgress>,
    ) : GridRow

    /** A full-width section heading, not focusable. */
    data class Header(
        override val key: String,
        val title: String,
    ) : GridRow

    data class Tile(override val key: String, val item: BrowseItem) : GridRow
}

/** The category an item belongs to, or null when it has none. */
private fun BrowseItem.categoryIdOf(): String? = when (this) {
    is BrowseItem.Channel -> stream.categoryId
    is BrowseItem.MovieItem -> movie.categoryId
    is BrowseItem.SeriesItem -> series.categoryId
}

/**
 * Flattens the loaded items into grid rows.
 *
 * When the user picked a single category in the rail ([selectedCategoryId] is
 * non-null) the list is already filtered, so it renders flat as before. Under
 * "All" it is grouped: a Favorites section first, then one section per category
 * in the provider's `sortIndex` order. Items whose category is not in the list
 * still get a section rather than being dropped.
 *
 * Favourites are matched on [BrowseItem.favoriteKey], which live channels have
 * too, not on `mediaKey`, which is for metadata and which they lack.
 *
 * Under the rail's Favorites entry ([BrowseUiState.favoritesOnly]) the query
 * has already done the filtering, so only the tiles are returned: no headings,
 * and no Continue Watching, which is not limited to favourites.
 *
 * Sections are built from the loaded page. With 60-per-page paging a category's
 * section grows as more pages load, and a broad "All" view spreads its first
 * sections thinly — that is the price of paging the flat list. The rail remains
 * the precise filter.
 */
internal fun buildGridRows(state: BrowseUiState): List<GridRow> {
    if (state.favoritesOnly) return state.items.map { GridRow.Tile(it.key, it) }

    val rows = mutableListOf<GridRow>()
    if (state.continueWatching.isNotEmpty() && state.kind != ContentKind.LIVE) {
        rows += GridRow.Carousel(
            "continue-watching",
            "Continue watching",
            state.continueWatching,
        )
    }
    if (state.selectedCategoryId != null) {
        state.items.forEach { rows += GridRow.Tile(it.key, it) }
        return rows
    }

    val favorites = state.favoriteMediaKeys
    fun isFavorite(item: BrowseItem) = item.favoriteKey != null && item.favoriteKey in favorites
    val favoriteItems = state.items.filter(::isFavorite)
    if (favoriteItems.isNotEmpty()) {
        rows += GridRow.Header("header-favorites", "Favorites")
        favoriteItems.forEach { rows += GridRow.Tile(it.key, it) }
    }

    val byCategory = state.items.filter { !isFavorite(it) }.groupBy { it.categoryIdOf() }
    for (category in state.categories) {
        val items = byCategory[category.id].orEmpty()
        if (items.isEmpty()) continue
        rows += GridRow.Header(key = "header-cat-${category.id}", title = category.name)
        items.forEach { rows += GridRow.Tile(it.key, it) }
    }

    // Items whose category is not in the list, or that have none at all — an
    // M3U entry without a group, a panel row without a category id. Dropping
    // them would silently hide content; a playlist with no groups whatever
    // used to show an empty grid with nothing to say why.
    val known = state.categories.map { it.id }.toSet()
    val orphans = byCategory.filterKeys { it == null || it !in known }.values.flatten()
    if (orphans.isNotEmpty()) {
        rows += GridRow.Header("header-other", "Other")
        orphans.forEach { rows += GridRow.Tile(it.key, it) }
    }
    return rows
}

/**
 * The cached poster for a tile, when the provider supplied none.
 *
 * Only ever a cache read — see `BrowseUiState.metadata` for why a list screen
 * must not fetch.
 */
private fun fetchedFor(state: BrowseUiState, item: BrowseItem): String? =
    item.mediaKey?.let { key -> state.metadata[key]?.posterUrl }
