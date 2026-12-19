package com.ondatv

import com.ondatv.data.remote.m3u.M3uClassifier
import com.ondatv.data.remote.m3u.M3uEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uClassifierTest {

    private fun entry(name: String, url: String, type: String? = null) =
        M3uEntry(name = name, url = url, type = type)

    @Test
    fun `a ts stream is live`() {
        assertEquals(
            M3uClassifier.Kind.Live,
            M3uClassifier.classify(entry("BBC One", "http://host/live/u/p/1.ts")),
        )
    }

    @Test
    fun `an mp4 under a movie path is a movie`() {
        assertEquals(
            M3uClassifier.Kind.Movie,
            M3uClassifier.classify(entry("Dune", "http://host/movie/u/p/42.mp4")),
        )
    }

    @Test
    fun `an SxxEyy token makes it an episode and splits the series name`() {
        val kind = M3uClassifier.classify(
            entry("Breaking Bad S02E07 - Negro y Azul", "http://host/series/u/p/9.mkv")
        )
        assertEquals(M3uClassifier.Kind.EpisodeOf("Breaking Bad", 2, 7), kind)
    }

    @Test
    fun `the NxM token form is also an episode`() {
        assertEquals(
            M3uClassifier.Kind.EpisodeOf("The Wire", 3, 12),
            M3uClassifier.classify(entry("The Wire 3x12", "http://host/series/u/p/10.mkv")),
        )
    }

    @Test
    fun `the episode title comes from the text after the token`() {
        val result = M3uClassifier.classification(
            entry("Breaking Bad S02E07 - Negro y Azul", "http://host/series/u/p/9.mkv")
        )
        assertEquals("Negro y Azul", result.episodeTitle)
    }

    @Test
    fun `a live path marker beats a video file extension`() {
        // `…/index.mpeg` and `/live/` are live endpoints even though the
        // extension looks like on-demand video. This ordering is the whole
        // reason the classifier checks live markers before extensions.
        assertEquals(
            M3uClassifier.Kind.Live,
            M3uClassifier.classify(entry("Channel", "http://host/live/u/p/5.mpeg")),
        )
        assertEquals(
            M3uClassifier.Kind.Live,
            M3uClassifier.classify(entry("Channel", "http://host/channel/5/index.mpeg")),
        )
    }

    @Test
    fun `an explicit video type marks VOD even on a live-looking url`() {
        assertEquals(
            M3uClassifier.Kind.Movie,
            M3uClassifier.classify(
                entry("Some Film", "http://host/stream/9/index.mpeg", type = "video")
            ),
        )
    }

    @Test
    fun `m3u8 is live, not a video file`() {
        assertEquals(
            M3uClassifier.Kind.Live,
            M3uClassifier.classify(entry("Channel", "http://host/x/9.m3u8")),
        )
    }

    @Test
    fun `an extensionless url defaults to live`() {
        assertEquals(
            M3uClassifier.Kind.Live,
            M3uClassifier.classify(entry("Channel", "http://host/abc/9")),
        )
    }

    @Test
    fun `a title that is only a token is not an episode`() {
        // There would be no series name to file it under.
        assertNull(M3uClassifier.episodeInfo("S01E01"))
    }

    @Test
    fun `query strings do not confuse the extension test`() {
        assertTrue(M3uClassifier.isLiveStreamUrl("http://host/live/u/p/1.ts?token=abc"))
        assertEquals(
            M3uClassifier.Kind.Movie,
            M3uClassifier.classify(entry("Film", "http://host/vod/1.mkv?token=abc")),
        )
    }

    @Test
    fun `a VOD group title alone does not make an entry a movie`() {
        val entry = M3uEntry(name = "Film", url = "http://host/abc/9", group = "VOD | Action")
        assertEquals(M3uClassifier.Kind.Live, M3uClassifier.classify(entry))
    }

    @Test
    fun `a type attribute with surrounding whitespace is not a VOD marker`() {
        assertEquals(
            M3uClassifier.Kind.Live,
            M3uClassifier.classify(entry("Channel", "http://host/abc/9", type = " video ")),
        )
        assertEquals(
            M3uClassifier.Kind.Movie,
            M3uClassifier.classify(entry("Channel", "http://host/abc/9", type = "VIDEO")),
        )
    }

    @Test
    fun `separator trimming stops at non-space whitespace between separators`() {
        // Whitespace, then separators and spaces, then whitespace: the tab
        // between the two dashes ends the separator pass.
        val info = M3uClassifier.episodeInfo("Show -\t- S01E02 -\t- Pilot")!!
        assertEquals("Show -", info.series)
        assertEquals("- Pilot", info.title)
    }

    @Test
    fun `classification ignores a Turkish default locale`() {
        // In tr-TR, "I".lowercase() is a dotless ı, so "/MOVIE/" would not
        // match "/movie/" and the entry would fall through to live.
        val saved = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale("tr", "TR"))
        try {
            assertEquals(
                M3uClassifier.Kind.Movie,
                M3uClassifier.classify(entry("Dune", "http://HOST/MOVIE/U/P/42.MKV")),
            )
            assertEquals(
                M3uClassifier.Kind.Movie,
                M3uClassifier.classify(entry("Dune", "http://host/x/42", type = "MOVIE")),
            )
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }
}
