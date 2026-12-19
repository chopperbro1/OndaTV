package com.ondatv

import com.ondatv.data.remote.redirectDowngraded
import com.ondatv.data.remote.useResponse
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [useResponse]: cancellation through the body read, and the per-host gate. */
class HttpUseResponseTest {

    /**
     * A server that answers every connection with headers promising a large
     * body, sends [sent] bytes of it, then stalls until released.
     */
    private class StallingServer(private val sent: Int = 16) : AutoCloseable {
        val socket = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        val release = CountDownLatch(1)
        private val clients = CopyOnWriteArrayList<Socket>()
        private val acceptor = thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                clients += client
                thread(isDaemon = true) {
                    runCatching {
                        // Drain the request line and headers.
                        val input = client.getInputStream().bufferedReader()
                        while (input.readLine()?.isNotEmpty() == true) Unit
                        val out = client.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 10000000\r\n\r\n".toByteArray())
                        out.write(ByteArray(sent) { 'x'.code.toByte() })
                        out.flush()
                        release.await(10, TimeUnit.SECONDS)
                    }
                    runCatching { client.close() }
                }
            }
        }
        val url get() = "http://127.0.0.1:${socket.localPort}/"

        override fun close() {
            release.countDown()
            runCatching { socket.close() }
            clients.forEach { runCatching { it.close() } }
            acceptor.join(2_000)
        }
    }

    private fun client() = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()

    @Test
    fun `cancelling while the body is being read cancels the call`() = runBlocking {
        StallingServer().use { server ->
            val http = client()
            val inBody = CompletableDeferred<Call?>()
            var cancelled = false
            val job = launch(Dispatchers.IO) {
                try {
                    http.useResponse(Request.Builder().url(server.url).build()) { response ->
                        val source = response.body!!.source()
                        source.require(16)
                        inBody.complete(null)
                        // Blocks: the server never sends the rest.
                        source.readByteArray()
                    }
                } catch (_: CancellationException) {
                    cancelled = true
                }
            }
            withTimeout(5_000) { inBody.await() }
            job.cancel()
            withTimeout(5_000) { job.join() }
            assertTrue("a cancelled body read should end as a cancellation", cancelled)
            http.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `the gate is held until the body has been consumed`() = runBlocking {
        StallingServer().use { server ->
            val http = client()
            val gate = Mutex()
            val firstInBody = CompletableDeferred<Unit>()
            val finishFirst = CompletableDeferred<Unit>()
            val order = CopyOnWriteArrayList<String>()
            val first = async(Dispatchers.IO) {
                http.useResponse(Request.Builder().url(server.url).build(), gate) {
                    order += "first-start"
                    firstInBody.complete(Unit)
                    finishFirst.await()
                    order += "first-end"
                }
            }
            withTimeout(5_000) { firstInBody.await() }
            val second = async(Dispatchers.IO) {
                http.useResponse(Request.Builder().url(server.url).build(), gate) {
                    order += "second-start"
                }
            }
            // The first response's headers are long in, yet the second waits.
            Thread.sleep(300)
            assertFalse(order.contains("second-start"))
            assertTrue(gate.isLocked)
            finishFirst.complete(Unit)
            withTimeout(5_000) {
                first.await()
                second.await()
            }
            assertEquals(listOf("first-start", "first-end", "second-start"), order)
            http.dispatcher.executorService.shutdown()
        }
    }

    // MARK: - redirect downgrade

    private fun hop(url: String, prior: Response? = null): Response =
        Response.Builder()
            .request(Request.Builder().url(url).build())
            .protocol(Protocol.HTTP_1_1)
            .code(if (prior == null) 302 else 200)
            .message("x")
            .priorResponse(prior)
            .build()

    @Test
    fun `an https to http hop anywhere in the chain is a downgrade`() {
        assertTrue(redirectDowngraded(hop("http://h/b", hop("https://h/a"))))
        assertTrue(redirectDowngraded(hop("https://h/c", hop("http://h/b", hop("https://h/a")))))
        assertTrue(redirectDowngraded(hop("https://h/c", hop("http://h/b", hop("https://h/a", hop("http://h/0"))))))
    }

    @Test
    fun `upgrades and same-scheme redirects are allowed`() {
        assertFalse(redirectDowngraded(hop("https://h/b", hop("http://h/a"))))
        assertFalse(redirectDowngraded(hop("http://h/b", hop("http://h/a"))))
        assertFalse(redirectDowngraded(hop("https://h/b", hop("https://h/a"))))
        assertFalse(redirectDowngraded(hop("http://h/a")))
    }
}
