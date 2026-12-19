package com.ondatv.data.remote.xtream

import com.ondatv.data.model.Playlist
import com.ondatv.data.remote.CatalogException
import com.ondatv.data.remote.Http
import com.ondatv.data.remote.redactErrorText
import com.ondatv.data.remote.useResponse
import com.ondatv.data.remote.xtream.LenientJson.readLenientList
import com.ondatv.data.remote.xtream.LenientJson.readTopLevelList
import com.ondatv.data.remote.xtream.LenientJson.streamTopLevelList
import com.squareup.moshi.JsonEncodingException
import com.squareup.moshi.JsonReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException

/**
 * Client for the Xtream Codes `player_api.php` surface.
 *
 * Every call parses straight off the socket — the response body is never
 * turned into a `String` first. That matters: a large provider's
 * `get_vod_streams` is tens of megabytes, and buffering it would double peak
 * memory on a device that may have 1 GB of RAM in total.
 */
class XtreamClient(
    private val client: OkHttpClient = Http.catalog,
) {

    suspend fun authenticate(playlist: Playlist): XtAuthResponse =
        get(XtreamUrls.api(playlist, null)) { parseAuth(it) }

    suspend fun liveCategories(playlist: Playlist): List<XtCategory> =
        get(XtreamUrls.api(playlist, "get_live_categories")) { r ->
            r.readTopLevelList { parseCategory(it) }
        }

    suspend fun liveStreams(playlist: Playlist, categoryId: String? = null): List<XtLiveStream> =
        get(categoryScoped(playlist, "get_live_streams", categoryId)) { r ->
            r.readTopLevelList { parseLiveStream(it) }
        }

    /**
     * [liveStreams], delivered to [sink] in batches of up to [batchSize]
     * while the reply is still being read; see [LenientJson.streamTopLevelList].
     * Returns the number of rows delivered.
     */
    suspend fun streamLiveStreams(
        playlist: Playlist,
        batchSize: Int,
        sink: suspend (List<XtLiveStream>) -> Unit,
    ): Int = get(XtreamUrls.api(playlist, "get_live_streams")) { r ->
        r.streamTopLevelList(batchSize, ::parseLiveStream, passThrough(sink))
    }

    suspend fun vodCategories(playlist: Playlist): List<XtCategory> =
        get(XtreamUrls.api(playlist, "get_vod_categories")) { r ->
            r.readTopLevelList { parseCategory(it) }
        }

    suspend fun vodStreams(playlist: Playlist, categoryId: String? = null): List<XtVodStream> =
        get(categoryScoped(playlist, "get_vod_streams", categoryId)) { r ->
            r.readTopLevelList { parseVodStream(it) }
        }

    /** [vodStreams] in batches; see [streamLiveStreams]. */
    suspend fun streamVodStreams(
        playlist: Playlist,
        batchSize: Int,
        sink: suspend (List<XtVodStream>) -> Unit,
    ): Int = get(XtreamUrls.api(playlist, "get_vod_streams")) { r ->
        r.streamTopLevelList(batchSize, ::parseVodStream, passThrough(sink))
    }

    suspend fun vodInfo(playlist: Playlist, streamId: Int): XtVodInfo =
        get(XtreamUrls.api(playlist, "get_vod_info", "vod_id" to streamId.toString())) {
            parseVodInfo(it)
        }

    suspend fun seriesCategories(playlist: Playlist): List<XtCategory> =
        get(XtreamUrls.api(playlist, "get_series_categories")) { r ->
            r.readTopLevelList { parseCategory(it) }
        }

    suspend fun series(playlist: Playlist, categoryId: String? = null): List<XtSeries> =
        get(categoryScoped(playlist, "get_series", categoryId)) { r ->
            r.readTopLevelList { parseSeries(it) }
        }

    /** [series] in batches; see [streamLiveStreams]. */
    suspend fun streamSeries(
        playlist: Playlist,
        batchSize: Int,
        sink: suspend (List<XtSeries>) -> Unit,
    ): Int = get(XtreamUrls.api(playlist, "get_series")) { r ->
        r.streamTopLevelList(batchSize, ::parseSeries, passThrough(sink))
    }

    suspend fun seriesInfo(playlist: Playlist, seriesId: Int): XtSeriesInfoResponse =
        get(XtreamUrls.api(playlist, "get_series_info", "series_id" to seriesId.toString())) {
            parseSeriesInfo(it)
        }

    /**
     * Now-and-next for one channel.
     *
     * Wrapped in `{"epg_listings": [...]}` on most panels and returned as a
     * bare array on others; both are handled by [readLenientList]'s wrapper
     * tolerance plus the explicit key below.
     */
    suspend fun shortEpg(playlist: Playlist, streamId: Int, limit: Int = 4): List<XtEpgEntry> =
        get(
            XtreamUrls.api(
                playlist,
                "get_short_epg",
                "stream_id" to streamId.toString(),
                "limit" to limit.toString(),
            )
        ) { reader ->
            var listings: List<XtEpgEntry>? = null
            when (reader.peek()) {
                JsonReader.Token.BEGIN_OBJECT -> {
                    reader.beginObject()
                    while (reader.hasNext()) {
                        if (reader.nextName() == "epg_listings") {
                            listings = reader.readLenientList { parseEpgEntry(it) }
                        } else {
                            reader.skipValue()
                        }
                    }
                    reader.endObject()
                }
                else -> listings = reader.readTopLevelList { parseEpgEntry(it) }
            }
            listings.orEmpty()
        }

    private fun categoryScoped(playlist: Playlist, action: String, categoryId: String?): String =
        if (categoryId.isNullOrBlank()) {
            XtreamUrls.api(playlist, action)
        } else {
            XtreamUrls.api(playlist, action, "category_id" to categoryId)
        }

    /**
     * Issues one request and hands a streaming reader to [parse].
     *
     * `isLenient` is on because panels prepend BOMs, PHP warnings and stray
     * whitespace to otherwise valid JSON often enough that strict parsing
     * fails on live providers that every other player handles.
     *
     * The host's catalogue gate is held until [parse] returns, so nothing else
     * reaches the panel while a body is still streaming (see
     * [com.ondatv.data.remote.useResponse]). [parse] may suspend — the batch
     * sinks of the streaming endpoints write to Room — but must not itself
     * issue a request to the same host.
     */
    private suspend fun <T> get(url: String, parse: suspend (JsonReader) -> T): T =
        withContext(Dispatchers.IO) {
            val request = Http.request(url)
            try {
                client.useResponse(request, gate = Http.catalogGate(request)) { response ->
                    read(response, parse)
                }
            } catch (e: IOException) {
                // Only the connection itself gets here: read() turns every
                // failure once the response has arrived into a CatalogException.
                throw CatalogException(
                    "Could not reach the server: ${redactErrorText(e.message.orEmpty())}",
                    e,
                )
            }
        }

    private suspend fun <T> read(response: Response, parse: suspend (JsonReader) -> T): T {
        if (!response.isSuccessful) {
            throw CatalogException(
                when (response.code) {
                    401, 403 -> "The server rejected these credentials (HTTP ${response.code}). " +
                        "If the account works elsewhere, it may be at its connection limit."
                    404 -> "The server has no Xtream API at this address (HTTP 404)."
                    else -> "The server returned HTTP ${response.code}."
                }
            )
        }
        val body = response.body ?: throw CatalogException("The server sent an empty response.")
        return try {
            JsonReader.of(body.source())
                .apply { isLenient = true }
                .use { reader -> parse(reader) }
        } catch (e: SinkFailure) {
            // The caller's own failure (a database write), not the panel's.
            throw e.cause
        } catch (e: CatalogException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: JsonEncodingException) {
            // Malformed JSON is an IOException subclass in Moshi, but it is a
            // bad reply, not a broken transfer.
            throw invalidJson(e)
        } catch (e: IOException) {
            throw CatalogException(
                "The transfer failed partway through: ${redactErrorText(e.message.orEmpty())}",
                e,
            )
        } catch (e: Exception) {
            throw invalidJson(e)
        }
    }

    private fun invalidJson(e: Exception) = CatalogException(
        "The server's reply was not valid Xtream JSON. " +
            "This usually means the address points at a web page rather than a panel.",
        e,
    )

    /**
     * Marks a failure thrown by a batch sink, so that [read] hands it back
     * unchanged instead of reporting it as a bad reply from the panel.
     */
    private class SinkFailure(override val cause: Throwable) : Exception(cause)

    private fun <T> passThrough(sink: suspend (List<T>) -> Unit): suspend (List<T>) -> Unit = { batch ->
        try {
            sink(batch)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SinkFailure(e)
        }
    }
}
