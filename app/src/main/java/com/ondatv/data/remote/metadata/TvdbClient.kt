package com.ondatv.data.remote.metadata

import com.ondatv.data.remote.Http
import com.ondatv.data.remote.await
import com.ondatv.data.repo.httpUrl
import com.squareup.moshi.JsonReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * TheTVDB, v4, for series.
 *
 * TVDB is a two-step API: the key is exchanged for a bearer token at
 * `/v4/login`, and every other call carries that token. Tokens are valid for
 * about a month, but they are only held in memory here — the process rarely
 * lives long enough for the difference to matter, and a token is a credential
 * that does not need to be written to disk to be useful.
 *
 * Only `/v4/search` is used, for the same reason the TMDB client only
 * searches: the search result already carries the overview and artwork.
 */
class TvdbClient(
    private val client: OkHttpClient = Http.metadata,
) {

    private val tokenLock = Mutex()
    private var token: String? = null
    private var tokenForKey: String? = null

    /**
     * The best series match for [title], or null if there is none.
     *
     * A 401 on the search is retried once with a fresh token: a token that
     * expired mid-session is indistinguishable from a bad key at the call
     * site, and only one of those is worth telling the viewer about.
     */
    suspend fun searchSeries(apiKey: String, title: String, year: String?): RemoteMetadata? {
        val used = authToken(apiKey)
        try {
            return search(used, title, year)
        } catch (_: TokenExpired) {
            // Fall through to one retry with a fresh token.
        }
        // Only the token that failed is dropped: a concurrent search may
        // already have replaced it with a fresh one, which must survive.
        invalidateToken(used)
        return try {
            search(authToken(apiKey), title, year)
        } catch (_: TokenExpired) {
            // A token minted a moment ago refused as well: the key itself is
            // not accepted for search.
            throw MetadataAuthException("TheTVDB rejected the API key.")
        }
    }

    private suspend fun authToken(apiKey: String): String = tokenLock.withLock {
        // A changed key must not reuse the old key's token.
        token?.takeIf { tokenForKey == apiKey }?.let { return it }
        val fresh = login(apiKey)
        token = fresh
        tokenForKey = apiKey
        fresh
    }

    /** Forgets [failed], if it is still the current token. */
    private suspend fun invalidateToken(failed: String) = tokenLock.withLock {
        if (token == failed) {
            token = null
            tokenForKey = null
        }
    }

    private suspend fun login(apiKey: String): String = withContext(Dispatchers.IO) {
        // Built by hand rather than with a JSON writer: it is one field, and
        // the key is the only value in it.
        val payload = """{"apikey":"${apiKey.jsonEscaped()}"}"""
        val request = Request.Builder()
            .url("$BASE/login")
            .header("Accept", "application/json")
            .post(payload.toRequestBody(JSON))
            .build()

        client.newCall(request).await().use { response ->
            if (response.code == 401 || response.code == 403) {
                throw MetadataAuthException(
                    "TheTVDB rejected the API key. A v4 subscriber key is " +
                        "needed; a user-supported key also requires a PIN, " +
                        "which this app does not yet send."
                )
            }
            if (!response.isSuccessful) throw IOException("TheTVDB login answered ${response.code}")
            val body = response.body ?: throw IOException("TheTVDB login returned no body")
            JsonReader.of(body.source()).use { reader ->
                parseToken(reader) ?: throw IOException("TheTVDB login returned no token")
            }
        }
    }

    private fun parseToken(reader: JsonReader): String? {
        // An error page or a bare string is "no token", not a crash.
        if (reader.peek() != JsonReader.Token.BEGIN_OBJECT) return null
        var token: String? = null
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() == "data" && reader.peek() == JsonReader.Token.BEGIN_OBJECT) {
                reader.beginObject()
                while (reader.hasNext()) {
                    if (reader.nextName() == "token") token = reader.nextStringOrNull()
                    else reader.skipValue()
                }
                reader.endObject()
            } else {
                reader.skipValue()
            }
        }
        reader.endObject()
        return token
    }

    private suspend fun search(token: String, title: String, year: String?): RemoteMetadata? {
        val url = "$BASE/search".toHttpUrl().newBuilder()
            .addQueryParameter("query", title)
            .addQueryParameter("type", "series")
            .addQueryParameter("limit", "1")
            .apply { if (year != null) addQueryParameter("year", year) }
            .build()

        return withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $token")
                .build()
            client.newCall(request).await().use { response ->
                if (response.code == 401) throw TokenExpired()
                if (!response.isSuccessful) throw IOException("TheTVDB answered ${response.code}")
                val body = response.body ?: return@use null
                JsonReader.of(body.source()).use { reader -> parseFirstResult(reader) }
            }
        }
    }

    private fun parseFirstResult(reader: JsonReader): RemoteMetadata? {
        var result: RemoteMetadata? = null
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() == "data") {
                // `data` is an array for a search and an object for a record
                // lookup; only the array shape is expected here, but a panel
                // that returns the other one should not crash the screen.
                if (reader.peek() == JsonReader.Token.BEGIN_ARRAY) {
                    reader.beginArray()
                    if (reader.hasNext()) result = parseSeries(reader)
                    while (reader.hasNext()) reader.skipValue()
                    reader.endArray()
                } else {
                    reader.skipValue()
                }
            } else {
                reader.skipValue()
            }
        }
        reader.endObject()
        return result
    }

    private fun parseSeries(reader: JsonReader): RemoteMetadata {
        var id = ""
        var name = ""
        var overview: String? = null
        var imageUrl: String? = null
        var year: String? = null
        var genres: String? = null

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                // `tvdb_id` is a string in v4, unlike TMDB's integer id.
                "tvdb_id" -> id = reader.nextStringOrNull().orEmpty()
                "name" -> name = reader.nextStringOrNull().orEmpty()
                "overview" -> overview = reader.nextStringOrNull()
                "image_url" -> imageUrl = reader.nextStringOrNull()
                "year" -> year = reader.nextStringOrNull()
                "genres" -> genres = reader.readStringArray()
                else -> reader.skipValue()
            }
        }
        reader.endObject()

        return RemoteMetadata(
            remoteId = id,
            title = name,
            overview = overview?.takeIf { it.isNotBlank() },
            // Only an http(s) address, scheme lowercased, reaches the loader.
            posterUrl = httpUrl(imageUrl),
            // TVDB search returns one image, a poster. A backdrop needs the
            // artwork endpoint, which is a second request for something the
            // detail screen can do without.
            backdropUrl = null,
            // Search carries no score; TVDB's is on the full record.
            rating = null,
            year = year?.takeIf { it.length >= 4 }?.take(4),
            genres = genres,
        )
    }

    private fun JsonReader.readStringArray(): String? {
        if (peek() != JsonReader.Token.BEGIN_ARRAY) {
            skipValue()
            return null
        }
        val values = mutableListOf<String>()
        beginArray()
        while (hasNext()) {
            nextStringOrNull()?.takeIf { it.isNotBlank() }?.let(values::add)
        }
        endArray()
        return values.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    /** An expired bearer token, worth one silent retry. */
    private class TokenExpired : Exception("TheTVDB token expired")

    private companion object {
        const val BASE = "https://api4.thetvdb.com/v4"
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

/**
 * Escapes a value for the one hand-built JSON body in this file.
 *
 * An API key is alphanumeric in practice, but a mistyped one pasted from a
 * password manager need not be, and an unescaped quote would turn a bad key
 * into malformed JSON and a confusing error.
 */
private fun String.jsonEscaped(): String = buildString(length) {
    for (char in this@jsonEscaped) {
        when (char) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
        }
    }
}
