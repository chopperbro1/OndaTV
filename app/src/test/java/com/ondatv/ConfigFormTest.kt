package com.ondatv

import com.ondatv.data.model.Playlist
import com.ondatv.data.model.PlaylistKind
import com.ondatv.data.remote.pairing.PlaylistForm
import com.ondatv.data.remote.pairing.RejectedForm
import com.ondatv.data.remote.pairing.SavedKeys
import com.ondatv.data.remote.pairing.configPageHtml
import com.ondatv.data.remote.pairing.deleteRefusal
import com.ondatv.data.remote.pairing.generateSessionToken
import com.ondatv.data.remote.pairing.keyDecision
import com.ondatv.data.remote.pairing.maskCredentials
import com.ondatv.data.remote.pairing.originOf
import com.ondatv.data.remote.pairing.playlistToAdd
import com.ondatv.data.remote.pairing.playlistToUpdate
import com.ondatv.data.remote.pairing.sessionCookieHeader
import com.ondatv.data.remote.pairing.sessionTokenFrom
import com.ondatv.data.remote.pairing.unlockPageHtml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Settings phone page: what its forms mean, and what it must not show. */
class ConfigFormTest {

    private val xtream = Playlist(
        id = 7,
        name = "Home",
        kind = PlaylistKind.XTREAM,
        serverUrl = "http://panel:8080",
        username = "bob",
        password = "pw-secret",
        m3uUrl = "http://m3u-secret/list",
        epgUrl = "http://epg-secret/guide",
        lastSyncedAt = 1234L,
        backupUrls = listOf("http://b1", "http://b2"),
    )

    private fun valid(form: PlaylistForm) = (form as PlaylistForm.Valid).playlist
    private fun error(form: PlaylistForm) = (form as PlaylistForm.Invalid).message

    private val addXtream = mapOf(
        "kind" to "XTREAM", "serverUrl" to " http://h ", "username" to "u", "password" to "p",
    )

    // MARK: - Keys

    @Test
    fun `a blank key is kept, a typed one trimmed, and clearing wins`() {
        assertNull(keyDecision("", clear = false))
        assertNull(keyDecision("   ", clear = false))
        assertEquals("abc", keyDecision(" abc ", clear = false))
        assertEquals("", keyDecision("", clear = true))
        assertEquals("", keyDecision("abc", clear = true))
    }

    // MARK: - Add

    @Test
    fun `the selected kind decides, even when the other kind is filled in too`() {
        val both = addXtream + ("m3uUrl" to "http://h/list.m3u")
        assertEquals(PlaylistKind.XTREAM, valid(playlistToAdd(both)).kind)
        assertEquals(PlaylistKind.M3U, valid(playlistToAdd(both + ("kind" to "M3U"))).kind)
        assertEquals("http://h", valid(playlistToAdd(both)).serverUrl)
        error(playlistToAdd(both + ("kind" to "OTHER")))
        error(playlistToAdd(both - "kind"))
    }

    @Test
    fun `a blank name gets the onboarding default`() {
        assertEquals("My provider", valid(playlistToAdd(addXtream + ("name" to " "))).name)
        val m3u = mapOf("kind" to "M3U", "m3uUrl" to "http://h/list.m3u")
        assertEquals("My playlist", valid(playlistToAdd(m3u)).name)
        assertEquals("Mine", valid(playlistToAdd(m3u + ("name" to " Mine "))).name)
    }

    @Test
    fun `each kind has its own required fields`() {
        for (required in listOf("serverUrl", "username", "password")) {
            error(playlistToAdd(addXtream - required))
            error(playlistToAdd(addXtream + (required to "  ")))
        }
        error(playlistToAdd(addXtream + ("kind" to "M3U")))
    }

    @Test
    fun `backups split on lines and commas and must be http`() {
        val raw = "http://a\r\n\r\n HTTPS://b , http://c,"
        assertEquals(
            listOf("http://a", "HTTPS://b", "http://c"),
            valid(playlistToAdd(addXtream + ("backups" to raw))).backupUrls,
        )
        val message = error(playlistToAdd(addXtream + ("backups" to "http://a\nb.example")))
        assertTrue(message.contains("http://"))
        error(playlistToAdd(addXtream + ("backups" to "ftp://a")))
    }

    // MARK: - Edit

    @Test
    fun `blank secrets keep the stored values, and identity is preserved`() {
        val edited = valid(
            playlistToUpdate(
                xtream,
                mapOf(
                    "kind" to "XTREAM", "name" to "New", "serverUrl" to "http://new",
                    "username" to "eve", "password" to "", "m3uUrl" to " ", "epgUrl" to "",
                    "backups" to "",
                ),
            )
        )
        assertEquals(
            xtream.copy(
                name = "New", serverUrl = "http://new", username = "eve", backupUrls = emptyList(),
            ),
            edited,
        )
        assertEquals(7L, edited.id)
        assertEquals(1234L, edited.lastSyncedAt)
    }

    @Test
    fun `filled secrets replace the stored values`() {
        val edited = valid(
            playlistToUpdate(
                xtream,
                mapOf(
                    "kind" to "XTREAM", "password" to " p2 ", "m3uUrl" to "http://m2",
                    "epgUrl" to "http://e2",
                ),
            )
        )
        assertEquals(xtream.copy(password = "p2", m3uUrl = "http://m2", epgUrl = "http://e2"), edited)
    }

    @Test
    fun `switching kind keeps the other kind's fields`() {
        val asM3u = valid(playlistToUpdate(xtream, mapOf("kind" to "M3U")))
        assertEquals(xtream.copy(kind = PlaylistKind.M3U), asM3u)
        assertEquals(xtream, valid(playlistToUpdate(asM3u, mapOf("kind" to "XTREAM"))))
    }

    @Test
    fun `required fields are checked after merging`() {
        error(playlistToUpdate(xtream.copy(m3uUrl = ""), mapOf("kind" to "M3U")))
        error(playlistToUpdate(xtream, mapOf("kind" to "XTREAM", "username" to "")))
        error(playlistToUpdate(xtream, mapOf("kind" to "XTREAM", "backups" to "nope")))
    }

    @Test
    fun `masked backups that come back untouched keep their passwords`() {
        val stored = listOf("http://b/get.php?password=one", "http://b/get.php?password=two")
        val playlist = xtream.copy(backupUrls = stored)
        val shown = stored.joinToString("\r\n", transform = ::maskCredentials)
        assertFalse(shown.contains("one"))
        val same = playlistToUpdate(playlist, mapOf("kind" to "XTREAM", "backups" to shown))
        assertEquals(stored, valid(same).backupUrls)

        val changed = shown.replace("http://b/", "http://c/")
        error(playlistToUpdate(playlist, mapOf("kind" to "XTREAM", "backups" to changed)))
    }

    // MARK: - Delete

    @Test
    fun `deleting needs the confirmation`() {
        assertNotNull(deleteRefusal(mapOf("id" to "7")))
        assertNotNull(deleteRefusal(mapOf("id" to "7", "confirm" to "")))
        assertNull(deleteRefusal(mapOf("id" to "7", "confirm" to "1")))
    }

    // MARK: - Pages

    @Test
    fun `playlist details are escaped wherever they appear`() {
        val hostile = xtream.copy(
            name = "\"><script>x</script>",
            serverUrl = "http://h/\"><script>",
            username = "\"><script>",
            backupUrls = listOf("http://b/</textarea><script>"),
        )
        val html = configPageHtml(listOf(hostile), SavedKeys(tmdb = true, tvdb = false))
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("&lt;script&gt;"))
    }

    @Test
    fun `saved secrets are not on the page`() {
        val m3u = xtream.copy(
            id = 8,
            kind = PlaylistKind.M3U,
            m3uUrl = "http://h/get.php?username=bob&password=pw-secret",
            backupUrls = listOf("http://b/get.php?password=pw-secret", "http://u:pw-secret@b/x"),
        )
        val html = configPageHtml(listOf(xtream, m3u), SavedKeys(tmdb = true, tvdb = false))
        assertFalse(html.contains("pw-secret"))
        assertFalse(html.contains("m3u-secret"))
        assertFalse(html.contains("epg-secret"))
        // The M3U summary shows only where the playlist lives: a token in its
        // path is beyond any masking.
        assertTrue(html.contains("http://h<br>"))
        assertFalse(html.contains("http://h/get.php"))
        // What may be edited in place is there.
        assertTrue(html.contains("value=\"http://panel:8080\""))
        assertTrue(html.contains("value=\"bob\""))
        assertTrue(html.contains("http://b1\nhttp://b2"))
        assertTrue(html.contains("A key is saved — leave blank to keep it"))
        assertTrue(html.contains("No key saved"))
    }

    @Test
    fun `the opening playlist is marked and the others can be made it`() {
        val other = xtream.copy(id = 8, name = "Other")
        val html = configPageHtml(listOf(xtream, other), SavedKeys(false, false), activeId = 8)
        val sections = html.split("<section>").drop(1)
        assertTrue(sections[0].contains("action=\"/playlists/activate\""))
        assertFalse(sections[0].contains("Opens on the TV"))
        assertTrue(sections[1].contains("Opens on the TV"))
        assertFalse(sections[1].contains("action=\"/playlists/activate\""))
    }

    @Test
    fun `only the edit form explains what happens to the guide`() {
        val hint = "clears a guide URL"
        assertFalse(configPageHtml(emptyList(), SavedKeys(false, false)).contains(hint))
        assertTrue(configPageHtml(listOf(xtream), SavedKeys(false, false)).contains(hint))
    }

    @Test
    fun `a name that looks like a credential is not masked`() {
        val html = configPageHtml(listOf(xtream.copy(name = "pass=1")), SavedKeys(false, false))
        assertTrue(html.contains("value=\"pass=1\""))
    }

    @Test
    fun `a rejected form comes back without its secrets`() {
        val typed = mapOf(
            "kind" to "M3U", "name" to "Typed name", "password" to "typed-secret",
            "m3uUrl" to "http://typed-secret", "epgUrl" to "http://typed-secret",
            "serverUrl" to "http://u:typed-secret@h",
            "backups" to "http://b3\nhttp://b/?password=typed-secret",
        )
        for (id in listOf(null, 7L)) {
            val html = configPageHtml(
                listOf(xtream), SavedKeys(false, false), "No <good>", RejectedForm(id, typed),
            )
            assertFalse(html.contains("typed-secret"))
            assertTrue(html.contains("Typed name"))
            assertTrue(html.contains("http://b3"))
            assertTrue(html.contains("No &lt;good&gt;"))
        }
    }

    @Test
    fun `credentials in a URL are masked`() {
        assertEquals(
            "http://h/a?username=bob&password=••••&TOKEN=••••",
            maskCredentials("http://h/a?username=bob&password=x&TOKEN=y"),
        )
        assertEquals(
            "http://••••@h:80/a?access_token=••••&api_key=••••&session_token=••••&bypass=1",
            maskCredentials("http://bob:pw@h:80/a?access_token=t1&api_key=k2&session_token=t3&bypass=1"),
        )
        assertEquals("http://••••@h:80/a", maskCredentials("http://bob:pw@h:80/a"))
        assertEquals("http://h:80/a@b", maskCredentials("http://h:80/a@b"))
    }

    @Test
    fun `every post-unlock form embeds the csrf token`() {
        val other = xtream.copy(id = 8, name = "Other")
        val html = configPageHtml(
            listOf(xtream, other),
            SavedKeys(false, false),
            activeId = 7,
            csrfToken = "csrf-tok-123",
        )
        val formCount = Regex("<form ").findAll(html).count()
        val tokenCount = Regex("""<input type="hidden" name="csrf" value="csrf-tok-123">""").findAll(html).count()
        assertTrue(formCount >= 6)
        assertEquals(formCount, tokenCount)
    }

    // MARK: - Session

    @Test
    fun `session tokens are long, URL-safe and unique`() {
        val token = generateSessionToken()
        assertTrue(token.matches(Regex("[A-Za-z0-9_-]{43,}")))
        assertNotEquals(token, generateSessionToken())
    }

    @Test
    fun `the cookie is locked down and read back`() {
        val header = sessionCookieHeader("abc")
        for (attribute in listOf("HttpOnly", "Path=/", "SameSite=Strict")) {
            assertTrue(header.contains(attribute))
        }
        assertEquals("abc", sessionTokenFrom("x=1; onda_session=abc; y=2"))
        assertNull(sessionTokenFrom("xonda_session=abc"))
        assertNull(sessionTokenFrom(""))
    }

    @Test
    fun `the unlock page asks for the code and nothing else`() {
        val html = unlockPageHtml()
        assertTrue(html.contains("name=\"code\""))
        assertEquals(1, Regex("<form").findAll(html).count())
    }

    @Test
    fun `the origin of an address is its scheme, host and port only`() {
        assertEquals("http://h:8080", originOf("http://h:8080/get/tok3n/list.m3u?x=1#frag"))
        assertEquals("https://cdn.example", originOf("HTTPS://u:pw@cdn.example?password=x"))
        assertEquals("http://h", originOf(" http://h "))
        assertEquals("", originOf("not a url"))
        assertEquals("", originOf("http://"))
    }

    @Test
    fun `an M3U path token is not on the page`() {
        val m3u = xtream.copy(id = 9, kind = PlaylistKind.M3U, m3uUrl = "http://cdn.example:81/play/Zx9Tok3n/list.m3u")
        val html = configPageHtml(listOf(m3u), SavedKeys(tmdb = false, tvdb = false))
        assertFalse(html.contains("Zx9Tok3n"))
        assertTrue(html.contains("http://cdn.example:81<br>"))
    }
}
