// Rewritten for OndaTV with reference to OpenTV
// (https://github.com/opentvproject/opentv), Copyright (C) 2026 The OpenTV
// Contributors, GPL-3.0-or-later. Format behaviour follows the public
// Xtream Codes player_api.php conventions.
package com.ondatv.data.remote.xtream

import com.ondatv.data.remote.CatalogException
import com.squareup.moshi.JsonReader
import java.io.EOFException

/**
 * Coercing readers for Xtream Codes JSON.
 *
 * Xtream is a de-facto format rather than a specified one, and panels
 * disagree on types: an id may be `1234`, `"1234"` or `1234.0`; a missing
 * value may be `null`, `""`, `false` or `[]`. Binding to typed
 * models would abort a whole catalogue on the first surprise, so each field
 * is read through these helpers, which coerce what they can and otherwise
 * answer `null`.
 *
 * Everything works on Moshi's streaming [JsonReader]: a `get_vod_streams`
 * payload can be tens of megabytes, and a TV box cannot afford to hold it as
 * a tree.
 */
internal object LenientJson {

    /** Top-level keys some panels wrap a list in instead of answering with the bare array. */
    private val LIST_WRAPPERS = setOf("data", "result")

    /**
     * The current value as text.
     *
     * Strings and numbers keep their source spelling; booleans become
     * `"true"`/`"false"`. Objects and arrays are skipped. An empty string
     * counts as absent, since panels use `""` and a missing value alike. The
     * text `"null"` is returned as-is.
     */
    fun JsonReader.lenientString(): String? = when (peek()) {
        JsonReader.Token.STRING, JsonReader.Token.NUMBER ->
            nextString().ifEmpty { null }
        JsonReader.Token.BOOLEAN -> nextBoolean().toString()
        JsonReader.Token.NULL -> nextNull<Unit>().let { null }
        else -> skipValue().let { null }
    }

    /**
     * The current value as an int: a number, a numeric string, or a whole
     * number spelled as a float (`"1234.0"`). Booleans map to 1/0, because
     * panels send flags such as `is_adult` as `true`/`false` as often as
     * `1`/`0`.
     */
    fun JsonReader.lenientInt(): Int? {
        if (peek() == JsonReader.Token.BOOLEAN) return if (nextBoolean()) 1 else 0
        // Read as text rather than nextInt(): nextInt() throws on "1234.0",
        // and recovering mid-stream is harder than parsing a string. The text
        // is not trimmed first.
        val text = lenientString() ?: return null
        text.toIntOrNull()?.let { return it }
        val d = text.toDoubleOrNull() ?: return null
        return if (d.isFinite()) d.toInt() else null
    }

    /** The current value as a double, numeric strings included; booleans map to 1/0. */
    fun JsonReader.lenientDouble(): Double? {
        if (peek() == JsonReader.Token.BOOLEAN) return if (nextBoolean()) 1.0 else 0.0
        return lenientString()?.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /**
     * An epoch timestamp as milliseconds. Panels send seconds or milliseconds
     * without saying which; anything under 10^11 is taken as seconds (10^11
     * seconds is past the year 5000, while 10^11 ms is only 1973). Only a
     * whole number is accepted; a fractional spelling is null.
     */
    fun JsonReader.lenientEpochMillis(): Long? {
        val value = lenientString()?.trim()?.toLongOrNull() ?: return null
        return if (value < 100_000_000_000L) value * 1_000L else value
    }

    /**
     * Reads a list endpoint.
     *
     * Accepted shapes: a JSON array; an object keyed by position
     * (`{"0": {…}, "1": {…}}`, a PHP array that lost its ordering); and an
     * object wrapping the array under `data` or `result`. In an object, every
     * other key's value — status fields such as `error` included — is treated
     * as one element.
     *
     * Each element is parsed from its own byte range by a nested reader, so an
     * element that fails — wherever [parse] throws — costs that element and
     * nothing else. Elements for which [parse] returns `null` are dropped.
     *
     * If entries were present but every one failed, the first failure is
     * rethrown rather than reporting an empty list, because an empty list
     * lets a sync delete the user's catalogue. Entries that merely parse to
     * `null` — an `{"error": …}` body, say — give an empty list, not an error.
     */
    fun <T> JsonReader.readLenientList(parse: (JsonReader) -> T?): List<T> {
        val rows = ArrayList<T>()
        var entries = 0
        var failure: Throwable? = null

        fun element() {
            entries++
            try {
                nextSource().use { bytes ->
                    JsonReader.of(bytes).use { nested ->
                        nested.isLenient = true
                        parse(nested)?.let(rows::add)
                    }
                }
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }

        fun array() {
            beginArray()
            while (hasNext()) element()
            endArray()
        }

        when (peek()) {
            JsonReader.Token.BEGIN_ARRAY -> array()

            JsonReader.Token.BEGIN_OBJECT -> {
                beginObject()
                while (hasNext()) {
                    val key = nextName()
                    if (key in LIST_WRAPPERS && peek() == JsonReader.Token.BEGIN_ARRAY) array() else element()
                }
                endObject()
            }

            JsonReader.Token.NULL -> nextNull<Unit>()
            else -> skipValue()
        }

        if (rows.isEmpty() && entries > 0) failure?.let { throw it }
        return rows
    }

    /**
     * Reads a top-level list endpoint, rejecting non-collection replies such as
     * HTML error pages, `"Unauthorized"`, or `false` that Moshi's lenient mode
     * would otherwise tokenise as a scalar and skip as empty.
     */
    fun <T> JsonReader.readTopLevelList(parse: (JsonReader) -> T?): List<T> {
        val token = try {
            peek()
        } catch (_: EOFException) {
            throw CatalogException("The panel returned an unexpected reply.")
        }
        return when (token) {
            JsonReader.Token.BEGIN_ARRAY,
            JsonReader.Token.BEGIN_OBJECT,
            JsonReader.Token.NULL,
            -> readLenientList(parse)
            else -> throw CatalogException("The panel returned an unexpected reply.")
        }
    }

    /**
     * [readTopLevelList] for the big list endpoints, delivered in batches of
     * up to [batchSize] to [sink] instead of as one list, so that peak memory
     * is one batch rather than the whole catalogue. Returns the number of
     * rows delivered.
     *
     * The same shapes and the same failure rules as [readLenientList]. Each
     * element is parsed through [JsonReader.peekJson] — a second cursor over
     * the bytes the live reader is about to consume, not a copy of them —
     * and then skipped on the live reader. A [parse] that throws therefore
     * costs its element only and cannot leave the live reader part-way
     * through it; malformed JSON still fails the whole read when the skip
     * reaches it.
     *
     * If entries were present but every one failed, the first failure is
     * thrown; as nothing parsed, [sink] has not been called by then.
     */
    suspend fun <T> JsonReader.streamTopLevelList(
        batchSize: Int,
        parse: (JsonReader) -> T?,
        sink: suspend (List<T>) -> Unit,
    ): Int {
        require(batchSize > 0) { "batchSize must be positive" }
        val token = try {
            peek()
        } catch (_: EOFException) {
            throw CatalogException("The panel returned an unexpected reply.")
        }
        when (token) {
            JsonReader.Token.BEGIN_ARRAY,
            JsonReader.Token.BEGIN_OBJECT,
            JsonReader.Token.NULL,
            -> Unit
            else -> throw CatalogException("The panel returned an unexpected reply.")
        }

        var batch = ArrayList<T>(batchSize)
        var delivered = 0
        var entries = 0
        var failure: Throwable? = null

        suspend fun element() {
            entries++
            try {
                peekJson().use { nested -> parse(nested)?.let(batch::add) }
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
            skipValue()
            if (batch.size >= batchSize) {
                val full = batch
                batch = ArrayList(batchSize)
                delivered += full.size
                sink(full)
            }
        }

        suspend fun array() {
            beginArray()
            while (hasNext()) element()
            endArray()
        }

        when (token) {
            JsonReader.Token.BEGIN_ARRAY -> array()
            JsonReader.Token.BEGIN_OBJECT -> {
                beginObject()
                while (hasNext()) {
                    val key = nextName()
                    if (key in LIST_WRAPPERS && peek() == JsonReader.Token.BEGIN_ARRAY) array() else element()
                }
                endObject()
            }
            else -> nextNull<Unit>()
        }
        if (batch.isNotEmpty()) {
            delivered += batch.size
            sink(batch)
        }
        if (delivered == 0 && entries > 0) failure?.let { throw it }
        return delivered
    }

    /**
     * Calls [body] with each key of the current object; [body] must consume
     * the value. A non-object (`[]` for an empty section is common, `null`
     * too) is skipped and [body] is never called.
     */
    inline fun JsonReader.readObject(body: (String) -> Unit) {
        if (peek() != JsonReader.Token.BEGIN_OBJECT) {
            skipValue()
            return
        }
        beginObject()
        while (hasNext()) body(nextName())
        endObject()
    }
}
