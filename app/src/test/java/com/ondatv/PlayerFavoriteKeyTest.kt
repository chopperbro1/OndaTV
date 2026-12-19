package com.ondatv

import com.ondatv.data.repo.PlaybackKeys
import com.ondatv.ui.player.favoriteKeyFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerFavoriteKeyTest {

    @Test
    fun `channel, movie and series keys pass through unchanged`() {
        for (key in listOf(
            PlaybackKeys.live(1, 100),
            PlaybackKeys.movie(2, 200),
            PlaybackKeys.series(3, 300),
        )) {
            assertEquals(key, favoriteKeyFor(key, seriesIdForEpisode = null))
            // A stray series id must not redirect a key that is not an episode's.
            assertEquals(key, favoriteKeyFor(key, seriesIdForEpisode = 9))
        }
    }

    @Test
    fun `an episode is favourited as its series, in its own playlist`() {
        assertEquals("series:1:42", favoriteKeyFor(PlaybackKeys.episode(1, "555"), 42))
        assertEquals("series:7:42", favoriteKeyFor(PlaybackKeys.episode(7, "555"), 42))
    }

    @Test
    fun `an episode id containing a colon still resolves`() {
        assertEquals("series:7:42", favoriteKeyFor(PlaybackKeys.episode(7, "s1:e2"), 42))
    }

    @Test
    fun `an episode with no known series has no favourite key`() {
        assertNull(favoriteKeyFor(PlaybackKeys.episode(1, "555"), null))
    }

    @Test
    fun `malformed keys have no favourite key`() {
        for (key in listOf(
            "",
            "live",
            "live:1",
            "live:1:",
            "movie:x:100",
            "trailer:1:100",
            "episode:x:555",
            "episode:1",
        )) {
            assertNull(key, favoriteKeyFor(key, seriesIdForEpisode = 42))
        }
    }
}
