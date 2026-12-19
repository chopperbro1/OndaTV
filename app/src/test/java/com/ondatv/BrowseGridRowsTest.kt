package com.ondatv

import com.ondatv.data.model.Category
import com.ondatv.data.model.ContentKind
import com.ondatv.data.model.LiveStream
import com.ondatv.data.model.Movie
import com.ondatv.data.model.Playlist
import com.ondatv.data.model.PlaylistKind
import com.ondatv.data.repo.PlaybackKeys
import com.ondatv.data.model.WatchProgress
import com.ondatv.ui.home.BrowseItem
import com.ondatv.ui.home.BrowseUiState
import com.ondatv.ui.home.GridRow
import com.ondatv.ui.home.buildGridRows
import com.ondatv.ui.home.favoritesEmptyMessage
import com.ondatv.ui.home.railIndexOf
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests the grid section builder: under "All" the loaded pages group into a
 * Favorites section (first) then one section per category in provider order,
 * favorites pulled out of their category so no tile repeats or drops. Selecting
 * one category in the rail stays flat, and so does the rail's Favorites entry.
 * Channels are favourited under their favoriteKey, having no metadata mediaKey.
 */
class BrowseGridRowsTest {

    private fun category(id: String, name: String, kind: ContentKind = ContentKind.MOVIE) =
        Category(id = id, playlistId = 1, name = name, kind = kind)

    private fun movie(id: Int, name: String, categoryId: String?) =
        Movie(playlistId = 1, streamId = id, name = name, categoryId = categoryId)

    private fun movieItem(id: Int, name: String, categoryId: String?) =
        BrowseItem.MovieItem(movie = movie(id, name, categoryId), progress = null)

    private fun channel(id: Int, name: String, categoryId: String?) = BrowseItem.Channel(
        stream = LiveStream(playlistId = 1, streamId = id, name = name, categoryId = categoryId),
        now = null,
        nowProgress = null,
    )

    private fun sectionTitles(rows: List<GridRow>) =
        rows.filterIsInstance<GridRow.Header>().map { it.title }

    private fun tileTitles(rows: List<GridRow>) =
        rows.filterIsInstance<GridRow.Tile>().map { it.item.title }

    private fun state(
        categories: List<Category>,
        items: List<BrowseItem>,
        favorites: Set<String> = emptySet(),
        selectedCategoryId: String? = null,
        continueWatching: List<WatchProgress> = emptyList(),
        kind: ContentKind = ContentKind.MOVIE,
        favoritesOnly: Boolean = false,
    ) = BrowseUiState(
        kind = kind,
        categories = categories,
        items = items,
        favoriteMediaKeys = favorites,
        selectedCategoryId = selectedCategoryId,
        continueWatching = continueWatching,
        favoritesOnly = favoritesOnly,
    )

    @Test
    fun `favorites section first then categories in order, no duplicates or drops`() {
        val m1 = movie(1, "M1", "c1")
        val m2 = movie(2, "M2", "c2")
        val l1 = LiveStream(playlistId = 1, streamId = 100, name = "L1", categoryId = "c1")
        val rows = buildGridRows(
            state(
                categories = listOf(category("c1", "Action"), category("c2", "Comedy")),
                items = listOf(
                    BrowseItem.MovieItem(movie = m1, progress = null),
                    BrowseItem.MovieItem(movie = m2, progress = null),
                    BrowseItem.Channel(stream = l1, now = null, nowProgress = null),
                ),
                favorites = setOf(PlaybackKeys.of(m1)),
            ),
        )
        assertEquals(listOf("Favorites", "Action", "Comedy"), sectionTitles(rows))
        assertEquals(listOf("M1", "L1", "M2"), tileTitles(rows))
    }

    @Test
    fun `no favorites header when nothing is favourited`() {
        val rows = buildGridRows(
            state(
                categories = listOf(category("c1", "Action")),
                items = listOf(movieItem(1, "M1", "c1"), channel(100, "L1", "c1")),
            ),
        )
        assertFalse(sectionTitles(rows).contains("Favorites"))
        assertEquals(listOf("M1", "L1"), tileTitles(rows))
    }

    @Test
    fun `a channel has a favorite key but no metadata key`() {
        val item = channel(100, "L1", "c1")
        assertEquals("live:1:100", item.favoriteKey)
        // Null keeps channels out of the metadata lookup on every page.
        assertNull(item.mediaKey)
    }

    @Test
    fun `favorites only is just the tiles`() {
        val cw = WatchProgress(
            mediaKey = "movie:1:9",
            playlistId = 1,
            positionMs = 1000,
            durationMs = 10000,
            updatedAt = 0,
            title = "CW1",
            kind = ContentKind.MOVIE,
        )
        val rows = buildGridRows(
            state(
                categories = listOf(category("c1", "Action"), category("c2", "Comedy")),
                items = listOf(movieItem(1, "M1", "c1"), movieItem(2, "M2", "c2")),
                favorites = setOf("movie:1:1", "movie:1:2"),
                continueWatching = listOf(cw),
                favoritesOnly = true,
            ),
        )
        assertTrue(rows.all { it is GridRow.Tile })
        assertEquals(listOf("M1", "M2"), tileTitles(rows))
    }

    // MARK: - Empty Favorites list

    private fun emptyFavorites(
        kind: ContentKind,
        favorites: Set<String>,
        language: String?,
        playlistId: Long? = 1,
    ) = favoritesEmptyMessage(
        BrowseUiState(
            playlist = playlistId?.let { Playlist(id = it, name = "P", kind = PlaylistKind.XTREAM) },
            kind = kind,
            favoriteMediaKeys = favorites,
            activeLanguage = language,
            favoritesOnly = true,
        )
    )

    @Test
    fun `favorites hidden by the language filter are not called missing`() {
        // The platform names the language, in its own locale.
        val french = Locale.forLanguageTag("fr").displayLanguage
        val keys = mapOf(
            ContentKind.LIVE to PlaybackKeys.live(1, 5),
            ContentKind.MOVIE to PlaybackKeys.movie(1, 5),
            ContentKind.SERIES to PlaybackKeys.series(1, 5),
        )
        for ((kind, key) in keys) {
            val message = emptyFavorites(kind, setOf(key), "fr")
            assertEquals("No favorites in $french", message.title)
            assertTrue(message.detail.contains("language filter in Settings"))
        }
    }

    @Test
    fun `without hidden favorites the hint is how to add one`() {
        val movie = setOf(PlaybackKeys.movie(1, 5))
        val messages = listOf(
            emptyFavorites(ContentKind.MOVIE, emptySet(), "fr"),
            emptyFavorites(ContentKind.MOVIE, movie, language = null),
            // Favourites of another section or playlist are not hidden here.
            emptyFavorites(ContentKind.SERIES, movie, "fr"),
            emptyFavorites(ContentKind.MOVIE, setOf(PlaybackKeys.movie(11, 5)), "fr"),
            emptyFavorites(ContentKind.MOVIE, movie, "fr", playlistId = null),
        )
        for (message in messages) {
            assertEquals("No favorites yet", message.title)
            assertTrue(message.detail.contains("Add to Favorites"))
        }
    }

    @Test
    fun `rail index counts the All and Favorites rows`() {
        assertEquals(0, railIndexOf(favoritesOnly = false, entryIndex = -1))
        assertEquals(1, railIndexOf(favoritesOnly = true, entryIndex = -1))
        assertEquals(2, railIndexOf(favoritesOnly = false, entryIndex = 0))
        assertEquals(5, railIndexOf(favoritesOnly = false, entryIndex = 3))
    }

    @Test
    fun `selecting one category in the rail stays flat`() {
        val rows = buildGridRows(
            state(
                categories = listOf(category("c1", "Action"), category("c2", "Comedy")),
                items = listOf(movieItem(1, "M1", "c1"), movieItem(2, "M2", "c1")),
                selectedCategoryId = "c1",
            ),
        )
        assertEquals(emptyList<String>(), sectionTitles(rows))
        assertEquals(listOf("M1", "M2"), tileTitles(rows))
    }

    @Test
    fun `orphan category goes to Other rather than being dropped`() {
        val rows = buildGridRows(
            state(
                categories = listOf(category("c1", "Action")),
                items = listOf(movieItem(1, "M1", "c1"), movieItem(2, "M2", "cX")),
            ),
        )
        assertEquals(listOf("Action", "Other"), sectionTitles(rows))
        assertEquals(2, tileTitles(rows).size)
    }

    @Test
    fun `continue watching carousel is the first row`() {
        val cw = WatchProgress(
            mediaKey = "movie-1",
            playlistId = 1,
            positionMs = 1000,
            durationMs = 10000,
            updatedAt = 0,
            title = "CW1",
            kind = ContentKind.MOVIE,
        )
        val rows = buildGridRows(
            state(
                categories = listOf(category("c1", "Action")),
                items = listOf(movieItem(1, "M1", "c1")),
                continueWatching = listOf(cw),
            ),
        )
        assertTrue(rows.first() is GridRow.Carousel)
        assertEquals("Continue watching", (rows.first() as GridRow.Carousel).title)
    }

    @Test
    fun `a favourited live channel opens the favorites section under all`() {
        val rows = buildGridRows(
            state(
                categories = listOf(
                    category("c1", "Action", ContentKind.LIVE),
                    category("c2", "Comedy", ContentKind.LIVE),
                ),
                items = listOf(
                    channel(100, "L1", "c1"),
                    channel(101, "L2", "c2"),
                    channel(102, "L3", "c1"),
                ),
                favorites = setOf("live:1:102"),
                kind = ContentKind.LIVE,
            ),
        )
        assertEquals(listOf("Favorites", "Action", "Comedy"), sectionTitles(rows))
        assertEquals(listOf("L3", "L1", "L2"), tileTitles(rows))
    }

    @Test
    fun `items with no category go to Other rather than being dropped`() {
        // An M3U entry without a group has a null category; those used to
        // vanish from the "All" grid, which for a playlist with no groups at
        // all meant an empty screen.
        val rows = buildGridRows(
            state(
                categories = listOf(category("c1", "Action")),
                items = listOf(movieItem(1, "M1", "c1"), movieItem(2, "M2", null)),
            ),
        )
        assertEquals(listOf("Action", "Other"), sectionTitles(rows))
        assertEquals(listOf("M1", "M2"), tileTitles(rows))

        val ungrouped = buildGridRows(
            state(categories = emptyList(), items = listOf(movieItem(3, "M3", null))),
        )
        assertEquals(listOf("M3"), tileTitles(ungrouped))
    }
}
