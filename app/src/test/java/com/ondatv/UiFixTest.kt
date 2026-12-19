package com.ondatv

import androidx.compose.ui.input.key.Key
import androidx.media3.common.PlaybackException
import com.ondatv.data.model.Category
import com.ondatv.data.model.ContentKind
import com.ondatv.data.model.Movie
import com.ondatv.data.repo.PlaybackKeys
import com.ondatv.ui.home.BrowseItem
import com.ondatv.ui.home.BrowseUiState
import com.ondatv.ui.home.GuideMath
import com.ondatv.ui.home.buildGridRows
import com.ondatv.ui.home.guideEdgeShiftDelta
import com.ondatv.ui.onboarding.OnboardingViewModel
import com.ondatv.ui.onboarding.ServerLifecycle
import com.ondatv.ui.player.PlayerUiState
import com.ondatv.ui.player.describePlaybackError
import com.ondatv.ui.player.isButtonActivationKey
import com.ondatv.ui.settings.summarizeM3uSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for the UI / player / lifecycle helpers fixed in this batch. */
@OptIn(ExperimentalCoroutinesApi::class)
class UiFixTest {

    @Test
    fun `a gone stream is permanent, a refused one is retried`() {
        for (status in listOf(404, 410)) {
            assertTrue(com.ondatv.ui.player.isPermanentHttpStatus(status))
            assertEquals(
                "This stream is no longer on the provider's server.",
                describePlaybackError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, null, status),
            )
        }
        for (status in listOf(null, 403, 408, 429, 500, 503)) {
            assertFalse("$status", com.ondatv.ui.player.isPermanentHttpStatus(status))
        }
        // The connection-limit explanation stays for a 403.
        assertTrue(
            describePlaybackError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, null, 403)
                .contains("connection limit")
        )
    }

    @Test
    fun `describePlaybackError handles behind-live-window and redacts fallback credentials`() {
        val liveMsg = describePlaybackError(
            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
            "BehindLiveWindowException",
        )
        assertTrue(liveMsg.contains("live", ignoreCase = true))

        val fallback = describePlaybackError(
            PlaybackException.ERROR_CODE_UNSPECIFIED,
            "Failed reading http://alice:s3cret@panel.example:8080/live?token=tok999&password=pw1",
        )
        assertFalse(fallback.contains("s3cret"))
        assertFalse(fallback.contains("tok999"))
        assertFalse(fallback.contains("pw1"))

        assertEquals(
            "Playback failed.",
            describePlaybackError(PlaybackException.ERROR_CODE_UNSPECIFIED, null),
        )
        assertEquals(
            "Playback failed.",
            describePlaybackError(PlaybackException.ERROR_CODE_UNSPECIFIED, "   "),
        )
    }

    @Test
    fun `PlayerUiState keepAwake is true only while playing, buffering, or reconnecting`() {
        assertTrue(PlayerUiState(isPlaying = true, isBuffering = false, isReconnecting = false).keepAwake)
        assertTrue(PlayerUiState(isPlaying = false, isBuffering = true, isReconnecting = false).keepAwake)
        assertTrue(PlayerUiState(isPlaying = false, isBuffering = false, isReconnecting = true).keepAwake)
        assertFalse(PlayerUiState(isPlaying = false, isBuffering = false, isReconnecting = false).keepAwake)
        assertFalse(
            PlayerUiState(
                isPlaying = false,
                isBuffering = false,
                isReconnecting = false,
                error = "Playback failed.",
            ).keepAwake
        )
    }

    @Test
    fun `button activation keys accept select keys and exclude hardware media keys`() {
        assertTrue(isButtonActivationKey(Key.DirectionCenter))
        assertTrue(isButtonActivationKey(Key.Enter))
        assertTrue(isButtonActivationKey(Key.NumPadEnter))
        assertTrue(isButtonActivationKey(Key.Spacebar))

        assertFalse(isButtonActivationKey(Key.MediaPlayPause))
        assertFalse(isButtonActivationKey(Key.MediaPlay))
        assertFalse(isButtonActivationKey(Key.MediaPause))
        assertFalse(isButtonActivationKey(Key.MediaFastForward))
        assertFalse(isButtonActivationKey(Key.MediaRewind))
        assertFalse(isButtonActivationKey(Key.MediaStop))
    }

    @Test
    fun `buildGridRows namespaces category header keys so reserved names cannot collide`() {
        val favMovie = Movie(playlistId = 1, streamId = 1, name = "Fav", categoryId = "favorites")
        val catFavMovie = Movie(playlistId = 1, streamId = 2, name = "InFavCat", categoryId = "favorites")
        val catOtherMovie = Movie(playlistId = 1, streamId = 3, name = "InOtherCat", categoryId = "other")
        val orphanMovie = Movie(playlistId = 1, streamId = 4, name = "Orphan", categoryId = null)

        val rows = buildGridRows(
            BrowseUiState(
                kind = ContentKind.MOVIE,
                categories = listOf(
                    Category(id = "all", playlistId = 1, name = "All Cat", kind = ContentKind.MOVIE),
                    Category(id = "favorites", playlistId = 1, name = "Fav Cat", kind = ContentKind.MOVIE),
                    Category(id = "other", playlistId = 1, name = "Other Cat", kind = ContentKind.MOVIE),
                ),
                items = listOf(
                    BrowseItem.MovieItem(favMovie, null),
                    BrowseItem.MovieItem(catFavMovie, null),
                    BrowseItem.MovieItem(catOtherMovie, null),
                    BrowseItem.MovieItem(orphanMovie, null),
                ),
                favoriteMediaKeys = setOf(PlaybackKeys.of(favMovie)),
            )
        )

        val keys = rows.map { it.key }
        assertEquals(keys.size, keys.distinct().size)
        assertTrue("header-favorites" in keys)
        assertTrue("header-cat-favorites" in keys)
        assertTrue("header-cat-other" in keys)
        assertTrue("header-other" in keys)
    }

    @Test
    fun `guideEdgeShiftDelta respects LTR and RTL layout directions`() {
        // LTR
        assertEquals(GuideMath.SHIFT_MILLIS, guideEdgeShiftDelta(Key.DirectionRight, isFirst = false, isLast = true, isRtl = false))
        assertEquals(-GuideMath.SHIFT_MILLIS, guideEdgeShiftDelta(Key.DirectionLeft, isFirst = true, isLast = false, isRtl = false))
        assertNull(guideEdgeShiftDelta(Key.DirectionRight, isFirst = true, isLast = false, isRtl = false))
        assertNull(guideEdgeShiftDelta(Key.DirectionLeft, isFirst = false, isLast = true, isRtl = false))

        // RTL: Left advances forward at last cell, Right goes backward at first cell
        assertEquals(GuideMath.SHIFT_MILLIS, guideEdgeShiftDelta(Key.DirectionLeft, isFirst = false, isLast = true, isRtl = true))
        assertEquals(-GuideMath.SHIFT_MILLIS, guideEdgeShiftDelta(Key.DirectionRight, isFirst = true, isLast = false, isRtl = true))
        assertNull(guideEdgeShiftDelta(Key.DirectionLeft, isFirst = true, isLast = false, isRtl = true))
        assertNull(guideEdgeShiftDelta(Key.DirectionRight, isFirst = false, isLast = true, isRtl = true))
    }

    @Test
    fun `OnboardingViewModel isHttpUrl matches schemes case-insensitively`() {
        assertTrue(OnboardingViewModel.isHttpUrl("http://example.com"))
        assertTrue(OnboardingViewModel.isHttpUrl("https://example.com"))
        assertTrue(OnboardingViewModel.isHttpUrl("HTTP://EXAMPLE.COM:8080"))
        assertTrue(OnboardingViewModel.isHttpUrl("Https://Example.com/path"))
        assertFalse(OnboardingViewModel.isHttpUrl("ftp://example.com"))
        assertFalse(OnboardingViewModel.isHttpUrl("example.com"))
    }

    @Test
    fun `summarizeM3uSource strips path tokens, query params, and userinfo`() {
        assertEquals(
            "http://iptv.example.com:8080",
            summarizeM3uSource("http://iptv.example.com:8080/get.php?username=bob&password=secret"),
        )
        assertEquals(
            "https://cdn.example.com",
            summarizeM3uSource("https://cdn.example.com/secret-token-abc123/playlist.m3u8"),
        )
        assertEquals(
            "https://panel.example.com:8443",
            summarizeM3uSource("https://user:pass@panel.example.com:8443/live/tok/list.m3u"),
        )
        assertEquals(
            "http://panel.example.com",
            summarizeM3uSource("http://panel.example.com:80/tok/list.m3u"),
        )
        assertEquals(
            "http://[::1]:8080",
            summarizeM3uSource("http://[::1]:8080/secret/list.m3u"),
        )
    }

    @Test
    fun `ServerLifecycle serializes rapid stop-start and invalidates old session before restarting`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
        var running = false
        val lifecycle = ServerLifecycle(
            scope = this,
            onStart = {
                events += "start"
                running = true
            },
            onStop = {
                events += "stop"
                running = false
            },
            isRunning = { running },
            dispatcher = dispatcher,
        )

        lifecycle.start()
        advanceUntilIdle()
        assertTrue(running)
        assertEquals(listOf("start"), events)

        // Rapid ON_STOP -> ON_START must stop first (invalidating sessions/code) and end running.
        lifecycle.stop()
        lifecycle.start()
        advanceUntilIdle()
        assertTrue(running)
        assertEquals(listOf("start", "stop", "start"), events)

        // Repeated start while already running does not restart.
        lifecycle.start()
        advanceUntilIdle()
        assertTrue(running)
        assertEquals(listOf("start", "stop", "start"), events)

        // Rapid start -> stop ends stopped.
        lifecycle.start()
        lifecycle.stop()
        advanceUntilIdle()
        assertFalse(running)

        // Close stops permanently and ignores further starts.
        lifecycle.close()
        lifecycle.start()
        advanceUntilIdle()
        assertFalse(running)
    }
}
