// Rewritten for OndaTV with reference to OpenTV
// (https://github.com/opentvproject/opentv), Copyright (C) 2026 The OpenTV
// Contributors, GPL-3.0-or-later. Field names are the Xtream Codes
// player_api.php wire format.
package com.ondatv.data.remote.xtream

import com.ondatv.data.remote.xtream.LenientJson.lenientDouble
import com.ondatv.data.remote.xtream.LenientJson.lenientEpochMillis
import com.ondatv.data.remote.xtream.LenientJson.lenientInt
import com.ondatv.data.remote.xtream.LenientJson.lenientString
import com.ondatv.data.remote.xtream.LenientJson.readLenientList
import com.ondatv.data.remote.xtream.LenientJson.readObject
import com.squareup.moshi.JsonReader
import com.ondatv.data.remote.CatalogException
import java.io.EOFException
import java.util.Locale

/*
 * Streaming readers for each player_api.php response.
 *
 * Each reader walks the object once, picks up the fields it knows and skips
 * the rest. Values are taken as sent (no trimming). Where panels disagree on a
 * field's name, these spellings are read:
 *
 *  - stream / series id: `stream_id` / `series_id` only; a row without it is dropped
 *  - title:        `name`
 *  - TMDB id:      `tmdb`, else `tmdb_id` (VOD info reads `tmdb_id` only)
 *  - release date: `releasedate` / `releaseDate` for series; `releasedate` for
 *                  VOD info; for episodes `air_date`, else `releasedate` / `releaseDate`
 *  - plot:         `plot`; VOD info alone falls back to `description`
 *  - rating:       `rating` (0–10), or `rating_5based` doubled when it arrives
 *                  before any `rating` has been read; a later `rating` overwrites it
 *  - EPG channel:  whichever of `epg_id` / `channel_id` first carries a value
 */

// ---- Auth ------------------------------------------------------------------

data class XtUserInfo(
    val username: String?,
    val status: String?,
    val expDate: String?,
    val isTrial: String?,
    val activeCons: String?,
    val maxConnections: String?,
    /**
     * Lowercased live containers the account may request (`ts`, `m3u8`, …).
     * Empty when the panel does not say, in which case callers use `ts`.
     */
    val allowedOutputFormats: List<String>,
) {
    /** `"Active"` in any case, or `"1"` on some panels. */
    val isActive: Boolean
        get() = status.equals("active", ignoreCase = true) || status == "1"
}

data class XtServerInfo(
    val url: String?,
    val port: String?,
    val httpsPort: String?,
    val serverProtocol: String?,
    val timezone: String?,
)

data class XtAuthResponse(
    val userInfo: XtUserInfo?,
    val serverInfo: XtServerInfo?,
)

/**
 * Reads the login handshake (`player_api.php` with no action).
 *
 * Requires a JSON object at the top level. The lenient reader accepts any
 * bytes as one unquoted string — an HTML page, or a gzip body nobody
 * decompressed — and without this check that would come back as an auth
 * response with nothing in it, which reads to the user as a wrong address
 * when the real problem is that the reply was not JSON at all.
 */
internal fun parseAuth(reader: JsonReader): XtAuthResponse {
    val top = reader.peek()
    check(top == JsonReader.Token.BEGIN_OBJECT) { "auth response is $top at the top level, not an object" }

    var userInfo: XtUserInfo? = null
    var serverInfo: XtServerInfo? = null
    reader.readObject { key ->
        when (key) {
            "user_info" -> userInfo = readUserInfo(reader)
            "server_info" -> serverInfo = readServerInfo(reader)
            else -> reader.skipValue()
        }
    }
    return XtAuthResponse(userInfo, serverInfo)
}

private fun readUserInfo(reader: JsonReader): XtUserInfo {
    val fields = HashMap<String, String?>()
    val formats = ArrayList<String>()
    reader.readObject { key ->
        when (key) {
            "username", "status", "exp_date", "is_trial", "active_cons", "max_connections" ->
                fields[key] = reader.lenientString()
            "allowed_output_formats" ->
                reader.readLenientList { it.lenientString()?.lowercase(Locale.ROOT) }.forEach(formats::add)
            else -> reader.skipValue()
        }
    }
    return XtUserInfo(
        username = fields["username"],
        status = fields["status"],
        expDate = fields["exp_date"],
        isTrial = fields["is_trial"],
        activeCons = fields["active_cons"],
        maxConnections = fields["max_connections"],
        allowedOutputFormats = formats,
    )
}

private fun readServerInfo(reader: JsonReader): XtServerInfo {
    val fields = HashMap<String, String?>()
    reader.readObject { key ->
        when (key) {
            "url", "port", "https_port", "server_protocol", "timezone" -> fields[key] = reader.lenientString()
            else -> reader.skipValue()
        }
    }
    return XtServerInfo(
        url = fields["url"],
        port = fields["port"],
        httpsPort = fields["https_port"],
        serverProtocol = fields["server_protocol"],
        timezone = fields["timezone"],
    )
}

// ---- Categories ------------------------------------------------------------

data class XtCategory(val categoryId: String, val categoryName: String)

/** Null for a category without an id, which nothing could be filed under. */
internal fun parseCategory(reader: JsonReader): XtCategory? {
    var id: String? = null
    var name: String? = null
    reader.readObject { key ->
        when (key) {
            "category_id" -> id = reader.lenientString()
            "category_name" -> name = reader.lenientString()
            else -> reader.skipValue()
        }
    }
    return id?.let { XtCategory(it, name ?: "") }
}

// ---- Shared field resolution -------------------------------------------------

/**
 * Collects a title's common fields while an object is read, and resolves them
 * once it is done.
 */
private class TitleFields {
    var name: String? = null
    var rating: Double? = null
    var tmdbId: String? = null
    var tmdb: String? = null

    /** Handles [key] if it is one of the shared fields; false otherwise. */
    fun read(key: String, reader: JsonReader): Boolean {
        when (key) {
            "name" -> name = reader.lenientString()
            "rating" -> rating = reader.lenientDouble()
            // Wire order matters: only used when no `rating` has been read
            // yet, and a `rating` arriving later overwrites it.
            "rating_5based" ->
                if (rating == null) rating = reader.lenientDouble()?.times(2.0) else reader.skipValue()
            "tmdb_id" -> tmdbId = reader.lenientString()
            "tmdb" -> tmdb = reader.lenientString()
            else -> return false
        }
        return true
    }

    fun resolvedName(): String? = name

    fun resolvedRating(): Double = rating ?: 0.0

    fun resolvedTmdb(): String? = tmdb ?: tmdbId
}

// ---- Live ------------------------------------------------------------------

data class XtLiveStream(
    val num: Int?,
    val name: String?,
    val streamId: Int?,
    val streamIcon: String?,
    val epgChannelId: String?,
    val isAdult: Boolean,
    val categoryId: String?,
)

/** Null without a stream id: there would be no play URL to build. */
internal fun parseLiveStream(reader: JsonReader): XtLiveStream? {
    val common = TitleFields()
    var num: Int? = null
    var streamId: Int? = null
    var icon: String? = null
    var epgId: String? = null
    var adult: Int? = null
    var categoryId: String? = null
    reader.readObject { key ->
        if (common.read(key, reader)) return@readObject
        when (key) {
            "num" -> num = reader.lenientInt()
            "stream_id" -> streamId = reader.lenientInt()
            "stream_icon" -> icon = reader.lenientString()
            "epg_channel_id" -> epgId = reader.lenientString()
            "is_adult" -> adult = reader.lenientInt()
            "category_id" -> categoryId = reader.lenientString()
            else -> reader.skipValue()
        }
    }
    val id = streamId ?: return null
    return XtLiveStream(
        num = num,
        name = common.resolvedName(),
        streamId = id,
        streamIcon = icon,
        epgChannelId = epgId,
        isAdult = (adult ?: 0) != 0,
        categoryId = categoryId,
    )
}

// ---- Movies ----------------------------------------------------------------

data class XtVodStream(
    val num: Int?,
    val name: String?,
    val streamId: Int?,
    val streamIcon: String?,
    val rating: Double,
    val isAdult: Boolean,
    val categoryId: String?,
    val containerExtension: String?,
    val tmdb: String?,
    val addedAt: Long?,
)

internal fun parseVodStream(reader: JsonReader): XtVodStream? {
    val common = TitleFields()
    var num: Int? = null
    var streamId: Int? = null
    var icon: String? = null
    var adult: Int? = null
    var categoryId: String? = null
    var extension: String? = null
    var added: Long? = null
    reader.readObject { key ->
        if (common.read(key, reader)) return@readObject
        when (key) {
            "num" -> num = reader.lenientInt()
            "stream_id" -> streamId = reader.lenientInt()
            "stream_icon" -> icon = reader.lenientString()
            "is_adult" -> adult = reader.lenientInt()
            "category_id" -> categoryId = reader.lenientString()
            "container_extension" -> extension = reader.lenientString()
            "added" -> added = reader.lenientEpochMillis()
            else -> reader.skipValue()
        }
    }
    val id = streamId ?: return null
    return XtVodStream(
        num = num,
        name = common.resolvedName(),
        streamId = id,
        streamIcon = icon,
        rating = common.resolvedRating(),
        isAdult = (adult ?: 0) != 0,
        categoryId = categoryId,
        containerExtension = extension,
        tmdb = common.resolvedTmdb(),
        addedAt = added,
    )
}

data class XtVodInfo(
    val name: String?,
    val movieImage: String?,
    val releaseDate: String?,
    val durationSecs: Int?,
    val director: String?,
    val actors: String?,
    val plot: String?,
    val genre: String?,
    val tmdbId: String?,
    val containerExtension: String?,
)

/** Reads `get_vod_info`: details under `info`, the container under `movie_data`. */
internal fun parseVodInfo(reader: JsonReader): XtVodInfo {
    val common = TitleFields()
    var image: String? = null
    var release: String? = null
    var duration: Int? = null
    var director: String? = null
    var actors: String? = null
    var plot: String? = null
    var description: String? = null
    var genre: String? = null
    var extension: String? = null

    reader.requireObject()
    reader.readObject { section ->
        when (section) {
            "info" -> reader.readObject { key ->
                if (common.read(key, reader)) return@readObject
                when (key) {
                    "movie_image" -> image = reader.lenientString()
                    "releasedate" -> release = reader.lenientString()
                    "duration_secs" -> duration = reader.lenientInt()
                    "director" -> director = reader.lenientString()
                    "actors" -> actors = reader.lenientString()
                    "plot" -> plot = reader.lenientString()
                    "description" -> description = reader.lenientString()
                    "genre" -> genre = reader.lenientString()
                    else -> reader.skipValue()
                }
            }
            "movie_data" -> reader.readObject { key ->
                when (key) {
                    "container_extension" -> extension = reader.lenientString()
                    else -> reader.skipValue()
                }
            }
            else -> reader.skipValue()
        }
    }
    return XtVodInfo(
        name = common.resolvedName(),
        movieImage = image,
        releaseDate = release,
        durationSecs = duration,
        director = director,
        actors = actors,
        // `plot` is the documented field; `description` the fallback some panels fill.
        plot = plot ?: description,
        genre = genre,
        // get_vod_info is read for `tmdb_id` only.
        tmdbId = common.tmdbId,
        containerExtension = extension,
    )
}

// ---- Series ----------------------------------------------------------------

data class XtSeries(
    val num: Int?,
    val name: String?,
    val seriesId: Int?,
    val cover: String?,
    val plot: String?,
    val cast: String?,
    val director: String?,
    val genre: String?,
    val releaseDate: String?,
    val rating: Double,
    val categoryId: String?,
    val tmdb: String?,
    val lastModified: Long?,
)

internal fun parseSeries(reader: JsonReader): XtSeries? {
    val common = TitleFields()
    var num: Int? = null
    var seriesId: Int? = null
    var cover: String? = null
    var plot: String? = null
    var cast: String? = null
    var director: String? = null
    var genre: String? = null
    var release: String? = null
    var categoryId: String? = null
    var lastModified: Long? = null
    reader.readObject { key ->
        if (common.read(key, reader)) return@readObject
        when (key) {
            "num" -> num = reader.lenientInt()
            "series_id" -> seriesId = reader.lenientInt()
            "cover" -> cover = reader.lenientString()
            "plot" -> plot = reader.lenientString()
            "cast" -> cast = reader.lenientString()
            "director" -> director = reader.lenientString()
            "genre" -> genre = reader.lenientString()
            "releaseDate", "releasedate" -> release = reader.lenientString()
            "category_id" -> categoryId = reader.lenientString()
            "last_modified" -> lastModified = reader.lenientEpochMillis()
            else -> reader.skipValue()
        }
    }
    val id = seriesId ?: return null
    return XtSeries(
        num = num,
        name = common.resolvedName(),
        seriesId = id,
        cover = cover,
        plot = plot,
        cast = cast,
        director = director,
        genre = genre,
        releaseDate = release,
        rating = common.resolvedRating(),
        categoryId = categoryId,
        tmdb = common.resolvedTmdb(),
        lastModified = lastModified,
    )
}

data class XtEpisode(
    val id: String?,
    val episodeNum: Int?,
    val title: String?,
    val containerExtension: String?,
    val season: Int?,
    val plot: String?,
    val stillUrl: String?,
    val durationSecs: Int?,
    val airDate: String?,
    val directSource: String?,
)

/** One episode of `get_series_info`. Null without an id, which its play URL needs. */
internal fun parseEpisode(reader: JsonReader): XtEpisode? {
    var id: String? = null
    var number: Int? = null
    var title: String? = null
    var extension: String? = null
    var season: Int? = null
    var directSource: String? = null
    var plot: String? = null
    var still: String? = null
    var duration: Int? = null
    var airDate: String? = null
    var release: String? = null

    reader.readObject { key ->
        when (key) {
            "id" -> id = reader.lenientString()
            "episode_num" -> number = reader.lenientInt()
            "title" -> title = reader.lenientString()
            "container_extension" -> extension = reader.lenientString()
            "season" -> season = reader.lenientInt()
            "direct_source" -> directSource = reader.lenientString()
            "info" -> reader.readObject { infoKey ->
                when (infoKey) {
                    "plot" -> plot = reader.lenientString()
                    "movie_image" -> still = reader.lenientString()
                    "duration_secs" -> duration = reader.lenientInt()
                    "air_date" -> airDate = reader.lenientString()
                    "releasedate", "releaseDate" -> release = reader.lenientString()
                    else -> reader.skipValue()
                }
            }
            else -> reader.skipValue()
        }
    }
    val episodeId = id ?: return null
    return XtEpisode(
        id = episodeId,
        episodeNum = number,
        title = title,
        containerExtension = extension,
        season = season,
        plot = plot,
        stillUrl = still,
        durationSecs = duration,
        airDate = airDate ?: release,
        directSource = directSource,
    )
}

data class XtSeriesInfoResponse(
    val name: String?,
    val cover: String?,
    val plot: String?,
    val cast: String?,
    val director: String?,
    val genre: String?,
    val releaseDate: String?,
    /** Season number → its episodes, ordered by episode number. */
    val episodes: Map<Int, List<XtEpisode>>,
)

/**
 * Reads `get_series_info`.
 *
 * `episodes` comes in several shapes, all handled:
 *  - an object keyed by season number, each value a list of episodes read by
 *    [readLenientList] (the common case). A key that is not a number falls
 *    back to the first episode's `season`, then to 1, for the whole list;
 *  - a flat array of episodes, each filed under its own `season` (else 1);
 *  - an array of per-season arrays, each filed under its first episode's
 *    `season`, else its 1-based position.
 */
internal fun parseSeriesInfo(reader: JsonReader): XtSeriesInfoResponse {
    val common = TitleFields()
    var cover: String? = null
    var plot: String? = null
    var cast: String? = null
    var director: String? = null
    var genre: String? = null
    var release: String? = null
    val seasons = LinkedHashMap<Int, MutableList<XtEpisode>>()

    fun file(season: Int, episodes: List<XtEpisode>) {
        if (episodes.isEmpty()) return
        seasons.getOrPut(season) { ArrayList() }.addAll(episodes)
    }

    reader.requireObject()
    reader.readObject { section ->
        when (section) {
            "info" -> reader.readObject { key ->
                if (common.read(key, reader)) return@readObject
                when (key) {
                    "cover" -> cover = reader.lenientString()
                    "plot" -> plot = reader.lenientString()
                    "cast" -> cast = reader.lenientString()
                    "director" -> director = reader.lenientString()
                    "genre" -> genre = reader.lenientString()
                    "releaseDate", "releasedate" -> release = reader.lenientString()
                    else -> reader.skipValue()
                }
            }

            "episodes" -> when (reader.peek()) {
                JsonReader.Token.BEGIN_OBJECT -> reader.readObject { seasonKey ->
                    val episodes = reader.readLenientList { parseEpisode(it) }
                    file(seasonKey.toIntOrNull() ?: episodes.firstOrNull()?.season ?: 1, episodes)
                }

                JsonReader.Token.BEGIN_ARRAY -> {
                    reader.beginArray()
                    var position = 0
                    while (reader.hasNext()) {
                        position++
                        if (reader.peek() == JsonReader.Token.BEGIN_ARRAY) {
                            val episodes = reader.readLenientList { parseEpisode(it) }
                            file(episodes.firstOrNull()?.season ?: position, episodes)
                        } else {
                            parseEpisode(reader)?.let { file(it.season ?: 1, listOf(it)) }
                        }
                    }
                    reader.endArray()
                }

                else -> reader.skipValue()
            }

            else -> reader.skipValue()
        }
    }

    return XtSeriesInfoResponse(
        name = common.resolvedName(),
        cover = cover,
        plot = plot,
        cast = cast,
        director = director,
        genre = genre,
        releaseDate = release,
        episodes = seasons.mapValues { (_, list) -> list.sortedBy { it.episodeNum ?: 0 } },
    )
}

// ---- Short EPG -------------------------------------------------------------

data class XtEpgEntry(
    val channelId: String?,
    val title: String?,
    val description: String?,
    val startMillis: Long?,
    val endMillis: Long?,
)

/**
 * One `get_short_epg` / `get_simple_data_table` listing.
 *
 * `title` and `description` are base64 on many panels and plain on others,
 * so both go through [Base64Text.decode], which leaves plain text alone.
 * The epoch `start_timestamp` / `stop_timestamp` are preferred; the
 * `start` / `end` strings carry no zone and are only a fallback. The channel
 * is whichever of `epg_id` / `channel_id` comes first with a value.
 */
internal fun parseEpgEntry(reader: JsonReader): XtEpgEntry? {
    var channelId: String? = null
    var title: String? = null
    var description: String? = null
    var startEpoch: Long? = null
    var endEpoch: Long? = null
    var startText: Long? = null
    var endText: Long? = null

    reader.readObject { key ->
        when (key) {
            "epg_id", "channel_id" ->
                if (channelId == null) channelId = reader.lenientString() else reader.skipValue()
            "title" -> title = reader.lenientString()
            "description" -> description = reader.lenientString()
            "start_timestamp" -> startEpoch = reader.lenientEpochMillis()
            "stop_timestamp", "end_timestamp" -> endEpoch = reader.lenientEpochMillis()
            "start" -> startText = XtreamTime.parse(reader.lenientString())
            "end", "stop" -> endText = XtreamTime.parse(reader.lenientString())
            else -> reader.skipValue()
        }
    }

    val start = startEpoch ?: startText ?: return null
    val end = endEpoch ?: endText ?: return null
    return XtEpgEntry(
        channelId = channelId,
        title = Base64Text.decode(title),
        description = Base64Text.decode(description),
        startMillis = start,
        endMillis = end,
    )
}

/**
 * Fails unless the reply is a JSON object, as `get_vod_info` and
 * `get_series_info` always are when they answer at all.
 *
 * Without this an HTML page, `false` or `[]` read as an object with no
 * sections: a title with no details, or a series with no episodes, and
 * nothing to say the panel had actually refused. The message is a
 * [CatalogException], so the client passes it on as written.
 */
private fun JsonReader.requireObject() {
    val token = try {
        peek()
    } catch (_: EOFException) {
        throw CatalogException(UNEXPECTED_REPLY)
    }
    if (token != JsonReader.Token.BEGIN_OBJECT) throw CatalogException(UNEXPECTED_REPLY)
}

private const val UNEXPECTED_REPLY = "The panel returned an unexpected reply."
