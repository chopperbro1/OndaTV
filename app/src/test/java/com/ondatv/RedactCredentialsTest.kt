package com.ondatv

import com.ondatv.data.remote.CatalogException
import com.ondatv.data.remote.Http
import com.ondatv.data.remote.redactErrorText
import com.ondatv.data.remote.sanitizeThrowable
import com.ondatv.ui.settings.redactCredentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The masking applied to URLs and error messages before display or logging. */
class RedactCredentialsTest {

    @Test
    fun `masks the password in an Xtream guide url`() {
        assertEquals(
            "http://panel.example:8080/xmltv.php?username=bob&password=••••",
            redactCredentials("http://panel.example:8080/xmltv.php?username=bob&password=s3cret"),
        )
    }

    @Test
    fun `masks a password that is not the last parameter`() {
        assertEquals(
            "http://h/get.php?username=bob&password=••••&type=m3u_plus&output=ts",
            redactCredentials("http://h/get.php?username=bob&password=hunter2&type=m3u_plus&output=ts"),
        )
    }

    @Test
    fun `matches the parameter name in any case and other common names`() {
        assertEquals(
            "http://h/a?PASSWORD=••••&pwd=••••&token=••••",
            redactCredentials("http://h/a?PASSWORD=x&pwd=y&token=z"),
        )
    }

    @Test
    fun `masks userinfo and extended credential query parameter names`() {
        assertEquals(
            "http://••••@panel.example:8080/get.php?username=bob&access_token=••••&api_key=••••&user_token=••••",
            redactCredentials(
                "http://bob:s3cret@panel.example:8080/get.php?username=bob&access_token=tok1&api_key=key2&user_token=tok3"
            ),
        )
        assertEquals(
            "https://h/p?passwd=••••&auth_token=••••&refresh_token=••••&apikey=••••&key=••••&secret=••••&auth=••••",
            redactCredentials(
                "https://h/p?passwd=1&auth_token=2&refresh_token=3&apikey=4&key=5&secret=6&auth=7"
            ),
        )
    }

    @Test
    fun `leaves parameters that only end in pass alone`() {
        val url = "http://h/a?bypass=1&compass=north"
        assertEquals(url, redactCredentials(url))
    }

    @Test
    fun `leaves a url without credentials untouched`() {
        assertEquals("None", redactCredentials("None"))
        assertEquals("http://h/epg.xml.gz", redactCredentials("http://h/epg.xml.gz"))
    }

    @Test
    fun `redactErrorText masks credentials inside free-form exception messages`() {
        val raw = "Failed to connect to 'http://alice:pw123@host/xmltv.php?username=alice&password=pw456&api_key=k789'"
        val redacted = redactErrorText(raw)
        assertFalse(redacted.contains("pw123"))
        assertFalse(redacted.contains("pw456"))
        assertFalse(redacted.contains("k789"))
        assertTrue(redacted.contains("http://••••@host/xmltv.php?username=alice&password=••••&api_key=••••'"))
    }

    @Test
    fun `sanitizeThrowable strips secrets and preserves exception class`() {
        val ex = IllegalStateException("Bad url http://u:secret1@h/x?access_token=secret2")
        val summary = sanitizeThrowable(ex)
        assertTrue(summary.startsWith("IllegalStateException: "))
        assertFalse(summary.contains("secret1"))
        assertFalse(summary.contains("secret2"))
    }

    @Test
    fun `Http request rejects malformed url without quoting credentials`() {
        val ex = assertThrows(CatalogException::class.java) {
            Http.request("not-a-scheme://user:topsecret@host/api?password=alsosecret")
        }
        assertFalse(ex.message.orEmpty().contains("topsecret"))
        assertFalse(ex.message.orEmpty().contains("alsosecret"))
    }

    @Test
    fun `masks hyphenated parameter names`() {
        assertEquals(
            "https://h/a?api-key=••••&access-token=••••&x-api-key=••••&client-secret=••••",
            redactCredentials("https://h/a?api-key=k1&access-token=t2&x-api-key=k3&client-secret=s4"),
        )
    }

    @Test
    fun `masks secrets after semicolon, comma and fragment boundaries`() {
        assertEquals(
            "http://h/a;token=••••;x=1",
            redactCredentials("http://h/a;token=t1;x=1"),
        )
        assertEquals(
            "https://h/cb#access_token=••••&state=ok",
            redactCredentials("https://h/cb#access_token=t2&state=ok"),
        )
        assertEquals("http://h/a?x=1,password=••••", redactCredentials("http://h/a?x=1,password=p3"))
        // Names that only end in a secret word stay untouched at the new boundaries too.
        assertEquals("http://h/a;bypass=1#compass=n", redactCredentials("http://h/a;bypass=1#compass=n"))
    }

    @Test
    fun `masks authorization scheme tokens in error text`() {
        val redacted = redactErrorText("HTTP 401 for Authorization: Bearer eyJhbGciOi.J9-x_y and Basic dXNlcjpwYXNz==")
        assertFalse(redacted.contains("eyJhbGciOi"))
        assertFalse(redacted.contains("dXNlcjpwYXNz"))
        assertTrue(redacted.contains("Bearer ••••"))
        assertTrue(redacted.contains("Basic ••••"))
        // Prose is left alone.
        assertEquals("Basic auth failed", redactErrorText("Basic auth failed"))
    }

    @Test
    fun `masks hyphenated names and fragments in error text`() {
        val redacted = redactErrorText("failed: https://h/x#api-key=K1 (refresh-token=R2)")
        assertFalse(redacted.contains("K1"))
        assertFalse(redacted.contains("R2"))
    }
}
