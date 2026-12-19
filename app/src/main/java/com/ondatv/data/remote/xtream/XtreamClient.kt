package com.ondatv.data.remote.xtream

import com.ondatv.data.model.Playlist
import com.ondatv.data.remote.CatalogException
import com.ondatv.data.remote.Http
import com.ondatv.data.remote.await
import com.ondatv.data.remote.redactErrorText
import com.ondatv.data.remote.xtream.LenientJson.readLenientList
import com.ondatv.data.remote.xtream.LenientJson.readTopLevelList
import com.squareup.moshi.JsonReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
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

    suspend fun vodCategories(playlist: Playlist): List<XtCategory> =
        get(XtreamUrls.api(playlist, "get_vod_categories")) { r ->
            r.readTopLevelList { parseCategory(it) }
        }

    suspend fun vodStreams(playlist: Playlist, categoryId: String? = null): List<XtVodStream> =
        get(categoryScoped(playlist, "get_vod_streams", categoryId)) { r ->
            r.readTopLevelList { parseVodStream(it) }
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
     */
    private suspend fun <T> get(url: String, parse: (JsonReader) -> T): T =
        withContext(Dispatchers.IO) {
            val response = try {
                client.newCall(Http.request(url)).await()
            } catch (e: IOException) {
                throw CatalogException(
                    "Could not reach the server: ${redactErrorText(e.message.orEmpty())}",
                    e,
                )
            }

            response.use {
                if (!it.isSuccessful) {
                    throw CatalogException(
                        when (it.code) {
                            401, 403 -> "The server rejected these credentials (HTTP ${it.code}). " +
                                "If the account works elsewhere, it may be at its connection limit."
                            404 -> "The server has no Xtream API at this address (HTTP 404)."
                            else -> "The server returned HTTP ${it.code}."
                        }
                    )
                }
                val body = it.body ?: throw CatalogException("The server sent an empty response.")
                try {
                    JsonReader.of(body.source())
                        .apply { isLenient = true }
                        .use { reader -> parse(reader) }
                } catch (e: CatalogException) {
                    throw e
                } catch (e: IOException) {
                    throw CatalogException(
                        "The transfer failed partway through: ${redactErrorText(e.message.orEmpty())}",
                        e,
                    )
                } catch (e: Exception) {
                    throw CatalogException(
                        "The server's reply was not valid Xtream JSON. " +
                            "This usually means the address points at a web page rather than a panel.",
                        e,
                    )
                }
            }
        }
}
