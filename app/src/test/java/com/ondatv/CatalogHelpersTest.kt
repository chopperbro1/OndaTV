package com.ondatv

import com.ondatv.data.model.Movie
import com.ondatv.data.remote.xtream.XtVodInfo
import com.ondatv.data.remote.xtream.parseSeriesInfo
import com.ondatv.data.repo.episodeRowsFrom
import com.ondatv.data.repo.mergePanelDetails
import com.squareup.moshi.JsonReader
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The pure pieces of CatalogRepository: episode caching rows and panel detail merging. */
class CatalogHelpersTest {

    private fun info(json: String) =
        parseSeriesInfo(JsonReader.of(Buffer().writeUtf8(json)).apply { isLenient = true })

    @Test
    fun `duplicate episode ids keep the first row only`() {
        val rows = episodeRowsFrom(
            playlistId = 1,
            seriesId = 5,
            info = info(
                """{"episodes":{"1":[{"id":"10","title":"A"},{"id":"11"},{"id":"10","title":"dup"}],
                   "2":[{"id":"11","title":"dup2"},{"title":"no id"},{"id":"12"}]}}"""
            ),
        )
        assertEquals(listOf("10", "11", "12"), rows.map { it.episodeId })
        assertEquals("A", rows.first().title)
        assertEquals(listOf(1, 1, 2), rows.map { it.season })
    }

    @Test
    fun `episode stills are normalised and only http kept`() {
        val rows = episodeRowsFrom(
            1, 5,
            info(
                """{"episodes":{"1":[
                    {"id":"1","info":{"movie_image":" HTTPS://cdn/a.jpg "}},
                    {"id":"2","info":{"movie_image":"file:///sdcard/x.jpg"}},
                    {"id":"3","info":{"movie_image":"content://evil/x"}}]}}"""
            ),
        )
        assertEquals(listOf("https://cdn/a.jpg", null, null), rows.map { it.stillUrl })
    }

    private val info = XtVodInfo(
        name = null, movieImage = "http://p/poster.jpg", releaseDate = "2020", durationSecs = 5400,
        director = "D", actors = "A", plot = "P", genre = "G", tmdbId = "9", containerExtension = "mkv",
    )

    @Test
    fun `panel details fill gaps without overwriting or changing the container`() {
        val movie = Movie(playlistId = 1, streamId = 7, name = "m", containerExtension = "mp4", plot = "Own plot")
        val merged = mergePanelDetails(movie, info)
        assertEquals("Own plot", merged.plot)
        assertEquals("D", merged.director)
        assertEquals("A", merged.actors)
        assertEquals(5400, merged.durationSecs)
        assertEquals("http://p/poster.jpg", merged.posterUrl)
        assertEquals("mp4", merged.containerExtension)
    }

    @Test
    fun `nothing new from the panel leaves the movie as it was`() {
        val full = mergePanelDetails(Movie(playlistId = 1, streamId = 7, name = "m"), info)
        assertEquals(full, mergePanelDetails(full, info))
        val bare = XtVodInfo(null, "ftp://x", null, 0, null, null, null, null, null, null)
        val movie = Movie(playlistId = 1, streamId = 7, name = "m")
        assertEquals(movie, mergePanelDetails(movie, bare))
        assertNull(mergePanelDetails(movie, bare).posterUrl)
    }
}
