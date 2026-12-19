package com.ondatv

import com.ondatv.data.remote.xtream.parseAuth
import com.squareup.moshi.JsonReader
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The auth handshake, and the failure that looked like a dead address.
 */
class XtreamAuthTest {

    private fun reader(source: Buffer): JsonReader =
        JsonReader.of(source).apply { isLenient = true }

    private fun gzipped(text: String): Buffer {
        val out = Buffer()
        GzipSink(out).buffer().use { it.writeUtf8(text) }
        return out
    }

    @Test
    fun `a normal handshake yields the user info`() {
        val json = """
            {"user_info":{"username":"u","status":"Active","max_connections":"1"},
             "server_info":{"url":"example.com","port":"8080"}}
        """.trimIndent()
        val auth = parseAuth(reader(Buffer().writeUtf8(json)))
        assertEquals("u", auth.userInfo?.username)
        assertEquals("Active", auth.userInfo?.status)
        assertTrue(auth.userInfo!!.isActive)
    }

    /**
     * The regression this exists for.
     *
     * Setting `Accept-Encoding: gzip` by hand turns off OkHttp's transparent
     * decompression, so the parser was handed raw gzip. The lenient reader
     * reads the magic bytes as one unquoted string rather than failing, so
     * the old code skipped the body and reported an auth response with no
     * user_info — indistinguishable from a wrong address. It must throw.
     */
    @Test
    fun `an undecompressed gzip body is an error, not an empty auth`() {
        val body = gzipped("""{"user_info":{"username":"u","status":"Active"}}""")
        assertThrows(IllegalStateException::class.java) {
            parseAuth(reader(body))
        }
    }

    @Test
    fun `an html block page is an error rather than an empty auth`() {
        val html = Buffer().writeUtf8("<html><body>Blocked</body></html>")
        assertThrows(IllegalStateException::class.java) {
            parseAuth(reader(html))
        }
    }

    @Test
    fun `a panel that omits user_info still parses as absent`() {
        // A real object with no user_info is a different fault from a body
        // that was never JSON, and must stay distinguishable.
        val auth = parseAuth(reader(Buffer().writeUtf8("""{"server_info":{"port":"80"}}""")))
        assertEquals(null, auth.userInfo)
        assertEquals("80", auth.serverInfo?.port)
    }

    @Test
    fun `allowed output formats are lowercased but not trimmed`() {
        val json = """{"user_info":{"status":"Active","allowed_output_formats":["M3U8"," ts"]}}"""
        val auth = parseAuth(reader(Buffer().writeUtf8(json)))
        assertEquals(listOf("m3u8", " ts"), auth.userInfo?.allowedOutputFormats)
    }
}
