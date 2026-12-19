package com.ondatv.data.remote.pairing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the TV shows so a phone can connect. */
data class PairingInfo(val host: String, val port: Int, val code: String) {
    val url: String get() = "http://$host:$port/"
}

/**
 * A tiny HTTP server that lets a phone on the same network fill in the
 * playlist form, because typing a login with a TV remote is painful.
 *
 * Security posture:
 *  - LAN-only by design. The advertised address is a private IPv4 one, and
 *    nothing is relayed through an outside service.
 *  - Gated by a 6-digit code that is only ever shown on the TV. Each code is
 *    good for one successful submission and is then replaced.
 *  - Repeated wrong codes lock that client out for a while and replace the code;
 *    see [UnlockGuard].
 *  - Lives exactly as long as the onboarding screen's ViewModel. Nothing about
 *    a pairing is persisted.
 *  - Plain HTTP, for the local pairing moment only; a TV has no certificate a
 *    phone would trust. Afterwards the credentials go to the user's own panel
 *    over whatever scheme they configured.
 *  - A submission only fills in the form. The user still presses Connect on
 *    the TV, so nobody on the network can add a playlist by themselves.
 *  - Submitted values are never logged, and neither are request errors, whose
 *    messages can quote the input.
 */
class PairingServer(
    /** Monotonic milliseconds, so a clock correction cannot cut a lockout short; replaced in tests. */
    private val clock: () -> Long = ::monotonicMillis,
) {

    private val _info = MutableStateFlow<PairingInfo?>(null)

    /** The address and current code, or null while there is nothing to connect to. */
    val info: StateFlow<PairingInfo?> = _info.asStateFlow()

    private val _submission = MutableStateFlow<PairingSubmission?>(null)

    /** The latest accepted submission. */
    val submission: StateFlow<PairingSubmission?> = _submission.asStateFlow()

    private val lock = Any()
    private val unlockGuard = UnlockGuard()
    private val http = LanHttpServer(
        name = "pairing",
        unreadablePage = {
            pairingFormHtml(error = "That request could not be read. Please try again.")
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

    /** Stops serving and invalidates the current code. Safe to call repeatedly. */
    fun stop(): Unit = synchronized(lock) {
        _info.value = null
        _submission.value = null
        http.stop()
    }

    private fun respond(request: Request): Response = when (request.path) {
        "/" -> if (request.method == "GET") {
            Response("200 OK", pairingFormHtml())
        } else {
            Response("405 Method Not Allowed", pairingFormHtml(), "Allow: GET")
        }
        // Where a successful submission is redirected (post/redirect/get), so
        // a reload of the confirmation does not post the form again.
        "/done" -> if (request.method == "GET") {
            Response("200 OK", pairingSuccessHtml())
        } else {
            Response("405 Method Not Allowed", pairingFormHtml(), "Allow: GET")
        }
        "/submit" -> if (request.method == "POST") {
            submit(request)
        } else {
            Response("405 Method Not Allowed", pairingFormHtml(), "Allow: POST")
        }
        else -> Response("404 Not Found", pairingFormHtml())
    }

    private fun submit(request: Request): Response {
        // Another site open on the phone must not be able to post here.
        if (request.isCrossSite) {
            return Response(
                "403 Forbidden",
                pairingFormHtml(error = "Cross-site requests are not allowed."),
            )
        }
        val fields = try {
            parseFormBody(request.body)
        } catch (_: IllegalArgumentException) {
            throw BadRequest("400 Bad Request")
        }
        val submission = submissionFrom(fields)

        // Checked, counted and replaced under one lock, so that two phones
        // sending the same code at once cannot both succeed.
        synchronized(lock) {
            val current = _info.value ?: return wrongCode(fields)
            val matches = isPairingCodeValid(fields[PairingFields.CODE].orEmpty(), current.code)
            when (unlockGuard.attempt(request.remoteAddress, matches, clock())) {
                UnlockGuard.Verdict.ACCEPTED -> Unit
                UnlockGuard.Verdict.WRONG -> return wrongCode(fields)
                UnlockGuard.Verdict.LOCKOUT_STARTED -> {
                    _info.value = current.copy(code = replacePairingCode(current.code))
                    return lockedOut(fields)
                }
                UnlockGuard.Verdict.LOCKED_OUT -> return lockedOut(fields)
            }
            missingFieldMessage(submission)?.let {
                return Response("422 Unprocessable Entity", pairingFormHtml(fields, it))
            }
            _info.value = current.copy(code = replacePairingCode(current.code))
            _submission.value = submission
        }
        return seeOther("/done", pairingSuccessHtml())
    }

    private fun wrongCode(fields: Map<String, String>) = Response(
        "403 Forbidden",
        pairingFormHtml(fields, "That code does not match the one on the TV."),
    )

    /** The same whatever code was sent, so that guessing on during a lockout teaches nothing. */
    private fun lockedOut(fields: Map<String, String>) = Response(
        "429 Too Many Requests",
        pairingFormHtml(fields, UnlockGuard.LOCKED_OUT_MESSAGE),
    )
}
