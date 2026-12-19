package com.ondatv.data.remote.epg

import android.util.Xml
import java.io.InputStream
import org.xmlpull.v1.XmlPullParser

/** One guide programme, before it is tied to a local channel row. */
data class XmltvProgramme(
    val channelId: String,
    val startMillis: Long,
    val endMillis: Long,
    val title: String,
    val description: String?,
)

/**
 * Streaming XMLTV reader.
 *
 * A guide for a large provider is a multi-hundred-megabyte XML document with
 * millions of `<programme>` elements, so this is a pull parse that emits
 * batches and never builds a document tree. It also never retains the
 * channel-display-name map beyond what the caller asks for.
 */
object XmltvParser {

    const val DEFAULT_BATCH_SIZE: Int = 2_000

    /**
     * Parses [input], invoking [onBatch] every [batchSize] programmes and once
     * for the remainder. Returns the number of programmes emitted.
     *
     * Programmes whose window is missing, zero-length or inverted are dropped:
     * they would otherwise make a channel look like it has a current
     * programme forever.
     */
    fun parse(
        input: InputStream,
        batchSize: Int = DEFAULT_BATCH_SIZE,
        onBatch: (List<XmltvProgramme>) -> Unit,
    ): Int {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, null)

        val batch = ArrayList<XmltvProgramme>(batchSize)
        var total = 0

        var channelId: String? = null
        var start: Long? = null
        var stop: Long? = null
        var title: String? = null
        var description: String? = null
        var inProgramme = false
        // Only the first <title> and <desc> of a programme are kept; XMLTV
        // allows repeats for alternate languages.
        var currentText: StringBuilder? = null
        var textTarget: String? = null

        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break

            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "programme" -> {
                        inProgramme = true
                        channelId = parser.getAttributeValue(null, "channel")?.trim()
                        start = parseXmltvTime(parser.getAttributeValue(null, "start"))
                        stop = parseXmltvTime(parser.getAttributeValue(null, "stop"))
                        title = null
                        description = null
                    }
                    "title" -> if (inProgramme && title == null) {
                        currentText = StringBuilder()
                        textTarget = "title"
                    }
                    "desc" -> if (inProgramme && description == null) {
                        currentText = StringBuilder()
                        textTarget = "desc"
                    }
                }

                XmlPullParser.TEXT -> currentText?.append(parser.text)

                XmlPullParser.END_TAG -> when (parser.name) {
                    "title" -> {
                        if (textTarget == "title") title = currentText?.toString()?.trim()?.ifEmpty { null }
                        currentText = null
                        textTarget = null
                    }
                    "desc" -> {
                        if (textTarget == "desc") description = currentText?.toString()?.trim()?.ifEmpty { null }
                        currentText = null
                        textTarget = null
                    }
                    "programme" -> {
                        inProgramme = false
                        val id = channelId
                        val from = start
                        val to = stop
                        val name = title
                        if (!id.isNullOrEmpty() && from != null && to != null && to > from && !name.isNullOrEmpty()) {
                            batch.add(
                                XmltvProgramme(
                                    channelId = id,
                                    startMillis = from,
                                    endMillis = to,
                                    title = name,
                                    description = description?.ifEmpty { null },
                                )
                            )
                            total++
                            if (batch.size >= batchSize) {
                                onBatch(ArrayList(batch))
                                batch.clear()
                            }
                        }
                    }
                }
            }
        }

        if (batch.isNotEmpty()) onBatch(ArrayList(batch))
        return total
    }

    /**
     * Parses an XMLTV timestamp: `YYYYMMDDHHMMSS` optionally followed by a
     * ` +HHMM` offset.
     *
     * The offset is optional in the spec and absent from a great many real
     * guides; those are read as UTC, which is what every other player does.
     * Parsing is manual rather than via `SimpleDateFormat` because this runs
     * millions of times per guide, and so is the date arithmetic: a
     * `GregorianCalendar` (and a time zone lookup) per call was most of the
     * cost of reading a large guide. Out-of-range fields are rejected, as a
     * non-lenient calendar would, rather than rolled over.
     */
    fun parseXmltvTime(raw: String?): Long? {
        val value = raw?.trim() ?: return null
        if (value.length < 14) return null

        val year = value.substring(0, 4).toIntOrNull() ?: return null
        val month = value.substring(4, 6).toIntOrNull() ?: return null
        val day = value.substring(6, 8).toIntOrNull() ?: return null
        val hour = value.substring(8, 10).toIntOrNull() ?: return null
        val minute = value.substring(10, 12).toIntOrNull() ?: return null
        val second = value.substring(12, 14).toIntOrNull() ?: return null

        if (year < 1 || month !in 1..12 || day !in 1..daysInMonth(year, month)) return null
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null

        val base = epochDay(year, month, day) * DAY_MILLIS +
            (hour * 3_600L + minute * 60L + second) * 1_000L

        // Trailing offset, e.g. "20240101120000 +0200". The spec's form is
        // `+HHMM`; `+HH:MM` also turns up and is read the same way.
        val offsetPart = value.substring(14).trim()
        if (offsetPart.length < 5) return base
        val sign = when (offsetPart[0]) {
            '+' -> 1
            '-' -> -1
            else -> return base
        }
        val offsetDigits = offsetPart.substring(1).replace(":", "")
        if (offsetDigits.length < 4) return base
        val offsetHours = offsetDigits.substring(0, 2).toIntOrNull() ?: return base
        val offsetMinutes = offsetDigits.substring(2, 4).toIntOrNull() ?: return base
        val offsetMillis = sign * ((offsetHours * 60 + offsetMinutes) * 60_000L)
        return base - offsetMillis
    }

    private const val DAY_MILLIS = 86_400_000L

    private fun daysInMonth(year: Int, month: Int): Int = when (month) {
        2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    /** Days from 1970-01-01 to the given proleptic Gregorian date. */
    private fun epochDay(year: Int, month: Int, day: Int): Long {
        // Counted from March, so the leap day falls at the end of the year.
        val y = if (month <= 2) year - 1 else year
        val era = (if (y >= 0) y else y - 399) / 400
        val yearOfEra = y - era * 400
        val dayOfYear = (153 * ((month + 9) % 12) + 2) / 5 + day - 1
        val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
        return era * 146_097L + dayOfEra - 719_468L
    }
}
