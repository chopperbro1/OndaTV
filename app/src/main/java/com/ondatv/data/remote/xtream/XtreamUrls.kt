// Rewritten for OndaTV with reference to OpenTV
// (https://github.com/opentvproject/opentv), Copyright (C) 2026 The OpenTV
// Contributors, GPL-3.0-or-later. Endpoint paths and URL shapes are the
// Xtream Codes server's public wire format.
package com.ondatv.data.remote.xtream

import android.net.Uri
import com.ondatv.data.model.Episode
import com.ondatv.data.model.LiveStream
import com.ondatv.data.model.Movie
import com.ondatv.data.model.Playlist

/**
 * URL construction for an Xtream Codes account.
 *
 * Catalogue and guide calls are scripts under the server address,
 * `{server}/player_api.php` and `{server}/xmltv.php`, with the credentials as
 * `username` / `password` query parameters. Playback uses path URLs:
 *
 *     {server}/live/{username}/{password}/{stream_id}.{ext}
 *     {server}/movie/{username}/{password}/{stream_id}.{ext}
 *     {server}/series/{username}/{password}/{episode_id}.{ext}
 *
 * The script is appended *under* the address rather than at the host root,
 * because panels behind a reverse proxy live at addresses such as
 * `http://host:8080/iptv`. The address is otherwise used as given: a query
 * or fragment on it is kept, and the playback extension is appended verbatim.
 * Credentials are percent-encoded in paths: a password containing `/`, `?`
 * or `#` would otherwise point at another URL and fail with a 404
 * indistinguishable from a dead account.
 */
internal object XtreamUrls {

    /** The account's XMLTV guide, or null when the playlist has no server. */
    fun xmltv(playlist: Playlist): String? {
        if (playlist.serverUrl.isBlank()) return null
        return script(playlist, "xmltv.php", emptyList())
    }

    /** A `player_api.php` call; a null [action] is the login handshake. */
    fun api(
        playlist: Playlist,
        action: String?,
        vararg extra: Pair<String, String>,
    ): String {
        val params = buildList {
            if (action != null) add("action" to action)
            addAll(extra)
        }
        return script(playlist, "player_api.php", params)
    }

    /**
     * A live channel's play URL. [container] is `ts` unless the account
     * advertises another: a panel answers a container it does not offer with
     * a 405, not a redirect.
     */
    fun live(playlist: Playlist, stream: LiveStream, container: String = "ts"): String =
        stream.directUrl ?: playback(playlist, "live", stream.streamId.toString(), container)

    fun movie(playlist: Playlist, movie: Movie): String =
        movie.directUrl ?: playback(playlist, "movie", movie.streamId.toString(), movie.containerExtension)

    fun episode(playlist: Playlist, episode: Episode): String =
        episode.directUrl ?: playback(playlist, "series", episode.episodeId.toString(), episode.containerExtension)

    /** `{server}/{kind}/{user}/{pass}/{id}.{ext}`, by plain concatenation. */
    private fun playback(playlist: Playlist, kind: String, id: String, ext: String): String =
        "${playlist.normalizedServerUrl}/$kind/${encodeSegment(playlist.username)}/" +
            "${encodeSegment(playlist.password)}/$id.$ext"

    /** `{server}/{file}?username=…&password=…[&…]`, keeping the server address's own query and fragment. */
    private fun script(playlist: Playlist, file: String, params: List<Pair<String, String>>): String {
        val all = listOf("username" to playlist.username, "password" to playlist.password) + params
        val url = Uri.parse(playlist.normalizedServerUrl).buildUpon().appendPath(file)
        all.forEach { (k, v) -> url.appendQueryParameter(k, v) }
        return url.build().toString()
    }

    /** Percent-encodes a credential for use as a single path segment. */
    private fun encodeSegment(value: String): String = Uri.encode(value, "")
}
