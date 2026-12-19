package com.ondatv.data.remote

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Interceptor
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
 *    The dispatcher limit only covers a call up to its response headers, so
 *    every catalogue call also goes through [useResponse] with
 *    [catalogGate], which holds a per-host lock until the body is consumed.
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
            // Plain-HTTP panels redirecting to HTTPS are fine; an HTTPS
            // address handing the credentials in its URL on to plain HTTP is
            // not.
            .addNetworkInterceptor(RefuseHttpsDowngradeHop)
            .addInterceptor(RefuseHttpsDowngradeChain)
            .build()
    }

    private val hostGates = ConcurrentHashMap<String, Mutex>()

    /**
     * The lock that serialises [catalog] transfers to one host, held for a
     * response's whole lifetime by [useResponse]. Hosts are compared
     * case-insensitively, as OkHttp already lowercases them.
     */
    fun catalogGate(request: Request): Mutex =
        hostGates.getOrPut(request.url.host) { Mutex() }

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
            // These are HTTPS-only APIs carrying an API key or bearer token;
            // a redirect between schemes is never legitimate here.
            .followSslRedirects(false)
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

/**
 * Runs [request] on this client and hands the response to [block], closing it
 * afterwards.
 *
 * Unlike [await], which returns at the response headers:
 *  - with a [gate], the gate is held until [block] has finished with the body.
 *    OkHttp's dispatcher counts a call as finished once its headers are in,
 *    so `maxRequestsPerHost = 1` alone lets a second request start while the
 *    first is still streaming tens of megabytes — which a single-connection
 *    Xtream account answers with a 401.
 *  - cancelling the coroutine at any point, body reading included, cancels
 *    the call and so closes the socket. A blocking read cannot notice a
 *    cancelled coroutine by itself; it would otherwise run the transfer to
 *    the end.
 *
 * A failure that arrives because the coroutine was cancelled is reported as
 * the cancellation, not as whatever the closed socket threw.
 */
suspend fun <T> OkHttpClient.useResponse(
    request: Request,
    gate: Mutex? = null,
    block: suspend (Response) -> T,
): T = if (gate != null) {
    gate.withLock { executeCancellably(newCall(request), block) }
} else {
    executeCancellably(newCall(request), block)
}

@OptIn(InternalCoroutinesApi::class)
private suspend fun <T> executeCancellably(call: Call, block: suspend (Response) -> T): T {
    val job = currentCoroutineContext()[Job]
    // onCancelling: the job only *completes* once this function returns, which
    // a blocking body read would never do; it starts *cancelling* at once.
    val handle = job?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
        if (cause != null) call.cancel()
    }
    try {
        return call.await().use { response -> block(response) }
    } catch (t: Throwable) {
        currentCoroutineContext().ensureActive()
        throw t
    } finally {
        handle?.dispose()
    }
}

/**
 * True when a redirect chain ending in [response] went from an `https` hop to
 * a plain `http` one at any point.
 */
internal fun redirectDowngraded(response: Response): Boolean {
    // Newest hop first; flip to oldest first.
    val hops = generateSequence(response) { it.priorResponse }.map { it.request.url.isHttps }.toList().asReversed()
    return hops.zipWithNext().any { (earlier, later) -> earlier && !later }
}

/** Message of the failure raised for an HTTPS→HTTP redirect. */
internal const val HTTPS_DOWNGRADE_MESSAGE = "Refused a redirect from HTTPS to plain HTTP."

/**
 * Stops a plain-HTTP hop of a call that started on HTTPS before it is sent,
 * so the credentials in its URL never go out in the clear.
 */
private object RefuseHttpsDowngradeHop : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.call().request().url
        if (original.isHttps && !chain.request().url.isHttps) throw IOException(HTTPS_DOWNGRADE_MESSAGE)
        return chain.proceed(chain.request())
    }
}

/**
 * Catches what [RefuseHttpsDowngradeHop] cannot see, an `http → https → http`
 * chain, from the finished redirect history before the body is read.
 */
private object RefuseHttpsDowngradeChain : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (redirectDowngraded(response)) {
            response.close()
            throw IOException(HTTPS_DOWNGRADE_MESSAGE)
        }
        return response
    }
}

/** A failure that should be shown to the user rather than only logged. */
class CatalogException(message: String, cause: Throwable? = null) : Exception(message, cause)
