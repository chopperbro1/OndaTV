package com.ondatv.data.remote.xtream

import android.util.Base64
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Xtream base64-encodes EPG `title` and `description` — inconsistently.
 *
 * Some panels send plain text, some base64, and some send plain text that
 * happens to be valid base64 (a short all-letters title like "News"). Decoding
 * is therefore accepted only when the result is valid UTF-8 *and* the input
 * looked like padded base64, which keeps "News" from becoming mojibake.
 */
internal object Base64Text {

    private val LOOKS_BASE64 = Regex("^[A-Za-z0-9+/]+={0,2}$")

    fun decode(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // Some panels wrap long base64 at 76 columns; the line breaks are not
        // part of the data and must not count towards the length check.
        val compact = if ('\n' in value || '\r' in value) value.filterNot { it == '\n' || it == '\r' } else value
        if (compact.length < 4 || compact.length % 4 != 0) return value
        if (!LOOKS_BASE64.matches(compact)) return value

        val bytes = try {
            Base64.decode(compact, Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            return value
        }
        if (bytes.isEmpty()) return value

        val decoded = String(bytes, Charsets.UTF_8)
        // A replacement character means the bytes were not UTF-8 text, so the
        // input was coincidental base64 and should be used verbatim. Control
        // characters say the same thing.
        if (decoded.contains('�')) return value
        if (decoded.any { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }) return value
        return decoded.ifEmpty { value }
    }
}

/**
 * Parses the `"YYYY-MM-DD HH:MM:SS"` timestamps Xtream uses in the string form
 * of its EPG fields.
 *
 * These carry no offset and are nominally in the panel's own timezone, which
 * the client has no reliable way to learn, so they are read as UTC and treated
 * strictly as a fallback behind `start_timestamp` / `stop_timestamp`.
 */
internal object XtreamTime {

    private val formatter = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
                isLenient = false
            }
    }

    fun parse(raw: String?): Long? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // Already an epoch value in string clothing.
        value.toLongOrNull()?.let { return if (it < 100_000_000_000L) it * 1000L else it }
        return try {
            formatter.get()?.parse(value)?.time
        } catch (_: java.text.ParseException) {
            null
        }
    }
}
