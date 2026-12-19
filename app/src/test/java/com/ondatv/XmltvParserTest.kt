package com.ondatv

import com.ondatv.data.remote.epg.XmltvParser
import com.ondatv.data.remote.epg.XmltvProgramme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** XmltvParser uses android.util.Xml, so this runs under Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XmltvParserTest {

    private fun parse(xml: String): List<XmltvProgramme> {
        val out = ArrayList<XmltvProgramme>()
        XmltvParser.parse(xml.byteInputStream()) { out += it }
        return out
    }

    @Test
    fun `an empty first title or desc does not hide the next language`() {
        val programmes = parse(
            """
            <tv>
              <programme channel="bbc1" start="20240101120000 +0000" stop="20240101130000 +0000">
                <title lang="de"></title>
                <title lang="en">News</title>
                <desc lang="de">   </desc>
                <desc lang="en">The headlines.</desc>
              </programme>
            </tv>
            """.trimIndent()
        )
        assertEquals(1, programmes.size)
        assertEquals("News", programmes[0].title)
        assertEquals("The headlines.", programmes[0].description)
    }

    @Test
    fun `the first non-empty title wins`() {
        val programmes = parse(
            """
            <tv>
              <programme channel="bbc1" start="20240101120000 +0000" stop="20240101130000 +0000">
                <title lang="en">News</title>
                <title lang="de">Nachrichten</title>
              </programme>
            </tv>
            """.trimIndent()
        )
        assertEquals("News", programmes.single().title)
    }
}
