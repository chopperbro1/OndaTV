package com.ondatv.data.remote.metadata

import com.ondatv.data.remote.Http
import com.ondatv.data.remote.await
import com.squareup.moshi.JsonReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * The Movie Database, v3, for films.
 *
 * Uses the `api_key` query parameter rather than a v4 bearer token because the
 * key TMDB shows a new account on its API settings page is the v3 one, and
 * asking a viewer to find the other one is a support question waiting to
 * happen.
 *
 * Only `/search/movie` is called. The search result already carries the
 * overview, artwork paths, score and release date, so fetching `/movie/{id}`
 * as well would double the request count for the runtime, tagline and budget,
 * none of which this app shows.
 */
class TmdbClient(
    private val client: OkHttpClient = Http.metadata,
) {

    /**
     * The best match for [title], or null if the service knows of none.
     *
     * [year] narrows the search when the provider's name carried one. TMDB
     * treats it as a filter rather than a hint, so it is only sent when it was
     * actually found — sending a guessed year excludes the right film.
     */
    suspend fun searchMovie(apiKey: String, title: String, year: String?): RemoteMetadata? {
        val url = "https://api.themoviedb.org/3/search/movie".toHttpUrl().newBuilder()
            .addQueryParameter("api_key", apiKey)
            .addQueryParameter("query", title)
            .addQueryParameter("include_adult", "false")
            .apply { if (year != null) addQueryParameter("year", year) }
            .build()

        return withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .build()
            client.newCall(request).await().use { response ->
                if (response.code == 401) throw MetadataAuthException("TMDB rejected the API key.")
                if (!response.isSuccessful) {
                    throw IOException("TMDB answered ${response.code}")
                }
                val body = response.body ?: return@use null
                JsonReader.of(body.source()).use { reader -> parseFirstResult(reader) }
            }
        }
    }

    /**
     * Reads the first entry of `results` and skips the rest.
     *
     * TMDB orders by its own popularity score, and for a title that has been
     * cleaned up to something searchable the first hit is the right one often
     * enough to be worth not second-guessing. Parsing is done straight off the
     * socket, as everywhere else in this app.
     */
    internal fun parseFirstResult(reader: JsonReader): RemoteMetadata? {
        if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) return null
        var result: RemoteMetadata? = null
        reader.beginObject()
        while (reader.hasNext()) {
            // `results` may be JSON null on an error reply: no match.
            if (reader.nextName() == "results" && reader.peek() == JsonReader.Token.BEGIN_ARRAY) {
                reader.beginArray()
                if (reader.hasNext()) {
                    if (reader.peek() == JsonReader.Token.BEGIN_OBJECT) {
                        result = parseMovie(reader)
                    } else {
                        reader.skipValue()
                    }
                }
                while (reader.hasNext()) reader.skipValue()
                reader.endArray()
            } else {
                reader.skipValue()
            }
        }
        reader.endObject()
        return result
    }

    private fun parseMovie(reader: JsonReader): RemoteMetadata {
        var id = ""
        var title = ""
        var overview: String? = null
        var posterPath: String? = null
        var backdropPath: String? = null
        var rating: Double? = null
        var releaseDate: String? = null

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "id" -> id = reader.nextStringOrNull().orEmpty()
                "title" -> title = reader.nextStringOrNull().orEmpty()
                "overview" -> overview = reader.nextStringOrNull()
                "poster_path" -> posterPath = reader.nextStringOrNull()
                "backdrop_path" -> backdropPath = reader.nextStringOrNull()
                "vote_average" -> rating = reader.nextDoubleOrNull()
                "release_date" -> releaseDate = reader.nextStringOrNull()
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        return RemoteMetadata(
            remoteId = id,
            title = title,
            overview = overview?.takeIf { it.isNotBlank() },
            posterUrl = posterPath?.let { IMAGE_BASE + POSTER_SIZE + it },
            backdropUrl = backdropPath?.let { IMAGE_BASE + BACKDROP_SIZE + it },
            rating = rating?.takeIf { it > 0.0 },
            year = releaseDate?.takeIf { it.length >= 4 }?.take(4),
            // TMDB search returns `genre_ids`, which need a second request to
            // resolve to names. The provider's own genre string is already
            // shown, so that request is not worth making.
            genres = null,
        )
    }

    private companion object {
        const val IMAGE_BASE = "https://image.tmdb.org/t/p/"

        /** 342px wide: the posters are drawn at 120dp on a 1080p screen. */
        const val POSTER_SIZE = "w342"

        /** 1280px: wide enough for a full-bleed backdrop without being 4K. */
        const val BACKDROP_SIZE = "w1280"
    }
}

/** Reads a string, mapping JSON `null` to Kotlin null rather than throwing. */
internal fun JsonReader.nextStringOrNull(): String? = when (peek()) {
    JsonReader.Token.NULL -> nextNull<String>()
    // Numbers come back as their literal text, so an integer id reads too.
    JsonReader.Token.STRING, JsonReader.Token.NUMBER -> nextString()
    else -> {
        skipValue()
        null
    }
}

/**
 * Reads a number (or numeric string), mapping JSON `null` and anything that
 * is not a number to Kotlin null rather than throwing.
 */
internal fun JsonReader.nextDoubleOrNull(): Double? = when (peek()) {
    JsonReader.Token.NUMBER -> nextDouble()
    JsonReader.Token.STRING -> nextString().trim().toDoubleOrNull()
    else -> {
        skipValue()
        null
    }
}

/** The service refused the key, which is the viewer's to fix. */
class MetadataAuthException(message: String) : Exception(message)
