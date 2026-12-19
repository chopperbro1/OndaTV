package com.ondatv

import com.ondatv.data.model.Playlist
import com.ondatv.data.model.PlaylistKind
import com.ondatv.data.remote.CatalogException
import com.ondatv.data.remote.pairing.CatalogueLoad
import com.ondatv.data.remote.pairing.ConfigHandler
import com.ondatv.data.remote.pairing.ConfigServer
import com.ondatv.data.remote.pairing.PairingServer
import com.ondatv.data.remote.pairing.SavedKeys
import com.ondatv.data.remote.pairing.UnlockGuard
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Both phone servers over real sockets: who gets in, and what reaches the app.
 * Skipped on a machine without a private network address, where they do not start.
 */
class ConfigServerTest {

    private val handler = FakeHandler()

    // Volatile: read on the server's worker threads.
    @Volatile
    private var now = 1_000_000L
    private val server = ConfigServer(handler, clock = { now })

    @After
    fun tearDown() = server.stop()

    // Redirects are followed by hand below, as a browser would: carrying a
    // session cookie that the redirect itself set.
    private val httpClient = OkHttpClient.Builder().followRedirects(false).build()

    /** [redirected]: the POST was answered with a 303 that was then followed. */
    private class Reply(val status: Int, val body: String, val cookie: String?, val redirected: Boolean = false)
    private class SessionHandle(val cookie: String, val csrf: String)

    private fun send(
        host: String,
        port: Int,
        path: String,
        form: String? = null,
        cookie: String? = null,
        secFetchSite: String? = null,
    ): Reply {
        // OkHttp rather than HttpURLConnection: JDK 17's HttpURLConnection
        // silently strips `Sec-*` headers before they reach the wire.
        val reqBuilder = Request.Builder().url("http://$host:$port$path")
        cookie?.let { reqBuilder.header("Cookie", it) }
        secFetchSite?.let { reqBuilder.header("Sec-Fetch-Site", it) }
        if (form != null) {
            reqBuilder.post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
        }
        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            assertEquals("no-store", response.header("Cache-Control"))
            val setCookie = response.header("Set-Cookie")?.substringBefore(';')
            if (response.code == 303) {
                // Post/redirect/get: only a POST is redirected, and always
                // to a page on this server.
                assertNotNull(form)
                val location = response.header("Location")!!
                assertTrue(location.startsWith("/"))
                val followed = send(host, port, location, null, setCookie ?: cookie)
                return Reply(followed.status, followed.body, setCookie ?: followed.cookie, redirected = true)
            }
            return Reply(
                response.code,
                response.body?.string().orEmpty(),
                setCookie,
            )
        }
    }

    private fun send(
        path: String,
        form: String? = null,
        cookie: String? = null,
        secFetchSite: String? = null,
    ): Reply {
        val info = server.info.value!!
        return send(info.host, info.port, path, form, cookie, secFetchSite)
    }

    private fun sendAuthed(
        path: String,
        form: String,
        session: SessionHandle,
        secFetchSite: String? = null,
    ): Reply {
        val body = if (form.isEmpty()) "csrf=${session.csrf}" else "$form&csrf=${session.csrf}"
        return send(path, body, session.cookie, secFetchSite)
    }

    private fun extractCsrf(html: String): String {
        val match = Regex("""name="csrf" value="([^"]+)"""").find(html)
        assertNotNull("Expected hidden csrf input in rendered page", match)
        return match!!.groupValues[1]
    }

    private fun start() {
        server.start()
        assumeTrue("no LAN address", server.info.value != null)
    }

    private fun unlock(): SessionHandle {
        val reply = send("/unlock", "code=${server.info.value!!.code}")
        assertEquals(200, reply.status)
        return SessionHandle(reply.cookie!!, extractCsrf(reply.body))
    }

    @Test
    fun `nothing is shown or changed without a session`() {
        start()
        val requests = listOf("/" to null, "/nope" to null, "/keys" to null) +
            listOf("/keys", "/playlists/add", "/playlists/edit", "/playlists/delete", "/playlists/activate")
                .map { it to "id=1&confirm=1&tmdbKey=k" }
        for (cookie in listOf(null, "onda_session=", "onda_session=guess")) {
            for ((path, form) in requests) {
                val reply = send(path, form, cookie)
                if (form != null) assertEquals(403, reply.status)
                assertFalse(reply.body.contains("Home"))
                assertFalse(reply.body.contains("key is saved"))
            }
        }
        assertTrue(handler.calls.isEmpty())
    }

    @Test
    fun `mutating posts reject missing or wrong csrf token and cross-site Sec-Fetch-Site`() {
        start()
        val session = unlock()
        val endpoints = listOf(
            "/keys" to "tmdbKey=abc",
            "/playlists/add" to "kind=XTREAM&serverUrl=http%3A%2F%2Fh&username=u&password=p",
            "/playlists/edit" to "id=1&kind=XTREAM&name=New",
            "/playlists/delete" to "id=1&confirm=1",
            "/playlists/activate" to "id=1",
        )
        for ((path, form) in endpoints) {
            assertEquals("missing csrf on $path", 403, send(path, form, session.cookie).status)
            assertEquals("wrong csrf on $path", 403, send(path, "$form&csrf=wrong", session.cookie).status)
            assertEquals(
                "cross-site on $path",
                403,
                sendAuthed(path, form, session, secFetchSite = "cross-site").status,
            )
            assertEquals(
                "same-site on $path",
                403,
                sendAuthed(path, form, session, secFetchSite = "same-site").status,
            )
        }
        assertTrue(handler.calls.isEmpty())
        assertEquals(200, sendAuthed("/keys", "tmdbKey=ok", session, secFetchSite = "same-origin").status)
        assertEquals(200, sendAuthed("/keys", "tmdbKey=ok2", session, secFetchSite = "none").status)
    }

    @Test
    fun `the code opens one session and is replaced`() {
        start()
        val code = server.info.value!!.code
        val wrong = if (code == "000000") "000001" else "000000"
        assertEquals(403, send("/unlock", "code=$wrong").status)
        assertEquals(code, server.info.value!!.code)

        val reply = send("/unlock", "code=$code")
        assertEquals(200, reply.status)
        assertTrue(reply.redirected)
        assertTrue(reply.body.contains("Home"))
        assertNotEquals(code, server.info.value!!.code)
        assertEquals(403, send("/unlock", "code=$code").status)

        // The session goes on, including when the unlocked page is reloaded.
        assertTrue(send("/", cookie = reply.cookie).body.contains("Home"))
        assertEquals(200, send("/unlock", "code=$code", reply.cookie).status)
    }

    @Test
    fun `repeated wrong codes lock the prompt and replace the code`() {
        start()
        val oldCode = server.info.value!!.code
        val wrong = if (oldCode == "000000") "000001" else "000000"
        repeat(UnlockGuard.MAX_FAILURES - 1) {
            assertEquals(403, send("/unlock", "code=$wrong").status)
        }
        assertEquals(oldCode, server.info.value!!.code)

        val locking = send("/unlock", "code=$wrong")
        assertEquals(429, locking.status)
        assertTrue(locking.body.contains("Too many wrong codes"))
        val newCode = server.info.value!!.code
        assertNotEquals(oldCode, newCode)

        // Right or wrong, the answer is the same, and nobody gets in.
        now += UnlockGuard.LOCKOUT_MS - 1
        for (code in listOf(oldCode, newCode)) {
            val reply = send("/unlock", "code=$code")
            assertEquals(429, reply.status)
            assertEquals(locking.body, reply.body)
            assertNull(reply.cookie)
        }
        assertEquals(newCode, server.info.value!!.code)

        now += 1
        assertEquals(403, send("/unlock", "code=$oldCode").status)
        val unlocked = send("/unlock", "code=$newCode")
        assertEquals(200, unlocked.status)
        assertTrue(send("/", cookie = unlocked.cookie).body.contains("Home"))
    }

    @Test
    fun `keys reach the app as decisions`() {
        start()
        val session = unlock()
        val reply = sendAuthed("/keys", "tmdbKey=+abc+&tvdbKey=x&clearTvdb=1", session)
        assertEquals(200, reply.status)
        // Post/redirect/get: the outcome is shown once, then the normal page.
        assertTrue(reply.redirected)
        assertTrue(reply.body.contains("Keys saved"))
        assertFalse(send("/", cookie = session.cookie).body.contains("Keys saved"))
        assertEquals(listOf("keys abc/"), handler.calls)
        assertFalse(reply.body.contains("abc"))
    }

    @Test
    fun `a refusal by the provider is explained without the submitted secrets`() {
        start()
        val session = unlock()
        val form = "kind=XTREAM&name=Typed&serverUrl=http%3A%2F%2Fh&username=u&password=typed-secret"
        handler.failure = CatalogException("Refused http://h/?password=typed-secret")
        val refused = sendAuthed("/playlists/add", form, session)
        assertEquals(422, refused.status)
        assertTrue(refused.body.contains("Refused"))
        assertFalse(refused.body.contains("typed-secret"))

        handler.failure = IllegalArgumentException("Invalid URL host: typed-secret")
        val broken = sendAuthed("/playlists/add", form, session)
        assertEquals(422, broken.status)
        assertFalse(broken.body.contains("typed-secret"))
    }

    @Test
    fun `an edit is merged onto the stored playlist`() {
        start()
        val session = unlock()
        assertEquals(200, sendAuthed("/playlists/edit", "id=1&kind=XTREAM&name=New", session).status)
        assertEquals(listOf("update New/stored-pw"), handler.calls)
        assertEquals(422, sendAuthed("/playlists/edit", "id=99&kind=XTREAM", session).status)
    }

    @Test
    fun `a delete needs confirming, and is answered before the screen closes`() {
        start()
        val session = unlock()
        assertEquals(422, sendAuthed("/playlists/delete", "id=1", session).status)
        assertTrue(handler.calls.isEmpty())

        // Closing the screen stops the server, which must not cost the phone its answer.
        handler.whenAnswered = { server.stop() }
        val deleted = sendAuthed("/playlists/delete", "id=1&confirm=1", session)
        assertEquals(200, deleted.status)
        // Answered directly, not redirected: the server may be gone by then.
        assertFalse(deleted.redirected)
        assertTrue(handler.answered.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("delete 1"), handler.calls)
    }

    @Test
    fun `the opening playlist is marked, and can be changed`() {
        start()
        val session = unlock()
        // Nothing stored yet, so the first one is what opens.
        assertTrue(send("/", cookie = session.cookie).body.contains("Opens on the TV"))

        val reply = sendAuthed("/playlists/activate", "id=1", session)
        assertEquals(200, reply.status)
        assertTrue(reply.body.contains("Home"))
        assertEquals(422, sendAuthed("/playlists/activate", "id=99", session).status)
        assertEquals(422, sendAuthed("/playlists/activate", "", session).status)
        assertEquals(listOf("activate 1"), handler.calls)
    }

    @Test
    fun `a stopped server can be restarted with a fresh code and cleared sessions`() {
        start()
        val firstSession = unlock()
        server.stop()
        assertNull(server.info.value)

        server.start()
        val restarted = server.info.value
        assertNotNull(restarted)
        // Old session cookie from before stop() must no longer work.
        assertEquals(403, sendAuthed("/keys", "tmdbKey=x", firstSession).status)
        // A fresh session with the new code works normally.
        val secondSession = unlock()
        assertEquals(200, sendAuthed("/keys", "tmdbKey=fresh", secondSession).status)
    }

    @Test
    fun `onboarding entry still works over the shared transport`() {
        val pairing = PairingServer()
        try {
            pairing.start()
            val info = pairing.info.value
            assumeTrue("no LAN address", info != null)
            val form = "serverUrl=http%3A%2F%2Fh&username=u&password=p&code="
            assertEquals(200, send(info!!.host, info.port, "/").status)
            assertEquals(403, send(info.host, info.port, "/submit", form).status)
            assertNull(pairing.submission.value)
            val accepted = send(info.host, info.port, "/submit", form + info.code)
            assertEquals(200, accepted.status)
            assertTrue(accepted.redirected)
            assertNotNull(pairing.submission.value)
            assertNotEquals(info.code, pairing.info.value!!.code)
        } finally {
            pairing.stop()
        }
        assertNull(pairing.info.value)
    }

    @Test
    fun `repeated wrong codes lock onboarding entry and replace the code`() {
        val pairing = PairingServer(clock = { now })
        try {
            pairing.start()
            val info = pairing.info.value
            assumeTrue("no LAN address", info != null)
            val wrong = if (info!!.code == "000000") "000001" else "000000"
            val form = "serverUrl=http%3A%2F%2Ftyped&username=u&password=p&code="
            fun submit(code: String) = send(info.host, info.port, "/submit", form + code)

            // A success in between gives the whole budget back.
            repeat(UnlockGuard.MAX_FAILURES - 1) { assertEquals(403, submit(wrong).status) }
            assertEquals(200, submit(info.code).status)
            val accepted = pairing.submission.value
            val oldCode = pairing.info.value!!.code
            val wrongAgain = if (oldCode == "000000") "000001" else "000000"
            repeat(UnlockGuard.MAX_FAILURES - 1) { assertEquals(403, submit(wrongAgain).status) }
            assertEquals(oldCode, pairing.info.value!!.code)

            val locking = submit(wrongAgain)
            assertEquals(429, locking.status)
            assertTrue(locking.body.contains("Too many wrong codes"))
            // What was typed is still there to send again.
            assertTrue(locking.body.contains("http://typed"))
            val newCode = pairing.info.value!!.code
            assertNotEquals(oldCode, newCode)

            now += UnlockGuard.LOCKOUT_MS - 1
            assertEquals(429, submit(newCode).status)
            assertSame(accepted, pairing.submission.value)

            now += 1
            assertEquals(200, submit(newCode).status)
            assertNotSame(accepted, pairing.submission.value)
        } finally {
            pairing.stop()
        }
    }

    private class FakeHandler : ConfigHandler {
        val calls = mutableListOf<String>()
        val answered = CountDownLatch(1)
        var failure: Exception? = null
        var whenAnswered: () -> Unit = {}

        override suspend fun playlists() = listOf(
            Playlist(
                id = 1, name = "Home", kind = PlaylistKind.XTREAM,
                serverUrl = "http://panel", username = "bob", password = "stored-pw",
            )
        )

        override suspend fun savedKeys() = SavedKeys(tmdb = true, tvdb = false)

        override suspend fun applyKeys(tmdb: String?, tvdb: String?) {
            calls += "keys $tmdb/$tvdb"
        }

        override suspend fun addPlaylist(draft: Playlist): CatalogueLoad {
            failure?.let { throw it }
            return CatalogueLoad.STARTED
        }

        override suspend fun updatePlaylist(edited: Playlist): CatalogueLoad {
            calls += "update ${edited.name}/${edited.password}"
            return CatalogueLoad.NOT_NEEDED
        }

        override suspend fun deletePlaylist(id: Long) {
            calls += "delete $id"
        }

        override suspend fun activePlaylistId(): Long? = null

        override suspend fun activatePlaylist(id: Long) {
            calls += "activate $id"
        }

        override fun onDeleteAnswered(id: Long) {
            whenAnswered()
            answered.countDown()
        }
    }

    @Test
    fun `unlock and onboarding submit refuse cross-site posts`() {
        start()
        val code = server.info.value!!.code
        val crossSite = send("/unlock", "code=$code", secFetchSite = "cross-site")
        assertEquals(403, crossSite.status)
        assertNull(crossSite.cookie)
        // Not counted as a guess, nor did it use up the code.
        assertEquals(code, server.info.value!!.code)
        assertEquals(200, send("/unlock", "code=$code", secFetchSite = "same-origin").status)

        val pairing = PairingServer()
        try {
            pairing.start()
            val info = pairing.info.value
            assumeTrue("no LAN address", info != null)
            val form = "serverUrl=http%3A%2F%2Fh&username=u&password=p&code=${info!!.code}"
            assertEquals(403, send(info.host, info.port, "/submit", form, secFetchSite = "same-site").status)
            assertNull(pairing.submission.value)
            assertEquals(200, send(info.host, info.port, "/submit", form, secFetchSite = "none").status)
            assertNotNull(pairing.submission.value)
        } finally {
            pairing.stop()
        }
    }

    @Test
    fun `every page carries the hardening headers`() {
        start()
        val info = server.info.value!!
        httpClient.newCall(Request.Builder().url("http://${info.host}:${info.port}/").build()).execute().use {
            assertEquals("DENY", it.header("X-Frame-Options"))
            assertEquals(
                "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'",
                it.header("Content-Security-Policy"),
            )
            assertEquals("nosniff", it.header("X-Content-Type-Options"))
            assertEquals("no-referrer", it.header("Referrer-Policy"))
        }
    }

    @Test
    fun `a refusal quoting a bearer token or hyphenated key is masked`() {
        start()
        val session = unlock()
        handler.failure = CatalogException(
            "Rejected http://h/a?api-key=k-secret with Authorization: Bearer abcdefgh12345"
        )
        val reply = sendAuthed("/playlists/add", "kind=M3U&m3uUrl=http%3A%2F%2Fh%2Fl", session)
        assertEquals(422, reply.status)
        assertFalse(reply.body.contains("k-secret"))
        assertFalse(reply.body.contains("abcdefgh12345"))
    }
}
