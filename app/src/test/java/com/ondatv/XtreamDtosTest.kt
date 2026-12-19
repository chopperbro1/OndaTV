package com.ondatv

import com.ondatv.data.remote.xtream.parseEpgEntry
import com.ondatv.data.remote.xtream.parseEpisode
import com.ondatv.data.remote.xtream.parseLiveStream
import com.ondatv.data.remote.xtream.parseSeries
import com.ondatv.data.remote.xtream.parseSeriesInfo
import com.ondatv.data.remote.xtream.parseVodInfo
import com.ondatv.data.remote.xtream.parseVodStream
import com.ondatv.data.remote.CatalogException
import com.squareup.moshi.JsonReader
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Field spellings, fallbacks and precedence of the player_api.php readers.
 */
class XtreamDtosTest {

    private fun reader(json: String): JsonReader =
        JsonReader.of(Buffer().writeUtf8(json)).apply { isLenient = true }

    @Test
    fun `epg channel id and container extensions are kept untrimmed`() {
        val live = parseLiveStream(reader("""{"stream_id":1,"epg_channel_id":" bbc1.uk "}"""))!!
        assertEquals(" bbc1.uk ", live.epgChannelId)

        val vod = parseVodStream(reader("""{"stream_id":2,"container_extension":" mkv "}"""))!!
        assertEquals(" mkv ", vod.containerExtension)

        val info = parseVodInfo(reader("""{"movie_data":{"container_extension":"  "}}"""))
        assertEquals("  ", info.containerExtension)

        val episode = parseEpisode(reader("""{"id":"9","container_extension":" mp4"}"""))!!
        assertEquals(" mp4", episode.containerExtension)
    }

    @Test
    fun `short epg takes whichever channel field comes first`() {
        val channelFirst = parseEpgEntry(
            reader("""{"channel_id":"c","epg_id":"e","start_timestamp":1,"stop_timestamp":2}""")
        )!!
        assertEquals("c", channelFirst.channelId)

        val epgFirst = parseEpgEntry(
            reader("""{"epg_id":"e","channel_id":"c","start_timestamp":1,"stop_timestamp":2}""")
        )!!
        assertEquals("e", epgFirst.channelId)

        // An empty first value does not claim the slot.
        val emptyFirst = parseEpgEntry(
            reader("""{"epg_id":"","channel_id":"c","start_timestamp":1,"stop_timestamp":2}""")
        )!!
        assertEquals("c", emptyFirst.channelId)
    }

    @Test
    fun `a bare id is not a stream or series id`() {
        assertNull(parseLiveStream(reader("""{"id":5,"name":"x"}""")))
        assertNull(parseVodStream(reader("""{"id":5,"name":"x"}""")))
        assertNull(parseSeries(reader("""{"id":5,"name":"x"}""")))
    }

    @Test
    fun `only name is read as the title`() {
        val live = parseLiveStream(reader("""{"stream_id":1,"title":"T","stream_display_name":"D"}"""))!!
        assertNull(live.name)

        val vod = parseVodStream(reader("""{"stream_id":1,"name":"  ","title":"T"}"""))!!
        assertEquals("  ", vod.name)
    }

    @Test
    fun `tmdb wins over tmdb_id, and vod info reads tmdb_id only`() {
        val vod = parseVodStream(reader("""{"stream_id":1,"tmdb_id":"111","tmdb":"222"}"""))!!
        assertEquals("222", vod.tmdb)

        val series = parseSeries(reader("""{"series_id":1,"tmdb_id":"111","tmdb":"222"}"""))!!
        assertEquals("222", series.tmdb)

        val info = parseVodInfo(reader("""{"info":{"tmdb":"222"}}"""))
        assertNull(info.tmdbId)
    }

    @Test
    fun `a five-based rating applies only before any rating and a later rating overwrites it`() {
        val fiveFirst = parseVodStream(reader("""{"stream_id":1,"rating_5based":4,"rating":""}"""))!!
        assertEquals(0.0, fiveFirst.rating, 0.0)

        val ratingFirst = parseVodStream(reader("""{"stream_id":1,"rating":"7","rating_5based":4}"""))!!
        assertEquals(7.0, ratingFirst.rating, 0.0)

        val twoFives = parseSeries(reader("""{"series_id":1,"rating_5based":3,"rating_5based":4}"""))!!
        assertEquals(6.0, twoFives.rating, 0.0)
    }

    @Test
    fun `vod info has no cover, cast or camel-case release fallbacks`() {
        val info = parseVodInfo(
            reader("""{"info":{"cover_big":"c.jpg","cast":"A","releaseDate":"2020","description":"D"}}""")
        )
        assertNull(info.movieImage)
        assertNull(info.actors)
        assertNull(info.releaseDate)
        assertEquals("D", info.plot)
    }

    @Test
    fun `series rows and series info have no description or actors fallbacks`() {
        val series = parseSeries(reader("""{"series_id":1,"description":"D","actors":"A"}"""))!!
        assertNull(series.plot)
        assertNull(series.cast)

        val info = parseSeriesInfo(reader("""{"info":{"description":"D","actors":"A","title":"T"}}"""))
        assertNull(info.plot)
        assertNull(info.cast)
        assertNull(info.name)
    }

    @Test
    fun `a bare episode object under a season key yields no episodes`() {
        val info = parseSeriesInfo(reader("""{"episodes":{"1":{"id":"9","episode_num":1}}}"""))
        assertEquals(emptyMap<Int, Any>(), info.episodes)
    }

    @Test
    fun `a non-numeric season key files the whole list under one season`() {
        val info = parseSeriesInfo(
            reader("""{"episodes":{"x":[{"id":"1","episode_num":1},{"id":"2","episode_num":2,"season":3}]}}""")
        )
        assertEquals(setOf(1), info.episodes.keys)
        assertEquals(listOf("1", "2"), info.episodes.getValue(1).map { it.id })

        // The key is not trimmed before it is read as a number.
        val padded = parseSeriesInfo(reader("""{"episodes":{" 2":[{"id":"1","season":5}]}}"""))
        assertEquals(setOf(5), padded.episodes.keys)
    }

    @Test
    fun `info replies that are not objects are refused, not read as empty`() {
        for (json in listOf("[]", "false", "\"Unauthorized\"", "<html>", "")) {
            assertThrows(CatalogException::class.java) { parseSeriesInfo(reader(json)) }
            assertThrows(CatalogException::class.java) { parseVodInfo(reader(json)) }
        }
        // An object with nothing in it is still an answer.
        assertEquals(emptyMap<Int, Any>(), parseSeriesInfo(reader("{}")).episodes)
    }

    @Test
    fun `stored container extensions are trimmed and default to mp4`() {
        assertEquals("mkv", com.ondatv.data.repo.containerExtensionOrDefault(" mkv "))
        assertEquals("mp4", com.ondatv.data.repo.containerExtensionOrDefault("   "))
        assertEquals("mp4", com.ondatv.data.repo.containerExtensionOrDefault(null))

        val info = parseSeriesInfo(
            reader(
                """{"episodes":{"1":[
                  {"id":"1","container_extension":" mkv ","direct_source":" HTTPS://cdn/x.mkv "},
                  {"id":"2","container_extension":"  ","direct_source":"rtmp://cdn/y"}
                ]}}"""
            )
        )
        val rows = com.ondatv.data.repo.episodeRowsFrom(7L, 3, info)
        assertEquals(listOf("mkv", "mp4"), rows.map { it.containerExtension })
        assertEquals(listOf("https://cdn/x.mkv", null), rows.map { it.directUrl })
    }
}
