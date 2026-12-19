package com.ondatv

import com.ondatv.ui.home.guideTimeFormat
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class GuideTimeFormatTest {

    private val hour = 3_600_000L
    private val midnight = 1_699_920_000_000L // 2023-11-14T00:00:00Z

    private fun format(use24Hour: Boolean, millis: Long): String =
        guideTimeFormat(use24Hour, Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(millis)

    @Test
    fun `24-hour times are zero-padded and carry no marker`() {
        assertEquals("13:00", format(true, midnight + 13 * hour))
        assertEquals("09:05", format(true, midnight + 9 * hour + 5 * 60_000L))
    }

    @Test
    fun `12-hour times carry AM or PM and no leading zero`() {
        assertEquals("1:00 PM", format(false, midnight + 13 * hour))
        assertEquals("9:05 AM", format(false, midnight + 9 * hour + 5 * 60_000L))
    }

    @Test
    fun `midnight and noon are 12 rather than 0 on the 12-hour clock`() {
        assertEquals("00:00", format(true, midnight))
        assertEquals("12:00 AM", format(false, midnight))
        assertEquals("12:00", format(true, midnight + 12 * hour))
        assertEquals("12:00 PM", format(false, midnight + 12 * hour))
    }
}
