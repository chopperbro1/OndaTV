package com.ondatv

import com.ondatv.ui.settings.redactCredentials
import org.junit.Assert.assertEquals
import org.junit.Test

/** The masking Settings applies to the guide and M3U source URLs it shows. */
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
    fun `leaves parameters that only end in pass alone`() {
        val url = "http://h/a?bypass=1&compass=north"
        assertEquals(url, redactCredentials(url))
    }

    @Test
    fun `leaves a url without credentials untouched`() {
        assertEquals("None", redactCredentials("None"))
        assertEquals("http://h/epg.xml.gz", redactCredentials("http://h/epg.xml.gz"))
    }
}
