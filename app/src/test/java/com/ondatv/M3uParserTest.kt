package com.ondatv

import com.ondatv.data.remote.m3u.M3uEntry
import com.ondatv.data.remote.m3u.M3uParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class M3uParserTest {

    private fun parseAll(text: String): List<M3uEntry> {
        val out = mutableListOf<M3uEntry>()
        M3uParser.parse(text.lineSequence(), batchSize = 2) { out += it }
        return out
    }

    @Test
    fun `reads tvg attributes and display name`() {
        val entries = parseAll(
            """
            #EXTM3U url-tvg="http://guide.example/xmltv.xml"
            #EXTINF:-1 tvg-id="bbc1.uk" tvg-logo="http://img/bbc1.png" group-title="UK",BBC One HD
            http://host/live/u/p/1.ts
            """.trimIndent()
        )

        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals("BBC One HD", entry.name)
        assertEquals("bbc1.uk", entry.tvgId)
        assertEquals("http://img/bbc1.png", entry.logo)
        assertEquals("UK", entry.group)
        assertEquals("http://host/live/u/p/1.ts", entry.url)
    }

    @Test
    fun `header exposes the embedded guide url`() {
        var epg: String? = null
        M3uParser.parse(
            sequenceOf("""#EXTM3U x-tvg-url="http://guide.example/g.xml.gz""""),
            onHeader = { epg = it.epgUrl },
        ) { }
        assertEquals("http://guide.example/g.xml.gz", epg)
    }

    @Test
    fun `a comma inside a quoted attribute does not start the name`() {
        // The display name begins at the first comma *outside* a quoted value.
        val entry = parseAll(
            """
            #EXTINF:-1 group-title="Sport, Live",Sky Sports F1
            http://host/2.ts
            """.trimIndent()
        ).single()

        assertEquals("Sky Sports F1", entry.name)
        assertEquals("Sport, Live", entry.group)
    }

    @Test
    fun `an equals sign in the display name is not read as an attribute`() {
        val entry = parseAll(
            """
            #EXTINF:-1 tvg-id="f1",Sky F1=HD
            http://host/3.ts
            """.trimIndent()
        ).single()

        assertEquals("Sky F1=HD", entry.name)
        assertEquals("f1", entry.tvgId)
    }

    @Test
    fun `unquoted numeric attributes are read`() {
        val entry = parseAll(
            """
            #EXTINF:-1 catchup-days=7 tvg-id="x",Channel
            http://host/4.ts
            """.trimIndent()
        ).single()
        assertEquals("x", entry.tvgId)
        assertEquals("Channel", entry.name)
    }

    @Test
    fun `EXTGRP sets the group for following entries`() {
        val entries = parseAll(
            """
            #EXTGRP:Documentaries
            #EXTINF:-1,Nature
            http://host/5.ts
            """.trimIndent()
        )
        assertEquals("Documentaries", entries.single().group)
    }

    @Test
    fun `plain m3u with bare urls falls back to the filename`() {
        val entries = parseAll(
            """
            http://host/path/My Channel.ts
            http://host/path/other.mp4
            """.trimIndent()
        )
        assertEquals(listOf("My Channel", "other"), entries.map { it.name })
    }

    @Test
    fun `unknown directives are skipped and do not consume the url`() {
        val entries = parseAll(
            """
            #EXTINF:-1,Channel
            #EXTVLCOPT:http-user-agent=Mozilla
            #KODIPROP:inputstream=inputstream.adaptive
            http://host/6.ts
            """.trimIndent()
        )
        assertEquals(1, entries.size)
        assertEquals("http://host/6.ts", entries.single().url)
        assertEquals("Channel", entries.single().name)
    }

    @Test
    fun `tvg-name stands in for an empty display name`() {
        val entry = parseAll(
            """
            #EXTINF:-1 tvg-name="Fallback Name",
            http://host/7.ts
            """.trimIndent()
        ).single()
        assertEquals("Fallback Name", entry.name)
    }

    @Test
    fun `entries are emitted in batches and the remainder is flushed`() {
        val batches = mutableListOf<Int>()
        val text = (1..5).joinToString("\n") { "#EXTINF:-1,Ch $it\nhttp://host/$it.ts" }
        val total = M3uParser.parse(text.lineSequence(), batchSize = 2) { batches += it.size }

        assertEquals(5, total)
        assertEquals(listOf(2, 2, 1), batches)
    }

    @Test
    fun `header is not treated as an entry`() {
        val entries = parseAll("#EXTM3U\n")
        assertEquals(0, entries.size)
        assertNull(entries.firstOrNull())
    }

    @Test
    fun `an entry with no display name and no tvg-name is named by its whole url`() {
        val entry = parseAll(
            """
            #EXTINF:-1 tvg-id="x",
            http://host/path/News.ts?token=1
            """.trimIndent()
        ).single()
        assertEquals("http://host/path/News.ts?token=1", entry.name)
    }

    @Test
    fun `attribute keys are case-sensitive`() {
        val entry = parseAll(
            """
            #EXTINF:-1 TVG-ID="upper" Group-Title="Upper",Channel
            http://host/8.ts
            """.trimIndent()
        ).single()
        assertNull(entry.tvgId)
        assertNull(entry.group)

        var epg: String? = "unset"
        M3uParser.parse(
            sequenceOf("""#EXTM3U URL-TVG="http://guide.example/g.xml""""),
            onHeader = { epg = it.epgUrl },
        ) { }
        assertNull(epg)
    }

    @Test
    fun `attribute values are not trimmed`() {
        val entry = parseAll(
            """
            #EXTINF:-1 tvg-id=" bbc1 " group-title="  " tvg-logo=" http://img/a.png",Channel
            http://host/9.ts
            """.trimIndent()
        ).single()
        assertEquals(" bbc1 ", entry.tvgId)
        assertEquals("  ", entry.group)
        assertEquals(" http://img/a.png", entry.logo)

        var epg: String? = null
        M3uParser.parse(
            sequenceOf("""#EXTM3U url-tvg=" http://guide.example/g.xml """"),
            onHeader = { epg = it.epgUrl },
        ) { }
        // The guide address, unlike entry attributes, is a URL and is trimmed.
        assertEquals("http://guide.example/g.xml", epg)
    }

    @Test
    fun `a leading byte-order mark does not hide the header`() {
        var epg: String? = null
        val count = M3uParser.parse(
            sequenceOf(
                "\uFEFF#EXTM3U url-tvg=\"http://guide.example/g.xml\"",
                "#EXTINF:-1,Channel",
                "http://host/1.ts",
            ),
            onHeader = { epg = it.epgUrl },
        ) { }
        assertEquals("http://guide.example/g.xml", epg)
        assertEquals(1, count)
    }

    @Test
    fun `a comma-separated guide list yields its first http address`() {
        var epg: String? = null
        M3uParser.parse(
            sequenceOf("""#EXTM3U url-tvg="guide.xml, http://a.example/g.xml ,http://b.example/g.xml""""),
            onHeader = { epg = it.epgUrl },
        ) { }
        assertEquals("http://a.example/g.xml", epg)
    }

    @Test
    fun `a bare logo attribute is not used as the logo`() {
        val entry = parseAll(
            """
            #EXTINF:-1 logo="http://img/x.png",Channel
            http://host/10.ts
            """.trimIndent()
        ).single()
        assertNull(entry.logo)
    }
}
