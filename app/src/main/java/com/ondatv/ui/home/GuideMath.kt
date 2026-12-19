package com.ondatv.ui.home

import com.ondatv.data.model.EpgListing
import java.util.TimeZone

/**
 * The arithmetic behind the Live TV guide: which slice of time is on screen,
 * where each programme sits inside it, and how far the viewer can page.
 *
 * Kept free of Android and Compose so the fractions and clamps are unit
 * tested rather than eyeballed on a TV.
 */
object GuideMath {

    const val HOUR_MILLIS: Long = 3_600_000L

    /** How much of the day the guide shows at once: three hours fits the
     *  channel label column and still-readable programme titles at 1080p. */
    const val WINDOW_MILLIS: Long = 3 * HOUR_MILLIS

    /** One Right/Left press at the edge pages by a single hour, so the
     *  programme under focus stays partly in view instead of jumping rows. */
    const val SHIFT_MILLIS: Long = HOUR_MILLIS

    /** Retained depths mirror SyncManager's EPG retention (6 h back, 48 h
     *  forward): paging past what was kept would show an empty guide that
     *  looks broken rather than merely unrecorded. */
    const val PAST_MILLIS: Long = 6 * HOUR_MILLIS
    const val FUTURE_MILLIS: Long = 48 * HOUR_MILLIS

    /**
     * The start of the local hour containing [millis], in [zone]. Local, not
     * UTC: in a zone half or three-quarters of an hour off UTC (India, Nepal,
     * parts of Australia) a UTC hour starts at :30 or :45 on the wall clock,
     * and the guide's columns would be labelled 13:30, 14:30….
     */
    fun floorHour(millis: Long, zone: TimeZone = TimeZone.getDefault()): Long {
        val offset = zone.getOffset(millis).toLong()
        val local = millis + offset
        var floored = local - local.mod(HOUR_MILLIS) - offset
        // Across a DST change the offset can differ by the floored instant;
        // never return a start after [millis].
        if (floored > millis) floored -= HOUR_MILLIS
        return floored
    }

    /**
     * The window the guide opens on: the hour before now, so the current
     * programme sits in the left third with context behind it and the next
     * two hours ahead.
     */
    fun initialWindowStart(now: Long, zone: TimeZone = TimeZone.getDefault()): Long =
        floorHour(now, zone) - HOUR_MILLIS

    fun windowEnd(start: Long): Long = start + WINDOW_MILLIS

    /** Shift [start] by [deltaMillis], clamped to the retained depth. */
    fun shiftWindow(
        start: Long,
        deltaMillis: Long,
        now: Long,
        zone: TimeZone = TimeZone.getDefault(),
    ): Long {
        val earliest = floorHour(now, zone) - PAST_MILLIS
        val latest = floorHour(now, zone) + FUTURE_MILLIS - WINDOW_MILLIS
        return (start + deltaMillis).coerceIn(earliest, latest)
    }

    /**
     * Whether [shiftWindow] would move the window at all. False at the ends
     * of the retained depth, where the guide must let a Left/Right press go
     * rather than swallow it for a page turn that cannot happen.
     */
    fun canShift(
        start: Long,
        deltaMillis: Long,
        now: Long,
        zone: TimeZone = TimeZone.getDefault(),
    ): Boolean = shiftWindow(start, deltaMillis, now, zone) != start

    /** Where now falls inside the window as a fraction, or null off-screen. */
    fun nowFraction(now: Long, windowStart: Long): Float? {
        if (now < windowStart || now >= windowEnd(windowStart)) return null
        return (now - windowStart).toFloat() / WINDOW_MILLIS.toFloat()
    }

    /** Hour labels for the ruler: both edges and every hour between. */
    fun hourMarks(windowStart: Long): List<Long> =
        (0..(WINDOW_MILLIS / HOUR_MILLIS)).map { windowStart + it * HOUR_MILLIS }

    /** One programme clipped to the window, as fractions of its width. */
    data class Cell(
        val listing: EpgListing,
        val startFraction: Float,
        val endFraction: Float,
    )

    /**
     * The guide cells for one channel: programmes overlapping the window,
     * clipped to its edges and in start order. Programmes with no overlap,
     * or with a zero/inverted span, are dropped — they would draw either
     * nowhere or as an eternal sliver.
     *
     * The cells never overlap. Providers publish duplicate and alternate
     * listings for one channel, and those cannot share a single timeline:
     * the row lays cells out in sequence, so an overlapping one is displaced
     * into a later slot or off the timeline, where it also breaks focus
     * search. The earliest programme wins and the rest are dropped — not
     * clipped, which would leave a cell disagreeing with its listing's times.
     */
    fun cells(listings: List<EpgListing>, windowStart: Long): List<Cell> {
        val windowEnd = windowEnd(windowStart)
        val kept = mutableListOf<EpgListing>()
        listings
            .filter { it.endMillis > windowStart && it.startMillis < windowEnd && it.endMillis > it.startMillis }
            .sortedWith(compareBy({ it.startMillis }, { it.endMillis }))
            .forEach { listing ->
                // Starting exactly when the last one ends is adjacent, not overlapping.
                if (kept.isEmpty() || listing.startMillis >= kept.last().endMillis) kept += listing
            }
        return kept.map { listing ->
            Cell(
                listing = listing,
                startFraction = ((listing.startMillis.coerceAtLeast(windowStart) - windowStart).toFloat() /
                    WINDOW_MILLIS.toFloat()),
                endFraction = ((listing.endMillis.coerceAtMost(windowEnd) - windowStart).toFloat() /
                    WINDOW_MILLIS.toFloat()),
            )
        }
    }
}
