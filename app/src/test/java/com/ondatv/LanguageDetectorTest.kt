package com.ondatv

import com.ondatv.data.remote.LanguageDetector
import org.junit.Assert.assertEquals
import java.util.Locale
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Language detection for the filter.
 *
 * The prefix cases are taken from this provider's real catalogue — live names
 * like `UK| BBC 1 HD` and `AR| BEIN SPORTS`, and category names like
 * `|EN| DRAMA`. The last group guards the failure that matters most: a word
 * that merely starts with letters two codes share must stay untagged, because
 * filing an English title under Norwegian hides it from the wrong viewers.
 */
class LanguageDetectorTest {

    @Test
    fun `reads bar-delimited name tags`() {
        assertEquals("en", LanguageDetector.fromText("UK| BBC 1 HD"))
        assertEquals("ar", LanguageDetector.fromText("AR| BEIN SPORTS 7 FHD"))
        assertEquals("fr", LanguageDetector.fromText("FR| LE 10"))
        assertEquals("de", LanguageDetector.fromText("DE| SAT.1"))
        assertEquals("es", LanguageDetector.fromText("ES| LA 1 HD"))
        assertEquals("en", LanguageDetector.fromText("US| ESPN+ PPV VIP"))
    }

    @Test
    fun `reads bracketed and category tags`() {
        assertEquals("fr", LanguageDetector.fromText("[FR] Dune Part Two"))
        assertEquals("es", LanguageDetector.fromText("(ES) Algo"))
        assertEquals("en", LanguageDetector.fromText("|EN| DRAMA"))
        assertEquals("en", LanguageDetector.fromText("|EN| BROADWAY/MUSICAL"))
    }

    @Test
    fun `reads spaced separators`() {
        assertEquals("fr", LanguageDetector.fromText("FR - Dune Part Two"))
        assertEquals("en", LanguageDetector.fromText("EN | SUGAR RUSH"))
        assertEquals("de", LanguageDetector.fromText("DE: Eine Sendung"))
    }

    @Test
    fun `maps countries to the language they broadcast in`() {
        assertEquals("en", LanguageDetector.fromText("GB| Channel"))
        assertEquals("pt", LanguageDetector.fromText("BR| Globo"))
        assertEquals("nl", LanguageDetector.fromText("NL| NPO 1"))
        assertEquals("tr", LanguageDetector.fromText("TR| Kanal D"))
        // `UK` is Ukrainian as a language code; on a panel it means the United
        // Kingdom, and that reading has to win or BBC ends up filtered out of
        // an English selection.
        assertEquals("en", LanguageDetector.fromText("UK| ITV X VIP"))
        assertEquals("uk", LanguageDetector.fromText("UA| Kyiv"))
    }

    @Test
    fun `falls back to the category when the name declares nothing`() {
        assertEquals(
            "en",
            LanguageDetector.detect("The Gray Man 4K", "|EN| 4K MOVIES"),
        )
        // A tagged name wins over a tagged category.
        assertEquals(
            "fr",
            LanguageDetector.detect("FR| Un film", "|EN| FILMS"),
        )
    }

    @Test
    fun `leaves ordinary titles untagged`() {
        assertNull(LanguageDetector.fromText("NO EVENT STREAMING NOW - | 8"))
        assertNull(LanguageDetector.fromText("ITV X VIP"))
        assertNull(LanguageDetector.fromText("WALL-E"))
        assertNull(LanguageDetector.fromText("NETFLIX KIDS"))
        assertNull(LanguageDetector.fromText("TOP IMDB/OSCAR MOVIES"))
        assertNull(LanguageDetector.fromText("24/7 SHOWS VIP"))
    }

    @Test
    fun `ignores unknown and empty input`() {
        assertNull(LanguageDetector.fromText(null))
        assertNull(LanguageDetector.fromText(""))
        assertNull(LanguageDetector.fromText("   "))
        assertNull(LanguageDetector.fromText("XX| Something"))
        assertNull(LanguageDetector.fromText("MKV| Remux"))
        assertNull(LanguageDetector.detect(null, null))
    }

    @Test
    fun `tags read the same under a Turkish default locale`() {
        // Default-locale case mapping turns `it` into `İT` there, which
        // matched nothing and left every such tag untagged.
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("it", LanguageDetector.fromText("IT| RAI 1"))
            assertEquals("hi", LanguageDetector.fromText("IN| STAR PLUS"))
            assertEquals("fi", LanguageDetector.fromText("[fi] Uutiset"))
        } finally {
            Locale.setDefault(saved)
        }
    }
}
