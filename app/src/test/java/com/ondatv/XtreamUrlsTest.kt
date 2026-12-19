package com.ondatv

import com.ondatv.data.model.Episode
import com.ondatv.data.model.LiveStream
import com.ondatv.data.model.Movie
import com.ondatv.data.model.Playlist
import com.ondatv.data.model.PlaylistKind
import com.ondatv.data.remote.xtream.XtreamUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the URLs XtreamUrls builds. Runs under Robolectric so the real
 * android.net.Uri does the parsing and encoding, exactly as on a device.
 *
 * Path credentials go through `Uri.encode(v, "")`, which leaves only
 * `A-Z a-z 0-9 _ - ! . ~ ' ( ) *` intact and percent-encodes everything else
 * (uppercase hex, space as `%20`). Query parameters use the same encoding.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XtreamUrlsTest {

    private fun playlist(
        server: String,
        user: String = "u",
        pass: String = "p",
    ) = Playlist(
        name = "test",
        kind = PlaylistKind.XTREAM,
        serverUrl = server,
        username = user,
        password = pass,
    )

    private fun live(directUrl: String? = null) =
        LiveStream(playlistId = 1, streamId = 42, name = "ch", directUrl = directUrl)

    private fun movie(ext: String = "mp4", directUrl: String? = null) =
        Movie(playlistId = 1, streamId = 77, name = "m", containerExtension = ext, directUrl = directUrl)

    private fun episode(ext: String = "mkv", directUrl: String? = null) =
        Episode(
            playlistId = 1, seriesId = 5, episodeId = "9001", season = 1, episodeNum = 2,
            title = "e", containerExtension = ext, directUrl = directUrl,
        )

    // --- api ---------------------------------------------------------------

    @Test
    fun `api handshake goes under the server root`() {
        assertEquals(
            "http://host:8080/player_api.php?username=u&password=p",
            XtreamUrls.api(playlist("http://host:8080"), null),
        )
    }

    @Test
    fun `api trailing slash on the server is dropped`() {
        assertEquals(
            "http://host:8080/player_api.php?username=u&password=p",
            XtreamUrls.api(playlist("http://host:8080/"), null),
        )
    }

    @Test
    fun `api script is appended under a server path`() {
        assertEquals(
            "http://host:8080/iptv/player_api.php?username=u&password=p",
            XtreamUrls.api(playlist("http://host:8080/iptv"), null),
        )
    }

    @Test
    fun `api parameter order is username, password, action, then extras in order`() {
        assertEquals(
            "http://host:8080/iptv/player_api.php?username=u&password=p" +
                "&action=get_series_info&series_id=12&b=2&a=1",
            XtreamUrls.api(
                playlist("http://host:8080/iptv"),
                "get_series_info",
                "series_id" to "12", "b" to "2", "a" to "1",
            ),
        )
    }

    @Test
    fun `api extras without an action follow the credentials`() {
        assertEquals(
            "http://host/player_api.php?username=u&password=p&x=1",
            XtreamUrls.api(playlist("http://host"), null, "x" to "1"),
        )
    }

    @Test
    fun `api keeps the server address's own query and fragment`() {
        assertEquals(
            "http://host:8080/iptv/player_api.php?token=abc&username=u&password=p" +
                "&action=get_live_streams#frag",
            XtreamUrls.api(playlist("http://host:8080/iptv?token=abc#frag"), "get_live_streams"),
        )
    }

    @Test
    fun `api query values are percent-encoded`() {
        assertEquals(
            "http://host/player_api.php?username=a%20b%40c&password=%2F%23%3F%40%3A%2B%3D~*!%26%20" +
                "&action=x%20y",
            XtreamUrls.api(playlist("http://host", user = "a b@c", pass = "/#?@:+=~*!& "), "x y"),
        )
    }

    // --- xmltv -------------------------------------------------------------

    @Test
    fun `xmltv is appended under a server path`() {
        assertEquals(
            "http://host:8080/iptv/xmltv.php?username=u&password=p",
            XtreamUrls.xmltv(playlist("http://host:8080/iptv")),
        )
    }

    @Test
    fun `xmltv keeps the server address's own query and fragment`() {
        assertEquals(
            "http://host:8080/iptv/xmltv.php?token=abc&username=u&password=p#frag",
            XtreamUrls.xmltv(playlist("http://host:8080/iptv?token=abc#frag")),
        )
    }

    @Test
    fun `xmltv is null without a server`() {
        assertNull(XtreamUrls.xmltv(playlist("")))
        assertNull(XtreamUrls.xmltv(playlist("   ")))
    }

    // --- path credential encoding -------------------------------------------

    @Test
    fun `each reserved character in a password is encoded as Uri encode does`() {
        val expected = mapOf(
            "/" to "%2F",
            "#" to "%23",
            "?" to "%3F",
            "@" to "%40",
            ":" to "%3A",
            "+" to "%2B",
            "=" to "%3D",
            "~" to "~",
            "*" to "*",
            "!" to "!",
            " " to "%20",
        )
        for ((raw, enc) in expected) {
            assertEquals(
                "password '$raw'",
                "http://host/live/u/a${enc}b/42.ts",
                XtreamUrls.live(playlist("http://host", pass = "a${raw}b"), live()),
            )
        }
    }

    @Test
    fun `each reserved character in a username is encoded as Uri encode does`() {
        val expected = mapOf(
            "/" to "%2F",
            "#" to "%23",
            "?" to "%3F",
            "@" to "%40",
            ":" to "%3A",
            "+" to "%2B",
            "=" to "%3D",
            "~" to "~",
            "*" to "*",
            "!" to "!",
            " " to "%20",
        )
        for ((raw, enc) in expected) {
            assertEquals(
                "username '$raw'",
                "http://host/movie/a${enc}b/p/77.mp4",
                XtreamUrls.movie(playlist("http://host", user = "a${raw}b"), movie()),
            )
        }
    }

    @Test
    fun `all reserved characters together in both credentials`() {
        val p = playlist("http://host:8080/iptv", user = "us er/#", pass = "/#?@:+=~*! ")
        assertEquals(
            "http://host:8080/iptv/live/us%20er%2F%23/%2F%23%3F%40%3A%2B%3D~*!%20/42.ts",
            XtreamUrls.live(p, live()),
        )
        assertEquals(
            "http://host:8080/iptv/movie/us%20er%2F%23/%2F%23%3F%40%3A%2B%3D~*!%20/77.mp4",
            XtreamUrls.movie(p, movie()),
        )
        assertEquals(
            "http://host:8080/iptv/series/us%20er%2F%23/%2F%23%3F%40%3A%2B%3D~*!%20/9001.mkv",
            XtreamUrls.episode(p, episode()),
        )
    }

    @Test
    fun `playback uses the server address by plain concatenation`() {
        // Unlike the script URLs, a query on the server address is not moved:
        // the path is concatenated after it as text.
        assertEquals(
            "http://host/iptv?token=abc/live/u/p/42.ts",
            XtreamUrls.live(playlist("http://host/iptv?token=abc/"), live()),
        )
    }

    // --- extension -----------------------------------------------------------

    @Test
    fun `live container defaults to ts and takes an override`() {
        val p = playlist("http://host")
        assertEquals("http://host/live/u/p/42.ts", XtreamUrls.live(p, live()))
        assertEquals("http://host/live/u/p/42.m3u8", XtreamUrls.live(p, live(), "m3u8"))
    }

    @Test
    fun `extension is reduced to letters and digits`() {
        val p = playlist("http://host")
        assertEquals("http://host/live/u/p/42.m3u8", XtreamUrls.live(p, live(), ".m3u8"))
        assertEquals("http://host/movie/u/p/77.mp4", XtreamUrls.movie(p, movie(ext = ".mp4")))
        assertEquals("http://host/series/u/p/9001.mkv", XtreamUrls.episode(p, episode(ext = " mkv ")))
        assertEquals("http://host/movie/u/p/77.mp4", XtreamUrls.movie(p, movie(ext = "m p4")))
        // Nothing in the extension can reach the query, the fragment or another path.
        assertEquals("http://host/movie/u/p/77.mp4x", XtreamUrls.movie(p, movie(ext = "mp4?x#/../")))
    }

    @Test
    fun `empty extension leaves a trailing dot`() {
        val p = playlist("http://host")
        assertEquals("http://host/live/u/p/42.", XtreamUrls.live(p, live(), ""))
        assertEquals("http://host/movie/u/p/77.", XtreamUrls.movie(p, movie(ext = "")))
        assertEquals("http://host/series/u/p/9001.", XtreamUrls.episode(p, episode(ext = "")))
        assertEquals("http://host/movie/u/p/77.", XtreamUrls.movie(p, movie(ext = "..")))
    }

    @Test
    fun `episode id is percent-encoded as one path segment`() {
        val p = playlist("http://host")
        val e = episode().copy(episodeId = "9/../x?y#z")
        assertEquals("http://host/series/u/p/9%2F..%2Fx%3Fy%23z.mkv", XtreamUrls.episode(p, e))
    }

    // --- directUrl -------------------------------------------------------------

    @Test
    fun `directUrl takes precedence over construction`() {
        val p = playlist("http://host", user = "a/b", pass = "c#d")
        assertEquals("http://cdn/x.ts", XtreamUrls.live(p, live(directUrl = "http://cdn/x.ts"), "m3u8"))
        assertEquals("http://cdn/m.mkv", XtreamUrls.movie(p, movie(directUrl = "http://cdn/m.mkv")))
        assertEquals("http://cdn/e.mp4", XtreamUrls.episode(p, episode(directUrl = "http://cdn/e.mp4")))
    }
}
