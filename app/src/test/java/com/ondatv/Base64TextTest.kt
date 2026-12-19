package com.ondatv

import com.ondatv.data.remote.xtream.Base64Text
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Base64Text runs on android.util.Base64, so this runs under Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Base64TextTest {

    @Test
    fun `line-wrapped base64 is decoded`() {
        val wrapped = "QSBsb25nIHByb2dyYW1tZSBkZXNjcmlwdGlvbiB0aGF0IHBhbmVscyB3cmFwIGFjcm9zcyBzZXZl\ncmFsIGxpbmVzIG9mIGJhc2U2NC4="
        assertEquals("A long programme description that panels wrap across several lines of base64.", Base64Text.decode(wrapped))
        assertEquals("A long programme description that panels wrap across several lines of base64.", Base64Text.decode(wrapped.replace("\n", "\r\n")))
    }

    @Test
    fun `plain text and short words are left alone`() {
        assertEquals("News", Base64Text.decode("News"))
        assertEquals("Late film", Base64Text.decode("Late film"))
        assertEquals("Hello", Base64Text.decode("SGVsbG8="))
    }
}
