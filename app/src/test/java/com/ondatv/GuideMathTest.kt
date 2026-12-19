package com.ondatv

import com.ondatv.data.model.EpgListing
import com.ondatv.ui.home.GuideMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideMathTest {

    private val hour = 3_600_000L
    private val t0 = 1_700_000_000_000L / hour * hour // an exact hour boundary
    private val eps = 0.0001f
    private val utc = java.util.TimeZone.getTimeZone("UTC")

    private fun listing(
        start: Long,
        end: Long,
        channel: String = "ch1",
        title: String = "Programme",
    ) = EpgListing(
        playlistId = 1,
        channelId = channel,
        startMillis = start,
        endMillis = end,
        title = title,
    )

    @Test
    fun `initial window starts an hour or more before now and contains it`() {
        val now = t0 + 13 * hour + 30 * 60_000L
        val start = GuideMath.initialWindowStart(now, utc)
        assertTrue(start <= now && now < start + GuideMath.WINDOW_MILLIS)
        val offset = now - start
        assertTrue("offset was $offset", offset in hour until 2 * hour)
        assertEquals(0L, start % hour)
    }

    @Test
    fun `initial window at an exact hour still starts before now`() {
        val now = t0 + 13 * hour
        val start = GuideMath.initialWindowStart(now, utc)
        assertEquals(now - hour, start)
    }

    @Test
    fun `hours are floored on the local clock in a half-hour zone`() {
        val kolkata = java.util.TimeZone.getTimeZone("Asia/Kolkata") // UTC+5:30, no DST
        // 13:10 UTC is 18:40 in Kolkata; the local hour began at 18:00 = 12:30 UTC.
        val now = t0 + 13 * hour + 10 * 60_000L
        assertEquals(t0 + 12 * hour + 30 * 60_000L, GuideMath.floorHour(now, kolkata))
        // Exactly on a local hour (13:30 UTC = 19:00 local) stays put.
        val onHour = t0 + 13 * hour + 30 * 60_000L
        assertEquals(onHour, GuideMath.floorHour(onHour, kolkata))
        // And the opening window starts on a local hour, an hour before it.
        assertEquals(t0 + 11 * hour + 30 * 60_000L, GuideMath.initialWindowStart(now, kolkata))
    }

    @Test
    fun `hours are floored on the local clock in a quarter-hour zone`() {
        val kathmandu = java.util.TimeZone.getTimeZone("Asia/Kathmandu") // UTC+5:45
        val now = t0 + 13 * hour + 20 * 60_000L // 19:05 local
        assertEquals(t0 + 13 * hour + 15 * 60_000L, GuideMath.floorHour(now, kathmandu))
    }

    @Test
    fun `flooring never lands after the instant across a DST change`() {
        val london = java.util.TimeZone.getTimeZone("Europe/London")
        // 2024-03-31 01:30 UTC, half an hour after clocks went forward.
        val now = 1_711_848_600_000L
        val floored = GuideMath.floorHour(now, london)
        assertTrue(floored <= now)
        assertTrue(now - floored < hour)
    }

    @Test
    fun `cells clip a programme crossing the left edge`() {
        val start = t0 + 13 * hour
        val cells = GuideMath.cells(listOf(listing(start - 30 * 60_000L, start + hour / 2)), start)
        assertEquals(1, cells.size)
        assertEquals(0f, cells[0].startFraction, eps)
        assertEquals(0.5f / 3f, cells[0].endFraction, eps)
    }

    @Test
    fun `cells clip a programme crossing the right edge`() {
        val start = t0 + 13 * hour
        val cells = GuideMath.cells(listOf(listing(start + 5 * hour / 2, start + 4 * hour)), start)
        assertEquals(1, cells.size)
        assertEquals(2.5f / 3f, cells[0].startFraction, eps)
        assertEquals(1f, cells[0].endFraction, eps)
    }

    @Test
    fun `cells drop programmes outside the window and inverted ones`() {
        val start = t0 + 13 * hour
        val cells = GuideMath.cells(
            listOf(
                listing(start - 2 * hour, start - hour), // entirely before
                listing(start + 4 * hour, start + 5 * hour), // entirely after
                listing(start + hour, start + hour), // zero length
                listing(start + 2 * hour, start + hour), // inverted
                listing(start + hour, start + 2 * hour), // the keeper
            ),
            start,
        )
        assertEquals(1, cells.size)
        assertEquals(1f / 3f, cells[0].startFraction, eps)
        assertEquals(2f / 3f, cells[0].endFraction, eps)
    }

    @Test
    fun `cells come back in start order`() {
        val start = t0 + 13 * hour
        val cells = GuideMath.cells(
            listOf(
                listing(start + hour, start + 2 * hour),
                listing(start, start + hour),
            ),
            start,
        )
        assertEquals(listOf(start, start + hour), cells.map { it.listing.startMillis })
    }

    @Test
    fun `cells keep one programme per slot when listings are duplicated`() {
        val start = t0 + 13 * hour
        val cells = GuideMath.cells(
            listOf(
                listing(start, start + hour, title = "First A"),
                listing(start, start + hour, title = "First B"),
                listing(start + hour, start + 2 * hour, title = "Second A"),
                listing(start + hour, start + 2 * hour, title = "Second B"),
            ),
            start,
        )
        assertEquals(listOf("First A", "Second A"), cells.map { it.listing.title })
        assertEquals(0f, cells[0].startFraction, eps)
        assertEquals(1f / 3f, cells[0].endFraction, eps)
        assertEquals(1f / 3f, cells[1].startFraction, eps)
        assertEquals(2f / 3f, cells[1].endFraction, eps)
    }

    @Test
    fun `cells drop programmes starting inside a long one from before the window`() {
        val start = t0 + 13 * hour
        val minute = 60_000L
        val cells = GuideMath.cells(
            listOf(
                listing(start - hour, start + 5 * hour / 2, title = "Long"),
                listing(start, start + 15 * minute, title = "Short"),
                listing(start + 15 * minute, start + 75 * minute, title = "Next"),
            ),
            start,
        )
        assertEquals(listOf("Long"), cells.map { it.listing.title })
        assertEquals(0f, cells[0].startFraction, eps)
        assertEquals(2.5f / 3f, cells[0].endFraction, eps)
    }

    @Test
    fun `cells keep adjacent programmes that only share a boundary`() {
        val start = t0 + 13 * hour
        val cells = GuideMath.cells(
            listOf(
                listing(start, start + hour, title = "Earlier"),
                listing(start + hour, start + 2 * hour, title = "Later"),
            ),
            start,
        )
        assertEquals(listOf("Earlier", "Later"), cells.map { it.listing.title })
    }

    @Test
    fun `now fraction is inside the window and null outside it`() {
        val start = t0 + 13 * hour
        assertEquals(0.5f, GuideMath.nowFraction(start + 3 * hour / 2, start)!!, eps)
        assertEquals(0f, GuideMath.nowFraction(start, start)!!, eps)
        assertNull(GuideMath.nowFraction(start - 1, start))
        assertNull(GuideMath.nowFraction(start + GuideMath.WINDOW_MILLIS, start))
    }

    @Test
    fun `shifting clamps to the retained guide depth`() {
        val now = t0 + 13 * hour + 30 * 60_000L
        val start = GuideMath.initialWindowStart(now)
        assertEquals(start + hour, GuideMath.shiftWindow(start, hour, now))
        assertEquals(
            GuideMath.floorHour(now) - GuideMath.PAST_MILLIS,
            GuideMath.shiftWindow(start, -100 * hour, now),
        )
        assertEquals(
            GuideMath.floorHour(now) + GuideMath.FUTURE_MILLIS - GuideMath.WINDOW_MILLIS,
            GuideMath.shiftWindow(start, 1000 * hour, now),
        )
    }

    @Test
    fun `can shift both ways from the initial window`() {
        val now = t0 + 13 * hour + 30 * 60_000L
        val start = GuideMath.initialWindowStart(now)
        assertTrue(GuideMath.canShift(start, -GuideMath.SHIFT_MILLIS, now))
        assertTrue(GuideMath.canShift(start, GuideMath.SHIFT_MILLIS, now))
    }

    @Test
    fun `cannot shift past the earliest window but can come back from it`() {
        val now = t0 + 13 * hour + 30 * 60_000L
        val earliest = GuideMath.floorHour(now) - GuideMath.PAST_MILLIS
        assertFalse(GuideMath.canShift(earliest, -GuideMath.SHIFT_MILLIS, now))
        assertTrue(GuideMath.canShift(earliest, GuideMath.SHIFT_MILLIS, now))
        // One page short of the edge is still a real shift.
        assertTrue(GuideMath.canShift(earliest + hour, -GuideMath.SHIFT_MILLIS, now))
    }

    @Test
    fun `cannot shift past the latest window but can come back from it`() {
        val now = t0 + 13 * hour + 30 * 60_000L
        val latest = GuideMath.floorHour(now) + GuideMath.FUTURE_MILLIS - GuideMath.WINDOW_MILLIS
        assertFalse(GuideMath.canShift(latest, GuideMath.SHIFT_MILLIS, now))
        assertTrue(GuideMath.canShift(latest, -GuideMath.SHIFT_MILLIS, now))
        assertTrue(GuideMath.canShift(latest - hour, GuideMath.SHIFT_MILLIS, now))
    }

    @Test
    fun `hour marks label the window edges and each hour inside it`() {
        val start = t0 + 13 * hour
        val marks = GuideMath.hourMarks(start)
        assertEquals(
            listOf(start, start + hour, start + 2 * hour, start + 3 * hour),
            marks,
        )
    }
}
