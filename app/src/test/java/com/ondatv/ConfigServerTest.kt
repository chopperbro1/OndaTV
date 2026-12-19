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
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

    private class Reply(val status: Int, val body: String, val cookie: String?)

    private fun send(port: Int, path: String, form: String? = null, cookie: String? = null): Reply {
        val connection = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        cookie?.let { connection.setRequestProperty("Cookie", it) }
        if (form != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(form.toByteArray()) }
        }
        val status = connection.responseCode
        val stream = if (status < 400) connection.inputStream else connection.errorStream
        assertEquals("no-store", connection.getHeaderField("Cache-Control"))
        return Reply(
            status,
            stream.use { it.readBytes().toString(Charsets.UTF_8) },
            connection.getHeaderField("Set-Cookie")?.substringBefore(';'),
        )
    }

    private fun send(path: String, form: String? = null, cookie: String? = null) =
        send(server.info.value!!.port, path, form, cookie)

    private fun start() {
        server.start()
        assumeTrue("no LAN address", server.info.value != null)
    }

    private fun unlock(): String = send("/unlock", "code=${server.info.value!!.code}").cookie!!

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
    fun `the code opens one session and is replaced`() {
        start()
        val code = server.info.value!!.code
        val wrong = if (code == "000000") "000001" else "000000"
        assertEquals(403, send("/unlock", "code=$wrong").status)
        assertEquals(code, server.info.value!!.code)

        val reply = send("/unlock", "code=$code")
        assertEquals(200, reply.status)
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
        val reply = send("/keys", "tmdbKey=+abc+&tvdbKey=x&clearTvdb=1", unlock())
        assertEquals(200, reply.status)
        assertEquals(listOf("keys abc/"), handler.calls)
        assertFalse(reply.body.contains("abc"))
    }

    @Test
    fun `a refusal by the provider is explained without the submitted secrets`() {
        start()
        val form = "kind=XTREAM&name=Typed&serverUrl=http%3A%2F%2Fh&username=u&password=typed-secret"
        handler.failure = CatalogException("Refused http://h/?password=typed-secret")
        val refused = send("/playlists/add", form, unlock())
        assertEquals(422, refused.status)
        assertTrue(refused.body.contains("Refused"))
        assertFalse(refused.body.contains("typed-secret"))

        handler.failure = IllegalArgumentException("Invalid URL host: typed-secret")
        val broken = send("/playlists/add", form, unlock())
        assertEquals(422, broken.status)
        assertFalse(broken.body.contains("typed-secret"))
    }

    @Test
    fun `an edit is merged onto the stored playlist`() {
        start()
        assertEquals(200, send("/playlists/edit", "id=1&kind=XTREAM&name=New", unlock()).status)
        assertEquals(listOf("update New/stored-pw"), handler.calls)
        assertEquals(422, send("/playlists/edit", "id=99&kind=XTREAM", unlock()).status)
    }

    @Test
    fun `a delete needs confirming, and is answered before the screen closes`() {
        start()
        val cookie = unlock()
        assertEquals(422, send("/playlists/delete", "id=1", cookie).status)
        assertTrue(handler.calls.isEmpty())

        // Closing the screen stops the server, which must not cost the phone its answer.
        handler.whenAnswered = { server.stop() }
        assertEquals(200, send("/playlists/delete", "id=1&confirm=1", cookie).status)
        assertTrue(handler.answered.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("delete 1"), handler.calls)
    }

    @Test
    fun `the opening playlist is marked, and can be changed`() {
        start()
        val cookie = unlock()
        // Nothing stored yet, so the first one is what opens.
        assertTrue(send("/", cookie = cookie).body.contains("Opens on the TV"))

        val reply = send("/playlists/activate", "id=1", cookie)
        assertEquals(200, reply.status)
        assertTrue(reply.body.contains("Home"))
        assertEquals(422, send("/playlists/activate", "id=99", cookie).status)
        assertEquals(422, send("/playlists/activate", "", cookie).status)
        assertEquals(listOf("activate 1"), handler.calls)
    }

    @Test
    fun `a stopped server does not start again`() {
        server.stop()
        server.start()
        assertNull(server.info.value)
    }

    @Test
    fun `onboarding entry still works over the shared transport`() {
        val pairing = PairingServer()
        try {
            pairing.start()
            val info = pairing.info.value
            assumeTrue("no LAN address", info != null)
            val form = "serverUrl=http%3A%2F%2Fh&username=u&password=p&code="
            assertEquals(200, send(info!!.port, "/").status)
            assertEquals(403, send(info.port, "/submit", form).status)
            assertNull(pairing.submission.value)
            assertEquals(200, send(info.port, "/submit", form + info.code).status)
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
            fun submit(code: String) = send(info.port, "/submit", form + code)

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
}
