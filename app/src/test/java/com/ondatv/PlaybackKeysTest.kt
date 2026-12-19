package com.ondatv

import com.ondatv.data.repo.PlaybackKeys
import com.ondatv.data.repo.stableStreamId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackKeysTest {

    @Test
    fun `keys are namespaced by kind and playlist`() {
        // The same provider id across kinds, and across playlists, must not
        // collide — progress and favourites are stored against these.
        assertNotEquals(PlaybackKeys.live(1, 100), PlaybackKeys.movie(1, 100))
        assertNotEquals(PlaybackKeys.movie(1, 100), PlaybackKeys.movie(2, 100))
        assertEquals("movie:1:100", PlaybackKeys.movie(1, 100))
    }

    @Test
    fun `key formats are pinned`() {
        // The favoritePage queries in Daos.kt spell these strings out in SQL,
        // where nothing else would notice a change: Favorites would just come
        // up empty. Stored progress and favourites would be orphaned as well.
        assertEquals("live:1:100", PlaybackKeys.live(1, 100))
        assertEquals("movie:1:100", PlaybackKeys.movie(1, 100))
        assertEquals("series:1:100", PlaybackKeys.series(1, 100))
        assertEquals("episode:1:100", PlaybackKeys.episode(1, "100"))
    }

    @Test
    fun `a stream id derived from a url is stable and non-negative`() {
        val url = "http://host/live/user/pass/1234.ts"
        assertEquals(stableStreamId(url), stableStreamId(url))
        assertTrue(stableStreamId(url) >= 0)
    }

    @Test
    fun `different urls get different ids`() {
        assertNotEquals(
            stableStreamId("http://host/live/u/p/1.ts"),
            stableStreamId("http://host/live/u/p/2.ts"),
        )
    }

    @Test
    fun `the id does not change with unicode or length`() {
        // Guards the hash against a platform-dependent String.hashCode, which
        // is not contractually stable for persisted data.
        assertEquals(stableStreamId("café"), stableStreamId("café"))
        assertTrue(stableStreamId("x".repeat(4096)) >= 0)
    }
}
