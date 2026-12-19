package com.ondatv.data.remote

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * The User-Agent catalogue requests go out with.
 *
 * Some panels only return JSON to a recognised player UA and answer anything
 * else with an HTML block page, which then fails to parse. A dedicated
 * catalogue UA is sent for the same reason.
 */
const val CATALOG_USER_AGENT: String = "OndaTV/1.0 (AndroidTV) VLC/3.0.18 LibVLC/3.0.18"

/**
 * Shared HTTP stack.
 *
 * Two clients, deliberately:
 *
 *  - [catalog] caps the pool at **one connection per host**. Many Xtream
 *    accounts are sold with a single concurrent connection and reject extras
 *    with a 401/403, so a detail request fired during a sync would look like
 *    expired credentials. Serialising means that request queues behind the
 *    sync's transfer instead. The read timeout is generous and the call
 *    timeout is disabled because `get_vod_streams` can run to tens of
 *    megabytes uncompressed.
 *
 *  - [media] is for playback and artwork, where a strict single connection
 *    would stall HLS segment fetches.
 */
object Http {

    val catalog: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 2
                    maxRequestsPerHost = 1
                }
            )
            .connectionPool(ConnectionPool(2, 5, TimeUnit.MINUTES))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            // No overall call timeout: a large catalogue transfer is allowed to
            // take minutes. The read timeout still kills a genuinely dead
            // socket.
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .build()
    }

    val media: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * TMDB and TVDB requests.
     *
     * Separate from [catalog] because that one is throttled to two requests in
     * flight to protect single-connection Xtream accounts, and queueing
     * description lookups behind a multi-megabyte catalogue transfer would
     * leave the detail screen blank for the length of a sync. These are
     * ordinary public APIs with no such limit.
     *
     * Timeouts are short: a description is optional, and a viewer should not
     * wait on one.
     */
    val metadata: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 4 })
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .build()
    }

    fun request(url: String): Request = try {
        Request.Builder()
            .url(url)
            .header("User-Agent", CATALOG_USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            // Accept-Encoding is deliberately NOT set here. OkHttp adds
            // `gzip` itself and transparently decompresses the response, but
            // only when the request carries no Accept-Encoding of its own
            // (BridgeInterceptor sets `transparentGzip` only in that case, and
            // skips the GzipSource wrap otherwise). Setting the header by hand
            // therefore keeps the compression and loses the decompression: the
            // body arrives as raw gzip, the lenient JSON reader sees the magic
            // bytes as an unquoted string rather than an object, and the panel
            // looks like it answered with something that is not Xtream JSON.
            .build()
    } catch (_: IllegalArgumentException) {
        throw CatalogException("The address is not a valid URL.")
    }
}

/**
 * Runs [this] asynchronously through OkHttp's [Dispatcher] so per-host limits
 * apply, and cancels the underlying call if the suspending coroutine is
 * cancelled.
 */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        runCatching { cancel() }
    }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) {
                cont.resume(response) { _, _, _ -> response.close() }
            } else {
                response.close()
            }
        }

        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) {
                cont.resumeWithException(e)
            }
        }
    })
}

/** A failure that should be shown to the user rather than only logged. */
class CatalogException(message: String, cause: Throwable? = null) : Exception(message, cause)
