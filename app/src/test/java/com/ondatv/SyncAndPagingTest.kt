package com.ondatv

import com.ondatv.data.model.LiveStream
import com.ondatv.data.remote.await
import com.ondatv.data.repo.LIVE_STREAM_SQLITE_ORDER
import com.ondatv.data.repo.compareUtf8Binary
import com.ondatv.data.repo.stripBom
import com.ondatv.data.repo.isGzipStream
import com.ondatv.data.repo.isValidM3uFirstLine
import com.ondatv.data.repo.pageInCategoryChunks
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

/**
 * Pure-logic and socket tests for sync validation (B11), gzip magic detection
 * (B13), SQLite chunked category paging (B14), and cancellable Call.await (B1).
 */
class SyncAndPagingTest {

    // MARK: - B11: M3U response validation

    @Test
    fun `isValidM3uFirstLine accepts extended and plain M3U headers and rejects HTML or empty`() {
        assertTrue(isValidM3uFirstLine("#EXTM3U"))
        assertTrue(isValidM3uFirstLine("\uFEFF#EXTM3U url-tvg=\"http://h/epg.xml\""))
        assertTrue(isValidM3uFirstLine("  #extm3u  "))
        assertTrue(isValidM3uFirstLine("#EXTINF:-1,BBC One"))
        assertTrue(isValidM3uFirstLine("http://host:8080/live/1.ts"))
        assertTrue(isValidM3uFirstLine("https://host/stream.m3u8"))

        assertFalse(isValidM3uFirstLine(null))
        assertFalse(isValidM3uFirstLine(""))
        assertFalse(isValidM3uFirstLine("   \t  "))
        assertFalse(isValidM3uFirstLine("<html><body>502 Bad Gateway</body></html>"))
        assertFalse(isValidM3uFirstLine("<!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\">"))
        assertFalse(isValidM3uFirstLine("Unauthorized"))
        assertFalse(isValidM3uFirstLine("{\"error\":true}"))
        // A line that merely mentions a URL is error text, not a URL list.
        assertFalse(isValidM3uFirstLine("Unauthorized, see http://host/help"))
        assertFalse(isValidM3uFirstLine("{\"error\":\"https://h\"}"))
        assertFalse(isValidM3uFirstLine("ftp://host/list"))
        assertTrue(isValidM3uFirstLine("\uFEFF\uFEFF  HTTPS://host/a.ts"))
    }

    // MARK: - B13: EPG gzip magic-byte detection

    @Test
    fun `isGzipStream detects gzip magic bytes without consuming stream`() {
        val xml = "<?xml version=\"1.0\"?><tv></tv>"
        val compressed = ByteArrayOutputStream().apply {
            GZIPOutputStream(this).use { it.write(xml.toByteArray(Charsets.UTF_8)) }
        }.toByteArray()

        val gzBuffer = Buffer().write(compressed)
        assertTrue(isGzipStream(gzBuffer))
        val decoded = GZIPInputStream(gzBuffer.inputStream()).use {
            it.readBytes().toString(Charsets.UTF_8)
        }
        assertEquals(xml, decoded)

        val plainBuffer = Buffer().writeUtf8(xml)
        assertFalse(isGzipStream(plainBuffer))
        assertEquals(xml, plainBuffer.readUtf8())

        assertFalse(isGzipStream(Buffer()))
        assertFalse(isGzipStream(Buffer().writeByte(0x1f)))
    }

    // MARK: - B14: SQLite IN-clause chunking and ordering

    @Test
    fun `pageInCategoryChunks keeps a single query when within chunk size`() = runBlocking {
        val calls = mutableListOf<Triple<List<String>, Int, Int>>()
        val result = pageInCategoryChunks(
            categoryIds = listOf("a", "b", "a"),
            limit = 10,
            offset = 5,
            chunkSize = 3,
        ) { chunk, limit, offset ->
            calls += Triple(chunk, limit, offset)
            listOf(stream(1, "Alpha", num = 1))
        }
        assertEquals(1, calls.size)
        assertEquals(Triple(listOf("a", "b"), 10, 5), calls.single())
        assertEquals(listOf("Alpha"), result.map { it.name })
    }

    @Test
    fun `pageInCategoryChunks chunks, merges, and preserves SQLite num-null-first and binary name order`() =
        runBlocking {
            val dataByCategory = mapOf(
                "c1" to listOf(
                    stream(1, "Zebra", num = 2),
                    stream(2, "alpha", num = null),
                ),
                "c2" to listOf(
                    stream(3, "Beta", num = 1),
                    stream(4, "Bravo", num = 2),
                ),
                "c3" to listOf(
                    stream(5, "Alpha", num = null),
                    stream(6, "Alpha", num = 10),
                ),
            )
            val seenChunkSizes = mutableListOf<Int>()
            val all = pageInCategoryChunks(
                categoryIds = listOf("c1", "c2", "c3"),
                limit = 10,
                offset = 0,
                chunkSize = 2,
            ) { chunk, limit, offset ->
                seenChunkSizes += chunk.size
                assertEquals(0, offset)
                chunk.flatMap { dataByCategory[it].orEmpty() }
                    .sortedWith(LIVE_STREAM_SQLITE_ORDER)
                    .drop(offset)
                    .take(limit)
            }
            assertEquals(listOf(2, 1), seenChunkSizes)
            // Expected SQLite ORDER BY num IS NULL, num, name (BINARY: 'A' < 'a', int 2 < int 10):
            assertEquals(
                listOf("Beta", "Bravo", "Zebra", "Alpha", "Alpha", "alpha"),
                all.map { it.name },
            )
            assertEquals(listOf(1, 2, 2, 10, null, null), all.map { it.num })

            // Verify OFFSET / LIMIT slicing across chunks matches full merged order.
            val page2 = pageInCategoryChunks(
                categoryIds = listOf("c1", "c2", "c3"),
                limit = 2,
                offset = 2,
                chunkSize = 2,
            ) { chunk, limit, offset ->
                chunk.flatMap { dataByCategory[it].orEmpty() }
                    .sortedWith(LIVE_STREAM_SQLITE_ORDER)
                    .drop(offset)
                    .take(limit)
            }
            assertEquals(listOf("Zebra", "Alpha"), page2.map { it.name })
            assertEquals(listOf(2, 10), page2.map { it.num })
        }

    // MARK: - B1: cancellable Call.await()

    @Test
    fun `Call await cancels underlying HTTP call when coroutine is cancelled`() = runBlocking {
        val accepted = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val acceptThread = thread(isDaemon = true) {
                runCatching {
                    server.accept().use {
                        accepted.countDown()
                        releaseServer.await(5, TimeUnit.SECONDS)
                    }
                }
            }
            val client = OkHttpClient.Builder().build()
            val call = client.newCall(
                Request.Builder().url("http://127.0.0.1:${server.localPort}/hang").build()
            )
            var cancelled = false
            val job = launch(Dispatchers.IO) {
                try {
                    call.await().close()
                } catch (_: CancellationException) {
                    cancelled = true
                }
            }
            assertTrue("server did not accept connection", accepted.await(5, TimeUnit.SECONDS))
            job.cancel()
            job.join()
            releaseServer.countDown()
            acceptThread.join(2_000)

            assertTrue("Call.await() should propagate CancellationException", cancelled)
            assertTrue("OkHttp call should be cancelled on coroutine cancellation", call.isCanceled())
            client.dispatcher.executorService.shutdown()
        }
    }

    private fun stream(id: Int, name: String, num: Int?) = LiveStream(
        playlistId = 1L,
        streamId = id,
        name = name,
        num = num,
    )

    @Test
    fun `stripBom removes every byte-order mark`() {
        assertEquals("#EXTM3U", stripBom("\uFEFF#EXTM3U"))
        assertEquals("#EXTM3U x", stripBom("\uFEFF#EXTM3U\uFEFF x"))
    }

    @Test
    fun `compareUtf8Binary agrees in sign with comparing UTF-8 bytes`() {
        fun bytes(a: String, b: String): Int {
            val ab = a.toByteArray(Charsets.UTF_8)
            val bb = b.toByteArray(Charsets.UTF_8)
            for (i in 0 until minOf(ab.size, bb.size)) {
                val d = (ab[i].toInt() and 0xff) - (bb[i].toInt() and 0xff)
                if (d != 0) return d
            }
            return ab.size - bb.size
        }
        val samples = listOf(
            "", "a", "B", "ab", "abc", "Zoo", "é", "e\u0301", "日本", "\uE000", "\uD83D\uDE00",
            "\uD83D\uDE00x", "a\uD800", "a?", "\uFFFF", "\u0080", "\u007F",
        )
        for (a in samples) for (b in samples) {
            assertEquals("$a vs $b", Integer.signum(bytes(a, b)), Integer.signum(compareUtf8Binary(a, b)))
        }
    }

    @Test
    fun `channel order breaks exact ties by stream id`() {
        val sorted = listOf(stream(9, "Same", 1), stream(3, "Same", 1), stream(5, "Same", null), stream(4, "Same", null))
            .sortedWith(LIVE_STREAM_SQLITE_ORDER)
        assertEquals(listOf(3, 9, 4, 5), sorted.map { it.streamId })
    }
}
