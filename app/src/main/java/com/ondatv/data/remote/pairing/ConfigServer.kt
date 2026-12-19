package com.ondatv.data.remote.pairing

import com.ondatv.data.model.Playlist
import com.ondatv.data.remote.CatalogException
import com.ondatv.data.remote.redactErrorText
import com.ondatv.data.settings.resolveActivePlaylist
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking

/**
 * What the page can do to the app. Called on the server's worker threads.
 * A [CatalogException] is shown to the user; anything else is a generic error.
 */
internal interface ConfigHandler {
    suspend fun playlists(): List<Playlist>
    suspend fun savedKeys(): SavedKeys

    /** Stores the given keys; null keeps the saved one. */
    suspend fun applyKeys(tmdb: String?, tvdb: String?)

    suspend fun addPlaylist(draft: Playlist): CatalogueLoad
    suspend fun updatePlaylist(edited: Playlist): CatalogueLoad
    suspend fun deletePlaylist(id: Long)

    /** The stored choice of playlist to open, which may be unset or out of date. */
    suspend fun activePlaylistId(): Long?

    /** Stores that choice. What the TV is showing now does not change. */
    suspend fun activatePlaylist(id: Long)

    /** Called once the phone has its answer to a delete, so this may stop the server. */
    fun onDeleteAnswered(id: Long)
}

/** What happened to the catalogue after a playlist was saved. */
internal enum class CatalogueLoad {
    STARTED,

    /** Another load is running, and those are not queued. */
    BUSY,

    /** The connection did not change. */
    NOT_NEEDED,
}

/**
 * Limits guessing at a code shown on the TV: after [MAX_FAILURES] wrong codes in
 * a row from one client, every attempt from it is refused for [LOCKOUT_MS].
 *
 * Counted per client (its address), so that one device on the network guessing
 * away cannot lock out the others.
 *
 * Not thread-safe: the caller must hold one lock over checking the code, this,
 * and replacing the code. The time is passed in so that tests need not wait.
 */
internal class UnlockGuard {

    enum class Verdict {
        ACCEPTED,
        WRONG,

        /** This failure used up the budget: the code must be replaced now. */
        LOCKOUT_STARTED,

        /** Refused without regard to the code, and not counted. */
        LOCKED_OUT,
    }

    private class Client {
        var failures = 0
        var lockedAt: Long? = null

        // A range, not "before the end": a TV often corrects its clock after
        // booting, and a step back must not stretch a minute into hours.
        fun isLocked(nowMillis: Long) = lockedAt?.let { nowMillis - it in 0 until LOCKOUT_MS } == true
    }

    /** Only clients with failures to remember, the least recently seen first. */
    private val clients = LinkedHashMap<String, Client>(16, 0.75f, true)

    internal val trackedClients: Int get() = clients.size

    fun attempt(key: String, codeMatches: Boolean, nowMillis: Long): Verdict {
        val known = clients[key]
        if (known != null && known.isLocked(nowMillis)) return Verdict.LOCKED_OUT
        // Nothing to remember after a success, nor of a lockout that is over.
        if (codeMatches || known?.lockedAt != null) clients.remove(key)
        if (codeMatches) return Verdict.ACCEPTED

        val client = clients.getOrPut(key) { Client() }
        val locks = ++client.failures >= MAX_FAILURES
        if (locks) client.lockedAt = nowMillis
        if (locks || clients.size > MAX_CLIENTS) prune(nowMillis)
        return if (locks) Verdict.LOCKOUT_STARTED else Verdict.WRONG
    }

    /**
     * Drops lockouts that are over and then, past [MAX_CLIENTS], whoever has
     * been quiet longest: a few failures never expire by themselves, and one
     * device can have any number of IPv6 addresses.
     */
    private fun prune(nowMillis: Long) {
        clients.values.removeAll { it.lockedAt != null && !it.isLocked(nowMillis) }
        while (clients.size > MAX_CLIENTS) clients.remove(clients.keys.first())
    }

    internal companion object {
        // Room for a person to mistype digits read off a TV, and a short wait if
        // they do run out. For a script it means about five guesses a minute at
        // a million codes, with a new code each time.
        const val MAX_FAILURES = 5
        const val LOCKOUT_MS = 60_000L

        // Far more than the devices on a home network.
        const val MAX_CLIENTS = 256

        const val LOCKED_OUT_MESSAGE =
            "Too many wrong codes — wait a minute, then enter the code shown on the TV."
    }
}

/**
 * Serves the page that manages API keys and playlists from a phone while
 * Settings is open on the TV.
 *
 * The same posture as [PairingServer] (LAN-only, plain HTTP, nothing logged),
 * but it changes things without a confirmation on the TV, so more is asked of
 * the visitor:
 *  - Without a session there is only the code prompt, which says nothing about
 *    what is configured.
 *  - The code on the TV opens one session and is then replaced. A session is a
 *    random token in a SameSite cookie, so another site open on the phone
 *    cannot submit these forms. Tokens exist only in this object, and end with
 *    [stop].
 *  - Repeated wrong codes lock that client out for a while and replace the code;
 *    see [UnlockGuard].
 *  - Saved passwords, keys and secret addresses are never sent to the phone.
 */
internal class ConfigServer(
    private val handler: ConfigHandler,
    /** Monotonic milliseconds, so a clock correction cannot cut a lockout short; replaced in tests. */
    private val clock: () -> Long = ::monotonicMillis,
) {

    private val _info = MutableStateFlow<PairingInfo?>(null)

    /** The address and current code, or null while there is nothing to connect to. */
    val info: StateFlow<PairingInfo?> = _info.asStateFlow()

    private class Session(val token: String, val csrfToken: String) {
        /**
         * The outcome of the last change, shown once by the page a change
         * redirects to (post/redirect/get), so that reloading that page does
         * not submit the change again.
         */
        @Volatile
        var notice: Pair<String, String>? = null
    }

    private val lock = Any()
    private val sessions = mutableListOf<Session>()
    private val unlockGuard = UnlockGuard()
    private val http = LanHttpServer(
        name = "config",
        unreadablePage = {
            unlockPageHtml("That request could not be read. Please go back and try again.")
        },
        respond = ::respond,
    )

    /**
     * Starts serving. Does nothing if already running or if the device has no
     * LAN address. May be called again after [stop] to start on a fresh port
     * with a new code.
     */
    fun start(): Unit = synchronized(lock) {
        val address = http.start() ?: return
        _info.value = PairingInfo(address.host, address.port, generatePairingCode())
    }

    /** Stops serving, invalidating the code and ending every session. Safe to call repeatedly. */
    fun stop(): Unit = synchronized(lock) {
        _info.value = null
        sessions.clear()
        http.stop()
    }

    private fun respond(request: Request): Response {
        val session = sessionFor(request)
        val post: ((Session, Map<String, String>) -> Response)? = when (request.path) {
            "/" -> null
            "/unlock" -> null
            "/keys" -> ::saveKeys
            "/playlists/add" -> ::add
            "/playlists/edit" -> ::edit
            "/playlists/delete" -> ::delete
            "/playlists/activate" -> ::activate
            else -> return Response("404 Not Found", homePage(session))
        }
        if (request.path == "/") {
            return if (request.method == "GET") {
                val notice = session?.notice
                if (notice != null) {
                    session.notice = null
                    Response("200 OK", configSuccessHtml(notice.first, notice.second))
                } else {
                    Response("200 OK", homePage(session))
                }
            } else {
                Response("405 Method Not Allowed", homePage(session), "Allow: GET")
            }
        }
        if (request.method != "POST") {
            return Response("405 Method Not Allowed", homePage(session), "Allow: POST")
        }
        if (request.path == "/unlock") {
            // A cross-site form must not be able to guess codes from the
            // phone's browser, nor plant a session in it.
            if (request.isCrossSite) {
                return Response("403 Forbidden", unlockPageHtml(CROSS_SITE))
            }
            // Reloading the page that /unlock returned sends the used code again.
            // A browser that is already in should not be thrown out for that.
            if (session != null) return Response("200 OK", homePage(session))
            val fields = parseFields(request.body)
            return unlock(request, fields)
        }
        if (session == null) {
            return Response("403 Forbidden", unlockPageHtml("Enter the code shown on the TV first."))
        }
        // Reject cross-site mutating requests when the browser advertises origin context.
        if (request.isCrossSite) {
            return Response("403 Forbidden", configPage(session, CROSS_SITE))
        }
        val fields = parseFields(request.body)
        val submittedCsrf = fields[ConfigFields.CSRF].orEmpty()
        if (submittedCsrf.isEmpty() ||
            !MessageDigest.isEqual(submittedCsrf.toByteArray(), session.csrfToken.toByteArray())
        ) {
            return Response(
                "403 Forbidden",
                configPage(session, "Your session could not be verified. Reload the page and try again."),
            )
        }
        return post!!(session, fields)
    }

    private fun parseFields(body: String): Map<String, String> = try {
        parseFormBody(body)
    } catch (_: IllegalArgumentException) {
        throw BadRequest("400 Bad Request")
    }

    private fun sessionFor(request: Request): Session? {
        val token = sessionTokenFrom(request.cookies)?.toByteArray() ?: return null
        return synchronized(lock) {
            sessions.firstOrNull { MessageDigest.isEqual(it.token.toByteArray(), token) }
        }
    }

    private fun homePage(session: Session?): String =
        if (session != null) configPage(session) else unlockPageHtml()

    private fun configPage(
        session: Session,
        error: String? = null,
        rejected: RejectedForm? = null,
    ): String =
        runBlocking {
            val playlists = handler.playlists()
            val active = resolveActivePlaylist(handler.activePlaylistId(), playlists)
            configPageHtml(
                playlists,
                handler.savedKeys(),
                error,
                rejected,
                activeId = active?.id,
                csrfToken = session.csrfToken,
            )
        }

    private fun unlock(request: Request, fields: Map<String, String>): Response {
        val session = Session(
            token = generateSessionToken(),
            csrfToken = generateSessionToken(),
        )
        // Checked, counted and replaced under one lock, so that two phones
        // sending the same code at once cannot both get in, nor two guessers
        // share one failure.
        synchronized(lock) {
            val current = _info.value ?: return wrongCode()
            val matches = isPairingCodeValid(fields[PairingFields.CODE].orEmpty(), current.code)
            when (unlockGuard.attempt(request.remoteAddress, matches, clock())) {
                UnlockGuard.Verdict.ACCEPTED -> {
                    _info.value = current.copy(code = replacePairingCode(current.code))
                    sessions += session
                }
                UnlockGuard.Verdict.WRONG -> return wrongCode()
                UnlockGuard.Verdict.LOCKOUT_STARTED -> {
                    _info.value = current.copy(code = replacePairingCode(current.code))
                    return lockedOut()
                }
                UnlockGuard.Verdict.LOCKED_OUT -> return lockedOut()
            }
        }
        // Redirected, so that a reload of the page shown next is a plain GET
        // and never sends the used code again.
        return seeOther("/", configPage(session), sessionCookieHeader(session.token))
    }

    private fun wrongCode() =
        Response("403 Forbidden", unlockPageHtml("That code does not match the one on the TV."))

    /** The same whatever code was sent, so that guessing on during a lockout teaches nothing. */
    private fun lockedOut() = Response(
        "429 Too Many Requests",
        unlockPageHtml(UnlockGuard.LOCKED_OUT_MESSAGE),
    )

    private fun saveKeys(session: Session, fields: Map<String, String>): Response {
        val tmdb = keyDecision(
            fields[ConfigFields.TMDB_KEY].orEmpty(), ConfigFields.CLEAR_TMDB in fields,
        )
        val tvdb = keyDecision(
            fields[ConfigFields.TVDB_KEY].orEmpty(), ConfigFields.CLEAR_TVDB in fields,
        )
        return attempt(session, rejected = null) {
            handler.applyKeys(tmdb, tvdb)
            success(session, "Keys saved", "Descriptions are fetched as titles are opened.")
        }
    }

    private fun add(session: Session, fields: Map<String, String>): Response {
        val rejected = RejectedForm(playlistId = null, fields)
        return when (val form = playlistToAdd(fields)) {
            is PlaylistForm.Invalid -> refuse(session, form.message, rejected)
            is PlaylistForm.Valid -> attempt(session, rejected) {
                val load = handler.addPlaylist(form.playlist)
                success(session, "Playlist added", "\"${form.playlist.name}\" was added. ${describe(load)}")
            }
        }
    }

    private fun edit(session: Session, fields: Map<String, String>): Response {
        val existing = existingPlaylist(fields) ?: return refuse(session, PLAYLIST_GONE)
        val rejected = RejectedForm(existing.id, fields)
        return when (val form = playlistToUpdate(existing, fields)) {
            is PlaylistForm.Invalid -> refuse(session, form.message, rejected)
            is PlaylistForm.Valid -> attempt(session, rejected) {
                val load = handler.updatePlaylist(form.playlist)
                success(session, "Changes saved", "\"${form.playlist.name}\" was updated. ${describe(load)}")
            }
        }
    }

    private fun delete(session: Session, fields: Map<String, String>): Response {
        deleteRefusal(fields)?.let { return refuse(session, it) }
        val existing = existingPlaylist(fields) ?: return refuse(session, PLAYLIST_GONE)
        return attempt(session, rejected = null) {
            handler.deletePlaylist(existing.id)
            Response(
                "200 OK",
                configSuccessHtml("Playlist deleted", "\"${existing.name}\" and its catalogue were removed."),
                afterSent = { handler.onDeleteAnswered(existing.id) },
            )
        }
    }

    private fun activate(session: Session, fields: Map<String, String>): Response {
        val existing = existingPlaylist(fields) ?: return refuse(session, PLAYLIST_GONE)
        return attempt(session, rejected = null) {
            handler.activatePlaylist(existing.id)
            success(
                session,
                "Opening playlist changed",
                "OndaTV will open \"${existing.name}\" the next time it starts. " +
                    "To switch right away, choose Open next to it in Settings on the TV.",
            )
        }
    }

    private fun existingPlaylist(fields: Map<String, String>): Playlist? {
        val id = fields[ConfigFields.ID]?.toLongOrNull() ?: return null
        return runBlocking { handler.playlists() }.firstOrNull { it.id == id }
    }

    /**
     * A change went through: redirect to `/`, which shows [title] and
     * [message] once (post/redirect/get). Not used for a delete, whose answer
     * may be the last thing the server sends before Settings closes and stops
     * it, so there would be nothing left to follow the redirect to.
     */
    private fun success(session: Session, title: String, message: String): Response {
        session.notice = title to message
        return seeOther("/", configSuccessHtml(title, message))
    }

    private fun refuse(session: Session, message: String, rejected: RejectedForm? = null) =
        Response("422 Unprocessable Entity", configPage(session, message, rejected))

    /** Runs a change, turning a failure into the page with an explanation. */
    private fun attempt(
        session: Session,
        rejected: RejectedForm?,
        change: suspend () -> Response,
    ): Response =
        try {
            runBlocking { change() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: InterruptedException) {
            throw e // stop() was called; there is no one left to answer.
        } catch (e: Exception) {
            // Only messages written for the user, and those masked: others,
            // such as a URL parser's, can quote a submitted address. The
            // error-text redaction, not the URL one: these are sentences that
            // may quote a URL anywhere, or an authorization header.
            val message = (e as? CatalogException)?.message?.let(::redactErrorText)
            refuse(session, message ?: "Something went wrong. Check the details and try again.", rejected)
        }

    private fun describe(load: CatalogueLoad): String = when (load) {
        CatalogueLoad.STARTED -> "Now loading its catalogue on the TV."
        CatalogueLoad.BUSY ->
            "The TV is busy loading a catalogue, so this one was not loaded. " +
                "Refresh it on the TV when that has finished."
        CatalogueLoad.NOT_NEEDED -> ""
    }

    private companion object {
        const val PLAYLIST_GONE = "That playlist no longer exists."
        const val CROSS_SITE = "Cross-site requests are not allowed."
    }
}
