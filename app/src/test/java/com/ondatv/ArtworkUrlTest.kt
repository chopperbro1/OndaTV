package com.ondatv

import com.ondatv.data.repo.httpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The artwork URL filter the sync applies.
 *
 * Every case here is a shape a panel or an M3U has actually sent. Losing a
 * URL to the filter costs a re-sync to repair, so the filter errs toward
 * keeping anything that could plausibly load.
 */
class ArtworkUrlTest {

    @Test
    fun `keeps ordinary urls`() {
        assertEquals("http://host/logo.png", httpUrl("http://host/logo.png"))
        assertEquals("https://host/logo.png", httpUrl("https://host/logo.png"))
    }

    @Test
    fun `keeps a padded url`() {
        assertEquals("http://host/logo.png", httpUrl("  http://host/logo.png "))
    }

    @Test
    fun `lowercases an uppercase scheme so the image loader fetches it`() {
        assertEquals("https://host/logo.png", httpUrl("HTTPS://host/logo.png"))
        assertEquals("http://host/logo.png", httpUrl("Http://host/logo.png"))
        assertEquals("http://host/logo.png", httpUrl("  HTTP://host/logo.png "))
    }

    @Test
    fun `leaves the rest of the url as sent`() {
        assertEquals("http://Host/Logo.PNG?Token=AbC", httpUrl("HTTP://Host/Logo.PNG?Token=AbC"))
    }

    @Test
    fun `drops anything that is not an absolute http url`() {
        assertNull(httpUrl(null))
        assertNull(httpUrl(""))
        assertNull(httpUrl("   "))
        assertNull(httpUrl("/logo/1369602.png"))
        assertNull(httpUrl("//cdn.example/logo.png"))
        assertNull(httpUrl("ftp://host/logo.png"))
        assertNull(httpUrl("javascript:alert(1)"))
    }

    @Test
    fun `refuses every scheme but http and https`() {
        // Artwork comes from the provider; the image loader would otherwise
        // read a local file or content provider for it.
        assertNull(httpUrl("file:///data/data/com.ondatv/databases/onda.db"))
        assertNull(httpUrl("content://com.example.provider/x"))
        assertNull(httpUrl("android.resource://com.ondatv/1"))
        assertNull(httpUrl("javascript:alert(1)"))
        assertNull(httpUrl("data:image/png;base64,AAAA"))
        assertNull(httpUrl("ftp://host/logo.png"))
        assertNull(httpUrl("/sdcard/logo.png"))
        assertEquals("https://Host/Logo.PNG", httpUrl(" HTTPS://Host/Logo.PNG "))
    }
}
