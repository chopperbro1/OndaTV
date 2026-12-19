package com.ondatv.data.repo

import com.ondatv.data.local.OndaDatabase
import com.ondatv.data.local.toEntity
import com.ondatv.data.local.toModel
import com.ondatv.data.model.Playlist
import com.ondatv.data.model.PlaylistKind
import com.ondatv.data.remote.CatalogException
import com.ondatv.data.remote.Http
import com.ondatv.data.remote.redactErrorText
import com.ondatv.data.remote.useResponse
import com.ondatv.data.remote.xtream.XtreamClient
import com.ondatv.data.remote.xtream.XtreamUrls
import androidx.room.withTransaction
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/** The outcome of [PlaylistRepository.updateChecked]. */
class UpdatedPlaylist(val playlist: Playlist, val connectionChanged: Boolean)

/**
 * The guide URL to store after an edit from [before] to [next], both normalized.
 *
 * A guide URL that came with the old address must not outlive it: it would go
 * on asking the old provider, as a sync only looks for a guide when the URL is
 * blank. So a changed connection clears it, and the next sync fills it again:
 *  - Xtream: only the address derived from the old login, which is
 *    recognisable (and contains that login).
 *  - M3U: whatever this edit left untouched. An address read from the old
 *    playlist's header looks like any other, so one typed in an earlier edit is
 *    cleared too; one entered together with the new address is kept.
 *
 * [derivedGuide] is a parameter because building it needs android.net.Uri,
 * which unit tests do not have.
 */
internal fun epgUrlAfterEdit(
    before: Playlist,
    next: Playlist,
    connectionChanged: Boolean,
    derivedGuide: (Playlist) -> String? = XtreamUrls::xmltv,
): String {
    if (!connectionChanged) return next.epgUrl
    val carriedOver = when (before.kind) {
        PlaylistKind.XTREAM -> derivedGuide(before)
        PlaylistKind.M3U -> before.epgUrl
    }
    return if (next.epgUrl == carriedOver) "" else next.epgUrl
}

/** Creating, validating and removing playlists. */
class PlaylistRepository(
    private val db: OndaDatabase,
    private val xtream: XtreamClient,
) {

    /**
     * Validates credentials against the provider and stores the playlist.
     *
     * Validation happens before the insert on purpose: a saved playlist that
     * has never authenticated leaves the user on an empty home screen with no
     * indication of what went wrong, so onboarding uses a
     * check-then-save order.
     *
     * Returns the stored playlist, with its assigned id.
     */
    suspend fun create(draft: Playlist): Playlist {
        val normalized = normalize(draft)
        verify(normalized)

        val id = db.playlists().insert(normalized.toEntity())
        return normalized.copy(id = id)
    }

    suspend fun update(playlist: Playlist) = db.playlists().upsert(normalize(playlist).toEntity())

    /**
     * Saves an edited playlist, first checking a changed connection against
     * the provider exactly as [create] does: a typo must not replace a login
     * that works. An edit that leaves the connection alone needs no network.
     *
     * @throws CatalogException if the connection is refused, or the playlist
     *   has been deleted in the meantime.
     */
    suspend fun updateChecked(edited: Playlist): UpdatedPlaylist {
        val next = normalize(edited)
        // Normalized like the edit, since a sync stores the addresses it finds
        // as they come, and those must not look changed for that alone.
        val before = normalize(byId(next.id) ?: throw CatalogException(PLAYLIST_GONE))
        val changed = connectionOf(next) != connectionOf(before)
        if (changed) verify(next) else validate(next)

        // Read again: the check can take many seconds, in which a sync may have
        // finished, or the playlist been removed on the TV. The read and the
        // write share one transaction, and the write is an UPDATE, so a
        // playlist removed in between is never brought back.
        val stored = db.withTransaction {
            val current = byId(next.id) ?: throw CatalogException(PLAYLIST_GONE)
            val stored = next.copy(
                epgUrl = epgUrlAfterEdit(before, next, connectionChanged = changed),
                lastSyncedAt = current.lastSyncedAt,
            )
            if (db.playlists().updateExisting(stored.toEntity()) == 0) {
                throw CatalogException(PLAYLIST_GONE)
            }
            stored
        }
        return UpdatedPlaylist(stored, connectionChanged = changed)
    }

    /** The fields that decide which account is used, and so need checking when they change. */
    private fun connectionOf(playlist: Playlist) = listOf(
        playlist.kind,
        playlist.serverUrl,
        playlist.username,
        playlist.password,
        playlist.m3uUrl,
    )

    /**
     * Removes a playlist. Its catalogue, progress and favourites go with it
     * through foreign keys; the metadata cache is not foreign-keyed, so its
     * entries for this playlist are dropped here. Otherwise a later playlist
     * that is given the same id would show this one's descriptions.
     */
    suspend fun delete(playlistId: Long) = db.withTransaction {
        db.playlists().delete(playlistId)
        val keys = metadataKeyPrefixes(playlistId)
        db.metadata().deleteWithPrefixes(keys[0], keys[1], keys[2], keys[3])
    }

    suspend fun byId(id: Long): Playlist? = db.playlists().byId(id)?.toModel()

    /**
     * Cleans user input.
     *
     * TV text entry is error-prone — a D-pad keyboard makes trailing spaces
     * and a missing scheme common — so a bare `host:port` is given `http://`
     * rather than rejected, which is what every other TV IPTV client does.
     */
    private fun normalize(playlist: Playlist): Playlist = playlist.copy(
        name = playlist.name.trim(),
        serverUrl = withScheme(playlist.serverUrl.trim()).trimEnd('/'),
        username = playlist.username.trim(),
        password = playlist.password.trim(),
        m3uUrl = withScheme(playlist.m3uUrl.trim()),
        epgUrl = playlist.epgUrl.trim().let { if (it.isEmpty()) "" else withScheme(it) },
        backupUrls = normalizedBackups(playlist),
    )

    /**
     * Backups cleaned like the primary address, without blanks, duplicates
     * or a copy of the primary — a trailing-slash variant included — so a
     * failover never retries the address that just failed.
     */
    private fun normalizedBackups(playlist: Playlist): List<String> {
        fun key(url: String) = url.trimEnd('/')
        val primary = if (playlist.isXtream) playlist.serverUrl else playlist.m3uUrl
        val primaryKey = key(withScheme(primary.trim()))
        return playlist.backupUrls
            .map { withScheme(it.trim()).let { url -> if (playlist.isXtream) url.trimEnd('/') else url } }
            .filter { it.isNotEmpty() && key(it) != primaryKey }
            .distinctBy(::key)
    }

    private fun withScheme(url: String): String = when {
        url.isEmpty() -> url
        url.startsWith("http://", ignoreCase = true) -> url
        url.startsWith("https://", ignoreCase = true) -> url
        else -> "http://$url"
    }

    /** Checks an already normalized playlist for completeness and against its provider. */
    private suspend fun verify(playlist: Playlist) {
        validate(playlist)
        when (playlist.kind) {
            PlaylistKind.XTREAM -> {
                val auth = xtream.authenticate(playlist)
                val user = auth.userInfo
                    ?: throw CatalogException(
                        "The address answered, but not with an Xtream API response. " +
                            "Check that it is the panel's base URL, with no path."
                    )
                if (!user.isActive) {
                    throw CatalogException(
                        "The provider reports this account as \"${user.status ?: "inactive"}\"."
                    )
                }
            }
            PlaylistKind.M3U -> probeM3u(playlist.m3uUrl)
        }
    }

    private fun validate(playlist: Playlist) {
        if (playlist.name.isEmpty()) throw CatalogException("Give the playlist a name.")
        when (playlist.kind) {
            PlaylistKind.XTREAM -> {
                if (playlist.serverUrl.isEmpty()) throw CatalogException("Enter the server address.")
                if (playlist.username.isEmpty()) throw CatalogException("Enter the username.")
                if (playlist.password.isEmpty()) throw CatalogException("Enter the password.")
            }
            PlaylistKind.M3U -> {
                if (playlist.m3uUrl.isEmpty()) throw CatalogException("Enter the playlist URL.")
            }
        }
    }

    /**
     * Checks an M3U URL is reachable and looks like a playlist.
     *
     * Only the first bytes are read: a provider export can be hundreds of
     * megabytes, and downloading it twice — once to validate, once to import —
     * would double the slowest part of onboarding. A `HEAD` would be cheaper
     * still, but many providers answer it with a 405.
     */
    private suspend fun probeM3u(url: String) = withContext(Dispatchers.IO) {
        val request = try {
            Request.Builder()
                .url(url)
                .header("User-Agent", com.ondatv.data.remote.CATALOG_USER_AGENT)
                .header("Range", "bytes=0-2047")
                .build()
        } catch (_: IllegalArgumentException) {
            throw CatalogException("The address is not a valid URL.")
        }

        try {
            Http.catalog.useResponse(request, gate = Http.catalogGate(request)) { res ->
                if (!res.isSuccessful) {
                    throw CatalogException("The playlist URL returned HTTP ${res.code}.")
                }
                val head = res.body?.source()?.peek()?.readUtf8Line().orEmpty()
                // A playlist that does not start with #EXTM3U is still accepted if
                // it begins with a URL — plain M3U is valid and some providers
                // omit the header — but an HTML error page is rejected here rather
                // than producing a confusing empty catalogue later.
                if (head.removePrefix("\uFEFF").trimStart().startsWith("<")) {
                    throw CatalogException(
                        "That URL returned a web page, not a playlist. Check the link."
                    )
                }
            }
        } catch (e: IOException) {
            throw CatalogException("Could not reach that URL: ${redactErrorText(e.message.orEmpty())}", e)
        }
    }

    private companion object {
        const val PLAYLIST_GONE = "That playlist no longer exists."
    }
}

/** The `PlaybackKeys` prefixes of every media key that belongs to [playlistId]. */
internal fun metadataKeyPrefixes(playlistId: Long): List<String> = listOf(
    PlaybackKeys.movie(playlistId, 0),
    PlaybackKeys.series(playlistId, 0),
    PlaybackKeys.episode(playlistId, "0"),
    PlaybackKeys.live(playlistId, 0),
).map { it.substringBeforeLast(':') + ":" }
