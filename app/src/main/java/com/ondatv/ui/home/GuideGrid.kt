package com.ondatv.ui.home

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ondatv.data.model.EpgListing
import com.ondatv.data.model.LiveStream
import com.ondatv.ui.common.ArtworkImage
import com.ondatv.ui.common.StatusMessage
import com.ondatv.ui.common.focusBorder
import com.ondatv.ui.common.focusableCard
import com.ondatv.ui.theme.OndaLive
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaSurface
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
    val channels = state.items.mapNotNull { (it as? BrowseItem.Channel)?.stream }
    val windowStart = state.guideWindowStart
    val now = remember { System.currentTimeMillis() }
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

    LaunchedEffect(pendingFocus) {
        if (pendingFocus == null) return@LaunchedEffect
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

    // After the hooks above: the unavailable branch must not change how
    // many remember calls a recomposition makes.
    if (!state.guideEpgAvailable) {
        StatusMessage(
            text = "No guide information",
            detail = "This provider does not publish a usable guide (EPG), so there is nothing to put in the guide grid.",
            action = {
                Button(onClick = onShowCards) { Text("Show channel cards") }
            },
        )
        return
    }

    Column(Modifier.fillMaxSize().padding(end = Overscan.horizontal)) {
        GuideDetailsStrip(focusedProgramme = focusedProgramme, clockFormat = clockFormat)

        GuideRuler(windowStart = windowStart, clockFormat = clockFormat)

        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(bottom = Overscan.vertical),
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
                        { delta: Long, fromStart: Long ->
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
    clockFormat: SimpleDateFormat,
) {
    val focused by focusedProgramme
    Box(Modifier.fillMaxWidth().height(46.dp), contentAlignment = Alignment.CenterStart) {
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
            Column {
                Text(
                    text = listing?.let {
                        "${stream.name} · ${it.title} · " +
                            "${clockFormat.format(it.startMillis)}–${clockFormat.format(it.endMillis)}"
                    } ?: "${stream.name} · No guide information",
                    style = MaterialTheme.typography.titleSmall,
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
private fun GuideRuler(windowStart: Long, clockFormat: SimpleDateFormat) {
    Row(Modifier.fillMaxWidth().height(22.dp)) {
        Spacer(Modifier.width(GuideChannelColumn))
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
            val marks = GuideMath.hourMarks(windowStart)
            marks.forEachIndexed { index, mark ->
                val fraction = (mark - windowStart).toFloat() / GuideMath.WINDOW_MILLIS.toFloat()
                // The last label hugs the right edge instead of overflowing it.
                val alignment = if (index == marks.lastIndex) Alignment.TopEnd else Alignment.TopStart
                Box(
                    Modifier
                        .align(alignment)
                        .offset(x = if (index == marks.lastIndex) 0.dp else maxWidth * fraction),
                ) {
                    Text(
                        text = clockFormat.format(mark),
                        style = MaterialTheme.typography.bodySmall,
                        color = OndaOnSurfaceMuted,
                        maxLines = 1,
                    )
                }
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
    onShift: (Long, Long) -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(GuideRowHeight)) {
        // Channel label: visual only. Focus lives on the programmes, so a
        // Down press changes channel and Left/Right change time — the two
        // axes a guide is actually navigated on.
        Row(
            Modifier.width(GuideChannelColumn).fillMaxHeight().padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.width(56.dp).height(32.dp).clip(RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                ArtworkImage(
                    url = stream.logoUrl,
                    contentDescription = stream.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
            Column(Modifier.padding(start = 10.dp)) {
                Text(
                    text = stream.name,
                    style = MaterialTheme.typography.titleSmall,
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
            Row(Modifier.fillMaxSize()) {
                if (cells.isEmpty()) {
                    GuideEmptyCell(
                        modifier = Modifier.fillMaxSize(),
                        isTarget = isPendingTarget,
                        cellRequester = cellRequester,
                        onFocused = onEmptyFocused,
                        onClick = onPlay,
                    )
                } else {
                    var cursor = 0f
                    cells.forEachIndexed { index, cell ->
                        val gap = cell.startFraction - cursor
                        if (gap > 0.001f) {
                            Spacer(Modifier.width(timelineWidth * gap))
                        }
                        val cellWidth = (timelineWidth * (cell.endFraction - cell.startFraction))
                            .coerceAtLeast(GuideCellMinWidth)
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
                                modifier = Modifier.width(cellWidth),
                                isFirst = index == 0,
                                isLast = index == cells.lastIndex,
                                isTarget = isPendingTarget && cell.listing.startMillis == chosenStart,
                                cellRequester = cellRequester,
                                onFocused = { onProgrammeFocused(cell.listing) },
                                onClick = onPlay,
                                onShift = { delta -> onShift(delta, cell.listing.startMillis) },
                            )
                        }
                        cursor = cell.endFraction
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
    Box(
        modifier
            .fillMaxHeight()
            .padding(horizontal = 1.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (isLive) OndaSurfaceVariant else OndaSurface)
            .focusBorder(if (focused) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color.Transparent, radius = 6)
            .then(if (isTarget) Modifier.focusRequester(cellRequester) else Modifier)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val delta = when (event.key) {
                    Key.DirectionRight -> if (isLast) GuideMath.SHIFT_MILLIS else null
                    Key.DirectionLeft -> if (isFirst) -GuideMath.SHIFT_MILLIS else null
                    else -> null
                } ?: return@onPreviewKeyEvent false
                // Consumed only for a page turn that will happen; otherwise
                // the press is left to focus search. Asked of the clock, not
                // of [now]: that is fixed when the guide opens, and the
                // window is clamped against the real time.
                if (!GuideMath.canShift(windowStart, delta, System.currentTimeMillis())) {
                    return@onPreviewKeyEvent false
                }
                onShift(delta)
                true
            }
            .focusableCard(onFocusChanged = { focused = it; if (it) onFocused() }, onClick = onClick),
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
            Text(
                text = listing.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${clockFormat.format(listing.startMillis)}–${clockFormat.format(listing.endMillis)}",
                style = MaterialTheme.typography.bodySmall,
                color = OndaOnSurfaceMuted,
                maxLines = 1,
            )
        }
        if (isLive) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(listing.progressAt(now).coerceIn(0f, 1f))
                    .height(3.dp)
                    .background(OndaLive),
            )
        }
    }
}

@Composable
private fun GuideEmptyCell(
    modifier: Modifier = Modifier,
    isTarget: Boolean,
    cellRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .padding(horizontal = 1.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(OndaSurface)
            .focusBorder(if (focused) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color.Transparent, radius = 6)
            .then(if (isTarget) Modifier.focusRequester(cellRequester) else Modifier)
            .focusableCard(onFocusChanged = { focused = it; if (it) onFocused() }, onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = "No guide information",
            style = MaterialTheme.typography.bodyMedium,
            color = OndaOnSurfaceMuted,
            modifier = Modifier.padding(horizontal = 8.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
