package com.ondatv

import com.ondatv.data.remote.epg.XmltvParser
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XmltvTimeTest {

    private fun utc(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int = 0,
    ): Long = java.util.GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(year, month - 1, day, hour, minute, second)
    }.timeInMillis

    @Test
    fun `a timestamp without an offset is read as UTC`() {
        assertEquals(
            utc(2024, 1, 1, 12, 0, 0),
            XmltvParser.parseXmltvTime("20240101120000"),
        )
    }

    @Test
    fun `a positive offset is subtracted to reach UTC`() {
        // 12:00 at +0200 is 10:00 UTC.
        assertEquals(
            utc(2024, 1, 1, 10, 0, 0),
            XmltvParser.parseXmltvTime("20240101120000 +0200"),
        )
    }

    @Test
    fun `a negative offset is added to reach UTC`() {
        assertEquals(
            utc(2024, 1, 1, 17, 30, 0),
            XmltvParser.parseXmltvTime("20240101123000 -0500"),
        )
    }

    @Test
    fun `an offset with no space is still read`() {
        assertEquals(
            utc(2024, 6, 1, 8, 0, 0),
            XmltvParser.parseXmltvTime("20240601100000+0200"),
        )
    }

    @Test
    fun `a truncated or junk timestamp is rejected`() {
        assertNull(XmltvParser.parseXmltvTime("2024010112"))
        assertNull(XmltvParser.parseXmltvTime("notatimestamp!"))
        assertNull(XmltvParser.parseXmltvTime(null))
        assertNull(XmltvParser.parseXmltvTime(""))
    }

    @Test
    fun `an impossible date is rejected rather than rolled over`() {
        // Month 13 would silently become January of the next year under a
        // lenient calendar, which would put a programme a year out.
        assertNull(XmltvParser.parseXmltvTime("20241301120000"))
    }

    @Test
    fun `an offset written with a colon is read like one without`() {
        assertEquals(
            utc(2024, 1, 1, 10, 0, 0),
            XmltvParser.parseXmltvTime("20240101120000 +02:00"),
        )
    }

    @Test
    fun `leap days and month lengths are checked`() {
        assertEquals(utc(2024, 2, 29, 0, 0, 0), XmltvParser.parseXmltvTime("20240229000000"))
        assertEquals(utc(2000, 2, 29, 23, 59, 59), XmltvParser.parseXmltvTime("20000229235959"))
        assertNull(XmltvParser.parseXmltvTime("20230229000000"))
        assertNull(XmltvParser.parseXmltvTime("19000229000000"))
        assertNull(XmltvParser.parseXmltvTime("20240431000000"))
        assertNull(XmltvParser.parseXmltvTime("20240100000000"))
        assertNull(XmltvParser.parseXmltvTime("20240101240000"))
        assertNull(XmltvParser.parseXmltvTime("20240101006000"))
    }

    @Test
    fun `matches the calendar across a spread of dates`() {
        // The parser does its own date arithmetic; check it against the
        // calendar it replaced on every day of a few years, around a leap year
        // and a century boundary, at an awkward time of day.
        for (year in listOf(1999, 2000, 2024, 2100)) {
            val calendar = java.util.GregorianCalendar(TimeZone.getTimeZone("UTC"))
            calendar.clear()
            calendar.set(year, 0, 1, 13, 7, 41)
            while (calendar.get(java.util.Calendar.YEAR) == year) {
                val raw = "%04d%02d%02d130741".format(
                    year,
                    calendar.get(java.util.Calendar.MONTH) + 1,
                    calendar.get(java.util.Calendar.DAY_OF_MONTH),
                )
                assertEquals(raw, calendar.timeInMillis, XmltvParser.parseXmltvTime(raw))
                calendar.add(java.util.Calendar.DAY_OF_MONTH, 1)
            }
        }
    }
}
