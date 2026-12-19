package com.ondatv

import com.ondatv.data.remote.metadata.TmdbClient
import com.squareup.moshi.JsonReader
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** TMDB search replies with JSON nulls where a value is usually present. */
class TmdbParseTest {

    private fun parse(json: String) =
        TmdbClient(okhttp3.OkHttpClient()).parseFirstResult(JsonReader.of(Buffer().writeUtf8(json)))

    @Test
    fun `null fields in a result are tolerated`() {
        val result = parse(
            """{"results":[{"id":null,"title":null,"vote_average":null,"overview":"x"}]}"""
        )!!
        assertEquals("", result.remoteId)
        assertEquals("", result.title)
        assertNull(result.rating)
        assertEquals("x", result.overview)
    }

    @Test
    fun `numeric fields are read`() {
        val result = parse("""{"results":[{"id":603,"title":"The Matrix","vote_average":8.2}]}""")!!
        assertEquals("603", result.remoteId)
        assertEquals("The Matrix", result.title)
        assertEquals(8.2, result.rating!!, 0.0001)
    }

    @Test
    fun `null or missing results mean no match`() {
        assertNull(parse("""{"results":null}"""))
        assertNull(parse("""{"results":[]}"""))
        assertNull(parse("""{"results":[null]}"""))
        assertNull(parse("""null"""))
    }
}
