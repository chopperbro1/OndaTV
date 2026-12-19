package com.ondatv.data.remote.pairing

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal class LanAddress(val host: String, val port: Int)

/**
 * Milliseconds from a monotonic clock, for timing lockouts: unlike the wall
 * clock it cannot be stepped back or forward by a time sync.
 */
internal fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L

/**
 * A `303 See Other` to [location] on this server, for the answer to a POST
 * that changed something (post/redirect/get). [html] is only for a client that
 * does not follow the redirect.
 */
internal fun seeOther(location: String, html: String, extraHeader: String? = null) = Response(
    "303 See Other",
    html,
    listOfNotNull("Location: $location", extraHeader).joinToString("\r\n"),
)

internal class Request(
    val method: String,
    val path: String,
    val body: String,
    /** The raw `Cookie` header, or empty. */
    val cookies: String = "",
    /** The IP address the request came from. */
    val remoteAddress: String = "",
    /** Lowercased `Sec-Fetch-Site` header, or null if absent. */
    val secFetchSite: String? = null,
) {
    /**
     * True when the browser says this request came from another site.
     *
     * Only a header that is present and neither `same-origin` nor `none`
     * (typed in, or a bookmark) counts; an older browser that sends no
     * header at all is let through, the code and cookies still applying.
     */
    val isCrossSite: Boolean
        get() = secFetchSite != null && secFetchSite != "same-origin" && secFetchSite != "none"
}

internal class BadRequest(val status: String) : Exception()

internal class Response(
    private val status: String,
    private val html: String,
    private val extraHeader: String? = null,
    /**
     * Runs once the response has been sent, or could not be. For work that may
     * stop the server, which would otherwise cut off its own answer.
     */
    val afterSent: (() -> Unit)? = null,
) {
    fun toBytes(): ByteArray {
        val body = html.toByteArray()
        val head = listOfNotNull(
            "HTTP/1.1 $status",
            "Content-Type: text/html; charset=utf-8",
            "Content-Length: ${body.size}",
            // The page can echo what was typed, so it must not be cached.
            "Cache-Control: no-store",
            "Connection: close",
            // The pages are static forms: no scripts, no frames, nothing
            // loaded from elsewhere, and no address leaked onward.
            "X-Frame-Options: DENY",
            "Content-Security-Policy: $CONTENT_SECURITY_POLICY",
            "X-Content-Type-Options: nosniff",
            "Referrer-Policy: no-referrer",
            extraHeader,
        ).joinToString(separator = "\r\n", postfix = "\r\n\r\n")
        return head.toByteArray(Charsets.US_ASCII) + body
    }

    internal companion object {
        const val CONTENT_SECURITY_POLICY =
            "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'"
    }
}

/**
 * The HTTP transport under [PairingServer] and [ConfigServer]: just enough of
 * HTTP/1.1 to serve a form to a phone browser on the same network.
 *
 * Shared so that the bounds that keep a hostile or broken client harmless
 * (worker pool, timeouts, header and body caps) exist once. What is served,
 * and who may see it, is entirely up to [respond], which runs on a worker
 * thread. Nothing about a request is logged, errors included: their messages
 * can quote the input.
 */
internal class LanHttpServer(
    private val name: String,
    /** The page sent when a request cannot be parsed. */
    private val unreadablePage: () -> String,
    private val respond: (Request) -> Response,
) {
    private val lock = Any()
    private var serverSocket: ServerSocket? = null
    private var workers: ThreadPoolExecutor? = null

    /**
     * Connections accepted and not yet finished, queued ones included, so
     * [stop] can close them: otherwise a stopped server keeps answering on
     * connections that were already open.
     */
    private val openConnections: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

    /**
     * Binds a free port on the advertised LAN interface and starts serving.
     * Null, with nothing done, if already running or if the device has no LAN
     * address. May be called again after [stop] to resume on a fresh port.
     */
    fun start(): LanAddress? = synchronized(lock) {
        if (serverSocket != null) return null
        val host = findLanAddress() ?: return null
        val socket = ServerSocket()
        try {
            socket.bind(InetSocketAddress(host, 0))
        } catch (_: IOException) {
            // Unbound sockets still hold a descriptor.
            runCatching { socket.close() }
            return null // No phone entry; the on-screen form still works.
        }
        // Several threads because browsers open spare connections and leave
        // them idle; bounded so a flood cannot exhaust the TV's memory.
        val pool = ThreadPoolExecutor(
            WORKERS, WORKERS, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(QUEUED_CONNECTIONS),
        ) { task -> Thread(task, "$name-worker").apply { isDaemon = true } }

        serverSocket = socket
        workers = pool
        thread(name = "$name-accept", isDaemon = true) { acceptLoop(socket, pool) }
        LanAddress(host, socket.localPort)
    }

    /** Stops serving and releases the socket and workers. Safe to call repeatedly. */
    fun stop(): Unit = synchronized(lock) {
        runCatching { serverSocket?.close() }
        serverSocket = null
        workers?.shutdownNow()
        workers = null
        for (connection in openConnections) runCatching { connection.close() }
        openConnections.clear()
    }

    private fun acceptLoop(server: ServerSocket, pool: ThreadPoolExecutor) {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (_: IOException) {
                // Closed by stop(), or a transient failure such as running out
                // of file descriptors; pause so the latter cannot spin.
                if (!server.isClosed) Thread.sleep(ACCEPT_RETRY_MS)
                continue
            }
            openConnections += client
            // stop() may have run between accept() and the line above; its
            // sweep would then have missed this connection.
            if (server.isClosed) {
                openConnections -= client
                runCatching { client.close() }
                continue
            }
            try {
                pool.execute { serve(client) }
            } catch (_: RejectedExecutionException) {
                openConnections -= client
                runCatching { client.close() }
            }
        }
    }

    private fun serve(client: Socket) {
        var afterSent: (() -> Unit)? = null
        try {
            client.use {
                it.soTimeout = SOCKET_TIMEOUT_MS
                val response = try {
                    respond(
                        readRequest(
                            BufferedInputStream(it.getInputStream()),
                            remoteAddress = it.inetAddress?.hostAddress.orEmpty(),
                            socket = it,
                        )
                    )
                } catch (e: BadRequest) {
                    Response(e.status, unreadablePage())
                }
                afterSent = response.afterSent
                it.getOutputStream().apply {
                    write(response.toBytes())
                    flush()
                }
                it.shutdownOutput()
            }
        } catch (_: Exception) {
            // A phone that went away, a timeout or junk input. Only this
            // connection is affected, and nothing is logged (see the class doc).
        } finally {
            openConnections -= client
        }
        afterSent?.invoke()
    }

    private fun readRequest(input: InputStream, remoteAddress: String, socket: Socket? = null): Request {
        // The socket timeout covers each read; this covers the whole request,
        // so a client trickling single bytes cannot hold a worker for long.
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REQUEST_TIMEOUT_MS)
        var headerBytes = 0

        // A single blocked read must not outlast the request deadline either:
        // the read timeout is cut down to what is left of it.
        fun tightenTimeout() {
            val leftMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (leftMs <= 0) throw SocketTimeoutException()
            if (socket != null && leftMs < SOCKET_TIMEOUT_MS) {
                socket.soTimeout = leftMs.toInt().coerceAtLeast(1)
            }
        }

        fun readLine(): String {
            tightenTimeout()
            val line = ByteArrayOutputStream()
            while (true) {
                val byte = input.read()
                if (byte == -1) throw IOException("Connection closed")
                if (++headerBytes > MAX_HEADER_BYTES) {
                    throw BadRequest("431 Request Header Fields Too Large")
                }
                if (System.nanoTime() > deadline) throw SocketTimeoutException()
                if (byte == '\n'.code) break
                line.write(byte)
            }
            return String(line.toByteArray(), Charsets.ISO_8859_1).trimEnd('\r')
        }

        val requestLine = readLine().split(' ')
        if (requestLine.size != 3 || !requestLine[2].startsWith("HTTP/")) {
            throw BadRequest("400 Bad Request")
        }

        var contentLength: String? = null
        var cookies = ""
        var secFetchSite: String? = null
        while (true) {
            val header = readLine()
            if (header.isEmpty()) break
            val value = header.substringAfter(':', "").trim()
            when (header.substringBefore(':').trim().lowercase(Locale.ROOT)) {
                "content-length" -> contentLength = value
                // Browsers may split cookies over several headers; keep all.
                "cookie" -> cookies = if (cookies.isEmpty()) value else "$cookies; $value"
                "sec-fetch-site" -> secFetchSite = value.lowercase(Locale.ROOT)
            }
        }

        val method = requestLine[0]
        var body = ""
        if (method == "POST") {
            val length = (contentLength ?: throw BadRequest("411 Length Required")).toLongOrNull()
            if (length == null || length < 0) throw BadRequest("400 Bad Request")
            if (length > MAX_BODY_BYTES) throw BadRequest("413 Content Too Large")
            val bytes = ByteArray(length.toInt())
            var read = 0
            while (read < bytes.size) {
                tightenTimeout()
                val count = input.read(bytes, read, bytes.size - read)
                if (count == -1) throw IOException("Connection closed")
                read += count
                if (System.nanoTime() > deadline) throw SocketTimeoutException()
            }
            body = String(bytes, Charsets.UTF_8)
        }
        return Request(
            method = method,
            path = requestLine[1].substringBefore('?'),
            body = body,
            cookies = cookies,
            remoteAddress = remoteAddress,
            secFetchSite = secFetchSite,
        )
    }

    private companion object {
        const val WORKERS = 8
        const val QUEUED_CONNECTIONS = 32
        const val SOCKET_TIMEOUT_MS = 10_000
        const val REQUEST_TIMEOUT_MS = 15_000L
        const val ACCEPT_RETRY_MS = 200L
        const val MAX_HEADER_BYTES = 64 * 1024
        const val MAX_BODY_BYTES = 64 * 1024
    }
}

/**
 * The first private (site-local) IPv4 address of an interface that is up, or
 * null when there is none. Point-to-point interfaces are left out entirely:
 * those are VPN tunnels, which often use private addresses too but are not
 * reachable from a phone on the same Wi-Fi — and serving the form there
 * would open it to the far side of the tunnel instead.
 */
private fun findLanAddress(): String? = try {
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
        .flatMap { it.inetAddresses.toList() }
        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && it.isSiteLocalAddress }
        ?.hostAddress
} catch (_: IOException) {
    null
}
