package com.ondatv

import com.ondatv.data.remote.CatalogException
import com.ondatv.data.remote.xtream.LenientJson.lenientDouble
import com.ondatv.data.remote.xtream.LenientJson.lenientEpochMillis
import com.ondatv.data.remote.xtream.LenientJson.lenientInt
import com.ondatv.data.remote.xtream.LenientJson.lenientString
import com.ondatv.data.remote.xtream.LenientJson.readLenientList
import com.ondatv.data.remote.xtream.LenientJson.readObject
import com.ondatv.data.remote.xtream.LenientJson.readTopLevelList
import com.ondatv.data.remote.xtream.LenientJson.streamTopLevelList
import kotlinx.coroutines.runBlocking
import com.squareup.moshi.JsonReader
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * These pin down the coercions real Xtream panels force on a client: the same
 * field arriving as a string on one fork and a number on another, lists
 * arriving as index-keyed objects, and a bad element in an otherwise good list.
 */
class LenientJsonTest {

    private fun reader(json: String): JsonReader =
        JsonReader.of(Buffer().writeUtf8(json)).apply { isLenient = true }

    /** Reads the single value under key `v`. */
    private fun <T> readValue(json: String, read: JsonReader.() -> T): T {
        val r = reader(json)
        var result: T? = null
        r.readObject { result = r.read() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    @Test
    fun `a number is readable as a string`() {
        assertEquals("1234", readValue("""{"v":1234}""") { lenientString() })
    }

    @Test
    fun `a numeric string is readable as an int`() {
        assertEquals(1234, readValue("""{"v":"1234"}""") { lenientInt() })
    }

    @Test
    fun `a float spelling of an id is readable as an int`() {
        assertEquals(1234, readValue("""{"v":1234.0}""") { lenientInt() })
        assertEquals(1234, readValue("""{"v":"1234.0"}""") { lenientInt() })
    }

    @Test
    fun `an empty string reads as absent`() {
        assertNull(readValue("""{"v":""}""") { lenientString() })
    }

    @Test
    fun `null reads as absent`() {
        assertNull(readValue("""{"v":null}""") { lenientString() })
        assertNull(readValue("""{"v":null}""") { lenientInt() })
    }

    @Test
    fun `an object where a scalar was expected is skipped, not fatal`() {
        assertNull(readValue("""{"v":{"nested":1}}""") { lenientString() })
        assertNull(readValue("""{"v":[1,2,3]}""") { lenientInt() })
    }

    @Test
    fun `booleans coerce rather than throw`() {
        assertEquals("true", readValue("""{"v":true}""") { lenientString() })
        assertEquals(1, readValue("""{"v":true}""") { lenientInt() })
        assertEquals(0.0, readValue("""{"v":false}""") { lenientDouble() }!!, 0.0)
    }

    @Test
    fun `a non-numeric string is not an int`() {
        assertNull(readValue("""{"v":"n/a"}""") { lenientInt() })
    }

    @Test
    fun `a json array parses as a list`() {
        val items = reader("""[{"id":1},{"id":2}]""").readLenientList { r ->
            var id: Int? = null
            r.readObject { id = r.lenientInt() }
            id
        }
        assertEquals(listOf(1, 2), items)
    }

    @Test
    fun `an index-keyed object parses as a list`() {
        // Some panel forks return {"0": {...}, "1": {...}} instead of an array.
        val items = reader("""{"0":{"id":7},"1":{"id":8}}""").readLenientList { r ->
            var id: Int? = null
            r.readObject { id = r.lenientInt() }
            id
        }
        assertEquals(listOf(7, 8), items)
    }

    @Test
    fun `a data wrapper around the list is unwrapped`() {
        val items = reader("""{"data":[{"id":3}]}""").readLenientList { r ->
            var id: Int? = null
            r.readObject { id = r.lenientInt() }
            id
        }
        assertEquals(listOf(3), items)
    }

    @Test
    fun `one bad element is dropped and the rest survive`() {
        val items = reader("""[{"id":1},{"id":2},{"id":3}]""").readLenientList { r ->
            var id: Int? = null
            r.readObject { id = r.lenientInt() }
            // Reject the middle element the way a required-field check would.
            if (id == 2) throw IllegalStateException("bad element") else id
        }
        assertEquals(listOf(1, 3), items)
    }

    @Test
    fun `a list where nothing parses rethrows rather than reporting empty`() {
        // Reporting garbage as "zero items" would let a sync prune the whole
        // catalogue, so this is deliberately fatal.
        assertThrows(IllegalStateException::class.java) {
            reader("""[{"id":1},{"id":2}]""").readLenientList<Int> { r ->
                r.readObject { r.skipValue() }
                throw IllegalStateException("always bad")
            }
        }
    }

    @Test
    fun `an empty list is not an error`() {
        val items = reader("""[]""").readLenientList { r -> r.lenientInt() }
        assertEquals(emptyList<Int>(), items)
    }

    @Test
    fun `an array in place of an empty object is tolerated`() {
        // Panels emit [] rather than {} for a section with no data.
        val r = reader("""[]""")
        var calls = 0
        r.readObject { calls++ }
        assertEquals(0, calls)
    }

    @Test
    fun `an error flag with no rows is an empty list, not a failure`() {
        // A sync must not fail on the flag alone: the status keys are read as
        // ordinary entries, which parse to nothing.
        val items = reader("""{"error":true,"message":"no streams","status":"error"}""").readLenientList { r ->
            var id: Int? = null
            r.readObject { id = r.lenientInt() }
            id
        }
        assertEquals(emptyList<Int>(), items)
    }

    @Test
    fun `only data and result are unwrapped`() {
        // Any other key holding an array is one element, not the list.
        val items = reader("""{"items":[{"id":3}]}""").readLenientList { r ->
            var id: Int? = null
            r.readObject { id = r.lenientInt() }
            id
        }
        assertEquals(emptyList<Int>(), items)
    }

    @Test
    fun `the text null is a value, not absent`() {
        assertEquals("null", readValue("""{"v":"null"}""") { lenientString() })
    }

    @Test
    fun `an epoch must be a whole number`() {
        assertEquals(1_700_000_000_000L, readValue("""{"v":" 1700000000 "}""") { lenientEpochMillis() })
        assertNull(readValue("""{"v":"1700000000.5"}""") { lenientEpochMillis() })
    }

    // Padded numeric strings. The text is not trimmed: toIntOrNull() rejects
    // the padding, but the toDoubleOrNull() fallback (java.lang.Double's
    // grammar, which allows leading/trailing whitespace) accepts it, so a
    // padded whole number still reads as an int and a padded float truncates.

    @Test
    fun `a padded numeric string is readable as an int`() {
        assertEquals(12, readValue("""{"v":" 12"}""") { lenientInt() })
        assertEquals(12, readValue("""{"v":"12 "}""") { lenientInt() })
        assertEquals(12, readValue("""{"v":"\t12"}""") { lenientInt() })
        assertEquals(1, readValue("""{"v":" 1.5 "}""") { lenientInt() })
    }

    @Test
    fun `a padded numeric string is readable as a double`() {
        assertEquals(12.0, readValue("""{"v":" 12"}""") { lenientDouble() }!!, 0.0)
        assertEquals(12.0, readValue("""{"v":"12 "}""") { lenientDouble() }!!, 0.0)
        assertEquals(12.0, readValue("""{"v":"\t12"}""") { lenientDouble() }!!, 0.0)
        assertEquals(1.5, readValue("""{"v":" 1.5 "}""") { lenientDouble() }!!, 0.0)
    }

    @Test
    fun `top-level list rejects HTML and scalar replies instead of wiping the catalogue`() {
        for (bad in listOf("<html><body>503</body></html>", "false", "\"\"", "123", "")) {
            assertThrows("Expected CatalogException for $bad", CatalogException::class.java) {
                reader(bad).readTopLevelList { r -> r.lenientInt() }
            }
        }
    }

    @Test
    fun `top-level list still accepts wrapped objects, empty arrays, and null`() {
        val wrapped = reader("""{"result":[{"id":9}]}""").readTopLevelList { r ->
            var id: Int? = null
            r.readObject { id = r.lenientInt() }
            id
        }
        assertEquals(listOf(9), wrapped)
        assertEquals(emptyList<Int>(), reader("[]").readTopLevelList { r -> r.lenientInt() })
        assertEquals(emptyList<Int>(), reader("null").readTopLevelList { r -> r.lenientInt() })
    }

    // MARK: - streaming list reader

    private fun streamIds(json: String, batchSize: Int = 2): Pair<List<List<Int>>, Int> = runBlocking {
        val batches = ArrayList<List<Int>>()
        val delivered = reader(json).streamTopLevelList(
            batchSize,
            parse = { r ->
                var id: Int? = null
                r.readObject { key -> if (key == "id") id = r.lenientInt() else r.skipValue() }
                id
            },
        ) { batches += it }
        batches to delivered
    }

    @Test
    fun `stream delivers bounded batches in order`() {
        val (batches, delivered) = streamIds("""[{"id":1},{"id":"2"},{"id":3},{"id":4},{"id":5}]""")
        assertEquals(listOf(listOf(1, 2), listOf(3, 4), listOf(5)), batches)
        assertEquals(5, delivered)
    }

    @Test
    fun `stream accepts the keyed and wrapped shapes`() {
        assertEquals(listOf(listOf(1, 2)), streamIds("""{"0":{"id":1},"1":{"id":2}}""").first)
        assertEquals(listOf(listOf(7)), streamIds("""{"data":[{"id":7}]}""").first)
        assertEquals(0, streamIds("null").second)
        assertEquals(0, streamIds("[]").second)
    }

    @Test
    fun `stream drops elements that fail or parse to null and keeps going`() {
        val (batches, delivered) = runBlocking {
            val out = ArrayList<List<String>>()
            val n = reader("""[{"id":"a"},{"id":"boom"},{"x":1},{"id":"b"}]""").streamTopLevelList(
                10,
                parse = { r ->
                    var id: String? = null
                    r.readObject { key -> if (key == "id") id = r.lenientString() else r.skipValue() }
                    if (id == "boom") error("bad element")
                    id
                },
            ) { out += it }
            out to n
        }
        assertEquals(listOf(listOf("a", "b")), batches)
        assertEquals(2, delivered)
    }

    @Test
    fun `stream rethrows when every element failed`() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                reader("""[{"id":1},{"id":2}]""").streamTopLevelList(10, parse = { error("nope") }) { }
            }
        }
    }

    @Test
    fun `stream rejects scalar replies`() {
        for (json in listOf("\"Unauthorized\"", "false", "<html>", "")) {
            assertThrows(CatalogException::class.java) { streamIds(json) }
        }
    }
}
