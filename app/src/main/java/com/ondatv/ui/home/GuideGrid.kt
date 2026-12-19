package com.ondatv.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ondatv.data.model.EpgListing
import com.ondatv.data.model.LiveStream
import com.ondatv.ui.common.ArtworkImage
import com.ondatv.ui.common.OndaButton
import com.ondatv.ui.common.OndaButtonVariant
import com.ondatv.ui.common.StatusMessage
import com.ondatv.ui.common.focusRing
import com.ondatv.ui.common.focusableCard
import com.ondatv.ui.common.hairlineBorder
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaFocus
import com.ondatv.ui.theme.OndaHairline
import com.ondatv.ui.theme.OndaHairlineStrong
import com.ondatv.ui.theme.OndaInk
import com.ondatv.ui.theme.OndaInkSecondary
import com.ondatv.ui.theme.OndaLive
import com.ondatv.ui.theme.OndaOnSurface
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaOnSurfaceSecondary
import com.ondatv.ui.theme.OndaRadius
import com.ondatv.ui.theme.OndaSurface
import com.ondatv.ui.theme.OndaSurfaceElevated
import com.ondatv.ui.theme.OndaSurfaceVariant
import com.ondatv.ui.theme.Overscan
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Width of the channel label column. Wider than the category rail: channel
 * names run long ("UK| Channel Entertainment 1") and truncating every label
 * to the same stub makes the column useless for telling channels apart.
 */
private val GuideChannelColumn = 240.dp

private val GuideRowHeight = 48.dp
private val GuideCellMinWidth = 28.dp
private val GuideDetailsShape = RoundedCornerShape(OndaRadius.md)
private val GuideCellShape = RoundedCornerShape(OndaRadius.sm)
private val GuideLogoShape = RoundedCornerShape(OndaRadius.xs)
private val GuideChannelBg = OndaSurface.copy(alpha = 0.72f)
private val GuideEmptyBg = OndaSurface.copy(alpha = 0.65f)
private val GuideDetailsBg = OndaSurface.copy(alpha = 0.86f)
private val GuideLiveTint = OndaLive.copy(alpha = 0.08f)
private val GuideLiveRestingBorder = OndaLive.copy(alpha = 0.36f)
private val GuideLiveTrackFocused = OndaInk.copy(alpha = 0.14f)
private val GuideLiveTrackResting = Color.Black.copy(alpha = 0.35f)

/**
 * Formats programme times, here and on the channel detail screen. Each caller
 * remembers its own instance: SimpleDateFormat is not safe to share between
 * threads.
 */
internal fun guideTimeFormat(
    use24Hour: Boolean,
    locale: Locale = Locale.getDefault(),
): SimpleDateFormat = SimpleDateFormat(if (use24Hour) "HH:mm" else "h:mm a", locale)

/**
 * The Live TV guide: one row per channel against a three-hour timeline.
 *
 * Rows are channels; cells are programmes, laid out left to right in start
 * order with widths proportional to their clipped spans (see [GuideMath]).
 * The window is not scrolled sideways — paging it by an hour at the edges
 * keeps one shared timeline for every row without nested lazy lists.
 *
 * OK on a programme watches the channel live now, wherever the programme
 * sits in the window. Left on a row's first programme and Right on its last
 * page the window instead of stranding focus at the edge — until the window
 * is as far as it goes, where the press moves focus as it would anywhere
 * else, so Left reaches the bucket rail.
 *
 * The focused-programme state is read only by [GuideDetailsStrip]: a focus
 * move must repaint one line of text, not recompose every row. (Hoisting
 * the read into this body made each D-pad press recompose the whole list —
 * multi-second frames on slow hardware, and input ANRs on the emulator.)
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun GuideGrid(
    state: BrowseUiState,
    onLoadMore: () -> Unit,
    onNavigate: (BrowseDestination) -> Unit,
    onShiftWindow: (Long) -> Unit,
    onShowCards: () -> Unit,
    restoreTarget: String?,
    onRowFocused: (String) -> Unit,
    onRestored: (Boolean) -> Unit,
) {
    val channels = remember(state.items) {
        state.items.mapNotNull { (it as? BrowseItem.Channel)?.stream }
    }
    val windowStart = state.guideWindowStart
    // Ticks while the guide is on screen, so the now-line, the live
    // highlight and progress bars keep up with the clock.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(GUIDE_CLOCK_TICK_MS)
            now = System.currentTimeMillis()
        }
    }
    val clockFormat = remember(state.guideClock24Hour) { guideTimeFormat(state.guideClock24Hour) }

    // Read only inside GuideDetailsStrip (and written from stable callbacks).
    val focusedProgramme = remember { mutableStateOf<Pair<LiveStream, EpgListing?>?>(null) }
    // One requester, attached only to the cell focus should land on after a
    // window shift or a return from the player — the BrowseGrid restore
    // pattern, applied to one cell at a time.
    val cellRequester = remember { FocusRequester() }
    var pendingFocus by remember { mutableStateOf<Pair<Int, Long?>?>(null) }
    var pendingIsRestore by remember { mutableStateOf(false) }
    var seeded by remember { mutableStateOf(false) }

    val latestOnRowFocused by rememberUpdatedState(onRowFocused)
    val latestOnNavigate by rememberUpdatedState(onNavigate)
    val latestOnShiftWindow by rememberUpdatedState(onShiftWindow)

    val listState = rememberLazyListState()

    // A restore target naming a channel that is no longer loaded resolves
    // to the section tab, exactly as a vanished grid tile does.
    val restoreStreamId = restoreTarget?.removePrefix("tile:live-")?.toIntOrNull()
    LaunchedEffect(restoreTarget, channels.size) {
        if (restoreStreamId != null && channels.isNotEmpty()) {
            val index = channels.indexOfFirst { it.streamId == restoreStreamId }
            if (index >= 0) {
                if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                    listState.scrollToItem(index)
                }
                pendingFocus = restoreStreamId to null
                pendingIsRestore = true
            } else {
                onRestored(false)
            }
        }
    }

    // First landing in the guide: focus the programme on air on the first
    // channel, so the details strip has something true to say and the first
    // Down press has somewhere sensible to seed from. Gated on the window
    // load having landed: seeding onto a placeholder cell loses focus when
    // the real cells replace it.
    LaunchedEffect(channels.size, state.guideLoaded) {
        if (!seeded && restoreStreamId == null && channels.isNotEmpty() && state.guideLoaded) {
            seeded = true
            val first = channels.first()
            val listings = first.epgChannelId?.let { state.guideListings[it] }.orEmpty()
            val start = listings.firstOrNull { it.isLiveAt(now) }?.startMillis
            pendingFocus = first.streamId to start
            pendingIsRestore = false
        }
    }

    // After a page turn the rows hold the old window's programmes until the
    // new ones land; a cell picked now could be a transient one that is
    // about to be replaced, taking focus with it. Wait for the real cells.
    val listingsCurrent = state.guideListingsWindowStart == windowStart
    LaunchedEffect(pendingFocus, listingsCurrent) {
        if (pendingFocus == null || !listingsCurrent) return@LaunchedEffect
        // One frame is not always enough for the target cell to be attached
        // (slow first frames on TV hardware); retry briefly instead of
        // silently stranding focus wherever Compose left it.
        var ok = false
        repeat(12) {
            withFrameNanos { }
            ok = runCatching { cellRequester.requestFocus() }.isSuccess
            if (ok) return@repeat
            delay(400)
        }
        val wasRestore = pendingIsRestore
        pendingFocus = null
        pendingIsRestore = false
        if (wasRestore) onRestored(ok)
    }

    LaunchedEffect(listState, channels.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { lastVisible ->
                if (lastVisible >= channels.size - 4) onLoadMore()
            }
    }

    // No guide, so no programme cell to restore focus to: let the section's
    // tab take it, as an empty section does.
    val latestOnRestored by rememberUpdatedState(onRestored)
    LaunchedEffect(state.guideEpgAvailable, restoreTarget) {
        if (!state.guideEpgAvailable && restoreTarget != null) latestOnRestored(false)
    }

    // After the hooks above: the unavailable branch must not change how
    // many remember calls a recomposition makes.
    if (!state.guideEpgAvailable) {
        StatusMessage(
            text = "No guide information",
            detail = "This provider does not publish a usable guide (EPG), so there is nothing to put in the guide grid.",
            icon = Icons.Rounded.CalendarToday,
            action = {
                OndaButton(
                    onClick = onShowCards,
                    variant = OndaButtonVariant.Primary,
                ) { Text("Show channel cards") }
            },
        )
        return
    }

    Column(Modifier.fillMaxSize().padding(end = Overscan.horizontal)) {
        GuideDetailsStrip(
            focusedProgramme = focusedProgramme,
            now = now,
            clockFormat = clockFormat,
        )

        Spacer(Modifier.height(8.dp))

        GuideRuler(windowStart = windowStart, now = now, clockFormat = clockFormat)

        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(5.dp),
            contentPadding = PaddingValues(top = 2.dp, bottom = Overscan.vertical),
            modifier = Modifier
                .fillMaxSize()
                .focusProperties {
                    exit = { direction ->
                        if (direction == FocusDirection.Down) FocusRequester.Cancel else FocusRequester.Default
                    }
                },
        ) {
            items(channels, key = { "guide-${it.streamId}" }) { stream ->
                val listings = stream.epgChannelId?.let { state.guideListings[it] }.orEmpty()
                val cells = remember(stream.streamId, listings, windowStart) {
                    GuideMath.cells(listings, windowStart)
                }
                // The cell a pending focus (shift or restore) should land on:
                // the preferred programme if it survived, else what is on
                // now, else the row's first cell.
                val wanted = pendingFocus?.takeIf { it.first == stream.streamId }
                val chosenStart = wanted?.let { (_, preferred) ->
                    cells.firstOrNull { it.listing.startMillis == preferred }?.listing?.startMillis
                        ?: cells.firstOrNull { it.listing.isLiveAt(now) }?.listing?.startMillis
                        ?: cells.firstOrNull()?.listing?.startMillis
                }

                val onProgrammeFocused = remember(stream.streamId) {
                    { listing: EpgListing ->
                        focusedProgramme.value = stream to listing
                        latestOnRowFocused("live-${stream.streamId}")
                    }
                }
                val onEmptyFocused = remember(stream.streamId) {
                    {
                        focusedProgramme.value = stream to null
                        latestOnRowFocused("live-${stream.streamId}")
                    }
                }

                GuideRow(
                    stream = stream,
                    cells = cells,
                    now = now,
                    windowStart = windowStart,
                    clockFormat = clockFormat,
                    isPendingTarget = wanted != null,
                    chosenStart = chosenStart,
                    cellRequester = cellRequester,
                    onProgrammeFocused = onProgrammeFocused,
                    onEmptyFocused = onEmptyFocused,
                    onPlay = remember(stream.streamId) {
                        { latestOnNavigate(BrowseDestination.ChannelNow(stream.streamId)) }
                    },
                    onShift = remember(stream.streamId) {
                        { delta: Long, fromStart: Long? ->
                            pendingFocus = stream.streamId to fromStart
                            pendingIsRestore = false
                            latestOnShiftWindow(delta)
                        }
                    },
                )
            }
        }
    }
}

/**
 * The focused programme, described. Reserved height so focus moves never
 * reflow the grid underneath. The only reader of the focused state: a
 * focus change recomposes this strip, not the rows behind it.
 */
@Composable
private fun GuideDetailsStrip(
    focusedProgramme: State<Pair<LiveStream, EpgListing?>?>,
    now: Long,
    clockFormat: SimpleDateFormat,
) {
    val focused by focusedProgramme
    val isLive = focused?.second?.isLiveAt(now) == true
    val accentBarColor = when {
        focused == null -> OndaHairlineStrong
        isLive -> OndaLive
        else -> OndaAccent
    }
    Row(
        Modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(GuideDetailsShape)
            .background(GuideDetailsBg)
            .hairlineBorder(OndaHairline, GuideDetailsShape)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(accentBarColor)
        )
        Spacer(Modifier.width(12.dp))
        if (focused == null) {
            Text(
                text = "OK watches the channel live · Left and right page through time",
                style = MaterialTheme.typography.bodyMedium,
                color = OndaOnSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            val (stream, listing) = focused!!
            Column(verticalArrangement = Arrangement.Center) {
                Text(
                    text = listing?.let {
                        "${stream.name} · ${it.title} · " +
                            "${clockFormat.format(it.startMillis)}–${clockFormat.format(it.endMillis)}"
                    } ?: "${stream.name} · No guide information",
                    style = MaterialTheme.typography.titleSmall,
                    color = OndaOnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listing?.description?.takeIf { it.isNotBlank() }
                        ?: "Press OK to watch ${stream.name} live now.",
                    style = MaterialTheme.typography.bodySmall,
                    color = OndaOnSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun GuideRuler(windowStart: Long, now: Long, clockFormat: SimpleDateFormat) {
    Row(Modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(GuideChannelColumn))
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
            val marks = GuideMath.hourMarks(windowStart)
            marks.forEachIndexed { index, mark ->
                val fraction = (mark - windowStart).toFloat() / GuideMath.WINDOW_MILLIS.toFloat()
                // The last label hugs the right edge instead of overflowing it.
                val alignment = if (index == marks.lastIndex) Alignment.CenterEnd else Alignment.CenterStart
                Row(
                    Modifier
                        .align(alignment)
                        .offset(x = if (index == marks.lastIndex) 0.dp else maxWidth * fraction),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (index != marks.lastIndex) {
                        Box(
                            Modifier
                                .width(1.dp)
                                .height(10.dp)
                                .background(OndaHairlineStrong)
                        )
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(
                        text = clockFormat.format(mark),
                        style = MaterialTheme.typography.labelMedium,
                        color = OndaOnSurfaceMuted,
                        maxLines = 1,
                    )
                }
            }
            GuideMath.nowFraction(now, windowStart)?.let { fraction ->
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .offset(x = maxWidth * fraction - 3.dp)
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(OndaLive),
                )
            }
        }
    }
}

@Composable
private fun GuideRow(
    stream: LiveStream,
    cells: List<GuideMath.Cell>,
    now: Long,
    windowStart: Long,
    clockFormat: SimpleDateFormat,
    isPendingTarget: Boolean,
    chosenStart: Long?,
    cellRequester: FocusRequester,
    onProgrammeFocused: (EpgListing) -> Unit,
    onEmptyFocused: () -> Unit,
    onPlay: () -> Unit,
    onShift: (Long, Long?) -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(GuideRowHeight)) {
        // Channel label: visual only. Focus lives on the programmes, so a
        // Down press changes channel and Left/Right change time — the two
        // axes a guide is actually navigated on.
        Row(
            Modifier
                .width(GuideChannelColumn)
                .fillMaxHeight()
                .padding(end = 8.dp, top = 2.dp, bottom = 2.dp)
                .clip(GuideCellShape)
                .background(GuideChannelBg)
                .hairlineBorder(OndaHairline, GuideCellShape)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .width(50.dp)
                    .height(30.dp)
                    .clip(GuideLogoShape)
                    .background(OndaSurfaceElevated)
                    .padding(3.dp),
                contentAlignment = Alignment.Center,
            ) {
                ArtworkImage(
                    url = stream.logoUrl,
                    contentDescription = stream.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                    fallback = {
                        Text(
                            text = stream.name.take(2).uppercase(),
                            style = MaterialTheme.typography.labelMedium,
                            color = OndaOnSurfaceMuted,
                            maxLines = 1,
                        )
                    },
                )
            }
            Column(Modifier.padding(start = 10.dp)) {
                Text(
                    text = stream.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = OndaOnSurfaceSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                stream.num?.let {
                    Text(
                        text = it.toString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = OndaOnSurfaceMuted,
                        maxLines = 1,
                    )
                }
            }
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
            val timelineWidth = maxWidth
            // Each cell is placed at its programme's own start, not after the
            // one before it: a short programme widened to the minimum cell
            // width would otherwise push every later cell right, out of line
            // with the ruler and past the window's edge.
            Box(Modifier.fillMaxSize()) {
                if (cells.isEmpty()) {
                    GuideEmptyCell(
                        modifier = Modifier.fillMaxSize(),
                        windowStart = windowStart,
                        isTarget = isPendingTarget,
                        cellRequester = cellRequester,
                        onFocused = onEmptyFocused,
                        onClick = onPlay,
                        onShift = { delta -> onShift(delta, null) },
                    )
                } else {
                    cells.forEachIndexed { index, cell ->
                        val cellWidth = (timelineWidth * (cell.endFraction - cell.startFraction))
                            .coerceAtLeast(GuideCellMinWidth)
                            .coerceAtMost(timelineWidth)
                        // Widened at the right edge, a cell moves left rather
                        // than hanging off the timeline.
                        val cellX = (timelineWidth * cell.startFraction)
                            .coerceAtMost(timelineWidth - cellWidth)
                        // A cell is its programme, not its position: when a
                        // window shift adds or drops cells before this one,
                        // focus and its remembered state must travel with the
                        // programme. Keyed by position, focus stayed on the
                        // first slot while a new programme moved into it, with
                        // no focus change to tell the details strip. Starts are
                        // unique in a row: GuideMath.cells drops overlaps.
                        key(cell.listing.startMillis) {
                            GuideProgrammeCell(
                                cell = cell,
                                now = now,
                                windowStart = windowStart,
                                clockFormat = clockFormat,
                                modifier = Modifier.offset(x = cellX).width(cellWidth),
                                isFirst = index == 0,
                                isLast = index == cells.lastIndex,
                                isTarget = isPendingTarget && cell.listing.startMillis == chosenStart,
                                cellRequester = cellRequester,
                                onFocused = { onProgrammeFocused(cell.listing) },
                                onClick = onPlay,
                                onShift = { delta -> onShift(delta, cell.listing.startMillis) },
                            )
                        }
                    }
                }
            }

            // The now-line, drawn over every row at the same x.
            GuideMath.nowFraction(now, windowStart)?.let { fraction ->
                Box(
                    Modifier
                        .offset(x = timelineWidth * fraction - 1.dp)
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(OndaLive),
                )
            }
        }
    }
}

@Composable
private fun GuideProgrammeCell(
    cell: GuideMath.Cell,
    now: Long,
    windowStart: Long,
    clockFormat: SimpleDateFormat,
    modifier: Modifier = Modifier,
    isFirst: Boolean,
    isLast: Boolean,
    isTarget: Boolean,
    cellRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onShift: (Long) -> Unit,
) {
    val listing = cell.listing
    // Keyed like the cell itself (see GuideRow), so a composition reused for
    // another programme could not carry the old one's border over to it.
    var focused by remember(cell.listing.startMillis) { mutableStateOf(false) }
    val isLive = listing.isLiveAt(now)
    val timeRange = remember(listing.startMillis, listing.endMillis, clockFormat) {
        "${clockFormat.format(listing.startMillis)}–${clockFormat.format(listing.endMillis)}"
    }
    val cellBgState = animateColorAsState(
        targetValue = when {
            focused -> Color.White
            isLive -> OndaSurfaceVariant
            else -> OndaSurface
        },
        animationSpec = tween(OndaFocus.durationMillis),
        label = "guideCellBg",
    )
    val titleColor by animateColorAsState(
        targetValue = when {
            focused -> OndaInk
            isLive -> OndaOnSurface
            else -> OndaOnSurfaceSecondary
        },
        animationSpec = tween(OndaFocus.durationMillis),
        label = "guideCellTitle",
    )
    val timeColor by animateColorAsState(
        targetValue = if (focused) OndaInkSecondary else OndaOnSurfaceMuted,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "guideCellTime",
    )
    val restingBorder = if (isLive) GuideLiveRestingBorder else OndaHairline

    Box(
        modifier
            .fillMaxHeight()
            .padding(horizontal = 2.dp, vertical = 2.dp)
            .clip(GuideCellShape)
            .drawBehind {
                drawRect(cellBgState.value)
                if (isLive && !focused) {
                    drawRect(GuideLiveTint)
                }
            }
            .focusRing(focused = focused, shape = GuideCellShape, restingColor = restingBorder)
            .then(if (isTarget) Modifier.focusRequester(cellRequester) else Modifier)
            .guideShiftKeys(isFirst = isFirst, isLast = isLast, windowStart = windowStart, onShift = onShift)
            .focusableCard(onFocusChanged = { focused = it; if (it) onFocused() }, onClick = onClick),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 9.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = listing.title,
                style = MaterialTheme.typography.bodyMedium,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = timeRange,
                style = MaterialTheme.typography.bodySmall,
                color = timeColor,
                maxLines = 1,
            )
        }
        if (isLive) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(if (focused) GuideLiveTrackFocused else GuideLiveTrackResting)
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(listing.progressAt(now).coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .background(OndaLive),
                )
            }
        }
    }
}

/**
 * Left/Right at the first or last cell of a row pages the guide window
 * instead of moving focus. Shared by programme cells and the empty row
 * placeholder (which is both first and last), so a channel without guide
 * data does not become a dead end for paging through time.
 */
@Composable
private fun Modifier.guideShiftKeys(
    isFirst: Boolean,
    isLast: Boolean,
    windowStart: Long,
    onShift: (Long) -> Unit,
): Modifier {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val delta = guideEdgeShiftDelta(
            key = event.key,
            isFirst = isFirst,
            isLast = isLast,
            isRtl = isRtl,
        ) ?: return@onPreviewKeyEvent false
        // Consumed only for a page turn that will happen; otherwise the press
        // is left to focus search. Asked of the clock, not of the guide's
        // `now`, which only ticks every half minute; the window is clamped
        // against the real time.
        if (!GuideMath.canShift(windowStart, delta, System.currentTimeMillis())) {
            return@onPreviewKeyEvent false
        }
        onShift(delta)
        true
    }
}

/**
 * Resolves edge-paging shift direction for a programme cell, flipping
 * horizontal keys under RTL layout direction.
 */
internal fun guideEdgeShiftDelta(
    key: Key,
    isFirst: Boolean,
    isLast: Boolean,
    isRtl: Boolean,
): Long? {
    val forwardKey = if (isRtl) Key.DirectionLeft else Key.DirectionRight
    val backwardKey = if (isRtl) Key.DirectionRight else Key.DirectionLeft
    return when (key) {
        forwardKey -> if (isLast) GuideMath.SHIFT_MILLIS else null
        backwardKey -> if (isFirst) -GuideMath.SHIFT_MILLIS else null
        else -> null
    }
}

@Composable
private fun GuideEmptyCell(
    modifier: Modifier = Modifier,
    windowStart: Long,
    isTarget: Boolean,
    cellRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onShift: (Long) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val cellBgState = animateColorAsState(
        targetValue = if (focused) Color.White else GuideEmptyBg,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "guideEmptyBg",
    )
    val textColor by animateColorAsState(
        targetValue = if (focused) OndaInkSecondary else OndaOnSurfaceMuted,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "guideEmptyText",
    )
    Box(
        modifier
            .padding(horizontal = 2.dp, vertical = 2.dp)
            .clip(GuideCellShape)
            .drawBehind { drawRect(cellBgState.value) }
            .focusRing(focused = focused, shape = GuideCellShape, restingColor = OndaHairline)
            .then(if (isTarget) Modifier.focusRequester(cellRequester) else Modifier)
            .guideShiftKeys(isFirst = true, isLast = true, windowStart = windowStart, onShift = onShift)
            .focusableCard(onFocusChanged = { focused = it; if (it) onFocused() }, onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = "No guide information",
            style = MaterialTheme.typography.bodyMedium,
            color = textColor,
            modifier = Modifier.padding(horizontal = 10.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** How often the guide's idea of "now" is refreshed while it is on screen. */
private const val GUIDE_CLOCK_TICK_MS = 30_000L
